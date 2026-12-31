#define _POSIX_C_SOURCE 200809L
#include "speed_ctrl.h"
#include "speedhack_shared.h"
#include "ptrace_inject.h"
#include "proc_maps.h"
#include "mem_pvm.h"

#include <fcntl.h>
#include <inttypes.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

void speed_state_init(SpeedState *st) {
    memset(st, 0, sizeof(*st));
    st->bound_type = VAL_F32;
    st->bound_base = 1.0;
    st->last_rate = 1.0;
    st->sleep_hook = 1;
}

static ssize_t read_remote(int pid, uint64_t addr, void *buf, size_t len) {
    ssize_t n = mem_read_pvm((pid_t)pid, addr, buf, len);
    if (n == (ssize_t)len) return n;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    ssize_t r = pread(fd, buf, len, (off_t)addr);
    close(fd);
    return r;
}

static ssize_t write_remote(int pid, uint64_t addr, const void *buf, size_t len) {
    ssize_t n = mem_write_pvm((pid_t)pid, addr, buf, len);
    if (n == (ssize_t)len) return n;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDWR);
    if (fd < 0) return -1;
    ssize_t w = pwrite(fd, buf, len, (off_t)addr);
    close(fd);
    return w;
}

static int verify_ctrl_block(int pid, uint64_t addr, SpeedControl *out) {
    if (addr == 0) return 0;
    SpeedControl sc;
    if (read_remote(pid, addr, &sc, sizeof(sc)) != (ssize_t)sizeof(sc)) return 0;
    if ((sc.magic != SPEEDHACK_MAGIC && sc.magic != SPEEDHACK_MAGIC_LEGACY) || sc.version != SPEEDHACK_VERSION) return 0;
    if (out) *out = sc;
    return 1;
}

static uint64_t find_speed_ctrl_addr(int pid, uint64_t cached) {
    if (cached != 0 && verify_ctrl_block(pid, cached, NULL)) {
        return cached;
    }

    MemMap map;
    if (mem_map_load_named(pid, &map) != 0) return 0;

    uint64_t found = 0;
    for (size_t i = 0; i < map.count && !found; i++) {
        const MemRegion *r = &map.regions[i];
        if (!strchr(r->perms, 'r') || !strchr(r->perms, 'w')) continue;
        if (!strstr(r->pathname, "libtime_sync") && !strstr(r->pathname, "libclk.so") && !strstr(r->pathname, "libspeedhack")) continue;

        uint64_t len = (uint64_t)(r->end - r->start);
        if (len < sizeof(SpeedControl) || len > 4ULL * 1024 * 1024) continue;

        unsigned char *buf = malloc((size_t)len);
        if (!buf) continue;
        if (read_remote(pid, (uint64_t)r->start, buf, (size_t)len) == (ssize_t)len) {
            for (size_t off = 0; off + sizeof(SpeedControl) <= (size_t)len; off += 8) {
                uint64_t magic = 0;
                memcpy(&magic, buf + off, sizeof(magic));
                if (magic == SPEEDHACK_MAGIC || magic == SPEEDHACK_MAGIC_LEGACY) {
                    SpeedControl cand;
                    memcpy(&cand, buf + off, sizeof(cand));
                    if (cand.version == SPEEDHACK_VERSION) {
                        found = (uint64_t)r->start + (uint64_t)off;
                        break;
                    }
                }
            }
        }
        free(buf);
    }

    mem_map_free(&map);
    return found;
}

static int write_bound_value(int pid, uint64_t addr, ValueType type, double value) {
    unsigned char raw[16];
    memset(raw, 0, sizeof(raw));
    size_t sz = value_type_size(type);

    switch (type) {
        case VAL_F32: {
            float f = (float)value;
            memcpy(raw, &f, 4);
            break;
        }
        case VAL_F64: {
            double d = value;
            memcpy(raw, &d, 8);
            break;
        }
        case VAL_I32: {
            int32_t v = (int32_t)llround(value);
            memcpy(raw, &v, 4);
            break;
        }
        case VAL_U32: {
            uint32_t v = (uint32_t)llround(value);
            memcpy(raw, &v, 4);
            break;
        }
        case VAL_I64: {
            int64_t v = (int64_t)llround(value);
            memcpy(raw, &v, 8);
            break;
        }
        case VAL_U64: {
            uint64_t v = (uint64_t)llround(value);
            memcpy(raw, &v, 8);
            break;
        }
        case VAL_I16: {
            int16_t v = (int16_t)llround(value);
            memcpy(raw, &v, 2);
            break;
        }
        case VAL_U16: {
            uint16_t v = (uint16_t)llround(value);
            memcpy(raw, &v, 2);
            break;
        }
        case VAL_I8: {
            int8_t v = (int8_t)llround(value);
            raw[0] = (unsigned char)v;
            break;
        }
        case VAL_U8: {
            uint8_t v = (uint8_t)llround(value);
            raw[0] = (unsigned char)v;
            break;
        }
        default: {
            char sbuf[64];
            snprintf(sbuf, sizeof(sbuf), "%.6g", value);
            return write_typed_value(pid, addr, type, sbuf);
        }
    }
    return write_remote(pid, addr, raw, sz) == (ssize_t)sz ? 0 : -1;
}

