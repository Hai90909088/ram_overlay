#define _GNU_SOURCE
#include "scanner.h"
#include "proc_maps.h"
#include "mem_pvm.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <inttypes.h>
#include <fcntl.h>
#include <pthread.h>
#include <unistd.h>

#define MAX_CANDIDATES 500000
#define MIN_REGION_BYTES 65536ULL
#define MAX_SCAN_THREADS 8
#define SCAN_SLICE_BYTES (4ULL * 1024 * 1024)
#define NEXT_MT_THRESHOLD 4096

int scanner_thread_count(void) {
    long ncpu = sysconf(_SC_NPROCESSORS_ONLN);
    if (ncpu < 1) ncpu = 1;
    if (ncpu > 4) ncpu = 4; // Up to 4 threads: fast memory scanning without starving system threads
    return (int)ncpu;
}

static int scanner_choose_threads(size_t work_items) {
    if (work_items <= 1) return 1;
    int max_t = scanner_thread_count();
    return (work_items < (size_t)max_t) ? (int)work_items : max_t;
}

// ---- IEEE 754 binary16 (FLOAT16) helpers ----------------------------------

static float f16_to_f32(uint16_t h) {
    uint32_t sign = ((uint32_t)(h & 0x8000u)) << 16;
    uint32_t exp  = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x03FFu;
    uint32_t f;
    if (exp == 0) {
        if (mant == 0) {
            f = sign;
        } else {
            exp = 127 - 15 + 1;
            while ((mant & 0x0400u) == 0) {
                mant <<= 1;
                exp--;
            }
            mant &= 0x03FFu;
            f = sign | (exp << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        f = sign | 0x7F800000u | (mant << 13);
    } else {
        f = sign | ((exp + (127 - 15)) << 23) | (mant << 13);
    }
    float out;
    memcpy(&out, &f, 4);
    return out;
}

static uint16_t f32_to_f16(float val) {
    uint32_t f;
    memcpy(&f, &val, 4);
    uint16_t sign = (uint16_t)((f >> 16) & 0x8000u);
    int32_t exp = (int32_t)((f >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = f & 0x007FFFFFu;
    if (exp <= 0) {
        if (exp < -10) return sign;
        mant |= 0x00800000u;
        uint32_t shift = (uint32_t)(14 - exp);
        return (uint16_t)(sign | (mant >> shift));
    } else if (exp >= 31) {
        return (uint16_t)(sign | 0x7C00u);
    }
    return (uint16_t)(sign | ((uint32_t)exp << 10) | (mant >> 13));
}

// ---- BigDouble (16-byte) helpers -------------------------------------------
static double read_bigdouble(const unsigned char *buf) {
    if (sizeof(long double) == 16) {
        long double ld;
        memcpy(&ld, buf, 16);
        return (double)ld;
    } else {
        double d;
        memcpy(&d, buf, 8);
        return d;
    }
}

size_t value_type_size(ValueType t) {
    switch (t) {
        case VAL_I8: case VAL_U8: return 1;
        case VAL_I16: case VAL_U16: case VAL_F16: return 2;
        case VAL_I32: case VAL_U32: case VAL_F32: return 4;
        case VAL_I64: case VAL_U64: case VAL_F64:
        case VAL_OBSCURED_INT: case VAL_OBSCURED_FLOAT: return 8;
        case VAL_BIGDOUBLE: return 16;
    }
    return 4;
}

const char *value_type_name(ValueType t) {
    switch (t) {
        case VAL_I8: return "BYTE";
        case VAL_U8: return "u8";
        case VAL_I16: return "SHORT";
        case VAL_U16: return "u16";
        case VAL_F16: return "FLOAT16";
        case VAL_I32: return "INT";
        case VAL_U32: return "u32";
        case VAL_I64: return "LONG";
        case VAL_U64: return "u64";
        case VAL_F32: return "FLOAT";
        case VAL_F64: return "DOUBLE";
        case VAL_BIGDOUBLE: return "BIGDOUBLE";
        case VAL_OBSCURED_INT: return "OBSCURED_INT";
        case VAL_OBSCURED_FLOAT: return "OBSCURED_FLOAT";
    }
    return "INT";
}

int parse_type(const char *s, ValueType *out) {
    struct { const char *name; ValueType t; } table[] = {
        {"i8", VAL_I8}, {"byte", VAL_I8},
        {"u8", VAL_U8},
        {"i16", VAL_I16}, {"short", VAL_I16},
        {"u16", VAL_U16},
        {"f16", VAL_F16}, {"float16", VAL_F16},
        {"i32", VAL_I32}, {"int", VAL_I32},
        {"u32", VAL_U32},
        {"i64", VAL_I64}, {"long", VAL_I64},
        {"u64", VAL_U64},
        {"f32", VAL_F32}, {"float", VAL_F32},
        {"f64", VAL_F64}, {"double", VAL_F64},
        {"f128", VAL_BIGDOUBLE}, {"bigdouble", VAL_BIGDOUBLE},
        {"obscured_int", VAL_OBSCURED_INT},
        {"obscured_float", VAL_OBSCURED_FLOAT},
    };
    for (size_t i = 0; i < sizeof(table) / sizeof(table[0]); i++) {
        if (strcasecmp(s, table[i].name) == 0) { *out = table[i].t; return 0; }
    }
    return -1;
}

void parse_value(ValueType type, const char *s, unsigned char *out) {
    memset(out, 0, 16);
    int base = (s[0] == '0' && (s[1] == 'x' || s[1] == 'X')) ? 16 : 10;
    switch (type) {
        case VAL_I8:  { int8_t v = (int8_t)strtol(s, NULL, base); memcpy(out, &v, 1); break; }
        case VAL_U8:  { uint8_t v = (uint8_t)strtoul(s, NULL, base); memcpy(out, &v, 1); break; }
        case VAL_I16: { int16_t v = (int16_t)strtol(s, NULL, base); memcpy(out, &v, 2); break; }
        case VAL_U16: { uint16_t v = (uint16_t)strtoul(s, NULL, base); memcpy(out, &v, 2); break; }
        case VAL_F16: { uint16_t h = f32_to_f16(strtof(s, NULL)); memcpy(out, &h, 2); break; }
        case VAL_I32: { int32_t v = (int32_t)strtol(s, NULL, base); memcpy(out, &v, 4); break; }
        case VAL_U32: { uint32_t v = (uint32_t)strtoul(s, NULL, base); memcpy(out, &v, 4); break; }
        case VAL_I64: { int64_t v = strtoll(s, NULL, base); memcpy(out, &v, 8); break; }
        case VAL_U64: { uint64_t v = strtoull(s, NULL, base); memcpy(out, &v, 8); break; }
        case VAL_F32: { float v = strtof(s, NULL); memcpy(out, &v, 4); break; }
        case VAL_F64: { double v = strtod(s, NULL); memcpy(out, &v, 8); break; }
        case VAL_BIGDOUBLE: {
            if (sizeof(long double) == 16) {
                long double ld = strtold(s, NULL);
                memcpy(out, &ld, 16);
            } else {
                double d = strtod(s, NULL);
                memcpy(out, &d, 8);
            }
            break;
        }
        case VAL_OBSCURED_INT: {
            // Luu gia tri int32 muc tieu vao 4 byte dau (dung khi match)
            int32_t v = (int32_t)strtol(s, NULL, base);
            memcpy(out, &v, 4);
            break;
        }
        case VAL_OBSCURED_FLOAT: {
            float v = strtof(s, NULL);
            memcpy(out, &v, 4);
            break;
        }
    }
}

static int32_t decode_obscured_int(const unsigned char *buf) {
    uint32_t u0, u1;
    memcpy(&u0, buf, 4);
    memcpy(&u1, buf + 4, 4);
    return (int32_t)(u0 ^ u1);
}

static float decode_obscured_float(const unsigned char *buf) {
    uint32_t u0, u1;
    memcpy(&u0, buf, 4);
    memcpy(&u1, buf + 4, 4);
    uint32_t bits = u0 ^ u1;
    float f;
    memcpy(&f, &bits, 4);
    return f;
}

void print_value(FILE *out, ValueType type, const unsigned char *buf) {
    switch (type) {
        case VAL_I8:  { int8_t v; memcpy(&v, buf, 1); fprintf(out, "%d", v); break; }
        case VAL_U8:  { uint8_t v; memcpy(&v, buf, 1); fprintf(out, "%u", v); break; }
        case VAL_I16: { int16_t v; memcpy(&v, buf, 2); fprintf(out, "%d", v); break; }
        case VAL_U16: { uint16_t v; memcpy(&v, buf, 2); fprintf(out, "%u", v); break; }
        case VAL_F16: { uint16_t h; memcpy(&h, buf, 2); fprintf(out, "%g", f16_to_f32(h)); break; }
        case VAL_I32: { int32_t v; memcpy(&v, buf, 4); fprintf(out, "%d", v); break; }
        case VAL_U32: { uint32_t v; memcpy(&v, buf, 4); fprintf(out, "%u", v); break; }
        case VAL_I64: { int64_t v; memcpy(&v, buf, 8); fprintf(out, "%" PRId64, v); break; }
        case VAL_U64: { uint64_t v; memcpy(&v, buf, 8); fprintf(out, "%" PRIu64, v); break; }
        case VAL_F32: { float v; memcpy(&v, buf, 4); fprintf(out, "%g", v); break; }
        case VAL_F64: { double v; memcpy(&v, buf, 8); fprintf(out, "%g", v); break; }
        case VAL_BIGDOUBLE: { fprintf(out, "%g", read_bigdouble(buf)); break; }
        case VAL_OBSCURED_INT: { fprintf(out, "%d", decode_obscured_int(buf)); break; }
        case VAL_OBSCURED_FLOAT: { fprintf(out, "%g", decode_obscured_float(buf)); break; }
    }
}

int compare_numeric(ValueType type, const unsigned char *a, const unsigned char *b) {
    switch (type) {
        case VAL_I8:  { int8_t x,y; memcpy(&x,a,1); memcpy(&y,b,1); return (x>y)-(x<y); }
        case VAL_U8:  { uint8_t x,y; memcpy(&x,a,1); memcpy(&y,b,1); return (x>y)-(x<y); }
        case VAL_I16: { int16_t x,y; memcpy(&x,a,2); memcpy(&y,b,2); return (x>y)-(x<y); }
        case VAL_U16: { uint16_t x,y; memcpy(&x,a,2); memcpy(&y,b,2); return (x>y)-(x<y); }
        case VAL_F16: {
            uint16_t hx, hy; memcpy(&hx,a,2); memcpy(&hy,b,2);
            float x = f16_to_f32(hx), y = f16_to_f32(hy);
            return (x>y)-(x<y);
        }
        case VAL_I32: { int32_t x,y; memcpy(&x,a,4); memcpy(&y,b,4); return (x>y)-(x<y); }
        case VAL_U32: { uint32_t x,y; memcpy(&x,a,4); memcpy(&y,b,4); return (x>y)-(x<y); }
        case VAL_I64: { int64_t x,y; memcpy(&x,a,8); memcpy(&y,b,8); return (x>y)-(x<y); }
        case VAL_U64: { uint64_t x,y; memcpy(&x,a,8); memcpy(&y,b,8); return (x>y)-(x<y); }
        case VAL_F32: { float x,y; memcpy(&x,a,4); memcpy(&y,b,4); return (x>y)-(x<y); }
        case VAL_F64: { double x,y; memcpy(&x,a,8); memcpy(&y,b,8); return (x>y)-(x<y); }
        case VAL_BIGDOUBLE: {
            if (sizeof(long double) == 16) {
                long double x, y; memcpy(&x,a,16); memcpy(&y,b,16);
                return (x>y)-(x<y);
            }
            double x = read_bigdouble(a), y = read_bigdouble(b);
            return (x>y)-(x<y);
        }
        case VAL_OBSCURED_INT: {
            int32_t x = decode_obscured_int(a), y = decode_obscured_int(b);
            return (x>y)-(x<y);
        }
        case VAL_OBSCURED_FLOAT: {
            float x = decode_obscured_float(a), y = decode_obscured_float(b);
            return (x>y)-(x<y);
        }
    }
    return 0;
}

int write_typed_value(int pid, uint64_t addr, ValueType type, const char *val_str) {
    unsigned char buf[16];
    parse_value(type, val_str, buf);
    size_t vsize = value_type_size(type);

    if (type == VAL_OBSCURED_INT || type == VAL_OBSCURED_FLOAT) {
        uint32_t target_bits = 0;
        memcpy(&target_bits, buf, 4);
        uint32_t pair[2] = {0, 0};
        if (mem_read_pvm((pid_t)pid, addr, pair, 8) != 8 || pair[0] == 0) {
            pair[0] = 0x13572468u;
        }
        pair[1] = pair[0] ^ target_bits;
        return mem_write_pvm((pid_t)pid, addr, pair, 8) == 8 ? 0 : -1;
    }

    return mem_write_pvm((pid_t)pid, addr, buf, vsize) == (ssize_t)vsize ? 0 : -1;
}

// ---- Memory region classification ------------------------------------------

static uint32_t classify_region(const MemRegion *r) {
    const char *p = r->pathname;
    if (p[0] == '\0') return REG_ANON;
    if (strstr(p, "dalvik-") || strstr(p, "dalvik-cache")) return REG_JAVA_HEAP;
    if (strstr(p, "[stack") || strstr(p, "stack_and_tls")) return REG_STACK;
    if (strstr(p, "ashmem") || strstr(p, "memfd")) return REG_ASHMEM;
    if (strstr(p, ".bss")) return REG_CPP_BSS;
    if (strstr(p, "scudo") || strstr(p, "malloc") ||
        strcmp(p, "[heap]") == 0 || strstr(p, "tcmalloc")) return REG_CPP_ALLOC;
    if (strstr(p, ".so")) {
        if (strchr(r->perms, 'w')) return REG_CPP_DATA;
        return REG_NATIVE_LIBS;
    }
    if (p[0] == '[') return REG_ANON;
    return REG_FILES;
}

void regions_get_sizes(int pid, uint64_t sizes_out[9]) {
    memset(sizes_out, 0, sizeof(uint64_t) * 9);
    MemMap map;
    if (mem_map_load(pid, &map) != 0) return;

    for (size_t i = 0; i < map.count; i++) {
        const MemRegion *r = &map.regions[i];
        if (!strchr(r->perms, 'r')) continue;
        uint64_t sz = r->end - r->start;
        uint32_t bit = classify_region(r);
        for (int b = 0; b < 9; b++) {
            if (bit == (1u << b)) {
                sizes_out[b] += sz;
                break;
            }
        }
    }
    mem_map_free(&map);
}

static int should_scan_region_default(const MemRegion *r) {
    if (!strchr(r->perms, 'r')) return 0;
    if (!strchr(r->perms, 'w')) return 0;
    if (r->perms[3] != 'p') return 0;
    if (strstr(r->pathname, "cfi shadow")) return 0;

    uint64_t size = (uint64_t)(r->end - r->start);

    if (r->pathname[0] && r->pathname[0] != '[') {
        if (strstr(r->pathname, ".so")) return 0;
        if (strstr(r->pathname, ".dex")) return 0;
        if (strstr(r->pathname, ".art")) return 0;
        if (strstr(r->pathname, ".oat")) return 0;
        if (strstr(r->pathname, ".vdex")) return 0;
        if (strstr(r->pathname, ".apk")) return 0;
        if (strstr(r->pathname, "/dev/")) return 0;
        return 1;
    }

    if (r->pathname[0] == '[' &&
        (strstr(r->pathname, "[heap]") || strstr(r->pathname, "[stack]"))) {
        return 1;
    }

    if (size < MIN_REGION_BYTES) return 0;
    if (strstr(r->pathname, "dalvik-")) return 0;
    if (strstr(r->pathname, "libc_malloc")) return 0;
    return 1;
}

static int should_scan_region_mask(const MemRegion *r, uint32_t region_mask) {
    if (region_mask == REG_DEFAULT) return should_scan_region_default(r);

    if (!strchr(r->perms, 'r')) return 0;
    if (strstr(r->pathname, "cfi shadow")) return 0;
    if (strstr(r->pathname, "/dev/") && !(region_mask & REG_ASHMEM)) return 0;

    uint32_t cat = classify_region(r);
    if ((cat & region_mask) == 0) return 0;

    // Cho phep doc Native Libraries r--p hoac r-xp chi khi user chon rieng Native Libraries
    if (!strchr(r->perms, 'w') && cat != REG_NATIVE_LIBS) return 0;
    if (r->perms[3] != 'p' && cat != REG_ASHMEM && cat != REG_NATIVE_LIBS) return 0;

    uint64_t size = (uint64_t)(r->end - r->start);
    if (cat == REG_ANON && size < MIN_REGION_BYTES) return 0;
    return 1;
}

// --- KPM resident-page lookup (replaces /proc/<pid>/pagemap) ----------------

static size_t kpm_resident_lower_bound(const struct hmkpm_region_entry *regs, size_t n, uint64_t addr) {
    size_t lo = 0, hi = n;
    while (lo < hi) {
        size_t mid = lo + (hi - lo) / 2;
        uint64_t end = regs[mid].start_va + regs[mid].size;
        if (end <= addr) lo = mid + 1;
        else hi = mid;
    }
    return lo;
}

int result_push_typed(ScanResult *r, uint64_t addr, ValueType type, const unsigned char *value, size_t value_size) {
    if (r->count >= MAX_CANDIDATES) return -1;
    if (r->count == r->capacity) {
        size_t newcap = r->capacity ? r->capacity * 2 : 4096;
        Candidate *tmp = realloc(r->items, sizeof(Candidate) * newcap);
        if (!tmp) return -1;
        r->items = tmp;
        r->capacity = newcap;
    }
    Candidate *c = &r->items[r->count++];
    c->addr = addr;
    c->type = type;
    memset(c->last_value, 0, sizeof(c->last_value));
    if (value_size > sizeof(c->last_value)) value_size = sizeof(c->last_value);
    memcpy(c->last_value, value, value_size);
    return 0;
}

static int match_value_at(const unsigned char *p, ValueType type, const unsigned char *target) {
    if (type == VAL_OBSCURED_INT) {
        uint32_t u0, u1, t;
        memcpy(&u0, p, 4);
        memcpy(&u1, p + 4, 4);
        memcpy(&t, target, 4);
        return (u0 != 0 && u1 != 0 && (u0 ^ u1) == t);
    }
    if (type == VAL_OBSCURED_FLOAT) {
        uint32_t u0, u1, t;
        memcpy(&u0, p, 4);
        memcpy(&u1, p + 4, 4);
        memcpy(&t, target, 4);
        return (u0 != 0 && u1 != 0 && (u0 ^ u1) == t);
    }
    return memcmp(p, target, value_type_size(type)) == 0;
}

static void scan_buffer_for_types(const unsigned char *buf, size_t got, uint64_t base_addr,
                                  uint64_t scan_end_limit,
                                  const ValueType *types, size_t ntypes,
                                  const unsigned char values[][16],
                                  ScanResult *out, int *capped,
                                  size_t *global_found, int *global_capped) {
    if (base_addr >= scan_end_limit) return;
    size_t max_start_off = (size_t)(scan_end_limit - base_addr);
    size_t before = out->count;

    for (size_t ti = 0; ti < ntypes && !(*capped); ti++) {
        ValueType t = types[ti];
        size_t vsz = value_type_size(t);
        if (got < vsz) continue;
        size_t limit_off = got - vsz + 1;
        if (limit_off > max_start_off) limit_off = max_start_off;
        if (limit_off == 0) continue;

        const unsigned char *target = values[ti];

        if (t == VAL_OBSCURED_INT || t == VAL_OBSCURED_FLOAT) {
            for (size_t off = 0; off < limit_off; off += 4) {
                if (match_value_at(buf + off, t, target)) {
                    if (result_push_typed(out, base_addr + off, t, buf + off, vsz) != 0) {
                        *capped = 1;
                        break;
                    }
                }
            }
            continue;
        }

        switch (vsz) {
            case 1: {
                uint8_t tv = target[0];
                size_t off = 0;
                while (off < limit_off) {
                    const unsigned char *hit = memchr(buf + off, tv, limit_off - off);
                    if (!hit) break;
                    size_t h_off = (size_t)(hit - buf);
                    if (result_push_typed(out, base_addr + h_off, t, hit, 1) != 0) {
                        *capped = 1;
                        break;
                    }
                    off = h_off + 1;
                }
                break;
            }
            case 2:
            case 4:
            case 8: {
                uint8_t b0 = target[0];
                size_t off = 0;
                while (off < limit_off) {
                    const unsigned char *hit = memchr(buf + off, b0, limit_off - off);
                    if (!hit) break;
                    size_t h_off = (size_t)(hit - buf);
                    if (memcmp(hit, target, vsz) == 0) {
                        if (result_push_typed(out, base_addr + h_off, t, hit, vsz) != 0) {
                            *capped = 1;
                            break;
                        }
                    }
                    off = h_off + 1;
                }
                break;
            }
            default:
                for (size_t off = 0; off < limit_off; off++) {
                    if (match_value_at(buf + off, t, target)) {
                        if (result_push_typed(out, base_addr + off, t, buf + off, vsz) != 0) {
                            *capped = 1;
                            break;
                        }
                    }
                }
                break;
        }
    }

    size_t added = out->count - before;
    if (added > 0 && global_found) {
        size_t total = __atomic_add_fetch(global_found, added, __ATOMIC_RELAXED);
        if (total >= MAX_CANDIDATES) {
            *capped = 1;
            if (global_capped) __atomic_store_n(global_capped, 1, __ATOMIC_RELAXED);
        }
    } else if (*capped && global_capped) {
        __atomic_store_n(global_capped, 1, __ATOMIC_RELAXED);
    }
}

#define RUN_BATCH_IOV 32
#define SCAN_READ_CHUNK (256 * 1024)
#define SCAN_CHUNK_STRIDE (SCAN_READ_CHUNK + 16)
#define SCAN_BATCH_BYTES (SCAN_CHUNK_STRIDE * RUN_BATCH_IOV)

static void flush_run_batch(int pid, unsigned char *buf,
                            const uint64_t *base_addrs, const uint64_t *scan_limits,
                            const size_t *buf_offs, const size_t *lens, size_t nbatch,
                            const ValueType *types, size_t ntypes,
                            const unsigned char values[][16],
                            ScanResult *out, int *capped,
                            size_t *global_found, int *global_capped) {
    if (!kpm_is_available()) return;

    unsigned char *dsts[RUN_BATCH_IOV];
    size_t got_lens[RUN_BATCH_IOV];
    for (size_t i = 0; i < nbatch; i++) {
        dsts[i] = buf + buf_offs[i];
        got_lens[i] = 0;
    }

    if (kpm_has_feature(HMKPM_FEATURE_READ_BATCH) &&
        mem_batch_read_spans((pid_t)pid, base_addrs, lens, dsts, got_lens, nbatch) == 0) {
        for (size_t i = 0; i < nbatch && !(*capped); i++) {
            if (global_capped && __atomic_load_n(global_capped, __ATOMIC_RELAXED)) {
                *capped = 1;
                break;
            }
            if (got_lens[i] > 0) {
                scan_buffer_for_types(dsts[i], got_lens[i], base_addrs[i], scan_limits[i],
                                      types, ntypes, values, out, capped,
                                      global_found, global_capped);
            }
        }
        return;
    }

    for (size_t i = 0; i < nbatch && !(*capped); i++) {
        if (global_capped && __atomic_load_n(global_capped, __ATOMIC_RELAXED)) {
            *capped = 1;
            break;
        }
        ssize_t got = mem_read_pvm((pid_t)pid, base_addrs[i], dsts[i], lens[i]);
        if (got > 0) {
            scan_buffer_for_types(dsts[i], (size_t)got, base_addrs[i], scan_limits[i],
                                  types, ntypes, values, out, capped,
                                  global_found, global_capped);
        }
    }
}

typedef struct {
    uint64_t start;
    uint64_t scan_end;
    uint64_t region_end;
} ScanTask;

typedef struct {
    int pid;
    const ValueType *types;
    size_t ntypes;
    size_t max_vsz;
    const unsigned char (*values)[16];
    const ScanTask *tasks;
    size_t ntasks;
    size_t next_task;
    size_t global_found;
    int global_capped;
} ScanFirstShared;

typedef struct {
    ScanFirstShared *shared;
    ScanResult res;
    int alloc_failed;
} ScanFirstWorker;

static void *scan_first_worker_fn(void *arg) {
    ScanFirstWorker *w = (ScanFirstWorker *)arg;
    ScanFirstShared *s = w->shared;

    w->res.items = NULL;
    w->res.count = 0;
    w->res.capacity = 0;
    w->res.type = s->types[0];
    w->alloc_failed = 0;

    unsigned char *buf = malloc(SCAN_BATCH_BYTES);
    if (!buf) {
        w->alloc_failed = 1;
        return NULL;
    }

    uint64_t batch_base[RUN_BATCH_IOV];
    uint64_t batch_limit[RUN_BATCH_IOV];
    size_t batch_off[RUN_BATCH_IOV];
    size_t batch_len[RUN_BATCH_IOV];
    size_t nbatch = 0;
    size_t batch_bytes = 0;
    int capped = 0;
    uint64_t overlap = (uint64_t)(s->max_vsz > 0 ? s->max_vsz - 1 : 0);

    while (!capped) {
        if (__atomic_load_n(&s->global_capped, __ATOMIC_RELAXED)) {
            capped = 1;
            break;
        }
        size_t tidx = __atomic_fetch_add(&s->next_task, 1, __ATOMIC_RELAXED);
        if (tidx >= s->ntasks) break;

        const ScanTask *task = &s->tasks[tidx];
        uint64_t read_end = task->scan_end + overlap;
        if (read_end < task->scan_end || read_end > task->region_end) read_end = task->region_end;

        uint64_t addr = task->start;
        while (addr < task->scan_end && !capped) {
            if (__atomic_load_n(&s->global_capped, __ATOMIC_RELAXED)) {
                capped = 1;
                break;
            }
            uint64_t chunk_scan_end = addr + SCAN_READ_CHUNK;
            if (chunk_scan_end < addr || chunk_scan_end > task->scan_end) {
                chunk_scan_end = task->scan_end;
            }
            uint64_t chunk_read_end = chunk_scan_end + overlap;
            if (chunk_read_end < chunk_scan_end || chunk_read_end > read_end) {
                chunk_read_end = read_end;
            }
            size_t want = (size_t)(chunk_read_end - addr);
            if (nbatch == RUN_BATCH_IOV || batch_bytes + want > SCAN_BATCH_BYTES) {
                flush_run_batch(s->pid, buf,
                                batch_base, batch_limit, batch_off, batch_len, nbatch,
                                s->types, s->ntypes, s->values,
                                &w->res, &capped, &s->global_found, &s->global_capped);
                nbatch = 0;
                batch_bytes = 0;
                if (capped) break;
            }
            batch_base[nbatch] = addr;
            batch_limit[nbatch] = chunk_scan_end;
            batch_off[nbatch] = batch_bytes;
            batch_len[nbatch] = want;
            nbatch++;
            batch_bytes += want;
            addr = chunk_scan_end;
        }
    }

    if (nbatch > 0 && !capped) {
        flush_run_batch(s->pid, buf,
                        batch_base, batch_limit, batch_off, batch_len, nbatch,
                        s->types, s->ntypes, s->values,
                        &w->res, &capped, &s->global_found, &s->global_capped);
    }

    free(buf);
    return NULL;
}

static int cmp_candidate_addr(const void *a, const void *b) {
    const Candidate *ca = (const Candidate *)a;
    const Candidate *cb = (const Candidate *)b;
    if (ca->addr < cb->addr) return -1;
    if (ca->addr > cb->addr) return 1;
    return ((int)ca->type > (int)cb->type) - ((int)ca->type < (int)cb->type);
}

static int value_type_to_kpm_scan_type(ValueType t, uint8_t *out_kpm_type) {
    switch (t) {
        case VAL_I8:  *out_kpm_type = HMKPM_SCAN_TYPE_I8;  return 1;
        case VAL_U8:  *out_kpm_type = HMKPM_SCAN_TYPE_U8;  return 1;
        case VAL_I16: *out_kpm_type = HMKPM_SCAN_TYPE_I16; return 1;
        case VAL_U16: *out_kpm_type = HMKPM_SCAN_TYPE_U16; return 1;
        case VAL_I32: *out_kpm_type = HMKPM_SCAN_TYPE_I32; return 1;
        case VAL_U32: *out_kpm_type = HMKPM_SCAN_TYPE_U32; return 1;
        case VAL_I64: *out_kpm_type = HMKPM_SCAN_TYPE_I64; return 1;
        case VAL_U64: *out_kpm_type = HMKPM_SCAN_TYPE_U64; return 1;
        case VAL_F32: *out_kpm_type = HMKPM_SCAN_TYPE_F32; return 1;
        case VAL_F64: *out_kpm_type = HMKPM_SCAN_TYPE_F64; return 1;
        default: return 0;
    }
}

static uint64_t pack_scalar_u64(ValueType t, const unsigned char *buf) {
    uint64_t v = 0;
    size_t vsz = value_type_size(t);
    if (vsz > 8) vsz = 8;
    memcpy(&v, buf, vsz);
    return v;
}

static size_t collect_scan_ranges(const MemMap *map, uint32_t region_mask,
                                  struct hmkpm_scan_range **out_ranges) {
    struct hmkpm_scan_range *ranges = NULL;
    size_t nranges = 0, cap_ranges = 0;
    for (size_t i = 0; i < map->count; i++) {
        const MemRegion *r = &map->regions[i];
        if (!should_scan_region_mask(r, region_mask)) continue;
        if (r->end <= r->start) continue;
        if (nranges == cap_ranges) {
            size_t newcap = cap_ranges ? cap_ranges * 2 : 128;
            struct hmkpm_scan_range *tmp = realloc(ranges, sizeof(*tmp) * newcap);
            if (!tmp) { free(ranges); *out_ranges = NULL; return 0; }
            ranges = tmp;
            cap_ranges = newcap;
        }
        ranges[nranges].start_va = r->start;
        ranges[nranges].size = r->end - r->start;
        nranges++;
    }
    *out_ranges = ranges;
    return nranges;
}

static int try_kpm_scan_single(int pid, const struct hmkpm_scan_range *ranges, size_t nranges,
                               ValueType type, const unsigned char *target_val,
                               ScanResult *out, int *out_capped) {
    uint8_t ktype = 0;
    if (!value_type_to_kpm_scan_type(type, &ktype)) return -1;
    if (!kpm_has_feature(HMKPM_FEATURE_SCAN_KERNEL)) return -1;
    if (nranges == 0 || out->count >= MAX_CANDIDATES) {
        if (out->count >= MAX_CANDIDATES) *out_capped = 1;
        return 0;
    }

    size_t vsz = value_type_size(type);
    uint64_t exact_u64 = pack_scalar_u64(type, target_val);
    uint32_t base_flags = HMKPM_SCAN_FLAG_WITH_VALUES | HMKPM_SCAN_FLAG_LOW_CONTENTION;

    size_t r_off = 0;
    while (r_off < nranges && out->count < MAX_CANDIDATES) {
        uint32_t chunk_r = (uint32_t)(nranges - r_off);
        if (chunk_r > HMKPM_MAX_SCAN_RANGES) chunk_r = HMKPM_MAX_SCAN_RANGES;

        uint32_t resume_idx = 0;
        uint64_t resume_va = 0;
        int is_resume = 0;

        while (out->count < MAX_CANDIDATES) {
            uint32_t rem_cap = (uint32_t)(MAX_CANDIDATES - out->count);
            size_t hdr_sz = sizeof(struct hmkpm_scan_hdr);
            size_t rng_sz = (size_t)chunk_r * sizeof(struct hmkpm_scan_range);
            size_t match_sz = (size_t)rem_cap * sizeof(struct hmkpm_scan_val_match);
            size_t total_len = hdr_sz + rng_sz + match_sz;

            unsigned char *pkt = malloc(total_len);
            if (!pkt) return -1;

            struct hmkpm_scan_hdr *hdr = (struct hmkpm_scan_hdr *)pkt;
            memset(hdr, 0, hdr_sz);
            hdr->pid = (int32_t)pid;
            hdr->type = ktype;
            hdr->op = HMKPM_SCAN_OP_EXACT;
            hdr->align = 1;
            hdr->flags = (uint8_t)(base_flags | (is_resume ? HMKPM_SCAN_FLAG_RESUME : 0U));
            hdr->range_count = chunk_r;
            hdr->max_matches = rem_cap;
            if (is_resume) {
                hdr->resume_range_idx = resume_idx;
                hdr->resume_va = resume_va;
            }
            hdr->criteria.exact.val = exact_u64;

            memcpy(pkt + hdr_sz, ranges + r_off, rng_sz);

            long ret = kpm_raw_syscall(HMKPM_MAGIC_SCAN_KERNEL, pkt, total_len);
            if (ret != 0) {
                free(pkt);
                return -1;
            }

            size_t stored = (size_t)hdr->matches_found;
            if (stored > rem_cap) stored = rem_cap;
            uint32_t status = hdr->scan_status;
            uint32_t next_idx = hdr->resume_range_idx;
            uint64_t next_va = hdr->resume_va;

            if (stored > 0) {
                const struct hmkpm_scan_val_match *m =
                    (const struct hmkpm_scan_val_match *)(pkt + hdr_sz + rng_sz);
                size_t need_cap = out->count + stored;
                if (need_cap > out->capacity) {
                    size_t new_cap = out->capacity ? out->capacity * 2 : 4096;
                    while (new_cap < need_cap) new_cap *= 2;
                    Candidate *tmp = realloc(out->items, sizeof(Candidate) * new_cap);
                    if (!tmp) {
                        free(pkt);
                        return -1;
                    }
                    out->items = tmp;
                    out->capacity = new_cap;
                }
                for (size_t i = 0; i < stored; i++) {
                    Candidate *c = &out->items[out->count++];
                    c->addr = m[i].va;
                    c->type = type;
                    memset(c->last_value, 0, sizeof(c->last_value));
                    memcpy(c->last_value, &m[i].value, vsz);
                }
            }

            free(pkt);

            if (out->count >= MAX_CANDIDATES) {
                *out_capped = 1;
                return 0;
            }
            if (status != HMKPM_SCAN_STATUS_TRUNCATED || next_idx >= chunk_r) {
                break;
            }
            is_resume = 1;
            resume_idx = next_idx;
            resume_va = next_va;
        }

        r_off += chunk_r;
    }

    return 0;
}

int scan_first_ex(int pid, const ValueType *types, size_t ntypes,
                  uint32_t region_mask, const unsigned char values[][16], ScanResult *out) {
    if (ntypes == 0 || !kpm_is_available()) return -1;

    MemMap map;
    if (mem_map_load(pid, &map) != 0) return -1;

    out->items = NULL;
    out->count = 0;
    out->capacity = 0;
    out->type = types[0];

    int kpm_capped = 0;
    ValueType fallback_types[16];
    unsigned char fallback_vals[16][16];
    size_t nfallback = 0;

    if (kpm_has_feature(HMKPM_FEATURE_SCAN_KERNEL)) {
        struct hmkpm_scan_range *ranges = NULL;
        size_t nranges = collect_scan_ranges(&map, region_mask, &ranges);

        int kernel_ok = 1;
        for (size_t i = 0; i < ntypes; i++) {
            uint8_t ktype = 0;
            if (value_type_to_kpm_scan_type(types[i], &ktype)) {
                if (nranges > 0 &&
                    try_kpm_scan_single(pid, ranges, nranges, types[i], values[i], out, &kpm_capped) != 0) {
                    kernel_ok = 0;
                    break;
                }
            } else {
                fallback_types[nfallback] = types[i];
                memcpy(fallback_vals[nfallback], values[i], 16);
                nfallback++;
            }
        }
        free(ranges);

        if (!kernel_ok) {
            scan_result_free(out);
            nfallback = ntypes;
            for (size_t i = 0; i < ntypes; i++) {
                fallback_types[i] = types[i];
                memcpy(fallback_vals[i], values[i], 16);
            }
            kpm_capped = 0;
        } else if (nfallback == 0 || kpm_capped) {
            mem_map_free(&map);
            if (out->count > 1) {
                qsort(out->items, out->count, sizeof(Candidate), cmp_candidate_addr);
            }
            return kpm_capped ? 1 : 0;
        }
    } else {
        nfallback = ntypes;
        for (size_t i = 0; i < ntypes; i++) {
            fallback_types[i] = types[i];
            memcpy(fallback_vals[i], values[i], 16);
        }
    }

    size_t max_vsz = 1;
    for (size_t i = 0; i < nfallback; i++) {
        size_t sz = value_type_size(fallback_types[i]);
        if (sz > max_vsz) max_vsz = sz;
    }

    // Dung KPM ENUM_REGIONS de chi quet cac trang vat ly dang hien dien (PGD->PTE), bo /proc/pid/pagemap
    struct hmkpm_region_entry *res_regs = NULL;
    size_t n_res = 0;
    uint32_t enum_flags = (region_mask == REG_DEFAULT) ? HMKPM_ENUM_FLAG_WRITABLE_ONLY : 0U;
    int have_res = (kpm_enum_regions((pid_t)pid, 0, 0, enum_flags, &res_regs, &n_res) == 0);

    ScanTask *tasks = NULL;
    size_t ntasks = 0, cap_tasks = 0;
    for (size_t i = 0; i < map.count; i++) {
        const MemRegion *r = &map.regions[i];
        if (!should_scan_region_mask(r, region_mask)) continue;

        if (have_res) {
            if (n_res == 0) continue;
            size_t ri = kpm_resident_lower_bound(res_regs, n_res, r->start);
            while (ri < n_res && res_regs[ri].start_va < r->end) {
                uint64_t rs = res_regs[ri].start_va;
                uint64_t re = rs + res_regs[ri].size;
                if (rs < r->start) rs = r->start;
                if (re > r->end) re = r->end;
                uint64_t pos = rs;
                while (pos < re) {
                    uint64_t next = pos + SCAN_SLICE_BYTES;
                    if (next < pos || next > re) next = re;
                    if (ntasks == cap_tasks) {
                        size_t newcap = cap_tasks ? cap_tasks * 2 : 128;
                        ScanTask *tmp = realloc(tasks, sizeof(ScanTask) * newcap);
                        if (!tmp) {
                            free(tasks); free(res_regs); mem_map_free(&map); scan_result_free(out);
                            return -1;
                        }
                        tasks = tmp;
                        cap_tasks = newcap;
                    }
                    tasks[ntasks].start = pos;
                    tasks[ntasks].scan_end = next;
                    tasks[ntasks].region_end = re;
                    ntasks++;
                    pos = next;
                }
                ri++;
            }
        } else {
            uint64_t pos = r->start;
            while (pos < r->end) {
                uint64_t next = pos + SCAN_SLICE_BYTES;
                if (next < pos || next > r->end) next = r->end;
                if (ntasks == cap_tasks) {
                    size_t newcap = cap_tasks ? cap_tasks * 2 : 128;
                    ScanTask *tmp = realloc(tasks, sizeof(ScanTask) * newcap);
                    if (!tmp) {
                        free(tasks); mem_map_free(&map); scan_result_free(out);
                        return -1;
                    }
                    tasks = tmp;
                    cap_tasks = newcap;
                }
                tasks[ntasks].start = pos;
                tasks[ntasks].scan_end = next;
                tasks[ntasks].region_end = r->end;
                ntasks++;
                pos = next;
            }
        }
    }

    free(res_regs);

    if (ntasks == 0) {
        free(tasks);
        mem_map_free(&map);
        if (out->count > 1) qsort(out->items, out->count, sizeof(Candidate), cmp_candidate_addr);
        return kpm_capped ? 1 : 0;
    }

    ScanFirstShared shared;
    memset(&shared, 0, sizeof(shared));
    shared.pid = pid;
    shared.types = fallback_types;
    shared.ntypes = nfallback;
    shared.max_vsz = max_vsz;
    shared.values = fallback_vals;
    shared.tasks = tasks;
    shared.ntasks = ntasks;
    shared.global_found = out->count;
    shared.global_capped = kpm_capped;

    int nthreads = scanner_choose_threads(ntasks);
    ScanFirstWorker workers[MAX_SCAN_THREADS];
    pthread_t tids[MAX_SCAN_THREADS];
    int created[MAX_SCAN_THREADS];
    memset(workers, 0, sizeof(workers));
    memset(created, 0, sizeof(created));

    for (int t = 0; t < nthreads; t++) {
        workers[t].shared = &shared;
    }

    if (nthreads == 1) {
        scan_first_worker_fn(&workers[0]);
    } else {
        for (int t = 1; t < nthreads; t++) {
            if (pthread_create(&tids[t], NULL, scan_first_worker_fn, &workers[t]) == 0) {
                created[t] = 1;
            }
        }
        scan_first_worker_fn(&workers[0]);
        for (int t = 1; t < nthreads; t++) {
            if (created[t]) pthread_join(tids[t], NULL);
        }
    }

    free(tasks);
    mem_map_free(&map);

    size_t extra_total = 0;
    int any_alloc_fail = 0;
    for (int t = 0; t < nthreads; t++) {
        if (workers[t].alloc_failed) any_alloc_fail = 1;
        extra_total += workers[t].res.count;
    }

    size_t base_count = out->count;
    size_t total = base_count + extra_total;
    int capped = shared.global_capped;
    if (total > MAX_CANDIDATES) {
        total = MAX_CANDIDATES;
        capped = 1;
    }

    if (total > base_count) {
        Candidate *tmp = realloc(out->items, sizeof(Candidate) * total);
        if (!tmp) {
            for (int t = 0; t < nthreads; t++) scan_result_free(&workers[t].res);
            scan_result_free(out);
            return -1;
        }
        out->items = tmp;
        out->capacity = total;
        size_t dst_off = base_count;
        for (int t = 0; t < nthreads && dst_off < total; t++) {
            size_t take = workers[t].res.count;
            if (take > total - dst_off) take = total - dst_off;
            if (take > 0) {
                memcpy(out->items + dst_off, workers[t].res.items, sizeof(Candidate) * take);
                dst_off += take;
            }
        }
        out->count = dst_off;
    }

    if (out->count > 1) {
        qsort(out->items, out->count, sizeof(Candidate), cmp_candidate_addr);
    }

    for (int t = 0; t < nthreads; t++) {
        scan_result_free(&workers[t].res);
    }

    if (any_alloc_fail && out->count == 0) return -1;
    return capped ? 1 : 0;
}

static int candidate_matches_next(ValueType t, const unsigned char *cur,
                                  const unsigned char *prev_val,
                                  CompareType cmp, const unsigned char *exact_val) {
    size_t vsz = value_type_size(t);
    switch (cmp) {
        case CMP_EXACT:
            return match_value_at(cur, t, exact_val);
        case CMP_CHANGED:
            if (t == VAL_OBSCURED_INT) return decode_obscured_int(cur) != decode_obscured_int(prev_val);
            if (t == VAL_OBSCURED_FLOAT) return decode_obscured_float(cur) != decode_obscured_float(prev_val);
            return memcmp(cur, prev_val, vsz) != 0;
        case CMP_UNCHANGED:
            if (t == VAL_OBSCURED_INT) return decode_obscured_int(cur) == decode_obscured_int(prev_val);
            if (t == VAL_OBSCURED_FLOAT) return decode_obscured_float(cur) == decode_obscured_float(prev_val);
            return memcmp(cur, prev_val, vsz) == 0;
        case CMP_INCREASED:
            return compare_numeric(t, cur, prev_val) > 0;
        case CMP_DECREASED:
            return compare_numeric(t, cur, prev_val) < 0;
    }
    return 0;
}

typedef struct {
    int pid;
    int fallback_fd;
    int uniform;
    int per_type_exact;
    const ScanResult *prev;
    CompareType cmp;
    const unsigned char *exact_val;
    unsigned char parsed_targets[16][16];
    size_t start_idx;
    size_t end_idx;
    ScanResult res;
    int failed;
} ScanNextWorker;

static void *scan_next_worker_fn(void *arg) {
    ScanNextWorker *w = (ScanNextWorker *)arg;
    size_t slice = w->end_idx - w->start_idx;
    w->res.items = NULL;
    w->res.count = 0;
    w->res.capacity = 0;
    w->res.type = w->prev->type;
    w->failed = 0;
    if (slice == 0) return NULL;

    if (w->uniform) {
        size_t value_size = value_type_size(w->prev->type);
        uint64_t *addrs = malloc(sizeof(uint64_t) * slice);
        unsigned char *bufs = malloc(value_size * slice);
        int *ok = malloc(sizeof(int) * slice);
        if (!addrs || !bufs || !ok) {
            free(addrs); free(bufs); free(ok);
            w->failed = 1;
            return NULL;
        }
        for (size_t i = 0; i < slice; i++) addrs[i] = w->prev->items[w->start_idx + i].addr;
        mem_batch_read((pid_t)w->pid, w->fallback_fd, addrs, value_size, bufs, ok, slice);

        for (size_t i = 0; i < slice; i++) {
            if (!ok[i]) continue;
            const Candidate *orig = &w->prev->items[w->start_idx + i];
            unsigned char *cur = bufs + i * value_size;
            if (candidate_matches_next(orig->type, cur, orig->last_value, w->cmp, w->exact_val)) {
                result_push_typed(&w->res, addrs[i], orig->type, cur, value_size);
            }
        }
        free(addrs); free(bufs); free(ok);
    } else {
        uint64_t *addrs = malloc(sizeof(uint64_t) * slice);
        size_t *lens = malloc(sizeof(size_t) * slice);
        unsigned char *bufs = malloc(16 * slice);
        int *ok = malloc(sizeof(int) * slice);
        if (!addrs || !lens || !bufs || !ok) {
            free(addrs); free(lens); free(bufs); free(ok);
            w->failed = 1;
            return NULL;
        }
        for (size_t i = 0; i < slice; i++) {
            const Candidate *orig = &w->prev->items[w->start_idx + i];
            addrs[i] = orig->addr;
            lens[i] = value_type_size(orig->type);
        }
        mem_batch_read_mixed((pid_t)w->pid, w->fallback_fd, addrs, lens, bufs, ok, slice);

        for (size_t i = 0; i < slice; i++) {
            if (!ok[i]) continue;
            const Candidate *orig = &w->prev->items[w->start_idx + i];
            ValueType t = orig->type;
            size_t vsz = lens[i];
            const unsigned char *cur = bufs + i * 16;
            const unsigned char *target = w->per_type_exact ? w->parsed_targets[(int)t] : w->exact_val;
            if (candidate_matches_next(t, cur, orig->last_value, w->cmp, target)) {
                result_push_typed(&w->res, addrs[i], t, cur, vsz);
            }
        }
        free(addrs); free(lens); free(bufs); free(ok);
    }
    return NULL;
}

static int kpm_refine_append_slice(int pid, ValueType type, CompareType cmp,
                                   const unsigned char *exact_val,
                                   const Candidate *in_items, size_t nitems,
                                   ScanResult *out) {
    if (nitems == 0) return 0;
    uint8_t ktype = 0;
    if (!value_type_to_kpm_scan_type(type, &ktype)) return -1;
    if (!kpm_has_feature(HMKPM_FEATURE_SCAN_REFINE)) return -1;

    uint8_t rop = 0;
    switch (cmp) {
        case CMP_EXACT:     rop = HMKPM_REFINE_OP_EXACT;     break;
        case CMP_CHANGED:   rop = HMKPM_REFINE_OP_CHANGED;   break;
        case CMP_UNCHANGED: rop = HMKPM_REFINE_OP_UNCHANGED; break;
        case CMP_INCREASED: rop = HMKPM_REFINE_OP_INCREASED; break;
        case CMP_DECREASED: rop = HMKPM_REFINE_OP_DECREASED; break;
        default: return -1;
    }

    size_t vsz = value_type_size(type);
    size_t off = 0;
    while (off < nitems && out->count < MAX_CANDIDATES) {
        size_t chunk = nitems - off;
        if (chunk > HMKPM_MAX_REFINE_COUNT) chunk = HMKPM_MAX_REFINE_COUNT;

        size_t hdr_sz = sizeof(struct hmkpm_refine_hdr);
        size_t items_sz = chunk * sizeof(struct hmkpm_scan_val_match);
        size_t total_len = hdr_sz + items_sz;
        unsigned char *pkt = malloc(total_len);
        if (!pkt) return -1;

        struct hmkpm_refine_hdr *hdr = (struct hmkpm_refine_hdr *)pkt;
        memset(hdr, 0, hdr_sz);
        hdr->pid = (int32_t)pid;
        hdr->type = ktype;
        hdr->op = rop;
        hdr->flags = HMKPM_REFINE_FLAG_WITH_VALUES;
        hdr->count = (uint32_t)chunk;
        size_t rem_cap = MAX_CANDIDATES - out->count;
        hdr->max_matches = (uint32_t)(chunk < rem_cap ? chunk : rem_cap);
        if (cmp == CMP_EXACT && exact_val) {
            hdr->criteria.exact.val = pack_scalar_u64(type, exact_val);
        }

        struct hmkpm_scan_val_match *items = (struct hmkpm_scan_val_match *)(pkt + hdr_sz);
        for (size_t i = 0; i < chunk; i++) {
            items[i].va = in_items[off + i].addr;
            uint64_t pv = 0;
            memcpy(&pv, in_items[off + i].last_value, vsz <= 8 ? vsz : 8);
            items[i].value = pv;
        }

        long ret = kpm_raw_syscall(HMKPM_MAGIC_SCAN_REFINE, pkt, total_len);
        if (ret != 0) {
            free(pkt);
            return -1;
        }

        size_t kept = (size_t)hdr->matches_found;
        if (kept > hdr->max_matches) kept = hdr->max_matches;
        if (kept > 0) {
            size_t need = out->count + kept;
            if (need > out->capacity) {
                size_t newcap = out->capacity ? out->capacity * 2 : need;
                while (newcap < need) newcap *= 2;
                Candidate *tmp = realloc(out->items, sizeof(Candidate) * newcap);
                if (!tmp) {
                    free(pkt);
                    return -1;
                }
                out->items = tmp;
                out->capacity = newcap;
            }
            for (size_t i = 0; i < kept; i++) {
                Candidate *c = &out->items[out->count++];
                c->addr = items[i].va;
                c->type = type;
                memset(c->last_value, 0, sizeof(c->last_value));
                memcpy(c->last_value, &items[i].value, vsz <= 8 ? vsz : 8);
            }
        }

        free(pkt);
        off += chunk;
    }

    return 0;
}

static int try_kpm_scan_refine_all(int pid, const ScanResult *prev, CompareType cmp,
                                   const unsigned char *exact_val, const char *exact_str,
                                   int uniform, ScanResult *out) {
    if (prev->count == 0) return 0;
    if (!kpm_has_feature(HMKPM_FEATURE_SCAN_REFINE)) return -1;

    if (uniform) {
        if (kpm_refine_append_slice(pid, prev->type, cmp, exact_val, prev->items, prev->count, out) != 0) {
            scan_result_free(out);
            return -1;
        }
        return 0;
    }

    uint8_t dummy_k = 0;
    int seen_type[16];
    memset(seen_type, 0, sizeof(seen_type));
    for (size_t i = 0; i < prev->count; i++) {
        ValueType t = prev->items[i].type;
        if ((int)t < 0 || (int)t >= 16 || !value_type_to_kpm_scan_type(t, &dummy_k)) {
            return -1;
        }
        seen_type[(int)t] = 1;
    }

    for (int ti = 0; ti < 16; ti++) {
        if (!seen_type[ti]) continue;
        ValueType bt = (ValueType)ti;
        unsigned char parsed_val[16];
        const unsigned char *tval = exact_val;
        if (cmp == CMP_EXACT && exact_str != NULL) {
            parse_value(bt, exact_str, parsed_val);
            tval = parsed_val;
        }

        size_t bcnt = 0;
        for (size_t i = 0; i < prev->count; i++) {
            if (prev->items[i].type == bt) bcnt++;
        }
        if (bcnt == 0) continue;

        Candidate *bucket = malloc(sizeof(Candidate) * bcnt);
        if (!bucket) {
            scan_result_free(out);
            return -1;
        }
        size_t bi = 0;
        for (size_t i = 0; i < prev->count; i++) {
            if (prev->items[i].type == bt) bucket[bi++] = prev->items[i];
        }

        int rc = kpm_refine_append_slice(pid, bt, cmp, tval, bucket, bcnt, out);
        free(bucket);
        if (rc != 0) {
            scan_result_free(out);
            return -1;
        }
    }

    if (out->count > 1) {
        qsort(out->items, out->count, sizeof(Candidate), cmp_candidate_addr);
    }
    return 0;
}

static int scan_next_parallel_impl(int pid, const ScanResult *prev, CompareType cmp,
                                   const unsigned char *value, const char *exact_str,
                                   ScanResult *out) {
    size_t count = prev->count;
    out->items = NULL;
    out->count = 0;
    out->capacity = 0;
    out->type = prev->type;
    if (count == 0) return 0;

    int uniform = 1;
    for (size_t i = 0; i < count; i++) {
        if (prev->items[i].type != prev->type) { uniform = 0; break; }
    }

    if (try_kpm_scan_refine_all(pid, prev, cmp, value, exact_str, uniform, out) == 0) {
        return 0;
    }

    int per_type_exact = (!uniform && cmp == CMP_EXACT && exact_str != NULL);
    unsigned char parsed_targets[16][16];
    memset(parsed_targets, 0, sizeof(parsed_targets));
    if (per_type_exact) {
        for (int ti = 0; ti <= (int)VAL_OBSCURED_FLOAT && ti < 16; ti++) {
            parse_value((ValueType)ti, exact_str, parsed_targets[ti]);
        }
    }

    if (!kpm_is_available()) return -1;
    int fallback_fd = -1;

    int nthreads = (count >= NEXT_MT_THRESHOLD) ? scanner_choose_threads(count / 1024) : 1;
    ScanNextWorker workers[MAX_SCAN_THREADS];
    pthread_t tids[MAX_SCAN_THREADS];
    int created[MAX_SCAN_THREADS];
    memset(workers, 0, sizeof(workers));
    memset(created, 0, sizeof(created));

    size_t base_chunk = count / (size_t)nthreads;
    size_t rem = count % (size_t)nthreads;
    size_t cursor = 0;
    for (int t = 0; t < nthreads; t++) {
        size_t len = base_chunk + ((size_t)t < rem ? 1 : 0);
        workers[t].pid = pid;
        workers[t].fallback_fd = fallback_fd;
        workers[t].uniform = uniform;
        workers[t].per_type_exact = per_type_exact;
        workers[t].prev = prev;
        workers[t].cmp = cmp;
        workers[t].exact_val = value;
        if (per_type_exact) memcpy(workers[t].parsed_targets, parsed_targets, sizeof(parsed_targets));
        workers[t].start_idx = cursor;
        workers[t].end_idx = cursor + len;
        cursor += len;
    }

    if (nthreads == 1) {
        scan_next_worker_fn(&workers[0]);
    } else {
        for (int t = 1; t < nthreads; t++) {
            if (pthread_create(&tids[t], NULL, scan_next_worker_fn, &workers[t]) == 0) {
                created[t] = 1;
            }
        }
        scan_next_worker_fn(&workers[0]);
        for (int t = 1; t < nthreads; t++) {
            if (created[t]) pthread_join(tids[t], NULL);
        }
    }

    if (fallback_fd >= 0) close(fallback_fd);

    size_t total = 0;
    int failed = 0;
    for (int t = 0; t < nthreads; t++) {
        if (workers[t].failed) failed = 1;
        total += workers[t].res.count;
    }
    if (total > MAX_CANDIDATES) total = MAX_CANDIDATES;

    if (total > 0) {
        out->items = malloc(sizeof(Candidate) * total);
        if (!out->items) {
            for (int t = 0; t < nthreads; t++) scan_result_free(&workers[t].res);
            return -1;
        }
        out->capacity = total;
        size_t dst_off = 0;
        for (int t = 0; t < nthreads && dst_off < total; t++) {
            size_t take = workers[t].res.count;
            if (take > total - dst_off) take = total - dst_off;
            if (take > 0) {
                memcpy(out->items + dst_off, workers[t].res.items, sizeof(Candidate) * take);
                dst_off += take;
            }
        }
        out->count = dst_off;
    }

    for (int t = 0; t < nthreads; t++) {
        scan_result_free(&workers[t].res);
    }
    return (failed && out->count == 0) ? -1 : 0;
}

int scan_next_str(int pid, const ScanResult *prev, CompareType cmp,
                  const char *exact_str, ScanResult *out) {
    if (!kpm_is_available()) return -1;
    if (cmp != CMP_EXACT || !exact_str) {
        return scan_next_parallel_impl(pid, prev, cmp, NULL, NULL, out);
    }
    unsigned char val[16];
    parse_value(prev->type, exact_str, val);
    return scan_next_parallel_impl(pid, prev, CMP_EXACT, val, exact_str, out);
}

void scan_result_free(ScanResult *r) {
    free(r->items);
    r->items = NULL;
    r->count = r->capacity = 0;
}

int scan_result_copy(const ScanResult *src, ScanResult *dst) {
    dst->type = src->type;
    dst->count = dst->capacity = src->count;
    if (src->count == 0) { dst->items = NULL; return 0; }
    dst->items = malloc(sizeof(Candidate) * src->count);
    if (!dst->items) return -1;
    memcpy(dst->items, src->items, sizeof(Candidate) * src->count);
    return 0;
}

static size_t unknown_stride_for_type(ValueType t) {
    switch (t) {
        case VAL_I8: case VAL_U8: return 1;
        case VAL_I16: case VAL_U16: case VAL_F16: return 2;
        default: return 4;
    }
}

static uint8_t *alloc_full_valid_bits(size_t nslots) {
    size_t bit_bytes = (nslots + 7) / 8;
    if (bit_bytes == 0) bit_bytes = 1;
    uint8_t *bits = malloc(bit_bytes);
    if (!bits) return NULL;
    memset(bits, 0xFF, bit_bytes);
    size_t rem = nslots & 7;
    if (rem) bits[bit_bytes - 1] = (uint8_t)((1u << rem) - 1u);
    return bits;
}

static inline int bit_is_set(const uint8_t *bits, size_t idx) {
    return (bits[idx >> 3] >> (idx & 7)) & 1;
}

static inline void bit_clear(uint8_t *bits, size_t idx) {
    bits[idx >> 3] &= (uint8_t)~(1u << (idx & 7));
}

static int valid_bits_any_range(const uint8_t *bits, size_t s0, size_t s1) {
    if (!bits) return 1;
    if (s0 >= s1) return 0;
    size_t b0 = s0 >> 3;
    size_t b1 = (s1 - 1) >> 3;
    if (b0 == b1) {
        uint8_t mask = (uint8_t)(((0xFFu << (s0 & 7)) & (0xFFu >> (7 - ((s1 - 1) & 7)))));
        return (bits[b0] & mask) != 0;
    }
    if ((bits[b0] & (uint8_t)(0xFFu << (s0 & 7))) != 0) return 1;
    for (size_t b = b0 + 1; b < b1; b++) {
        if (bits[b] != 0) return 1;
    }
    if ((bits[b1] & (uint8_t)(0xFFu >> (7 - ((s1 - 1) & 7)))) != 0) return 1;
    return 0;
}

static void clear_range_bits(uint8_t *bits, size_t s0, size_t s1) {
    for (size_t s = s0; s < s1; s++) bit_clear(bits, s);
}

static void read_range_resilient(int pid, int fallback_fd, uint64_t addr,
                                 unsigned char *dst, size_t len,
                                 uint8_t *page_ok, size_t npages) {
    (void)fallback_fd;
    memset(page_ok, 1, npages);
    ssize_t got = mem_read_pvm((pid_t)pid, addr, dst, len);
    if (got == (ssize_t)len) return;

    size_t off = (got > 0) ? (size_t)got : 0;
    while (off < len) {
        size_t page_rem = 4096 - (size_t)((addr + off) & 4095ULL);
        size_t step = (len - off) < page_rem ? (len - off) : page_rem;
        ssize_t pg = mem_read_pvm((pid_t)pid, addr + off, dst + off, step);
        if (pg != (ssize_t)step) {
            memset(dst + off, 0, step);
            size_t pidx = off / 4096;
            if (pidx < npages) page_ok[pidx] = 0;
            size_t pidx2 = (off + step - 1) / 4096;
            if (pidx2 < npages) page_ok[pidx2] = 0;
        }
        off += step;
    }
}

typedef struct {
    int pid;
    int fallback_fd;
    size_t vsz;
    size_t stride;
    SnapshotRegion *regions;
    uint8_t *ok_flags;
    size_t count;
    size_t next_idx;
} SnapCaptureShared;

static void *snap_capture_worker_fn(void *arg) {
    SnapCaptureShared *s = (SnapCaptureShared *)arg;
    const size_t CHUNK = 1 << 20;
    uint8_t *page_ok = malloc((CHUNK / 4096) + 4);
    if (!page_ok) return NULL;

    while (1) {
        size_t idx = __atomic_fetch_add(&s->next_idx, 1, __ATOMIC_RELAXED);
        if (idx >= s->count) break;

        SnapshotRegion *sr = &s->regions[idx];
        unsigned char *region_buf = malloc((size_t)sr->len);
        if (!region_buf) continue;

        uint8_t *vbits = NULL;
        size_t off = 0;
        int any_ok = 0;
        while (off < (size_t)sr->len) {
            size_t want = ((size_t)sr->len - off) < CHUNK ? ((size_t)sr->len - off) : CHUNK;
            size_t np = (want + 4095) / 4096;
            read_range_resilient(s->pid, s->fallback_fd, sr->start + off,
                                 region_buf + off, want, page_ok, np);
            for (size_t p_i = 0; p_i < np; p_i++) {
                if (page_ok[p_i]) {
                    any_ok = 1;
                } else {
                    if (!vbits) vbits = alloc_full_valid_bits(sr->nslots);
                    if (vbits) {
                        size_t bad_b0 = off + p_i * 4096;
                        size_t bad_b1 = bad_b0 + 4096;
                        size_t s0 = (bad_b0 >= s->vsz) ? ((bad_b0 - s->vsz) / s->stride + 1) : 0;
                        size_t s1 = (bad_b1 - 1) / s->stride + 1;
                        if (s1 > sr->nslots) s1 = sr->nslots;
                        clear_range_bits(vbits, s0, s1);
                    }
                }
            }
            off += want;
        }

        if (!any_ok) {
            free(vbits);
            free(region_buf);
            continue;
        }

        sr->bytes = region_buf;
        sr->valid_bits = vbits;
        s->ok_flags[idx] = 1;
    }

    free(page_ok);
    return NULL;
}

int scan_unknown_regions(int pid, ValueType type, uint32_t region_mask, Snapshot *out) {
    if (!kpm_is_available()) return -1;
    MemMap map;
    if (mem_map_load(pid, &map) != 0) return -1;

    out->type = type;
    out->has_filtered = 0;
    out->regions = NULL;
    out->count = 0;
    out->capacity = 0;

    size_t vsz = value_type_size(type);
    size_t stride = unknown_stride_for_type(type);
    const uint64_t MAX_SNAPSHOT_BYTES = 320ULL * 1024 * 1024;
    uint64_t total_planned = 0;

    // Dung KPM ENUM_REGIONS de chi chup cac dai trang vat ly dang hien dien (PGD->PTE), khong mo /proc/pid/pagemap
    struct hmkpm_region_entry *res_regs = NULL;
    size_t n_res = 0;
    int have_res = (kpm_enum_regions((pid_t)pid, 0, 0, HMKPM_ENUM_FLAG_WRITABLE_ONLY, &res_regs, &n_res) == 0);

    // Giai doan 1: thu thap danh sach run uu tien (native/anon/bss/data truoc), chia lat cat <= 4 MB
    for (int pass = 0; pass < 2 && total_planned < MAX_SNAPSHOT_BYTES; pass++) {
        for (size_t i = 0; i < map.count && total_planned < MAX_SNAPSHOT_BYTES; i++) {
            const MemRegion *r = &map.regions[i];
            if (!strchr(r->perms, 'w')) continue;
            if (!should_scan_region_mask(r, region_mask)) continue;

            uint32_t cat = classify_region(r);
            int is_high_prio = (cat & (REG_ANON | REG_CPP_ALLOC | REG_CPP_BSS | REG_CPP_DATA)) != 0;
            if (pass == 0 && !is_high_prio) continue;
            if (pass == 1 && is_high_prio) continue;

            typedef struct { uint64_t s, e; } Run;
            Run *runs = NULL;
            size_t nruns = 0, cap_runs = 0;
            if (have_res) {
                size_t ri = kpm_resident_lower_bound(res_regs, n_res, r->start);
                while (ri < n_res && res_regs[ri].start_va < r->end) {
                    uint64_t rs = res_regs[ri].start_va;
                    uint64_t re = rs + res_regs[ri].size;
                    if (rs < r->start) rs = r->start;
                    if (re > r->end) re = r->end;
                    if (re > rs) {
                        if (nruns == cap_runs) {
                            cap_runs = cap_runs ? cap_runs * 2 : 16;
                            Run *tmp_runs = realloc(runs, sizeof(Run) * cap_runs);
                            if (!tmp_runs) break;
                            runs = tmp_runs;
                        }
                        runs[nruns].s = rs;
                        runs[nruns].e = re;
                        nruns++;
                    }
                    ri++;
                }
            } else {
                runs = malloc(sizeof(Run));
                if (runs) {
                    nruns = 1; cap_runs = 1;
                    runs[0].s = r->start; runs[0].e = r->end;
                }
            }

            for (size_t k = 0; k < nruns && total_planned < MAX_SNAPSHOT_BYTES; k++) {
                uint64_t pos = runs[k].s;
                uint64_t end = runs[k].e;
                while (pos < end && total_planned < MAX_SNAPSHOT_BYTES) {
                    uint64_t len = end - pos;
                    if (len > SCAN_SLICE_BYTES) len = SCAN_SLICE_BYTES;
                    if (len > MAX_SNAPSHOT_BYTES - total_planned) {
                        len = MAX_SNAPSHOT_BYTES - total_planned;
                    }
                    if (len < vsz) break;
                    if (out->count == out->capacity) {
                        size_t newcap = out->capacity ? out->capacity * 2 : 64;
                        SnapshotRegion *tmp = realloc(out->regions, sizeof(SnapshotRegion) * newcap);
                        if (!tmp) break;
                        out->regions = tmp;
                        out->capacity = newcap;
                    }
                    SnapshotRegion *sr = &out->regions[out->count++];
                    sr->start = pos;
                    sr->len = len;
                    sr->stride = stride;
                    sr->nslots = (size_t)((len - vsz) / stride) + 1;
                    sr->bytes = NULL;
                    sr->valid_bits = NULL;
                    total_planned += len;
                    pos += len;
                }
            }
            free(runs);
        }
    }

    free(res_regs);
    mem_map_free(&map);

    if (out->count == 0) return 0;

    // Giai doan 2: doc RAM song song tren nhieu luong pthread
    uint8_t *ok_flags = calloc(out->count, 1);
    if (!ok_flags) {
        snapshot_free(out);
        return -1;
    }

    int fallback_fd = -1;

    SnapCaptureShared shared;
    shared.pid = pid;
    shared.fallback_fd = fallback_fd;
    shared.vsz = vsz;
    shared.stride = stride;
    shared.regions = out->regions;
    shared.ok_flags = ok_flags;
    shared.count = out->count;
    shared.next_idx = 0;

    int nthreads = scanner_choose_threads(out->count);
    pthread_t tids[MAX_SCAN_THREADS];
    int created[MAX_SCAN_THREADS];
    memset(created, 0, sizeof(created));

    if (nthreads == 1) {
        snap_capture_worker_fn(&shared);
    } else {
        for (int t = 1; t < nthreads; t++) {
            if (pthread_create(&tids[t], NULL, snap_capture_worker_fn, &shared) == 0) {
                created[t] = 1;
            }
        }
        snap_capture_worker_fn(&shared);
        for (int t = 1; t < nthreads; t++) {
            if (created[t]) pthread_join(tids[t], NULL);
        }
    }

    if (fallback_fd >= 0) close(fallback_fd);

    // Giai doan 3: nen danh sach bo cac vung khong doc duoc
    size_t kept = 0;
    for (size_t i = 0; i < out->count; i++) {
        if (ok_flags[i] && out->regions[i].bytes) {
            if (kept != i) out->regions[kept] = out->regions[i];
            kept++;
        }
    }
    out->count = kept;
    free(ok_flags);
    return 0;
}

void snapshot_free(Snapshot *s) {
    for (size_t i = 0; i < s->count; i++) {
        free(s->regions[i].bytes);
        free(s->regions[i].valid_bits);
    }
    free(s->regions);
    s->regions = NULL;
    s->count = s->capacity = 0;
    s->has_filtered = 0;
}

int snapshot_copy(const Snapshot *src, Snapshot *dst) {
    dst->type = src->type;
    dst->has_filtered = src->has_filtered;
    dst->count = dst->capacity = src->count;
    if (src->count == 0) { dst->regions = NULL; return 0; }
    dst->regions = calloc(src->count, sizeof(SnapshotRegion));
    if (!dst->regions) return -1;
    for (size_t i = 0; i < src->count; i++) {
        dst->regions[i].start = src->regions[i].start;
        dst->regions[i].len = src->regions[i].len;
        dst->regions[i].stride = src->regions[i].stride;
        dst->regions[i].nslots = src->regions[i].nslots;
        dst->regions[i].bytes = malloc(src->regions[i].len);
        if (!dst->regions[i].bytes) { dst->count = i; snapshot_free(dst); return -1; }
        memcpy(dst->regions[i].bytes, src->regions[i].bytes, src->regions[i].len);
        if (src->regions[i].valid_bits && src->regions[i].nslots > 0) {
            size_t bit_bytes = (src->regions[i].nslots + 7) / 8;
            dst->regions[i].valid_bits = malloc(bit_bytes);
            if (!dst->regions[i].valid_bits) { dst->count = i + 1; snapshot_free(dst); return -1; }
            memcpy(dst->regions[i].valid_bits, src->regions[i].valid_bits, bit_bytes);
        }
    }
    return 0;
}

size_t snapshot_count_valid(const Snapshot *s) {
    size_t total = 0;
    for (size_t ri = 0; ri < s->count; ri++) {
        const SnapshotRegion *sr = &s->regions[ri];
        if (!sr->valid_bits) {
            total += sr->nslots;
            continue;
        }
        size_t full_bytes = sr->nslots >> 3;
        for (size_t b = 0; b < full_bytes; b++) {
            total += (size_t)__builtin_popcount((unsigned int)sr->valid_bits[b]);
        }
        size_t tail = full_bytes << 3;
        for (size_t idx = tail; idx < sr->nslots; idx++) {
            if (bit_is_set(sr->valid_bits, idx)) total++;
        }
    }
    return total;
}

size_t snapshot_collect_sample(const Snapshot *s, Candidate *out, size_t max_out) {
    size_t vsz = value_type_size(s->type);
    if (vsz > 16) vsz = 16;
    size_t collected = 0;
    for (size_t ri = 0; ri < s->count && collected < max_out; ri++) {
        const SnapshotRegion *sr = &s->regions[ri];
        size_t stride = sr->stride ? sr->stride : unknown_stride_for_type(s->type);
        if (sr->valid_bits && !valid_bits_any_range(sr->valid_bits, 0, sr->nslots)) continue;
        for (size_t slot = 0; slot < sr->nslots && collected < max_out; slot++) {
            if (sr->valid_bits && !bit_is_set(sr->valid_bits, slot)) continue;
            size_t p = slot * stride;
            Candidate *c = &out[collected++];
            c->addr = sr->start + p;
            c->type = s->type;
            memset(c->last_value, 0, sizeof(c->last_value));
            memcpy(c->last_value, sr->bytes + p, vsz);
        }
    }
    return collected;
}

typedef struct {
    int pid;
    int fallback_fd;
    Snapshot *snap;
    CompareType cmp;
    const unsigned char *exact_val;
    size_t vsz;
    size_t next_ri;
} SnapFilterShared;

typedef struct {
    SnapFilterShared *shared;
    size_t remaining;
    int alloc_failed;
} SnapFilterWorker;

static void *snap_filter_worker_fn(void *arg) {
    SnapFilterWorker *w = (SnapFilterWorker *)arg;
    SnapFilterShared *s = w->shared;
    const size_t CHUNK = 1 << 20;

    w->remaining = 0;
    w->alloc_failed = 0;

    unsigned char *new_buf = malloc(CHUNK + 32);
    uint8_t *page_ok = malloc((CHUNK + 32) / 4096 + 4);
    if (!new_buf || !page_ok) {
        free(new_buf);
        free(page_ok);
        w->alloc_failed = 1;
        return NULL;
    }

    size_t local_rem = 0;
    while (1) {
        size_t ri = __atomic_fetch_add(&s->next_ri, 1, __ATOMIC_RELAXED);
        if (ri >= s->snap->count) break;

        SnapshotRegion *sr = &s->snap->regions[ri];
        if (sr->nslots == 0) continue;
        size_t stride = sr->stride ? sr->stride : unknown_stride_for_type(s->snap->type);

        if (!sr->valid_bits) {
            sr->valid_bits = alloc_full_valid_bits(sr->nslots);
            if (!sr->valid_bits) continue;
        }
        if (!valid_bits_any_range(sr->valid_bits, 0, sr->nslots)) continue;

        size_t off = 0;
        while (off < (size_t)sr->len) {
            size_t step = ((size_t)sr->len - off) < CHUNK ? ((size_t)sr->len - off) : CHUNK;
            size_t slot0 = (off + stride - 1) / stride;
            size_t end_byte = off + step;
            size_t slot1 = (end_byte + stride - 1) / stride;
            if (slot1 > sr->nslots) slot1 = sr->nslots;

            if (!valid_bits_any_range(sr->valid_bits, slot0, slot1)) {
                off += step;
                continue;
            }

            size_t read_len = ((size_t)sr->len - off) < (step + s->vsz) ? ((size_t)sr->len - off) : (step + s->vsz);
            size_t np = (read_len + 4095) / 4096;
            read_range_resilient(s->pid, s->fallback_fd, sr->start + off, new_buf, read_len, page_ok, np);

            for (size_t slot = slot0; slot < slot1; slot++) {
                if (!bit_is_set(sr->valid_bits, slot)) continue;
                size_t p = slot * stride;
                size_t rel = p - off;
                size_t p_first = rel / 4096;
                size_t p_last = (rel + s->vsz - 1) / 4096;
                if (!page_ok[p_first] || !page_ok[p_last]) {
                    bit_clear(sr->valid_bits, slot);
                    continue;
                }
                const unsigned char *old_p = sr->bytes + p;
                const unsigned char *new_p = new_buf + rel;
                if (candidate_matches_next(s->snap->type, new_p, old_p, s->cmp, s->exact_val)) {
                    local_rem++;
                } else {
                    bit_clear(sr->valid_bits, slot);
                }
            }

            if (s->cmp != CMP_UNCHANGED) {
                memcpy(sr->bytes + off, new_buf, step);
            }
            off += step;
        }
    }

    free(page_ok);
    free(new_buf);
    w->remaining = local_rem;
    return NULL;
}

int scan_unknown_next_filter(int pid, Snapshot *snap, CompareType cmp,
                             const unsigned char *exact_val,
                             ScanResult *out_res, size_t *out_remaining) {
    if (!kpm_is_available()) return -1;
    size_t vsz = value_type_size(snap->type);

    int fallback_fd = -1;

    SnapFilterShared shared;
    shared.pid = pid;
    shared.fallback_fd = fallback_fd;
    shared.snap = snap;
    shared.cmp = cmp;
    shared.exact_val = exact_val;
    shared.vsz = vsz;
    shared.next_ri = 0;

    int nthreads = scanner_choose_threads(snap->count);
    SnapFilterWorker workers[MAX_SCAN_THREADS];
    pthread_t tids[MAX_SCAN_THREADS];
    int created[MAX_SCAN_THREADS];
    memset(workers, 0, sizeof(workers));
    memset(created, 0, sizeof(created));

    for (int t = 0; t < nthreads; t++) {
        workers[t].shared = &shared;
    }

    if (nthreads == 1) {
        snap_filter_worker_fn(&workers[0]);
    } else {
        for (int t = 1; t < nthreads; t++) {
            if (pthread_create(&tids[t], NULL, snap_filter_worker_fn, &workers[t]) == 0) {
                created[t] = 1;
            }
        }
        snap_filter_worker_fn(&workers[0]);
        for (int t = 1; t < nthreads; t++) {
            if (created[t]) pthread_join(tids[t], NULL);
        }
    }

    if (fallback_fd >= 0) close(fallback_fd);

    size_t remaining = 0;
    int any_alloc_fail = 0;
    for (int t = 0; t < nthreads; t++) {
        if (workers[t].alloc_failed) any_alloc_fail = 1;
        remaining += workers[t].remaining;
    }
    if (any_alloc_fail && remaining == 0 && snap->count > 0) return -1;

    snap->has_filtered = 1;
    if (out_remaining) *out_remaining = remaining;

    if (remaining <= MAX_CANDIDATES && out_res) {
        out_res->type = snap->type;
        out_res->items = NULL;
        out_res->count = 0;
        out_res->capacity = 0;
        if (remaining > 0) {
            out_res->items = malloc(sizeof(Candidate) * remaining);
            if (!out_res->items) return -1;
            out_res->capacity = remaining;
            out_res->count = snapshot_collect_sample(snap, out_res->items, remaining);
        }
        return 1; // Da thu hep <= MAX_CANDIDATES -> chuyen sang DSTATE_CANDIDATES
    }

    return 0; // Van con > MAX_CANDIDATES -> giu nguyen DSTATE_SNAPSHOT voi valid_bits
}
