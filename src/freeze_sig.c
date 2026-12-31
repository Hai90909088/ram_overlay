#define _POSIX_C_SOURCE 200809L
#include "freeze_sig.h"
#include "proc_maps.h"
#include "mem_pvm.h"
#include "mem_io.h"
#include <ctype.h>
#include <fcntl.h>
#include <inttypes.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define FSIG_WIN_BEFORE   24
#define FSIG_WIN_AFTER    24
#define FSIG_MAX_WIN      48
#define FSIG_CORE_BEFORE  12
#define FSIG_CORE_AFTER   12
#define FSIG_MAX_CORE     24
#define FSIG_MIN_FIXED    6
#define FSIG_MIN_NZ       2
#define FSIG_CORE_MIN_FIX 4
#define FSIG_CORE_MIN_NZ  2

static uint32_t fsig_classify_region(const MemRegion *r) {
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

static const char *fsig_basename(const char *path) {
    const char *sl = strrchr(path, '/');
    return sl ? sl + 1 : path;
}

static int fsig_is_static_module_path(const char *p) {
    if (!p || p[0] != '/') return 0;
    return strstr(p, ".so") != NULL ? 1 : 0;
}

static uint64_t fsig_find_module_base(const MemMap *map, const char *full_path) {
    for (size_t i = 0; i < map->count; i++) {
        if (strcmp(map->regions[i].pathname, full_path) == 0) {
            return map->regions[i].start;
        }
    }
    return 0;
}

static uint64_t fsig_find_module_base_by_name(const MemMap *map, const char *lib_name) {
    for (size_t i = 0; i < map->count; i++) {
        const char *p = map->regions[i].pathname;
        if (p[0] == '/' && strcmp(fsig_basename(p), lib_name) == 0) {
            return map->regions[i].start;
        }
    }
    return 0;
}

static int fsig_looks_like_aslr_ptr64(uint64_t v) {
    uint64_t top16 = v >> 48;
    uint64_t b40_47 = (v >> 40) & 0xFFu;
    uint64_t b32_39 = (v >> 32) & 0xFFu;
    if (v < 0x1000000000ULL) return 0;
    // 39-bit ARM64 Android user-space & Scudo/MTE tagged pointers
    if ((top16 & 0x00FFu) == 0 && b40_47 == 0 && b32_39 >= 0x50u && b32_39 <= 0x7Fu) {
        return 1;
    }
    // 47/48-bit Linux/ARM64 user-space & PIE/heap/mmap pointers
    if ((top16 & 0x00FFu) == 0 && b40_47 >= 0x50u && b40_47 <= 0x7Fu) {
        return 1;
    }
    return 0;
}

static int fsig_looks_like_art_ptr32(uint32_t v) {
    // Android ART compressed 32-bit object references in dalvik-heap / boot image
    if ((v & 7u) != 0) return 0; // ART objects are 8-byte aligned
    if (v >= 0x12C00000u && v <= 0x3FFFFFFFu) return 1;
    if (v >= 0x6F000000u && v <= 0x7FFFFFFFu) return 1;
    return 0;
}

static ssize_t fsig_read_mem(int pid, int fallback_fd, uint64_t addr, void *buf, size_t len) {
    ssize_t n = mem_read_pvm((pid_t)pid, addr, buf, len);
    if (n == (ssize_t)len) return n;
    if (fallback_fd >= 0) {
        return mem_read(fallback_fd, addr, buf, len);
    }
    return n;
}

static void fsig_sanitize_token(const char *src, char *dst, size_t cap) {
    size_t j = 0;
    for (size_t i = 0; src[i] && j + 1 < cap; i++) {
        unsigned char c = (unsigned char)src[i];
        if (c > 32 && c < 127) {
            dst[j++] = (char)c;
        }
    }
    if (j == 0) {
        dst[0] = '-';
        dst[1] = '\0';
    } else {
        dst[j] = '\0';
    }
}

static int fsig_format_live_value(ValueType type, const unsigned char *buf, char *out, size_t cap) {
    switch (type) {
        case VAL_I8: {
            int8_t v = (int8_t)buf[0];
            snprintf(out, cap, "%d", (int)v);
            return 0;
        }
        case VAL_U8:
            snprintf(out, cap, "%u", (unsigned)buf[0]);
            return 0;
        case VAL_I16: {
            int16_t v; memcpy(&v, buf, 2);
            snprintf(out, cap, "%d", (int)v);
            return 0;
        }
        case VAL_U16: {
            uint16_t v; memcpy(&v, buf, 2);
            snprintf(out, cap, "%u", (unsigned)v);
            return 0;
        }
        case VAL_I32: {
            int32_t v; memcpy(&v, buf, 4);
            snprintf(out, cap, "%" PRId32, v);
            return 0;
        }
        case VAL_U32: {
            uint32_t v; memcpy(&v, buf, 4);
            snprintf(out, cap, "%" PRIu32, v);
            return 0;
        }
        case VAL_I64: {
            int64_t v; memcpy(&v, buf, 8);
            snprintf(out, cap, "%" PRId64, v);
            return 0;
        }
        case VAL_U64: {
            uint64_t v; memcpy(&v, buf, 8);
            snprintf(out, cap, "%" PRIu64, v);
            return 0;
        }
        case VAL_F32: {
            float v; memcpy(&v, buf, 4);
            if (!isfinite(v)) return -1;
            snprintf(out, cap, "%.6g", (double)v);
            return 0;
        }
        case VAL_F64:
        case VAL_BIGDOUBLE: {
            double v; memcpy(&v, buf, 8);
            if (!isfinite(v)) return -1;
            snprintf(out, cap, "%.9g", v);
            return 0;
        }
        case VAL_OBSCURED_INT: {
            uint32_t u0, u1;
            memcpy(&u0, buf, 4);
            memcpy(&u1, buf + 4, 4);
            int32_t v = (int32_t)(u0 ^ u1);
            snprintf(out, cap, "%" PRId32, v);
            return 0;
        }
        case VAL_OBSCURED_FLOAT: {
            uint32_t u0, u1;
            memcpy(&u0, buf, 4);
            memcpy(&u1, buf + 4, 4);
            uint32_t bits = u0 ^ u1;
            float v; memcpy(&v, &bits, 4);
            if (!isfinite(v)) return -1;
            snprintf(out, cap, "%.6g", (double)v);
            return 0;
        }
        case VAL_F16: {
            uint16_t h; memcpy(&h, buf, 2);
            int sign = (h >> 15) & 1;
            int exp = (h >> 10) & 0x1F;
            int mant = h & 0x3FF;
            double v;
            if (exp == 0) v = ldexp((double)mant, -24);
            else if (exp == 31) return -1;
            else v = ldexp((double)(mant + 1024), exp - 25);
            if (sign) v = -v;
            snprintf(out, cap, "%.6g", v);
            return 0;
        }
    }
    return -1;
}

typedef struct {
    uint64_t start;
    uint64_t end;
} ExclRange;

static size_t parse_excl_csv(const char *csv, ExclRange *out, size_t max_out) {
    if (!csv || !csv[0] || strcmp(csv, "-") == 0) return 0;
    size_t cnt = 0;
    const char *p = csv;
    while (*p && cnt < max_out) {
        while (*p == ',' || *p == ' ') p++;
        if (!*p) break;
        char *endp = NULL;
        uint64_t s = strtoull(p, &endp, 16);
        if (endp == p) break;
        uint64_t len = 4;
        if (*endp == ':') {
            p = endp + 1;
            unsigned long l = strtoul(p, &endp, 10);
            if (l > 0 && l <= 64) len = (uint64_t)l;
        }
        if (s > 0) {
            out[cnt].start = s;
            out[cnt].end = s + len;
            cnt++;
        }
        p = endp;
        while (*p && *p != ',') p++;
    }
    return cnt;
}

static void encode_pat_slice(const unsigned char *s0, const uint8_t *mask,
                             size_t start_idx, size_t len,
                             size_t min_fixed, size_t min_nz, char *out) {
    size_t fixed_cnt = 0;
    size_t nz_cnt = 0;
    for (size_t i = 0; i < len; i++) {
        if (mask[start_idx + i]) {
            fixed_cnt++;
            if (s0[start_idx + i] != 0) nz_cnt++;
        }
    }
    if (fixed_cnt < min_fixed || nz_cnt < min_nz) {
        strcpy(out, "-");
        return;
    }
    static const char HEX[] = "0123456789abcdef";
    for (size_t i = 0; i < len; i++) {
        if (mask[start_idx + i]) {
            unsigned char b = s0[start_idx + i];
            out[i * 2]     = HEX[(b >> 4) & 0xF];
            out[i * 2 + 1] = HEX[b & 0xF];
        } else {
            out[i * 2]     = '?';
            out[i * 2 + 1] = '?';
        }
    }
    out[len * 2] = '\0';
}

int freeze_sig_capture(int pid, uint64_t addr, ValueType type, const char *excl_csv, FILE *out) {
    MemMap map;
    if (mem_map_load(pid, &map) != 0) {
        fprintf(out, "SIG_ERR khong doc duoc maps\n");
        return -1;
    }

    ssize_t ridx = -1;
    for (size_t i = 0; i < map.count; i++) {
        if (addr >= map.regions[i].start && addr < map.regions[i].end) {
            ridx = (ssize_t)i;
            break;
        }
    }
    if (ridx < 0) {
        mem_map_free(&map);
        fprintf(out, "SIG_ERR dia chi khong nam trong maps\n");
        return -1;
    }

    const MemRegion *r = &map.regions[ridx];
    uint32_t reg_mask = fsig_classify_region(r);

    // 1. Static module (.so + offset) detection (supports both .so data and trailing [anon:.bss])
    char lib_name[128] = "-";
    uint64_t lib_off = 0;

    if (fsig_is_static_module_path(r->pathname)) {
        uint64_t base = fsig_find_module_base(&map, r->pathname);
        if (base > 0 && addr >= base) {
            fsig_sanitize_token(fsig_basename(r->pathname), lib_name, sizeof(lib_name));
            lib_off = addr - base;
        }
    } else if (strstr(r->pathname, ".bss") != NULL) {
        for (ssize_t j = ridx - 1; j >= 0 && (ridx - j) <= 4; j--) {
            const MemRegion *prev = &map.regions[j];
            if (r->start < prev->end) break;
            if ((r->start - prev->end) > 65536ULL) break;
            if (fsig_is_static_module_path(prev->pathname)) {
                uint64_t base = fsig_find_module_base(&map, prev->pathname);
                if (base > 0 && addr >= base) {
                    fsig_sanitize_token(fsig_basename(prev->pathname), lib_name, sizeof(lib_name));
                    lib_off = addr - base;
                }
                break;
            }
        }
    }

    // 2. Dynamic context fingerprint (full 48B window + tight 24B core window)
    uint64_t win_start = (addr > r->start + FSIG_WIN_BEFORE) ? (addr - FSIG_WIN_BEFORE) : r->start;
    uint64_t win_end = addr + FSIG_WIN_AFTER;
    if (win_end > r->end) win_end = r->end;
    if (win_end > win_start + FSIG_MAX_WIN) win_end = win_start + FSIG_MAX_WIN;
    size_t win_len = (win_end > win_start) ? (size_t)(win_end - win_start) : 0;
    size_t target_off = (size_t)(addr - win_start);
    size_t vsz = value_type_size(type);

    uint32_t align = 1;
    if ((addr & 7ULL) == 0) align = 8;
    else if ((addr & 3ULL) == 0) align = 4;
    else if ((addr & 1ULL) == 0) align = 2;

    char pat_str[FSIG_MAX_WIN * 2 + 4];
    char core_str[FSIG_MAX_CORE * 2 + 4];
    char live_str[64];
    strcpy(pat_str, "-");
    strcpy(core_str, "-");
    strcpy(live_str, "-");
    size_t core_toff = 0;

    if (win_len >= 8) {
        unsigned char s0[FSIG_MAX_WIN];
        unsigned char s1[FSIG_MAX_WIN];
        uint8_t mask[FSIG_MAX_WIN];
        memset(mask, 1, sizeof(mask));

        char mpath[64];
        snprintf(mpath, sizeof(mpath), "/proc/%d/mem", pid);
        int ffd = open(mpath, O_RDONLY);

        ssize_t n0 = fsig_read_mem(pid, ffd, win_start, s0, win_len);
        if (n0 == (ssize_t)win_len) {
            if (target_off + vsz <= win_len) {
                char tmp_live[64];
                if (fsig_format_live_value(type, s0 + target_off, tmp_live, sizeof(tmp_live)) == 0) {
                    fsig_sanitize_token(tmp_live, live_str, sizeof(live_str));
                }
            }

            struct timespec ts = { 0, 50L * 1000 * 1000 }; // 50ms stability sample
            nanosleep(&ts, NULL);
            ssize_t n1 = fsig_read_mem(pid, ffd, win_start, s1, win_len);

            // Mask out the target value itself
            for (size_t i = target_off; i < target_off + vsz && i < win_len; i++) {
                mask[i] = 0;
            }
            // Mask out sibling frozen value ranges
            ExclRange excl[64];
            size_t excl_cnt = parse_excl_csv(excl_csv, excl, 64);
            for (size_t e = 0; e < excl_cnt; e++) {
                for (size_t i = 0; i < win_len; i++) {
                    uint64_t cur = win_start + i;
                    if (cur >= excl[e].start && cur < excl[e].end) {
                        mask[i] = 0;
                    }
                }
            }
            // Mask out live-changing bytes (and their containing 4-byte aligned word)
            if (n1 == (ssize_t)win_len) {
                for (size_t i = 0; i < win_len; i++) {
                    if (s0[i] != s1[i]) {
                        uint64_t wa = (win_start + i) & ~3ULL;
                        for (uint64_t k = 0; k < 4; k++) {
                            if (wa + k >= win_start && wa + k < win_start + win_len) {
                                mask[(size_t)(wa + k - win_start)] = 0;
                            }
                        }
                    }
                }
            }
            // Mask out 8-byte aligned ASLR 64-bit user-space pointers
            for (size_t i = 0; i + 8 <= win_len; i++) {
                if (((win_start + i) & 7ULL) != 0) continue;
                uint64_t q = 0;
                memcpy(&q, s0 + i, 8);
                if (fsig_looks_like_aslr_ptr64(q)) {
                    for (size_t k = 0; k < 8; k++) mask[i + k] = 0;
                }
            }
            // Mask out 4-byte aligned 32-bit ART/Java compressed pointers on Java/anon heaps
            if ((reg_mask & (REG_JAVA_HEAP | REG_ANON)) != 0) {
                for (size_t i = 0; i + 4 <= win_len; i++) {
                    if (((win_start + i) & 3ULL) != 0) continue;
                    uint32_t w = 0;
                    memcpy(&w, s0 + i, 4);
                    if (fsig_looks_like_art_ptr32(w)) {
                        for (size_t k = 0; k < 4; k++) mask[i + k] = 0;
                    }
                }
            }

            if (win_len >= 16) {
                encode_pat_slice(s0, mask, 0, win_len, FSIG_MIN_FIXED, FSIG_MIN_NZ, pat_str);
            }

            // Tight core slice: [-12 .. +12] around target_off (max 24B)
            size_t c_start = (target_off > FSIG_CORE_BEFORE) ? (target_off - FSIG_CORE_BEFORE) : 0;
            size_t c_end = target_off + FSIG_CORE_AFTER;
            if (c_end > win_len) c_end = win_len;
            if (c_end > c_start + FSIG_MAX_CORE) c_end = c_start + FSIG_MAX_CORE;
            size_t c_len = (c_end > c_start) ? (c_end - c_start) : 0;
            core_toff = target_off - c_start;
            if (c_len >= 8) {
                // Allow >=3 fixed bytes (even >=1 non-zero) for twin-value scoring
                encode_pat_slice(s0, mask, c_start, c_len, 3, 1, core_str);
            }
        }
        if (ffd >= 0) close(ffd);
    }

    mem_map_free(&map);
    fprintf(out, "SIG_OK reg=0x%x lib=%s off=0x%" PRIx64 " toff=%zu align=%u pat=%s ctoff=%zu core=%s live=%s\n",
            reg_mask, lib_name, lib_off, target_off, align, pat_str, core_toff, core_str, live_str);
    return 0;
}

static int hex_nibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static int parse_pat_ex(const char *pat_str, uint8_t *bytes, uint8_t *mask,
                        size_t *out_len, size_t max_len,
                        size_t min_fixed, size_t min_nz,
                        size_t *out_fixed, size_t *out_nz) {
    if (!pat_str || strcmp(pat_str, "-") == 0) return -1;
    size_t slen = strlen(pat_str);
    if (slen < 16 || (slen & 1u) != 0) return -1;
    size_t plen = slen / 2;
    if (plen > max_len) return -1;

    size_t fixed_cnt = 0;
    size_t nz_cnt = 0;
    for (size_t i = 0; i < plen; i++) {
        char c0 = pat_str[i * 2];
        char c1 = pat_str[i * 2 + 1];
        if (c0 == '?' && c1 == '?') {
            bytes[i] = 0;
            mask[i] = 0;
        } else {
            int hi = hex_nibble(c0);
            int lo = hex_nibble(c1);
            if (hi < 0 || lo < 0) return -1;
            bytes[i] = (uint8_t)((hi << 4) | lo);
            mask[i] = 1;
            fixed_cnt++;
            if (bytes[i] != 0) nz_cnt++;
        }
    }
    if (fixed_cnt < min_fixed || nz_cnt < min_nz) return -1;
    *out_len = plen;
    if (out_fixed) *out_fixed = fixed_cnt;
    if (out_nz) *out_nz = nz_cnt;
    return 0;
}

// Helper: exact pattern scan across regions matching reg_mask.
// Returns hit_count (>0), 0 if none, or -1 if ambiguous (> max_hits).
static int scan_exact_pattern(int pid, int ffd, const MemMap *map, uint32_t reg_mask,
                              unsigned char *buf, size_t chunk_sz,
                              const uint8_t *pbytes, const uint8_t *pmask, size_t plen,
                              size_t target_off, uint32_t align,
                              uint64_t *hits, size_t max_hits) {
    size_t anchor_idx = 0;
    int found_anchor = 0;
    for (size_t i = 0; i < plen; i++) {
        if (pmask[i] && pbytes[i] != 0) {
            anchor_idx = i;
            found_anchor = 1;
            break;
        }
    }
    if (!found_anchor) return 0;
    uint8_t anchor_val = pbytes[anchor_idx];

    size_t hit_count = 0;
    for (size_t i = 0; i < map->count; i++) {
        const MemRegion *r = &map->regions[i];
        if (!strchr(r->perms, 'r') || !strchr(r->perms, 'w')) continue;
        if (r->end <= r->start) continue;
        if ((fsig_classify_region(r) & reg_mask) == 0) continue;

        uint64_t rlen = r->end - r->start;
        if (rlen < plen) continue;

        uint64_t off = 0;
        while (off < rlen) {
            size_t want = (size_t)((rlen - off) < chunk_sz ? (rlen - off) : chunk_sz);
            uint64_t read_off = (off >= (plen - 1)) ? (off - (plen - 1)) : 0;
            size_t extra = (size_t)(off - read_off);
            ssize_t got = fsig_read_mem(pid, ffd, r->start + read_off, buf, want + extra);
            if (got >= (ssize_t)plen) {
                size_t scan_end = (size_t)got - plen + 1;
                size_t pos = 0;
                while (pos < scan_end) {
                    unsigned char *found = memchr(buf + pos + anchor_idx, anchor_val, scan_end - pos);
                    if (!found) break;
                    size_t cand_pos = (size_t)(found - buf) - anchor_idx;
                    pos = cand_pos + 1;

                    uint64_t cand_addr = r->start + read_off + cand_pos + target_off;
                    if (align > 1 && (cand_addr & (uint64_t)(align - 1)) != 0) continue;

                    int ok = 1;
                    for (size_t k = 0; k < plen; k++) {
                        if (pmask[k] && buf[cand_pos + k] != pbytes[k]) {
                            ok = 0;
                            break;
                        }
                    }
                    if (!ok) continue;

                    int dup = 0;
                    for (size_t h = 0; h < hit_count; h++) {
                        if (hits[h] == cand_addr) { dup = 1; break; }
                    }
                    if (dup) continue;

                    if (hit_count < max_hits) {
                        hits[hit_count++] = cand_addr;
                    } else {
                        return -1; // ambiguous
                    }
                }
            }
            off += want;
        }
    }
    return (int)hit_count;
}

static void emit_resolved(FILE *out, const char *mode, const uint64_t *hits, size_t cnt, int mm) {
    if (mm >= 0) {
        fprintf(out, "RESOLVED mode=%s count=%zu mm=%d addrs=", mode, cnt, mm);
    } else {
        fprintf(out, "RESOLVED mode=%s count=%zu addrs=", mode, cnt);
    }
    for (size_t h = 0; h < cnt; h++) {
        fprintf(out, "%s0x%" PRIx64, (h > 0 ? "," : ""), hits[h]);
    }
    fprintf(out, "\n");
}

int freeze_sig_resolve(int pid, uint32_t reg_mask, const char *lib_name,
                       uint64_t lib_off, size_t target_off, uint32_t align,
                       const char *pat_str, size_t core_toff, const char *core_pat,
                       size_t max_hits, FILE *out) {
    if (max_hits == 0) max_hits = 6;
    if (max_hits > 16) max_hits = 16;

    MemMap map;
    if (mem_map_load(pid, &map) != 0) {
        fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
        return -1;
    }

    char mpath[64];
    snprintf(mpath, sizeof(mpath), "/proc/%d/mem", pid);
    int ffd = open(mpath, O_RDONLY);

    // Priority 1: Static .so + offset resolution
    if (lib_name && strcmp(lib_name, "-") != 0 && lib_off > 0) {
        uint64_t base = fsig_find_module_base_by_name(&map, lib_name);
        if (base > 0) {
            uint64_t cand = base + lib_off;
            int in_rw = 0;
            for (size_t i = 0; i < map.count; i++) {
                if (cand >= map.regions[i].start && cand < map.regions[i].end) {
                    if (strchr(map.regions[i].perms, 'r') && strchr(map.regions[i].perms, 'w')) {
                        in_rw = 1;
                    }
                    break;
                }
            }
            if (in_rw) {
                unsigned char probe[4];
                if (fsig_read_mem(pid, ffd, cand, probe, sizeof(probe)) == (ssize_t)sizeof(probe)) {
                    if (ffd >= 0) close(ffd);
                    mem_map_free(&map);
                    emit_resolved(out, "static", &cand, 1, -1);
                    return 0;
                }
            }
        }
    }

    uint8_t pbytes[FSIG_MAX_WIN], pmask[FSIG_MAX_WIN];
    size_t plen = 0;
    int has_full = (parse_pat_ex(pat_str, pbytes, pmask, &plen, FSIG_MAX_WIN,
                                 FSIG_MIN_FIXED, FSIG_MIN_NZ, NULL, NULL) == 0 && target_off < plen);

    uint8_t cbytes[FSIG_MAX_CORE], cmask[FSIG_MAX_CORE];
    size_t clen = 0;
    int has_core = (parse_pat_ex(core_pat, cbytes, cmask, &clen, FSIG_MAX_CORE,
                                 FSIG_CORE_MIN_FIX, FSIG_CORE_MIN_NZ, NULL, NULL) == 0 && core_toff < clen);

    if (!has_full && !has_core) {
        if (ffd >= 0) close(ffd);
        mem_map_free(&map);
        fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
        return 0;
    }

    if (reg_mask == 0) {
        reg_mask = REG_ANON | REG_CPP_ALLOC | REG_CPP_BSS | REG_CPP_DATA;
    }

    const size_t CHUNK = 1u << 20; // 1 MB
    unsigned char *buf = malloc(CHUNK + FSIG_MAX_WIN);
    if (!buf) {
        if (ffd >= 0) close(ffd);
        mem_map_free(&map);
        fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
        return -1;
    }

    uint64_t hits[16];
    int ambiguous = 0;

    // Priority 2: Full 48B exact match in primary region
    if (has_full) {
        int rc = scan_exact_pattern(pid, ffd, &map, reg_mask, buf, CHUNK,
                                    pbytes, pmask, plen, target_off, align, hits, max_hits);
        if (rc > 0) {
            free(buf);
            if (ffd >= 0) close(ffd);
            mem_map_free(&map);
            emit_resolved(out, "sig", hits, (size_t)rc, -1);
            return 0;
        }
        if (rc < 0) ambiguous = 1;
    }

    // Priority 3: Tight 24B core exact match in primary region (beats outer heap noise on small objects)
    if (!ambiguous && has_core) {
        int rc = scan_exact_pattern(pid, ffd, &map, reg_mask, buf, CHUNK,
                                    cbytes, cmask, clen, core_toff, align, hits, max_hits);
        if (rc > 0) {
            free(buf);
            if (ffd >= 0) close(ffd);
            mem_map_free(&map);
            emit_resolved(out, "core", hits, (size_t)rc, -1);
            return 0;
        }
    }

    // Priority 4: Tolerant fuzzy 48B fallback in primary region
    if (!ambiguous && has_full) {
        size_t fixed_cnt = 0;
        size_t nz_indices[FSIG_MAX_WIN];
        size_t nz_cnt = 0;
        for (size_t i = 0; i < plen; i++) {
            if (pmask[i]) {
                fixed_cnt++;
                if (pbytes[i] != 0) nz_indices[nz_cnt++] = i;
            }
        }
        if (fixed_cnt >= 8 && nz_cnt >= 3) {
            size_t max_mm = fixed_cnt / 4;
            if (max_mm < 1) max_mm = 1;
            if (max_mm > 4) max_mm = 4;

            size_t anchors[5];
            size_t anchor_cnt = 0;
            size_t want_anchors = max_mm + 1;
            if (want_anchors > nz_cnt) want_anchors = nz_cnt;
            if (want_anchors > 5) want_anchors = 5;
            for (size_t a = 0; a < want_anchors; a++) {
                size_t pick = (want_anchors == 1) ? 0 : (a * (nz_cnt - 1)) / (want_anchors - 1);
                size_t idx = nz_indices[pick];
                int dup = 0;
                for (size_t j = 0; j < anchor_cnt; j++) {
                    if (anchors[j] == idx) { dup = 1; break; }
                }
                if (!dup) anchors[anchor_cnt++] = idx;
            }

            size_t best_mm = max_mm + 1;
            uint64_t best_hits[16];
            size_t best_count = 0;
            int best_overflow = 0;

            for (size_t i = 0; i < map.count; i++) {
                const MemRegion *r = &map.regions[i];
                if (!strchr(r->perms, 'r') || !strchr(r->perms, 'w')) continue;
                if (r->end <= r->start) continue;
                if ((fsig_classify_region(r) & reg_mask) == 0) continue;
                uint64_t rlen = r->end - r->start;
                if (rlen < plen) continue;

                uint64_t off = 0;
                while (off < rlen) {
                    size_t want = (size_t)((rlen - off) < CHUNK ? (rlen - off) : CHUNK);
                    uint64_t read_off = (off >= (plen - 1)) ? (off - (plen - 1)) : 0;
                    size_t extra = (size_t)(off - read_off);
                    ssize_t got = fsig_read_mem(pid, ffd, r->start + read_off, buf, want + extra);
                    if (got >= (ssize_t)plen) {
                        size_t scan_end = (size_t)got - plen + 1;
                        for (size_t a = 0; a < anchor_cnt; a++) {
                            size_t aidx = anchors[a];
                            uint8_t aval = pbytes[aidx];
                            size_t pos = 0;
                            while (pos < scan_end) {
                                unsigned char *found = memchr(buf + pos + aidx, aval, scan_end - pos);
                                if (!found) break;
                                size_t cand_pos = (size_t)(found - buf) - aidx;
                                pos = cand_pos + 1;

                                uint64_t cand_addr = r->start + read_off + cand_pos + target_off;
                                if (align > 1 && (cand_addr & (uint64_t)(align - 1)) != 0) continue;

                                size_t mm = 0;
                                size_t limit_mm = (best_mm <= max_mm) ? best_mm : max_mm;
                                for (size_t k = 0; k < plen; k++) {
                                    if (pmask[k] && buf[cand_pos + k] != pbytes[k]) {
                                        mm++;
                                        if (mm > limit_mm) break;
                                    }
                                }
                                if (mm > limit_mm) continue;

                                if (mm < best_mm) {
                                    best_mm = mm;
                                    best_hits[0] = cand_addr;
                                    best_count = 1;
                                    best_overflow = 0;
                                } else {
                                    int dup = 0;
                                    for (size_t h = 0; h < best_count; h++) {
                                        if (best_hits[h] == cand_addr) { dup = 1; break; }
                                    }
                                    if (dup) continue;
                                    if (best_count < max_hits) {
                                        best_hits[best_count++] = cand_addr;
                                    } else {
                                        best_overflow = 1;
                                    }
                                }
                            }
                        }
                    }
                    off += want;
                }
            }

            if (best_count > 0 && !best_overflow) {
                free(buf);
                if (ffd >= 0) close(ffd);
                mem_map_free(&map);
                emit_resolved(out, "fuzzy", best_hits, best_count, (int)best_mm);
                return 0;
            }
            if (best_overflow) ambiguous = 1;
        }
    }

    // Priority 5: Expanded heap region fallback if allocator moved between anon / cpp_alloc / java_heap
    uint32_t heap_group = REG_ANON | REG_CPP_ALLOC | REG_JAVA_HEAP;
    uint32_t extra_mask = heap_group & ~reg_mask;
    if (!ambiguous && (reg_mask & heap_group) != 0 && extra_mask != 0) {
        if (has_full) {
            int rc = scan_exact_pattern(pid, ffd, &map, extra_mask, buf, CHUNK,
                                        pbytes, pmask, plen, target_off, align, hits, max_hits);
            if (rc > 0) {
                free(buf);
                if (ffd >= 0) close(ffd);
                mem_map_free(&map);
                emit_resolved(out, "sig", hits, (size_t)rc, -1);
                return 0;
            }
        }
        if (has_core) {
            int rc = scan_exact_pattern(pid, ffd, &map, extra_mask, buf, CHUNK,
                                        cbytes, cmask, clen, core_toff, align, hits, max_hits);
            if (rc > 0) {
                free(buf);
                if (ffd >= 0) close(ffd);
                mem_map_free(&map);
                emit_resolved(out, "core", hits, (size_t)rc, -1);
                return 0;
            }
        }
    }

    free(buf);
    if (ffd >= 0) close(ffd);
    mem_map_free(&map);

    if (ambiguous) {
        fprintf(out, "RESOLVED mode=ambiguous count=0 addrs=-\n");
        return 0;
    }
    fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
    return 0;
}

int freeze_sig_read(int pid, uint64_t addr, ValueType type, FILE *out) {
    if (addr == 0) {
        fprintf(out, "LIVE_ERR\n");
        return -1;
    }
    size_t vsz = value_type_size(type);
    unsigned char buf[16];
    memset(buf, 0, sizeof(buf));

    char mpath[64];
    snprintf(mpath, sizeof(mpath), "/proc/%d/mem", pid);
    int ffd = open(mpath, O_RDONLY);
    ssize_t got = fsig_read_mem(pid, ffd, addr, buf, vsz);
    if (ffd >= 0) close(ffd);

    if (got != (ssize_t)vsz) {
        fprintf(out, "LIVE_ERR\n");
        return -1;
    }
    char val_str[64];
    if (fsig_format_live_value(type, buf, val_str, sizeof(val_str)) != 0) {
        fprintf(out, "LIVE_ERR\n");
        return -1;
    }
    fprintf(out, "LIVE_OK %s\n", val_str);
    return 0;
}

// Returns: 2 = exact match, 1 = +/-1 match (if allow_pm1), 0 = no match
static int fsig_match_live_val(ValueType type, const unsigned char *p,
                               int64_t ti, uint64_t tu, double td, int allow_pm1) {
    switch (type) {
        case VAL_I8: {
            int64_t v = (int64_t)(int8_t)p[0];
            if (v == ti) return 2;
            if (allow_pm1 && (v == ti - 1 || v == ti + 1)) return 1;
            return 0;
        }
        case VAL_U8: {
            uint64_t v = (uint64_t)p[0];
            if (v == tu) return 2;
            if (allow_pm1 && ((tu > 0 && v == tu - 1) || v == tu + 1)) return 1;
            return 0;
        }
        case VAL_I16: {
            int16_t raw; memcpy(&raw, p, 2);
            int64_t v = (int64_t)raw;
            if (v == ti) return 2;
            if (allow_pm1 && (v == ti - 1 || v == ti + 1)) return 1;
            return 0;
        }
        case VAL_U16: {
            uint16_t raw; memcpy(&raw, p, 2);
            uint64_t v = (uint64_t)raw;
            if (v == tu) return 2;
            if (allow_pm1 && ((tu > 0 && v == tu - 1) || v == tu + 1)) return 1;
            return 0;
        }
        case VAL_I32: {
            int32_t raw; memcpy(&raw, p, 4);
            int64_t v = (int64_t)raw;
            if (v == ti) return 2;
            if (allow_pm1 && (v == ti - 1 || v == ti + 1)) return 1;
            return 0;
        }
        case VAL_U32: {
            uint32_t raw; memcpy(&raw, p, 4);
            uint64_t v = (uint64_t)raw;
            if (v == tu) return 2;
            if (allow_pm1 && ((tu > 0 && v == tu - 1) || v == tu + 1)) return 1;
            return 0;
        }
        case VAL_I64: {
            int64_t v; memcpy(&v, p, 8);
            if (v == ti) return 2;
            if (allow_pm1 && (v == ti - 1 || v == ti + 1)) return 1;
            return 0;
        }
        case VAL_U64: {
            uint64_t v; memcpy(&v, p, 8);
            if (v == tu) return 2;
            if (allow_pm1 && ((tu > 0 && v == tu - 1) || v == tu + 1)) return 1;
            return 0;
        }
        case VAL_F32: {
            float raw; memcpy(&raw, p, 4);
            if (!isfinite(raw)) return 0;
            double diff = fabs((double)raw - td);
            if (diff <= 0.01) return 2;
            if (allow_pm1 && diff <= 1.05) return 1;
            return 0;
        }
        case VAL_F64:
        case VAL_BIGDOUBLE: {
            double raw; memcpy(&raw, p, 8);
            if (!isfinite(raw)) return 0;
            double diff = fabs(raw - td);
            if (diff <= 0.01) return 2;
            if (allow_pm1 && diff <= 1.05) return 1;
            return 0;
        }
        case VAL_OBSCURED_INT: {
            uint32_t u0, u1;
            memcpy(&u0, p, 4);
            memcpy(&u1, p + 4, 4);
            if (u0 == 0 || u1 == 0) return 0;
            int64_t v = (int64_t)(int32_t)(u0 ^ u1);
            if (v == ti) return 2;
            if (allow_pm1 && (v == ti - 1 || v == ti + 1)) return 1;
            return 0;
        }
        case VAL_OBSCURED_FLOAT: {
            uint32_t u0, u1;
            memcpy(&u0, p, 4);
            memcpy(&u1, p + 4, 4);
            if (u0 == 0 || u1 == 0) return 0;
            uint32_t bits = u0 ^ u1;
            float raw; memcpy(&raw, &bits, 4);
            if (!isfinite(raw)) return 0;
            double diff = fabs((double)raw - td);
            if (diff <= 0.01) return 2;
            if (allow_pm1 && diff <= 1.05) return 1;
            return 0;
        }
        case VAL_F16: {
            uint16_t h; memcpy(&h, p, 2);
            int sign = (h >> 15) & 1;
            int exp = (h >> 10) & 0x1F;
            int mant = h & 0x3FF;
            if (exp == 31) return 0;
            double raw = (exp == 0) ? ldexp((double)mant, -24) : ldexp((double)(mant + 1024), exp - 25);
            if (sign) raw = -raw;
            double diff = fabs(raw - td);
            if (diff <= 0.05) return 2;
            if (allow_pm1 && diff <= 1.05) return 1;
            return 0;
        }
    }
    return 0;
}

int freeze_sig_twin_resolve(int pid, uint32_t reg_mask, ValueType type,
                            const char *live_val_str, int allow_pm1,
                            size_t core_toff, uint32_t align,
                            const char *core_pat, uint64_t excl_addr, FILE *out) {
    if (!live_val_str || !live_val_str[0] || strcmp(live_val_str, "-") == 0) {
        fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
        return 0;
    }

    size_t vsz = value_type_size(type);
    int64_t ti = strtoll(live_val_str, NULL, 10);
    uint64_t tu = strtoull(live_val_str, NULL, 10);
    double td = strtod(live_val_str, NULL);

    uint8_t cbytes[FSIG_MAX_CORE], cmask[FSIG_MAX_CORE];
    size_t clen = 0, cfixed = 0, cnz = 0;
    int has_core = (parse_pat_ex(core_pat, cbytes, cmask, &clen, FSIG_MAX_CORE,
                                 3, 1, &cfixed, &cnz) == 0 && core_toff < clen);

    size_t step = align;
    if (step == 0 || (step & (step - 1)) != 0 || step > 8) {
        step = (vsz >= 4) ? 4 : vsz;
        if (step == 0) step = 1;
    }

    MemMap map;
    if (mem_map_load(pid, &map) != 0) {
        fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
        return -1;
    }

    if (reg_mask == 0) {
        reg_mask = REG_ANON | REG_CPP_ALLOC | REG_JAVA_HEAP | REG_CPP_BSS | REG_CPP_DATA;
    }
    uint32_t primary_mask = reg_mask;
    uint32_t scan_mask = reg_mask | REG_ANON | REG_CPP_ALLOC | REG_JAVA_HEAP;

    char mpath[64];
    snprintf(mpath, sizeof(mpath), "/proc/%d/mem", pid);
    int ffd = open(mpath, O_RDONLY);

    const size_t CHUNK = 1u << 20; // 1 MB
    const size_t PAD = FSIG_MAX_CORE;
    unsigned char *buf = malloc(CHUNK + PAD * 2 + 16);
    if (!buf) {
        if (ffd >= 0) close(ffd);
        mem_map_free(&map);
        fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
        return -1;
    }

    int best_score = -1000000;
    uint64_t best_addr = 0;
    size_t best_ties = 0;
    size_t total_val_hits = 0;

    size_t min_match_fixed = (cfixed >= 6) ? (cfixed / 2) : (cfixed >= 3 ? cfixed - 1 : 0);

    for (size_t i = 0; i < map.count; i++) {
        const MemRegion *r = &map.regions[i];
        if (!strchr(r->perms, 'r') || !strchr(r->perms, 'w')) continue;
        if (r->end <= r->start) continue;
        uint32_t cat = fsig_classify_region(r);
        if ((cat & scan_mask) == 0) continue;
        int in_primary = ((cat & primary_mask) != 0) ? 1 : 0;

        uint64_t rlen = r->end - r->start;
        if (rlen < vsz) continue;

        uint64_t off = 0;
        while (off < rlen) {
            size_t want = (size_t)((rlen - off) < CHUNK ? (rlen - off) : CHUNK);
            uint64_t read_start = (r->start + off > r->start + PAD) ? (r->start + off - PAD) : r->start;
            uint64_t read_end = r->start + off + want + PAD;
            if (read_end > r->end) read_end = r->end;
            size_t total_read = (size_t)(read_end - read_start);

            ssize_t got = fsig_read_mem(pid, ffd, read_start, buf, total_read);
            if (got >= (ssize_t)vsz) {
                uint64_t scan_lo = r->start + off;
                uint64_t scan_hi = r->start + off + want;
                if (scan_hi > read_start + (uint64_t)got - vsz + 1) {
                    scan_hi = read_start + (uint64_t)got - vsz + 1;
                }
                // Align scan_lo up to step
                uint64_t rem = scan_lo & (uint64_t)(step - 1);
                if (rem != 0) scan_lo += (uint64_t)step - rem;

                for (uint64_t cur = scan_lo; cur < scan_hi; cur += step) {
                    if (cur == excl_addr) continue;
                    size_t idx = (size_t)(cur - read_start);
                    int vm = fsig_match_live_val(type, buf + idx, ti, tu, td, allow_pm1);
                    if (vm == 0) continue;

                    total_val_hits++;

                    int score = (vm == 2 ? 4 : 0) + (in_primary ? 3 : 0);
                    if (has_core) {
                        if (idx < core_toff || idx - core_toff + clen > (size_t)got) continue;
                        size_t base_pos = idx - core_toff;
                        size_t matched_fixed = 0;
                        size_t matched_nz = 0;
                        for (size_t k = 0; k < clen; k++) {
                            if (!cmask[k]) continue;
                            if (buf[base_pos + k] == cbytes[k]) {
                                matched_fixed++;
                                if (cbytes[k] != 0) {
                                    matched_nz++;
                                    score += 10;
                                } else {
                                    score += 3;
                                }
                            } else {
                                score -= 8;
                            }
                        }
                        if (matched_fixed < min_match_fixed) continue;
                        if (cnz > 0 && matched_nz == 0) continue;
                        if (score <= 0) continue;
                    }

                    if (score > best_score) {
                        best_score = score;
                        best_addr = cur;
                        best_ties = 1;
                    } else if (score == best_score && cur != best_addr) {
                        best_ties++;
                    }
                }
            }
            off += want;
        }
    }

    free(buf);
    if (ffd >= 0) close(ffd);
    mem_map_free(&map);

    if (has_core) {
        if (best_addr != 0 && best_ties == 1) {
            fprintf(out, "RESOLVED mode=twin count=1 score=%d addrs=0x%" PRIx64 "\n", best_score, best_addr);
            return 0;
        }
    } else {
        // Without core fingerprint, only accept if literally unique in memory
        if (best_addr != 0 && total_val_hits == 1) {
            fprintf(out, "RESOLVED mode=twin count=1 score=%d addrs=0x%" PRIx64 "\n", best_score, best_addr);
            return 0;
        }
    }

    fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
    return 0;
}

int freeze_sig_check_rw(int pid, uint64_t addr, size_t len, FILE *out) {
    if (addr == 0) {
        fprintf(out, "CHECK_OK 0\n");
        return 0;
    }
    if (len == 0) len = 4;
    if (len > 16) len = 16;

    MemMap map;
    if (mem_map_load(pid, &map) != 0) {
        fprintf(out, "CHECK_OK 0\n");
        return -1;
    }
    int in_rw = 0;
    for (size_t i = 0; i < map.count; i++) {
        if (addr >= map.regions[i].start && addr + len <= map.regions[i].end) {
            if (strchr(map.regions[i].perms, 'r') && strchr(map.regions[i].perms, 'w')) {
                in_rw = 1;
            }
            break;
        }
    }
    mem_map_free(&map);
    if (!in_rw) {
        fprintf(out, "CHECK_OK 0\n");
        return 0;
    }

    unsigned char probe[16];
    char mpath[64];
    snprintf(mpath, sizeof(mpath), "/proc/%d/mem", pid);
    int ffd = open(mpath, O_RDONLY);
    ssize_t got = fsig_read_mem(pid, ffd, addr, probe, len);
    if (ffd >= 0) close(ffd);

    fprintf(out, "CHECK_OK %d\n", (got == (ssize_t)len) ? 1 : 0);
    return 0;
}