static int read_bound_as_double(int pid, uint64_t addr, ValueType type, double *out) {
    unsigned char raw[16];
    size_t sz = value_type_size(type);
    if (sz == 0 || sz > sizeof(raw)) return -1;
    if (read_remote(pid, addr, raw, sz) != (ssize_t)sz) return -1;
    switch (type) {
        case VAL_F32: { float f; memcpy(&f, raw, 4); *out = (double)f; return 0; }
        case VAL_F64: { double d; memcpy(&d, raw, 8); *out = d; return 0; }
        case VAL_I32: { int32_t v; memcpy(&v, raw, 4); *out = (double)v; return 0; }
        case VAL_U32: { uint32_t v; memcpy(&v, raw, 4); *out = (double)v; return 0; }
        case VAL_I64: { int64_t v; memcpy(&v, raw, 8); *out = (double)v; return 0; }
        case VAL_I16: { int16_t v; memcpy(&v, raw, 2); *out = (double)v; return 0; }
        default: return -1;
    }
}

int speed_ctrl_get_status(int pid, SpeedState *st, SpeedStatusInfo *out_info) {
    memset(out_info, 0, sizeof(*out_info));
    out_info->rate = st->last_rate > 0.0 ? st->last_rate : 1.0;
    out_info->sleep_hook = st->sleep_hook;

    st->ctrl_addr = find_speed_ctrl_addr(pid, st->ctrl_addr);
    SpeedControl sc;
    if (st->ctrl_addr != 0 && verify_ctrl_block(pid, st->ctrl_addr, &sc)) {
        out_info->clock_active = (sc.flags & SPEEDHACK_FLAG_ENABLED) ? 1 : 0;
        out_info->rate = out_info->clock_active ? sc.speed : 1.0;
        out_info->sleep_hook = ((sc.flags & SPEEDHACK_FLAG_ENABLED) &&
                                (sc.flags & SPEEDHACK_FLAG_SLEEP)) ? 1 : 0;
        out_info->hooked_libs = sc.hooked_libs;
        out_info->hooked_syms = sc.hooked_syms;
        out_info->calls_count = sc.calls_count;
        st->last_rate = out_info->rate;
        st->sleep_hook = out_info->sleep_hook;
    }

    if (st->has_bound && st->bound_addr != 0) {
        out_info->bound_active = 1;
        out_info->bound_addr = st->bound_addr;
        out_info->bound_base = st->bound_base;
    }
    return 0;
}

int speed_ctrl_set_rate(int pid, SpeedState *st, double rate, int hook_sleep,
                        SpeedStatusInfo *out_info, char *errbuf, size_t errsz) {
    if (rate < SPEEDHACK_MIN_RATE || rate > SPEEDHACK_MAX_RATE || rate != rate) {
        snprintf(errbuf, errsz, "Toc do phai nam trong khoang %.2fx - %.0fx",
                 SPEEDHACK_MIN_RATE, SPEEDHACK_MAX_RATE);
        return -1;
    }

    int applied = 0;
    st->ctrl_addr = find_speed_ctrl_addr(pid, st->ctrl_addr);
    SpeedControl sc;
    if (st->ctrl_addr != 0 && verify_ctrl_block(pid, st->ctrl_addr, &sc)) {
        sc.flags = SPEEDHACK_FLAG_ENABLED | (hook_sleep ? SPEEDHACK_FLAG_SLEEP : 0u);
        sc.speed = rate;
        if (rate < 0.9999 || rate > 1.0001) {
            sc.ever_activated = 1u;
        }
        sc.seq += 1;
        if (write_remote(pid, st->ctrl_addr, &sc, sizeof(sc)) == (ssize_t)sizeof(sc)) {
            applied = 1;
        } else {
            snprintf(errbuf, errsz, "Khong ghi duoc SpeedControl vao RAM PID %d", pid);
            return -1;
        }
    }

    if (st->has_bound && st->bound_addr != 0) {
        double target_val = st->bound_base * rate;
        if (write_bound_value(pid, st->bound_addr, st->bound_type, target_val) == 0) {
            applied = 1;
        } else if (!applied) {
            snprintf(errbuf, errsz, "Khong ghi duoc gia tri TimeScale tai 0x%" PRIx64, st->bound_addr);
            return -1;
        }
    }

    if (!applied) {
        snprintf(errbuf, errsz,
                 "Speed Engine chua duoc nap vao PID %d — bam 'Kich hoat Speed Engine' hoac gan dia chi TimeScale",
                 pid);
        return -1;
    }

    st->last_rate = rate;
    st->sleep_hook = hook_sleep ? 1 : 0;
    speed_ctrl_get_status(pid, st, out_info);
    return 0;
}

int speed_ctrl_bind_addr(int pid, SpeedState *st, uint64_t addr, ValueType type,
                         double base_val, int has_explicit_base,
                         char *errbuf, size_t errsz) {
    if (addr == 0) {
        snprintf(errbuf, errsz, "Dia chi TimeScale khong hop le");
        return -1;
    }
    double resolved_base = base_val;
    if (!has_explicit_base) {
        double cur = 1.0;
        if (read_bound_as_double(pid, addr, type, &cur) == 0 && cur > 0.0001 && cur < 1e9) {
            resolved_base = cur;
        } else {
            resolved_base = 1.0;
        }
    }
    if (resolved_base == 0.0) resolved_base = 1.0;
    st->bound_addr = addr;
    st->bound_type = type;
    st->bound_base = resolved_base;
    st->has_bound = 1;
    return 0;
}

void speed_ctrl_unbind_addr(SpeedState *st) {
    st->has_bound = 0;
    st->bound_addr = 0;
    st->bound_base = 1.0;
}

static uint64_t resolve_target_export(int pid, const char *sym) {
    uint64_t addr = 0;
    if (ptrace_resolve_export(pid, "libtime_sync", sym, &addr) == 0 && addr) return addr;
    if (ptrace_resolve_export(pid, "libclk.so", sym, &addr) == 0 && addr) return addr;
    if (ptrace_resolve_export(pid, "libspeedhack", sym, &addr) == 0 && addr) return addr;
    return 0;
}

static void publish_libc_fns(int pid) {
    static const char *const names[SPEEDHACK_LIBC_FN_COUNT] = {
        "clock_gettime",
        "gettimeofday",
        "time",
        "nanosleep",
        "usleep",
        "clock_nanosleep",
        "pthread_cond_timedwait",
        "pthread_cond_timedwait_monotonic_np",
        "pthread_cond_clockwait",
        "sem_timedwait",
        "sem_clockwait",
        "pthread_mutex_timedlock",
        "pthread_mutex_clocklock",
        "timerfd_settime",
        "syscall"
    };
    uint64_t fns[SPEEDHACK_LIBC_FN_COUNT];
    memset(fns, 0, sizeof(fns));
    for (int i = 0; i < SPEEDHACK_LIBC_FN_COUNT; i++) {
        (void)ptrace_resolve_export(pid, "libc.so", names[i], &fns[i]);
    }
    uint64_t table = resolve_target_export(pid, "g_time_sync_libc_fns");
    if (table == 0) table = resolve_target_export(pid, "g_ramdaemon_libc_fns");
    if (table != 0) {
        (void)write_remote(pid, table, fns, sizeof(fns));
    }
}

int speed_ctrl_live_enable(int pid, SpeedState *st, const char *so_path, int hook_sleep,
                           SpeedStatusInfo *out_info, char *errbuf, size_t errsz) {
    if (!so_path || !so_path[0]) {
        snprintf(errbuf, errsz, "Thieu duong dan thu vien speedhack (.so)");
        return -1;
    }

    const char *so_base = strrchr(so_path, '/');
    so_base = so_base ? so_base + 1 : so_path;

    st->ctrl_addr = find_speed_ctrl_addr(pid, st->ctrl_addr);
    SpeedControl sc;
    if (st->ctrl_addr == 0 || !verify_ctrl_block(pid, st->ctrl_addr, &sc)) {
        if (ptrace_inject_so(pid, so_path, NULL, errbuf, errsz) != 0) {
            return -1;
        }
        st->ctrl_addr = find_speed_ctrl_addr(pid, 0);
        if (st->ctrl_addr == 0 || !verify_ctrl_block(pid, st->ctrl_addr, &sc)) {
            snprintf(errbuf, errsz, "Da nap %s vao PID %d nhung khong tim thay SpeedControl", so_path, pid);
            return -1;
        }
    }

    publish_libc_fns(pid);

    if (sc.hooked_syms == 0) {
        char init_err[256] = {0};
        char tmp_err[256] = {0};
        static const char *const sym_cands[2] = { "time_sync_speed_init", "ramdaemon_speed_init" };
        const char *lib_cands[4] = { so_base, "libtime_sync", "libclk.so", "libspeedhack" };
        int init_rc = -1;
        for (int li = 0; li < 4 && init_rc != 0; li++) {
            for (int si = 0; si < 2 && init_rc != 0; si++) {
                tmp_err[0] = '\0';
                init_rc = ptrace_call_loaded_sym(pid, lib_cands[li], sym_cands[si], tmp_err, sizeof(tmp_err));
                if (init_rc != 0 && tmp_err[0] &&
                    (!init_err[0] || strstr(tmp_err, "chua duoc nap") == NULL)) {
                    snprintf(init_err, sizeof(init_err), "%s", tmp_err);
                }
            }
        }
        (void)verify_ctrl_block(pid, st->ctrl_addr, &sc);
        if (init_rc != 0 && sc.hooked_syms == 0 && sc.hooked_libs == 0) {
            snprintf(errbuf, errsz, "%s", init_err[0] ? init_err : "Loi khoi tao GOT hook trong target");
            return -1;
        }
    }

    if (sc.hooked_syms == 0 && sc.hooked_libs == 0) {
        snprintf(errbuf, errsz,
                 "Da nap thu vien vao PID %d nhung khong tim thay GOT clock/sleep de hook — hay thu Gan o nho TimeScale",
                 pid);
        return -1;
    }

    double rate = (st->last_rate >= SPEEDHACK_MIN_RATE && st->last_rate <= SPEEDHACK_MAX_RATE)
        ? st->last_rate : 1.0;
    sc.flags = SPEEDHACK_FLAG_ENABLED | (hook_sleep ? SPEEDHACK_FLAG_SLEEP : 0u);
    sc.speed = rate;
    if (rate < 0.9999 || rate > 1.0001) {
        sc.ever_activated = 1u;
    }
    sc.seq += 1;
    if (write_remote(pid, st->ctrl_addr, &sc, sizeof(sc)) != (ssize_t)sizeof(sc)) {
        snprintf(errbuf, errsz, "Khong ghi duoc SpeedControl vao RAM PID %d", pid);
        return -1;
    }

    st->last_rate = rate;
    st->sleep_hook = hook_sleep ? 1 : 0;
    speed_ctrl_get_status(pid, st, out_info);
    return 0;
}

int speed_ctrl_reset(int pid, SpeedState *st, SpeedStatusInfo *out_info,
                     char *errbuf, size_t errsz) {
    st->ctrl_addr = find_speed_ctrl_addr(pid, st->ctrl_addr);
    if (st->ctrl_addr != 0 || (st->has_bound && st->bound_addr != 0)) {
        return speed_ctrl_set_rate(pid, st, 1.0, st->sleep_hook, out_info, errbuf, errsz);
    }
    st->last_rate = 1.0;
    speed_ctrl_get_status(pid, st, out_info);
    return 0;
}

int speed_ctrl_disable(int pid, SpeedState *st, SpeedStatusInfo *out_info,
                       char *errbuf, size_t errsz) {
    (void)errbuf;
    (void)errsz;
    st->ctrl_addr = find_speed_ctrl_addr(pid, st->ctrl_addr);
    SpeedControl sc;
    if (st->ctrl_addr != 0 && verify_ctrl_block(pid, st->ctrl_addr, &sc)) {
        /*
         * Monotonic-safe, zero-ptrace soft disable:
         * - Clears ENABLED & SLEEP flags and resets speed to 1.0x immediately.
         * - Preserves ever_activated so CLOCK_MONOTONIC never jumps backwards
         *   (jumping backwards freezes Looper / timers / game frame loops) and
         *   timedwait hooks keep translating virtual deadlines cleanly.
         * - Avoids ptrace attach / mprotect GOT patching while worker threads run.
         */
        sc.flags = 0u;
        sc.speed = 1.0;
        sc.seq += 1;
        (void)write_remote(pid, st->ctrl_addr, &sc, sizeof(sc));
    }
    if (st->has_bound && st->bound_addr != 0) {
        (void)write_bound_value(pid, st->bound_addr, st->bound_type, st->bound_base);
        speed_ctrl_unbind_addr(st);
    }
    st->last_rate = 1.0;
    st->sleep_hook = 0;
    speed_ctrl_get_status(pid, st, out_info);
    return 0;
}
