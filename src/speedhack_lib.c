#define _GNU_SOURCE
#include "speedhack_shared.h"

#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/futex.h>
#include <pthread.h>
#include <semaphore.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/timerfd.h>
#include <time.h>
#include <unistd.h>

#ifndef FUTEX_WAIT_BITSET
#define FUTEX_WAIT_BITSET 9
#endif
#ifndef FUTEX_LOCK_PI
#define FUTEX_LOCK_PI 6
#endif
#ifndef FUTEX_WAIT_REQUEUE_PI
#define FUTEX_WAIT_REQUEUE_PI 11
#endif
#ifndef FUTEX_CLOCK_REALTIME
#define FUTEX_CLOCK_REALTIME 256
#endif
#ifndef FUTEX_CMD_MASK
#define FUTEX_CMD_MASK ~(FUTEX_PRIVATE_FLAG | FUTEX_CLOCK_REALTIME)
#endif
#ifndef TFD_TIMER_ABSTIME
#define TFD_TIMER_ABSTIME (1 << 0)
#endif

/*
 * Exported control block in writable .data section.
 * ramdaemon locates SPEEDHACK_MAGIC in /proc/<pid>/maps and updates
 * speed/flags/ever_activated/seq directly via process_vm_writev.
 *
 * CRITICAL ANDROID SAFETY DESIGN:
 * - ZERO __attribute__((constructor)) functions (no g_dl_mutex deadlock during dlopen).
 * - ZERO __thread (TLS) variables (never calls __tls_get_addr / __emutls_get_address).
 * - ZERO pthread_mutex or heap allocations in clock/sleep/timedwait wrappers.
 * - Seqlock + atomic monotonic floor prevents backward clock jumps under contention.
 * - Translates absolute virtual deadlines in clock_nanosleep(TIMER_ABSTIME),
 *   pthread_cond_timedwait*, sem_timedwait*, and pthread_mutex_timedlock* back to
 *   real kernel time so drifted virtual clocks NEVER stall futex/condvar waits.
 * - Never hooks libart.so / libutils.so / libandroid_runtime.so (protects ART GC,
 *   HWUI RenderThread, Choreographer VSYNC, and Binder/Input Looper from hangs).
 */
#define g_ramdaemon_speed_ctrl g_time_sync_ctrl
#define g_ramdaemon_libc_fns g_time_sync_libc_fns
#define g_ramdaemon_call_scs g_time_sync_call_scs
#define g_ramdaemon_call_stack g_time_sync_call_stack

__attribute__((visibility("default"), used))
SpeedControl g_time_sync_ctrl = {
    .magic = SPEEDHACK_MAGIC,
    .version = SPEEDHACK_VERSION,
    .flags = SPEEDHACK_FLAG_ENABLED | SPEEDHACK_FLAG_SLEEP,
    .speed = 1.0,
    .seq = 1,
    .hooked_libs = 0,
    .hooked_syms = 0,
    .calls_count = 0,
    .ever_activated = 0,
    .reserved0 = 0
};

/* Filled by the daemon through /proc/<pid>/mem before time_sync_speed_init(). */
__attribute__((visibility("default"), used))
uint64_t g_time_sync_libc_fns[SPEEDHACK_LIBC_FN_COUNT];

/* Dedicated .bss scratch stacks for safe ptrace_call_loaded_sym() on ARM64 SCS/stack */
__attribute__((visibility("default"), used, aligned(16)))
uint64_t g_time_sync_call_scs[512];

__attribute__((visibility("default"), used, aligned(16)))
uint64_t g_time_sync_call_stack[4096];

#ifdef __ANDROID__
typedef struct timezone *speedhack_tz_t;
#else
typedef void *speedhack_tz_t;
#endif

/* ---- Direct kernel syscall wrappers (100% linker/TLS/mutex-free) --------- */

static inline int sys_clock_gettime(clockid_t clk_id, struct timespec *tp) {
    return (int)syscall(__NR_clock_gettime, clk_id, tp);
}

static inline int sys_gettimeofday(struct timeval *tv, speedhack_tz_t tz) {
#ifdef __NR_gettimeofday
    return (int)syscall(__NR_gettimeofday, tv, tz);
#else
    (void)tz;
    struct timespec ts;
    int rc = sys_clock_gettime(CLOCK_REALTIME, &ts);
    if (rc == 0 && tv) {
        tv->tv_sec = ts.tv_sec;
        tv->tv_usec = (suseconds_t)(ts.tv_nsec / 1000L);
    }
    return rc;
#endif
}

static inline int sys_nanosleep(const struct timespec *req, struct timespec *rem) {
    return (int)syscall(__NR_nanosleep, req, rem);
}

static inline int sys_clock_nanosleep(clockid_t clk_id, int flags,
                                      const struct timespec *req, struct timespec *rem) {
    long r = syscall(__NR_clock_nanosleep, clk_id, flags, req, rem);
    if (r == 0) return 0;
    return errno ? errno : EINVAL;
}

static inline int sys_openat_ro(const char *path) {
    return (int)syscall(__NR_openat, AT_FDCWD, path, O_RDONLY, 0);
}

static inline ssize_t sys_read_fd(int fd, void *buf, size_t len) {
    return (ssize_t)syscall(__NR_read, fd, buf, len);
}

static inline int sys_close_fd(int fd) {
    return (int)syscall(__NR_close, fd);
}

static inline int sys_mprotect(void *addr, size_t len, int prot) {
    return (int)syscall(__NR_mprotect, addr, len, prot);
}

static inline void cpu_relax_hint(void) {
#if defined(__aarch64__) || defined(__arm__)
    __asm__ __volatile__("yield" ::: "memory");
#elif defined(__x86_64__) || defined(__i386__)
    __asm__ __volatile__("pause" ::: "memory");
#else
    __asm__ __volatile__("" ::: "memory");
#endif
}

/* ---- Lock-free seqlock piecewise-linear virtual clock engine ------------- */

#define MAX_CLOCK_SLOTS 6
#define SLOT_REALTIME   0
#define SLOT_MONOTONIC  1
#define NS_PER_SEC      1000000000LL
#define REANCHOR_NS     2000000000LL /* Re-anchor every 2s to keep delta tiny */

typedef struct {
    volatile uint32_t ver;            /* Seqlock counter: odd = write in progress */
    volatile int      lock;           /* Writer mutex */
    int               initialized;
    int64_t           real_anchor_ns;
    int64_t           virt_anchor_ns;
    double            active_speed;
    uint64_t          last_seq;
    int64_t           max_virt_ns;    /* Atomic monotonic floor */
} ClockTrack;

static ClockTrack g_tracks[MAX_CLOCK_SLOTS];

/*
 * Scale monotonic & realtime app clocks.
 * Unify CLOCK_REALTIME, CLOCK_REALTIME_COARSE, gettimeofday, and time onto slot 0
 * so wall-clock APIs never diverge from each other.
 * Leave CPU accounting clocks untouched.
 */
static int clock_id_to_slot(clockid_t clk_id) {
    switch (clk_id) {
        case CLOCK_REALTIME:           return SLOT_REALTIME;
#ifdef CLOCK_REALTIME_COARSE
        case CLOCK_REALTIME_COARSE:    return SLOT_REALTIME;
#endif
        case CLOCK_MONOTONIC:          return SLOT_MONOTONIC;
#ifdef CLOCK_MONOTONIC_RAW
        case CLOCK_MONOTONIC_RAW:      return 2;
#endif
#ifdef CLOCK_MONOTONIC_COARSE
        case CLOCK_MONOTONIC_COARSE:   return 3;
#endif
#ifdef CLOCK_BOOTTIME
        case CLOCK_BOOTTIME:           return 4;
#endif
        default:                       return -1;
    }
}

typedef struct {
    uint64_t seq;
    uint32_t flags;
    double   speed;
} SpeedSnapshot;

static inline SpeedSnapshot read_speed_snapshot(void) {
    SpeedSnapshot s;
    s.seq = __atomic_load_n(&g_ramdaemon_speed_ctrl.seq, __ATOMIC_ACQUIRE);
    s.flags = __atomic_load_n(&g_ramdaemon_speed_ctrl.flags, __ATOMIC_RELAXED);
    double spd = g_ramdaemon_speed_ctrl.speed;
    if (!(s.flags & SPEEDHACK_FLAG_ENABLED)) spd = 1.0;
    if (spd < SPEEDHACK_MIN_RATE || spd > SPEEDHACK_MAX_RATE || spd != spd) spd = 1.0;
    s.speed = spd;
    return s;
}

static inline int64_t clamp_monotonic_floor(ClockTrack *tr, int64_t cand) {
    int64_t prev = __atomic_load_n(&tr->max_virt_ns, __ATOMIC_RELAXED);
    while (cand > prev) {
        if (__atomic_compare_exchange_n(&tr->max_virt_ns, &prev, cand, 1,
                                        __ATOMIC_RELAXED, __ATOMIC_RELAXED)) {
            return cand;
        }
    }
    return prev;
}

static inline int64_t compute_virt_from_anchor(int64_t real_ns,
                                               int64_t real_anchor,
                                               int64_t virt_anchor,
                                               double speed,
                                               int is_monotonic) {
    int64_t delta = real_ns - real_anchor;
    if (is_monotonic && delta < 0) delta = 0;
    double scaled = (double)delta * speed;
    if (scaled > 4e18) scaled = 4e18;
    if (scaled < -4e18) scaled = -4e18;
    int64_t virt_now = virt_anchor + (int64_t)scaled;
    if (is_monotonic && virt_now < virt_anchor) {
        virt_now = virt_anchor;
    }
    return virt_now;
}

/* Lock-free read of current virtual time without mutating anchors */
static int64_t peek_virt_clock_ns(int slot, int64_t real_ns, int is_monotonic) {
    if (slot < 0 || slot >= MAX_CLOCK_SLOTS) return real_ns;
    ClockTrack *tr = &g_tracks[slot];
    for (int tries = 0; tries < 64; tries++) {
        uint32_t v1 = __atomic_load_n(&tr->ver, __ATOMIC_ACQUIRE);
        if (v1 & 1u) {
            cpu_relax_hint();
            continue;
        }
        int init = tr->initialized;
        int64_t ra = tr->real_anchor_ns;
        int64_t va = tr->virt_anchor_ns;
        double spd = tr->active_speed;
        uint32_t v2 = __atomic_load_n(&tr->ver, __ATOMIC_ACQUIRE);
        if (v1 == v2) {
            if (!init) return real_ns;
            int64_t vn = compute_virt_from_anchor(real_ns, ra, va, spd, is_monotonic);
            if (is_monotonic) {
                int64_t floor_v = __atomic_load_n(&tr->max_virt_ns, __ATOMIC_RELAXED);
                if (vn < floor_v) vn = floor_v;
            }
            return vn;
        }
    }
    if (is_monotonic) {
        int64_t floor_v = __atomic_load_n(&tr->max_virt_ns, __ATOMIC_RELAXED);
        if (floor_v > 0) return floor_v;
    }
    return real_ns;
}

static int64_t transform_clock_ns(int slot, int64_t real_ns, int is_monotonic) {
    SpeedSnapshot snap = read_speed_snapshot();
    double cur_speed = (snap.flags & SPEEDHACK_FLAG_ENABLED) ? snap.speed : 1.0;
    ClockTrack *tr = &g_tracks[slot];

    /* 1. Lock-free seqlock fast path (no contention when anchors are fresh) */
    for (int tries = 0; tries < 8; tries++) {
        uint32_t v1 = __atomic_load_n(&tr->ver, __ATOMIC_ACQUIRE);
        if (v1 & 1u) {
            cpu_relax_hint();
            continue;
        }
        int init = tr->initialized;
        int64_t ra = tr->real_anchor_ns;
        int64_t va = tr->virt_anchor_ns;
        double spd = tr->active_speed;
        uint64_t lseq = tr->last_seq;
        uint32_t v2 = __atomic_load_n(&tr->ver, __ATOMIC_ACQUIRE);
        if (v1 != v2) continue;

        if (init && lseq == snap.seq && spd == cur_speed) {
            int64_t delta = real_ns - ra;
            if (delta >= -REANCHOR_NS && delta <= REANCHOR_NS) {
                int64_t virt_now = compute_virt_from_anchor(real_ns, ra, va, spd, is_monotonic);
                if (is_monotonic) {
                    virt_now = clamp_monotonic_floor(tr, virt_now);
                }
                return virt_now;
            }
        }
        break;
    }

    /* 2. Slow path: initialize or re-anchor under short writer lock */
    int acquired = 0;
    for (int tries = 0; tries < 4096; tries++) {
        if (__atomic_exchange_n(&tr->lock, 1, __ATOMIC_ACQUIRE) == 0) {
            acquired = 1;
            break;
        }
        cpu_relax_hint();
    }
    if (!acquired) {
        int64_t vn = peek_virt_clock_ns(slot, real_ns, is_monotonic);
        return is_monotonic ? clamp_monotonic_floor(tr, vn) : vn;
    }

    uint32_t cur_ver = __atomic_load_n(&tr->ver, __ATOMIC_RELAXED);
    __atomic_store_n(&tr->ver, cur_ver + 1u, __ATOMIC_RELEASE);

    int64_t virt_now;
    if (!tr->initialized) {
        tr->real_anchor_ns = real_ns;
        tr->virt_anchor_ns = real_ns;
        tr->active_speed = cur_speed;
        tr->last_seq = snap.seq;
        tr->initialized = 1;
        virt_now = real_ns;
    } else {
        virt_now = compute_virt_from_anchor(real_ns, tr->real_anchor_ns,
                                            tr->virt_anchor_ns, tr->active_speed, is_monotonic);
        if (is_monotonic) {
            int64_t floor_v = __atomic_load_n(&tr->max_virt_ns, __ATOMIC_RELAXED);
            if (virt_now < floor_v) virt_now = floor_v;
        }
        int64_t delta = real_ns - tr->real_anchor_ns;
        if (snap.seq != tr->last_seq ||
            cur_speed != tr->active_speed ||
            delta > REANCHOR_NS || delta < -REANCHOR_NS) {
            tr->real_anchor_ns = real_ns;
            tr->virt_anchor_ns = virt_now;
            tr->active_speed = cur_speed;
            tr->last_seq = snap.seq;
        }
    }

    __atomic_store_n(&tr->ver, cur_ver + 2u, __ATOMIC_RELEASE);
    __atomic_store_n(&tr->lock, 0, __ATOMIC_RELEASE);

    if (is_monotonic) {
        virt_now = clamp_monotonic_floor(tr, virt_now);
    }
    return virt_now;
}

static int64_t scale_sleep_ns(int64_t req_ns) {
    if (req_ns <= 0) return req_ns;
    SpeedSnapshot snap = read_speed_snapshot();
    if (!(snap.flags & SPEEDHACK_FLAG_ENABLED) ||
        !(snap.flags & SPEEDHACK_FLAG_SLEEP) ||
        (snap.speed > 0.999 && snap.speed < 1.001)) {
        return req_ns;
    }
    double scaled = (double)req_ns / snap.speed;
    if (snap.speed > 1.0) {
        /* 150us floor prevents CPU starvation in tight 50x-500x render/poll loops */
        const int64_t floor_ns = 150000LL;
        if (scaled < (double)floor_ns) {
            scaled = (req_ns < floor_ns) ? (double)req_ns : (double)floor_ns;
        }
    } else {
        if (scaled > 200000000.0) scaled = 200000000.0;
    }
    return (int64_t)scaled;
}

/*
 * Translate an absolute timespec deadline (potentially constructed from a hooked
 * virtual clock that has drifted ahead of or behind real kernel time) back into
 * real kernel time before passing it to libc/kernel wait primitives.
 *
 * Returns 1 if out_real was populated with a translated deadline, 0 to pass abstime as-is.
 */
static int translate_abstime_to_real(clockid_t clk_id, int auto_detect_clk,
                                     const struct timespec *abstime,
                                     struct timespec *out_real) {
    if (!abstime || !out_real) return 0;
    if (abstime->tv_sec < 0 || abstime->tv_nsec < 0 || abstime->tv_nsec >= NS_PER_SEC) {
        return 0;
    }
    if (__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0) {
        return 0;
    }

    clockid_t eff_clk = clk_id;
    if (auto_detect_clk) {
        /* Unix epoch (CLOCK_REALTIME) is > 1e9s (year 2001+); uptime (CLOCK_MONOTONIC) is < 5e8s */
        eff_clk = (abstime->tv_sec >= 1000000000LL) ? CLOCK_REALTIME : CLOCK_MONOTONIC;
    }

    int slot = clock_id_to_slot(eff_clk);
    if (slot < 0) return 0;
    int is_mono = (slot != SLOT_REALTIME);

    struct timespec real_ts;
    if (sys_clock_gettime(eff_clk, &real_ts) != 0) return 0;

    int64_t real_now = (int64_t)real_ts.tv_sec * NS_PER_SEC + (int64_t)real_ts.tv_nsec;
    int64_t virt_now = peek_virt_clock_ns(slot, real_now, is_mono);
    int64_t req_ns   = (int64_t)abstime->tv_sec * NS_PER_SEC + (int64_t)abstime->tv_nsec;

    int64_t drift_ns = virt_now - real_now;
    int64_t d_virt   = req_ns - virt_now;
    int64_t d_real   = req_ns - real_now;

    int64_t abs_dv = (d_virt < 0) ? -d_virt : d_virt;
    int64_t abs_dr = (d_real < 0) ? -d_real : d_real;

    int64_t delta_virt;
    if (drift_ns != 0) {
        /* Only translate if abstime clearly belongs to the virtual clock domain */
        if (abs_dv >= abs_dr) {
            return 0;
        }
        delta_virt = d_virt;
    } else {
        /* Zero drift right now; only adjust if actively speeding up with sleep hook */
        SpeedSnapshot snap = read_speed_snapshot();
        if (!(snap.flags & SPEEDHACK_FLAG_ENABLED) ||
            !(snap.flags & SPEEDHACK_FLAG_SLEEP) ||
            (snap.speed > 0.999 && snap.speed < 1.001)) {
            return 0;
        }
        delta_virt = d_real;
    }

    int64_t target_real_ns;
    if (delta_virt <= 0) {
        /* Deadline already expired in virtual time -> wake immediately */
        target_real_ns = real_now;
    } else {
        int64_t delta_real = scale_sleep_ns(delta_virt);
        if (delta_real < 0) delta_real = 0;
        target_real_ns = real_now + delta_real;
    }
    if (target_real_ns < 0) target_real_ns = 0;

    out_real->tv_sec  = (time_t)(target_real_ns / NS_PER_SEC);
    out_real->tv_nsec = (long)(target_real_ns % NS_PER_SEC);
    return 1;
}

/* ---- Exported clock & sleep wrappers ------------------------------------- */

__attribute__((visibility("default"), used))
int clock_gettime(clockid_t clk_id, struct timespec *tp) {
    __atomic_fetch_add(&g_ramdaemon_speed_ctrl.calls_count, 1, __ATOMIC_RELAXED);
    if (__builtin_expect(__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0, 1)) {
        return sys_clock_gettime(clk_id, tp);
    }
    int rc = sys_clock_gettime(clk_id, tp);
    struct timespec *volatile tp_chk = tp;
    if (rc != 0 || !tp_chk) return rc;

    int slot = clock_id_to_slot(clk_id);
    if (slot < 0) return rc;

    int is_mono = (slot != SLOT_REALTIME);
    int64_t real_ns = (int64_t)tp->tv_sec * NS_PER_SEC + (int64_t)tp->tv_nsec;
    int64_t virt_ns = transform_clock_ns(slot, real_ns, is_mono);
    if (virt_ns < 0) virt_ns = 0;
    tp->tv_sec = (time_t)(virt_ns / NS_PER_SEC);
    tp->tv_nsec = (long)(virt_ns % NS_PER_SEC);
    return 0;
}

__attribute__((visibility("default"), used))
int gettimeofday(struct timeval *tv, speedhack_tz_t tz) {
    __atomic_fetch_add(&g_ramdaemon_speed_ctrl.calls_count, 1, __ATOMIC_RELAXED);
    if (__builtin_expect(__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0, 1)) {
        return sys_gettimeofday(tv, tz);
    }
    int rc = sys_gettimeofday(tv, tz);
    struct timeval *volatile tv_chk = tv;
    if (rc != 0 || !tv_chk) return rc;

    int64_t real_ns = (int64_t)tv->tv_sec * NS_PER_SEC + (int64_t)tv->tv_usec * 1000LL;
    int64_t virt_ns = transform_clock_ns(SLOT_REALTIME, real_ns, 0);
    if (virt_ns < 0) virt_ns = 0;
    tv->tv_sec = (time_t)(virt_ns / NS_PER_SEC);
    tv->tv_usec = (suseconds_t)((virt_ns % NS_PER_SEC) / 1000LL);
    return 0;
}

__attribute__((visibility("default"), used))
time_t time(time_t *tloc) {
    __atomic_fetch_add(&g_ramdaemon_speed_ctrl.calls_count, 1, __ATOMIC_RELAXED);
    struct timespec ts;
    if (sys_clock_gettime(CLOCK_REALTIME, &ts) != 0) return (time_t)-1;
    if (__builtin_expect(__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0, 1)) {
        if (tloc) *tloc = ts.tv_sec;
        return ts.tv_sec;
    }
    int64_t real_ns = (int64_t)ts.tv_sec * NS_PER_SEC + (int64_t)ts.tv_nsec;
    int64_t virt_ns = transform_clock_ns(SLOT_REALTIME, real_ns, 0);
    if (virt_ns < 0) virt_ns = 0;
    time_t out = (time_t)(virt_ns / NS_PER_SEC);
    if (tloc) *tloc = out;
    return out;
}

__attribute__((visibility("default"), used))
int nanosleep(const struct timespec *req, struct timespec *rem) {
    __atomic_fetch_add(&g_ramdaemon_speed_ctrl.calls_count, 1, __ATOMIC_RELAXED);
    if (__builtin_expect(__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0, 1) ||
        !req || req->tv_sec < 0 || req->tv_nsec < 0 || req->tv_nsec >= NS_PER_SEC) {
        return sys_nanosleep(req, rem);
    }
    int64_t req_ns = (int64_t)req->tv_sec * NS_PER_SEC + (int64_t)req->tv_nsec;
    int64_t adj_ns = scale_sleep_ns(req_ns);
    if (adj_ns == req_ns) return sys_nanosleep(req, rem);

    struct timespec adj;
    adj.tv_sec = (time_t)(adj_ns / NS_PER_SEC);
    adj.tv_nsec = (long)(adj_ns % NS_PER_SEC);
    return sys_nanosleep(&adj, rem);
}

__attribute__((visibility("default"), used))
int usleep(useconds_t usec) {
    __atomic_fetch_add(&g_ramdaemon_speed_ctrl.calls_count, 1, __ATOMIC_RELAXED);
    int64_t req_ns = (int64_t)usec * 1000LL;
    int64_t adj_ns = (__builtin_expect(__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0, 1))
        ? req_ns
        : scale_sleep_ns(req_ns);
    struct timespec req;
    req.tv_sec = (time_t)(adj_ns / NS_PER_SEC);
    req.tv_nsec = (long)(adj_ns % NS_PER_SEC);
    return sys_nanosleep(&req, NULL);
}

typedef int (*fn_clock_nanosleep_t)(clockid_t, int, const struct timespec *, struct timespec *);
typedef int (*fn_pthread_cond_timedwait_t)(pthread_cond_t *, pthread_mutex_t *, const struct timespec *);
typedef int (*fn_pthread_cond_clockwait_t)(pthread_cond_t *, pthread_mutex_t *, clockid_t, const struct timespec *);
typedef int (*fn_sem_timedwait_t)(sem_t *, const struct timespec *);
typedef int (*fn_sem_clockwait_t)(sem_t *, clockid_t, const struct timespec *);
typedef int (*fn_pthread_mutex_timedlock_t)(pthread_mutex_t *, const struct timespec *);
typedef int (*fn_pthread_mutex_clocklock_t)(pthread_mutex_t *, clockid_t, const struct timespec *);
typedef int (*fn_timerfd_settime_t)(int, int, const struct itimerspec *, struct itimerspec *);
typedef long (*fn_syscall_t)(long, long, long, long, long, long, long);

static inline int call_orig_clock_nanosleep(clockid_t clk_id, int flags,
                                            const struct timespec *req, struct timespec *rem) {
    uintptr_t orig = (uintptr_t)g_ramdaemon_libc_fns[SH_FN_CLOCK_NANOSLEEP];
    if (orig) {
        return ((fn_clock_nanosleep_t)orig)(clk_id, flags, req, rem);
    }
    return sys_clock_nanosleep(clk_id, flags, req, rem);
}

__attribute__((visibility("default"), used))
int clock_nanosleep(clockid_t clk_id, int flags,
                    const struct timespec *req, struct timespec *rem) {
    __atomic_fetch_add(&g_ramdaemon_speed_ctrl.calls_count, 1, __ATOMIC_RELAXED);
    if (__builtin_expect(__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0, 1) ||
        !req || req->tv_sec < 0 || req->tv_nsec < 0 || req->tv_nsec >= NS_PER_SEC) {
        return call_orig_clock_nanosleep(clk_id, flags, req, rem);
    }
    if (flags & TIMER_ABSTIME) {
        struct timespec adj;
        if (translate_abstime_to_real(clk_id, 0, req, &adj)) {
            return call_orig_clock_nanosleep(clk_id, flags, &adj, rem);
        }
        return call_orig_clock_nanosleep(clk_id, flags, req, rem);
    }
    int64_t req_ns = (int64_t)req->tv_sec * NS_PER_SEC + (int64_t)req->tv_nsec;
    int64_t adj_ns = scale_sleep_ns(req_ns);
    if (adj_ns == req_ns) return call_orig_clock_nanosleep(clk_id, flags, req, rem);

    struct timespec adj;
    adj.tv_sec = (time_t)(adj_ns / NS_PER_SEC);
    adj.tv_nsec = (long)(adj_ns % NS_PER_SEC);
    return call_orig_clock_nanosleep(clk_id, flags, &adj, rem);
}

/* ---- Static wrappers for timed wait & futex primitives (prevent drift stalls) ---- */

static int sh_pthread_cond_timedwait(pthread_cond_t *cond, pthread_mutex_t *mutex,
                                     const struct timespec *abstime) {
    fn_pthread_cond_timedwait_t orig =
        (fn_pthread_cond_timedwait_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT];
    if (!orig) return EINVAL;
    struct timespec adj;
    if (translate_abstime_to_real(CLOCK_REALTIME, 1, abstime, &adj)) {
        return orig(cond, mutex, &adj);
    }
    return orig(cond, mutex, abstime);
}

static int sh_pthread_cond_timedwait_mono_np(pthread_cond_t *cond, pthread_mutex_t *mutex,
                                             const struct timespec *abstime) {
    fn_pthread_cond_timedwait_t orig =
        (fn_pthread_cond_timedwait_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT_MONO_NP];
    if (!orig) return EINVAL;
    struct timespec adj;
    if (translate_abstime_to_real(CLOCK_MONOTONIC, 0, abstime, &adj)) {
        return orig(cond, mutex, &adj);
    }
    return orig(cond, mutex, abstime);
}

static int sh_pthread_cond_clockwait(pthread_cond_t *cond, pthread_mutex_t *mutex,
                                     clockid_t clk_id, const struct timespec *abstime) {
    fn_pthread_cond_clockwait_t orig =
        (fn_pthread_cond_clockwait_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_CLOCKWAIT];
    if (!orig) return EINVAL;
    struct timespec adj;
    if (translate_abstime_to_real(clk_id, 0, abstime, &adj)) {
        return orig(cond, mutex, clk_id, &adj);
    }
    return orig(cond, mutex, clk_id, abstime);
}

static int sh_sem_timedwait(sem_t *sem, const struct timespec *abstime) {
    fn_sem_timedwait_t orig =
        (fn_sem_timedwait_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_SEM_TIMEDWAIT];
    if (!orig) { errno = EINVAL; return -1; }
    struct timespec adj;
    if (translate_abstime_to_real(CLOCK_REALTIME, 1, abstime, &adj)) {
        return orig(sem, &adj);
    }
    return orig(sem, abstime);
}

static int sh_sem_clockwait(sem_t *sem, clockid_t clk_id, const struct timespec *abstime) {
    fn_sem_clockwait_t orig =
        (fn_sem_clockwait_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_SEM_CLOCKWAIT];
    if (!orig) { errno = EINVAL; return -1; }
    struct timespec adj;
    if (translate_abstime_to_real(clk_id, 0, abstime, &adj)) {
        return orig(sem, clk_id, &adj);
    }
    return orig(sem, clk_id, abstime);
}

static int sh_pthread_mutex_timedlock(pthread_mutex_t *mutex, const struct timespec *abstime) {
    fn_pthread_mutex_timedlock_t orig =
        (fn_pthread_mutex_timedlock_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_TIMEDLOCK];
    if (!orig) return EINVAL;
    struct timespec adj;
    if (translate_abstime_to_real(CLOCK_REALTIME, 1, abstime, &adj)) {
        return orig(mutex, &adj);
    }
    return orig(mutex, abstime);
}

static int sh_pthread_mutex_clocklock(pthread_mutex_t *mutex, clockid_t clk_id,
                                      const struct timespec *abstime) {
    fn_pthread_mutex_clocklock_t orig =
        (fn_pthread_mutex_clocklock_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_CLOCKLOCK];
    if (!orig) return EINVAL;
    struct timespec adj;
    if (translate_abstime_to_real(clk_id, 0, abstime, &adj)) {
        return orig(mutex, clk_id, &adj);
    }
    return orig(mutex, clk_id, abstime);
}

static int sh_timerfd_settime(int fd, int flags,
                              const struct itimerspec *new_value,
                              struct itimerspec *old_value) {
    fn_timerfd_settime_t orig =
        (fn_timerfd_settime_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_TIMERFD_SETTIME];
    if (!orig) { errno = EINVAL; return -1; }
    if (!new_value || __atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0) {
        return orig(fd, flags, new_value, old_value);
    }
    if ((flags & TFD_TIMER_ABSTIME) &&
        (new_value->it_value.tv_sec != 0 || new_value->it_value.tv_nsec != 0)) {
        struct itimerspec adj = *new_value;
        if (translate_abstime_to_real(CLOCK_MONOTONIC, 1, &new_value->it_value, &adj.it_value)) {
            return orig(fd, flags, &adj, old_value);
        }
    }
    return orig(fd, flags, new_value, old_value);
}

/*
 * Intercept libc syscall() calls made by libart.so (ConditionVariable::TimedWait ->
 * syscall(__NR_futex, ..., FUTEX_WAIT_BITSET, &abs_ts)) and native engines so drifted
 * virtual deadlines never hang ART GC / Monitor::Wait / Thread.sleep.
 */
__attribute__((visibility("default"), used))
long sh_syscall(long num, long a1, long a2, long a3, long a4, long a5, long a6) {
    fn_syscall_t orig = (fn_syscall_t)(uintptr_t)g_ramdaemon_libc_fns[SH_FN_SYSCALL];
    if (!orig) { errno = ENOSYS; return -1; }

    if (__builtin_expect(__atomic_load_n(&g_ramdaemon_speed_ctrl.ever_activated, __ATOMIC_RELAXED) == 0, 1)) {
        return orig(num, a1, a2, a3, a4, a5, a6);
    }

    if (num == __NR_futex && a4 != 0) {
        int op = (int)a2;
        int cmd = op & FUTEX_CMD_MASK;
        if (cmd == FUTEX_WAIT_BITSET || cmd == FUTEX_LOCK_PI || cmd == FUTEX_WAIT_REQUEUE_PI) {
            clockid_t clk = (op & FUTEX_CLOCK_REALTIME) ? CLOCK_REALTIME : CLOCK_MONOTONIC;
            int saved_errno = errno;
            struct timespec adj;
            int translated = translate_abstime_to_real(clk, 0, (const struct timespec *)(uintptr_t)a4, &adj);
            errno = saved_errno;
            if (translated) {
                return orig(num, a1, a2, a3, (long)(uintptr_t)&adj, a5, a6);
            }
        } else if (cmd == FUTEX_WAIT) {
            const struct timespec *rel = (const struct timespec *)(uintptr_t)a4;
            if (rel->tv_sec >= 0 && rel->tv_nsec >= 0 && rel->tv_nsec < NS_PER_SEC) {
                int64_t req_ns = (int64_t)rel->tv_sec * NS_PER_SEC + (int64_t)rel->tv_nsec;
                int64_t adj_ns = scale_sleep_ns(req_ns);
                if (adj_ns != req_ns) {
                    struct timespec adj;
                    adj.tv_sec = (time_t)(adj_ns / NS_PER_SEC);
                    adj.tv_nsec = (long)(adj_ns % NS_PER_SEC);
                    return orig(num, a1, a2, a3, (long)(uintptr_t)&adj, a5, a6);
                }
            }
        }
    } else if (num == __NR_clock_gettime && a2 != 0) {
        return (long)clock_gettime((clockid_t)a1, (struct timespec *)(uintptr_t)a2);
    } else if (num == __NR_nanosleep && a1 != 0) {
        return (long)nanosleep((const struct timespec *)(uintptr_t)a1, (struct timespec *)(uintptr_t)a2);
    } else if (num == __NR_clock_nanosleep && a3 != 0) {
        const struct timespec *req = (const struct timespec *)(uintptr_t)a3;
        if (req->tv_sec >= 0 && req->tv_nsec >= 0 && req->tv_nsec < NS_PER_SEC) {
            int flags = (int)a2;
            if (flags & TIMER_ABSTIME) {
                int saved_errno = errno;
                struct timespec adj;
                int translated = translate_abstime_to_real((clockid_t)a1, 0, req, &adj);
                errno = saved_errno;
                if (translated) {
                    return orig(num, a1, a2, (long)(uintptr_t)&adj, a4, a5, a6);
                }
            } else {
                int64_t req_ns = (int64_t)req->tv_sec * NS_PER_SEC + (int64_t)req->tv_nsec;
                int64_t adj_ns = scale_sleep_ns(req_ns);
                if (adj_ns != req_ns) {
                    struct timespec adj;
                    adj.tv_sec = (time_t)(adj_ns / NS_PER_SEC);
                    adj.tv_nsec = (long)(adj_ns % NS_PER_SEC);
                    return orig(num, a1, a2, (long)(uintptr_t)&adj, a4, a5, a6);
                }
            }
        }
    }

    return orig(num, a1, a2, a3, a4, a5, a6);
}

/* ---- Live ELF GOT/PLT Hooking Engine (no LD_PRELOAD / no wrap.<pkg>) ----- */

#if defined(__LP64__)
typedef Elf64_Ehdr Elf_Ehdr;
typedef Elf64_Phdr Elf_Phdr;
typedef Elf64_Dyn  Elf_Dyn;
typedef Elf64_Sym  Elf_Sym;
typedef Elf64_Rela Elf_Rela;
typedef Elf64_Rel  Elf_Rel;
#define ELF_R_SYM_ID(i)  ELF64_R_SYM(i)
#define ELF_R_TYPE_ID(i) ELF64_R_TYPE(i)
#else
typedef Elf32_Ehdr Elf_Ehdr;
typedef Elf32_Phdr Elf_Phdr;
typedef Elf32_Dyn  Elf_Dyn;
typedef Elf32_Sym  Elf_Sym;
typedef Elf32_Rela Elf_Rela;
typedef Elf32_Rel  Elf_Rel;
#define ELF_R_SYM_ID(i)  ELF32_R_SYM(i)
#define ELF_R_TYPE_ID(i) ELF32_R_TYPE(i)
#endif

#ifndef DT_ANDROID_REL
#define DT_ANDROID_REL    0x6000000d
#endif
#ifndef DT_ANDROID_RELSZ
#define DT_ANDROID_RELSZ  0x6000000e
#endif
#ifndef DT_ANDROID_RELA
#define DT_ANDROID_RELA   0x6000000f
#endif
#ifndef DT_ANDROID_RELASZ
#define DT_ANDROID_RELASZ 0x60000010
#endif

#define MAX_MAP_SEGS 32768
#define MAX_ELF_LIBS 1024

typedef struct {
    uintptr_t start;
    uintptr_t end;
    int       prot;
} MapSeg;

typedef struct {
    uintptr_t base;
    uintptr_t end;
} ElfLibEntry;

static MapSeg         g_segs[MAX_MAP_SEGS];
static size_t         g_seg_count = 0;
static ElfLibEntry    g_libs[MAX_ELF_LIBS];
static size_t         g_lib_count = 0;
static size_t         g_hook_count = 0;

/* Static scratch buffers for parse_self_maps() so stack usage stays tiny (< 256 B) */
static char g_maps_read_buf[8192];
static char g_maps_line_buf[1024];

static const char *str_basename(const char *s) {
    const char *sl = strrchr(s, '/');
    return sl ? sl + 1 : s;
}

static int str_ends_with(const char *s, const char *suf) {
    size_t sl = strlen(s), su = strlen(suf);
    return sl >= su && strcmp(s + sl - su, suf) == 0;
}

static int str_starts_with(const char *s, const char *pre) {
    size_t pr = strlen(pre);
    return strncmp(s, pre, pr) == 0;
}

static int is_elf_backing_path(const char *path) {
    if (!path || !path[0] || path[0] == '[') return 0;
    return str_ends_with(path, ".so") || str_ends_with(path, ".apk") || strstr(path, ".so!") != NULL;
}

static int should_hook_lib_path(const char *path) {
    if (!is_elf_backing_path(path)) return 0;

    const char *b = str_basename(path);
    if (strstr(b, "libclk.so") || strstr(b, "libtime_sync") || strstr(b, "libspeedhack") || strstr(b, "libsys_sync") || strstr(b, "libramdaemon") || strstr(b, "zygisk") || strstr(b, "arm64-v8a.so")) return 0;
    if (strcmp(b, "libc.so") == 0 || strcmp(b, "libdl.so") == 0 || strcmp(b, "libm.so") == 0) return 0;
    if (strcmp(b, "linker") == 0 || strcmp(b, "linker64") == 0) return 0;
    if (str_starts_with(b, "libbinder") || str_starts_with(b, "libhidl") ||
        strcmp(b, "liblog.so") == 0 || strcmp(b, "libcutils.so") == 0) {
        return 0;
    }

    if (str_starts_with(path, "/data/") || str_starts_with(path, "/mnt/expand/")) return 1;

    if (strcmp(b, "libart.so") == 0 || strcmp(b, "libopenjdk.so") == 0 ||
        strcmp(b, "libjavacore.so") == 0 || strcmp(b, "libandroid_runtime.so") == 0 ||
        strcmp(b, "libutils.so") == 0) {
        return 1;
    }
    return 0;
}

static uintptr_t parse_hex_u(const char **p) {
    uintptr_t v = 0;
    const char *s = *p;
    while (*s) {
        unsigned char c = (unsigned char)*s;
        if (c >= '0' && c <= '9') v = (v << 4) | (uintptr_t)(c - '0');
        else if (c >= 'a' && c <= 'f') v = (v << 4) | (uintptr_t)(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') v = (v << 4) | (uintptr_t)(c - 'A' + 10);
        else break;
        s++;
    }
    *p = s;
    return v;
}

static void parse_self_maps(int collect_libs) {
    g_seg_count = 0;
    if (collect_libs) g_lib_count = 0;

    int fd = sys_openat_ro("/proc/self/maps");
    if (fd < 0) return;

    size_t line_len = 0;
    int skip_to_eol = 0;
    ssize_t nr;

    while ((nr = sys_read_fd(fd, g_maps_read_buf, sizeof(g_maps_read_buf))) > 0) {
        for (ssize_t i = 0; i < nr; i++) {
            char c = g_maps_read_buf[i];
            if (skip_to_eol) {
                if (c == '\n') {
                    skip_to_eol = 0;
                    line_len = 0;
                }
                continue;
            }
            if (c == '\n') {
                g_maps_line_buf[line_len] = '\0';
                line_len = 0;

                const char *p = g_maps_line_buf;
                uintptr_t start = parse_hex_u(&p);
                if (*p != '-') continue;
                p++;
                uintptr_t end = parse_hex_u(&p);
                if (*p != ' ') continue;
                p++;
                if (!p[0] || !p[1] || !p[2] || !p[3]) continue;
                int prot = 0;
                if (p[0] == 'r') prot |= PROT_READ;
                if (p[1] == 'w') prot |= PROT_WRITE;
                if (p[2] == 'x') prot |= PROT_EXEC;

                /* Skip perms, offset, dev, inode to reach pathname */
                int spaces = 0;
                const char *q = g_maps_line_buf;
                while (*q) {
                    if (*q == ' ') {
                        while (*q == ' ') q++;
                        spaces++;
                        if (spaces == 5) break;
                    } else {
                        q++;
                    }
                }

                int elf_path = (*q && is_elf_backing_path(q));

                if ((prot & PROT_READ) && elf_path && g_seg_count < MAX_MAP_SEGS) {
                    g_segs[g_seg_count].start = start;
                    g_segs[g_seg_count].end = end;
                    g_segs[g_seg_count].prot = prot;
                    g_seg_count++;
                }

                if (collect_libs && (prot & PROT_READ) && *q && should_hook_lib_path(q) &&
                    g_lib_count < MAX_ELF_LIBS && (end - start) >= sizeof(Elf_Ehdr)) {
                    const unsigned char *hdr = (const unsigned char *)start;
                    if (hdr[0] == 0x7f && hdr[1] == 'E' && hdr[2] == 'L' && hdr[3] == 'F') {
                        const Elf_Ehdr *eh = (const Elf_Ehdr *)start;
                        if (eh->e_type == ET_DYN && eh->e_phnum > 0 && eh->e_phnum <= 64) {
                            int dup = 0;
                            for (size_t li = 0; li < g_lib_count; li++) {
                                if (g_libs[li].base == start) { dup = 1; break; }
                            }
                            if (!dup) {
                                g_libs[g_lib_count].base = start;
                                g_libs[g_lib_count].end = end;
                                g_lib_count++;
                            }
                        }
                    }
                }
            } else if (line_len >= sizeof(g_maps_line_buf) - 1) {
                skip_to_eol = 1;
                line_len = 0;
            } else {
                g_maps_line_buf[line_len++] = c;
            }
        }
    }
    sys_close_fd(fd);
}

static int find_seg_prot(uintptr_t addr, int *out_prot) {
    for (size_t i = 0; i < g_seg_count; i++) {
        if (addr >= g_segs[i].start && addr < g_segs[i].end) {
            if (out_prot) *out_prot = g_segs[i].prot;
            return 1;
        }
    }
    return 0;
}

static int is_readable_range(uintptr_t addr, size_t len) {
    if (addr == 0 || len == 0) return 0;
    uintptr_t end = addr + len;
    if (end < addr) return 0;
    for (size_t i = 0; i < g_seg_count; i++) {
        if ((g_segs[i].prot & PROT_READ) && addr >= g_segs[i].start && end <= g_segs[i].end) {
            return 1;
        }
    }
    return 0;
}

static uintptr_t lookup_hook_target(const char *sym_name) {
    if (!sym_name) return 0;
    if (strcmp(sym_name, "clock_gettime") == 0)   return (uintptr_t)&clock_gettime;
    if (strcmp(sym_name, "gettimeofday") == 0)    return (uintptr_t)&gettimeofday;
    if (strcmp(sym_name, "time") == 0)            return (uintptr_t)&time;
    if (strcmp(sym_name, "nanosleep") == 0)       return (uintptr_t)&nanosleep;
    if (strcmp(sym_name, "usleep") == 0)          return (uintptr_t)&usleep;
    if (strcmp(sym_name, "clock_nanosleep") == 0) return (uintptr_t)&clock_nanosleep;

    if (g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT] &&
        strcmp(sym_name, "pthread_cond_timedwait") == 0) {
        return (uintptr_t)&sh_pthread_cond_timedwait;
    }
    if (g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT_MONO_NP] &&
        strcmp(sym_name, "pthread_cond_timedwait_monotonic_np") == 0) {
        return (uintptr_t)&sh_pthread_cond_timedwait_mono_np;
    }
    if (g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_CLOCKWAIT] &&
        strcmp(sym_name, "pthread_cond_clockwait") == 0) {
        return (uintptr_t)&sh_pthread_cond_clockwait;
    }
    if (g_ramdaemon_libc_fns[SH_FN_SEM_TIMEDWAIT] &&
        strcmp(sym_name, "sem_timedwait") == 0) {
        return (uintptr_t)&sh_sem_timedwait;
    }
    if (g_ramdaemon_libc_fns[SH_FN_SEM_CLOCKWAIT] &&
        strcmp(sym_name, "sem_clockwait") == 0) {
        return (uintptr_t)&sh_sem_clockwait;
    }
    if (g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_TIMEDLOCK] &&
        strcmp(sym_name, "pthread_mutex_timedlock") == 0) {
        return (uintptr_t)&sh_pthread_mutex_timedlock;
    }
    if (g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_CLOCKLOCK] &&
        strcmp(sym_name, "pthread_mutex_clocklock") == 0) {
        return (uintptr_t)&sh_pthread_mutex_clocklock;
    }
    if (g_ramdaemon_libc_fns[SH_FN_TIMERFD_SETTIME] &&
        strcmp(sym_name, "timerfd_settime") == 0) {
        return (uintptr_t)&sh_timerfd_settime;
    }
    if (g_ramdaemon_libc_fns[SH_FN_SYSCALL] &&
        strcmp(sym_name, "syscall") == 0) {
        return (uintptr_t)&sh_syscall;
    }
    return 0;
}

static uintptr_t safe_lookup_hook_target(const char *strtab, uintptr_t strsz, uint32_t st_name) {
    if (!strtab) return 0;
    if (strsz > 0 && (uintptr_t)st_name >= strsz) return 0;
    const char *sname = strtab + st_name;
    /* Longest hooked symbol is "pthread_cond_timedwait_monotonic_np" (35 chars) */
    char tmp[48];
    size_t i = 0;
    if (is_readable_range((uintptr_t)sname, sizeof(tmp))) {
        for (; i < sizeof(tmp) - 1; i++) {
            tmp[i] = sname[i];
            if (tmp[i] == '\0') break;
        }
        if (i == sizeof(tmp) - 1 && sname[i] != '\0') return 0;
        tmp[i] = '\0';
        return lookup_hook_target(tmp);
    }
    for (; i < sizeof(tmp) - 1; i++) {
        if (!is_readable_range((uintptr_t)(sname + i), 1)) return 0;
        tmp[i] = sname[i];
        if (tmp[i] == '\0') return lookup_hook_target(tmp);
    }
    return 0;
}

static int is_our_wrapper(uintptr_t val) {
    return val == (uintptr_t)&clock_gettime ||
           val == (uintptr_t)&gettimeofday ||
           val == (uintptr_t)&time ||
           val == (uintptr_t)&nanosleep ||
           val == (uintptr_t)&usleep ||
           val == (uintptr_t)&clock_nanosleep ||
           val == (uintptr_t)&sh_pthread_cond_timedwait ||
           val == (uintptr_t)&sh_pthread_cond_timedwait_mono_np ||
           val == (uintptr_t)&sh_pthread_cond_clockwait ||
           val == (uintptr_t)&sh_sem_timedwait ||
           val == (uintptr_t)&sh_sem_clockwait ||
           val == (uintptr_t)&sh_pthread_mutex_timedlock ||
           val == (uintptr_t)&sh_pthread_mutex_clocklock ||
           val == (uintptr_t)&sh_timerfd_settime ||
           val == (uintptr_t)&sh_syscall;
}

static int is_got_reloc_type(uint32_t rtype) {
#if defined(__aarch64__)
    return rtype == R_AARCH64_JUMP_SLOT || rtype == R_AARCH64_GLOB_DAT || rtype == R_AARCH64_ABS64;
#elif defined(__arm__)
    return rtype == R_ARM_JUMP_SLOT || rtype == R_ARM_GLOB_DAT || rtype == R_ARM_ABS32;
#elif defined(__x86_64__)
    return rtype == R_X86_64_JUMP_SLOT || rtype == R_X86_64_GLOB_DAT || rtype == R_X86_64_64;
#else
    (void)rtype;
    return 0;
#endif
}

static size_t runtime_page_size(void) {
    int psz = getpagesize();
    return (psz > 0 && (psz & (psz - 1)) == 0) ? (size_t)psz : 4096U;
}

static int patch_got_slot(uintptr_t slot_addr, uintptr_t new_fn) {
    if ((slot_addr & (sizeof(uintptr_t) - 1)) != 0) return 0;
    if (!is_readable_range(slot_addr, sizeof(uintptr_t))) return 0;

    int orig_prot = 0;
    if (!find_seg_prot(slot_addr, &orig_prot)) return 0;
    if (!(orig_prot & PROT_READ) || (orig_prot & PROT_EXEC)) return 0;

    uintptr_t cur_val = __atomic_load_n((uintptr_t *)slot_addr, __ATOMIC_RELAXED);
    if (cur_val == 0 || cur_val == new_fn || is_our_wrapper(cur_val)) return 0;

    uintptr_t page_sz = (uintptr_t)runtime_page_size();
    uintptr_t page_start = slot_addr & ~(page_sz - 1);
    int need_mprotect = !(orig_prot & PROT_WRITE);
    if (need_mprotect) {
        if (sys_mprotect((void *)page_start, page_sz, PROT_READ | PROT_WRITE) != 0) {
            return 0;
        }
    }

    g_hook_count++;

    __atomic_store_n((uintptr_t *)slot_addr, new_fn, __ATOMIC_RELEASE);

    if (need_mprotect) {
        (void)sys_mprotect((void *)page_start, page_sz, orig_prot);
    }
    return 1;
}

static int read_sleb128(const uint8_t **pp, const uint8_t *end, int64_t *out) {
    const uint8_t *p = *pp;
    uint64_t res = 0;
    unsigned shift = 0;
    while (p < end) {
        uint8_t byte = *p++;
        if (shift < 64) {
            res |= (uint64_t)(byte & 0x7fu) << shift;
        }
        shift += 7;
        if ((byte & 0x80u) == 0) {
            if (shift < 64 && (byte & 0x40u)) {
                res |= (~0ULL) << shift;
            }
            *pp = p;
            *out = (int64_t)res;
            return 1;
        }
        if (shift > 70) return 0;
    }
    return 0;
}

static size_t hook_aps2_packed(uintptr_t addr, uintptr_t sz, uintptr_t load_bias,
                               const char *strtab, uintptr_t strsz, const Elf_Sym *symtab) {
    if (!addr || sz < 6 || !is_readable_range(addr, (size_t)sz)) return 0;
    const uint8_t *p = (const uint8_t *)addr;
    const uint8_t *end = p + sz;
    if (p[0] != 'A' || p[1] != 'P' || p[2] != 'S' || p[3] != '2') return 0;
    p += 4;

    int64_t num_relocs = 0, r_offset = 0;
    if (!read_sleb128(&p, end, &num_relocs) || num_relocs <= 0) return 0;
    if (!read_sleb128(&p, end, &r_offset)) return 0;

    enum {
        GRP_BY_INFO         = 1 << 0,
        GRP_BY_OFFSET_DELTA = 1 << 1,
        GRP_BY_ADDEND       = 1 << 2,
        GRP_HAS_ADDEND      = 1 << 3
    };

    size_t hooked = 0;
    int64_t done = 0;
    int64_t r_info = 0;
    int64_t r_addend = 0;

    while (done < num_relocs && p < end) {
        int64_t g_size = 0, g_flags = 0;
        if (!read_sleb128(&p, end, &g_size) || g_size <= 0) break;
        if (!read_sleb128(&p, end, &g_flags)) break;

        int64_t g_off_delta = 0;
        if (g_flags & GRP_BY_OFFSET_DELTA) {
            if (!read_sleb128(&p, end, &g_off_delta)) break;
        }
        if (g_flags & GRP_BY_INFO) {
            if (!read_sleb128(&p, end, &r_info)) break;
        }
        if ((g_flags & GRP_HAS_ADDEND) && (g_flags & GRP_BY_ADDEND)) {
            int64_t ad = 0;
            if (!read_sleb128(&p, end, &ad)) break;
            r_addend += ad;
        }

        for (int64_t j = 0; j < g_size && done < num_relocs; j++, done++) {
            if (g_flags & GRP_BY_OFFSET_DELTA) {
                r_offset += g_off_delta;
            } else {
                int64_t od = 0;
                if (!read_sleb128(&p, end, &od)) return hooked;
                r_offset += od;
            }
            if (!(g_flags & GRP_BY_INFO)) {
                if (!read_sleb128(&p, end, &r_info)) return hooked;
            }
            if ((g_flags & GRP_HAS_ADDEND) && !(g_flags & GRP_BY_ADDEND)) {
                int64_t ad = 0;
                if (!read_sleb128(&p, end, &ad)) return hooked;
                r_addend += ad;
            }

            uint32_t rtype = (uint32_t)ELF_R_TYPE_ID((uintptr_t)r_info);
            if (!is_got_reloc_type(rtype)) continue;
            uint32_t sidx = (uint32_t)ELF_R_SYM_ID((uintptr_t)r_info);
            if (sidx == 0) continue;
            uintptr_t sym_ptr = (uintptr_t)&symtab[sidx];
            if (!is_readable_range(sym_ptr, sizeof(Elf_Sym))) continue;
            uintptr_t fn = safe_lookup_hook_target(strtab, strsz, symtab[sidx].st_name);
            if (fn) {
                hooked += (size_t)patch_got_slot(load_bias + (uintptr_t)r_offset, fn);
            }
        }
    }
    return hooked;
}

typedef struct {
    uintptr_t orig_fn;
    uintptr_t hook_fn;
} LibcPair;

static size_t hook_one_elf(uintptr_t base, const LibcPair *pairs, size_t npairs) {
    if (!is_readable_range(base, sizeof(Elf_Ehdr))) return 0;
    const Elf_Ehdr *eh = (const Elf_Ehdr *)base;
    if (eh->e_phoff == 0 || eh->e_phnum == 0 || eh->e_phnum > 64) return 0;
    if (!is_readable_range(base + eh->e_phoff, (size_t)eh->e_phnum * sizeof(Elf_Phdr))) return 0;

    uintptr_t page_sz = (uintptr_t)runtime_page_size();
    const Elf_Phdr *ph = (const Elf_Phdr *)(base + eh->e_phoff);
    uintptr_t min_vaddr = (uintptr_t)-1;
    const Elf_Dyn *dyn = NULL;
    uintptr_t relro_vaddr = 0;
    uintptr_t relro_memsz = 0;

    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD) {
            uintptr_t vp = ph[i].p_vaddr & ~(page_sz - 1);
            if (vp < min_vaddr) min_vaddr = vp;
        } else if (ph[i].p_type == PT_DYNAMIC) {
            dyn = (const Elf_Dyn *)(ph[i].p_vaddr);
        } else if (ph[i].p_type == PT_GNU_RELRO) {
            relro_vaddr = ph[i].p_vaddr;
            relro_memsz = ph[i].p_memsz;
        }
    }
    if (min_vaddr == (uintptr_t)-1 || !dyn) return 0;

    uintptr_t load_bias = base - min_vaddr;

    /* Skip read-only anti-cheat mmap(PROT_READ) decoy copies whose PF_X segment lacks PROT_EXEC */
    int saw_exec_phdr = 0;
    int any_exec_mapped_ro = 0;
    int any_exec_mapped_rx = 0;
    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD && (ph[i].p_flags & PF_X) && ph[i].p_memsz > 0) {
            saw_exec_phdr = 1;
            int seg_prot = 0;
            if (find_seg_prot(load_bias + ph[i].p_vaddr, &seg_prot)) {
                if (seg_prot & PROT_EXEC) any_exec_mapped_rx = 1;
                else any_exec_mapped_ro = 1;
            }
        }
    }
    if (saw_exec_phdr && any_exec_mapped_ro && !any_exec_mapped_rx) return 0;

    dyn = (const Elf_Dyn *)(load_bias + (uintptr_t)dyn);
    if (!is_readable_range((uintptr_t)dyn, sizeof(Elf_Dyn))) return 0;

    const char *strtab = NULL;
    uintptr_t strsz = 0;
    const Elf_Sym *symtab = NULL;
    uintptr_t jmprel = 0, pltrelsz = 0, pltrel_type = 0;
    uintptr_t rela = 0, relasz = 0;
    uintptr_t rel = 0, relsz = 0;
    uintptr_t android_rel = 0, android_relsz = 0;
    uintptr_t android_rela = 0, android_relasz = 0;
    uintptr_t pltgot = 0;
    int has_android_packed = 0;

    for (const Elf_Dyn *d = dyn;
         is_readable_range((uintptr_t)d, sizeof(Elf_Dyn)) && d->d_tag != DT_NULL;
         d++) {
        switch (d->d_tag) {
            case DT_STRTAB:         strtab = (const char *)d->d_un.d_ptr; break;
            case DT_STRSZ:          strsz = (uintptr_t)d->d_un.d_val; break;
            case DT_SYMTAB:         symtab = (const Elf_Sym *)d->d_un.d_ptr; break;
            case DT_JMPREL:         jmprel = (uintptr_t)d->d_un.d_ptr; break;
            case DT_PLTRELSZ:       pltrelsz = (uintptr_t)d->d_un.d_val; break;
            case DT_PLTREL:         pltrel_type = (uintptr_t)d->d_un.d_val; break;
            case DT_RELA:           rela = (uintptr_t)d->d_un.d_ptr; break;
            case DT_RELASZ:         relasz = (uintptr_t)d->d_un.d_val; break;
            case DT_REL:            rel = (uintptr_t)d->d_un.d_ptr; break;
            case DT_RELSZ:          relsz = (uintptr_t)d->d_un.d_val; break;
            case DT_PLTGOT:         pltgot = (uintptr_t)d->d_un.d_ptr; break;
            case DT_ANDROID_REL:    android_rel = (uintptr_t)d->d_un.d_ptr; has_android_packed = 1; break;
            case DT_ANDROID_RELSZ:  android_relsz = (uintptr_t)d->d_un.d_val; break;
            case DT_ANDROID_RELA:   android_rela = (uintptr_t)d->d_un.d_ptr; has_android_packed = 1; break;
            case DT_ANDROID_RELASZ: android_relasz = (uintptr_t)d->d_un.d_val; break;
            default: break;
        }
    }
    if (!strtab || !symtab) return 0;

    if ((uintptr_t)strtab < base) strtab = (const char *)(load_bias + (uintptr_t)strtab);
    if ((uintptr_t)symtab < base) symtab = (const Elf_Sym *)(load_bias + (uintptr_t)symtab);
    if (jmprel && jmprel < base) jmprel += load_bias;
    if (rela && rela < base) rela += load_bias;
    if (rel && rel < base) rel += load_bias;
    if (android_rel && android_rel < base) android_rel += load_bias;
    if (android_rela && android_rela < base) android_rela += load_bias;
    if (pltgot && pltgot < base) pltgot += load_bias;

    if (!is_readable_range((uintptr_t)strtab, 1) ||
        !is_readable_range((uintptr_t)symtab, sizeof(Elf_Sym))) {
        return 0;
    }

    size_t hooked = 0;

    if (jmprel && pltrelsz > 0 && is_readable_range(jmprel, (size_t)pltrelsz)) {
#if defined(__LP64__)
        int use_rel = (pltrel_type == DT_REL);
#else
        int use_rel = (pltrel_type == DT_REL || pltrel_type == 0);
#endif
        if (use_rel) {
            size_t cnt = pltrelsz / sizeof(Elf_Rel);
            const Elf_Rel *r = (const Elf_Rel *)jmprel;
            for (size_t i = 0; i < cnt; i++) {
                if (!is_got_reloc_type((uint32_t)ELF_R_TYPE_ID(r[i].r_info))) continue;
                uint32_t sidx = (uint32_t)ELF_R_SYM_ID(r[i].r_info);
                if (sidx == 0 || !is_readable_range((uintptr_t)&symtab[sidx], sizeof(Elf_Sym))) continue;
                uintptr_t fn = safe_lookup_hook_target(strtab, strsz, symtab[sidx].st_name);
                if (fn) hooked += (size_t)patch_got_slot(load_bias + (uintptr_t)r[i].r_offset, fn);
            }
        } else {
            size_t cnt = pltrelsz / sizeof(Elf_Rela);
            const Elf_Rela *r = (const Elf_Rela *)jmprel;
            for (size_t i = 0; i < cnt; i++) {
                if (!is_got_reloc_type((uint32_t)ELF_R_TYPE_ID(r[i].r_info))) continue;
                uint32_t sidx = (uint32_t)ELF_R_SYM_ID(r[i].r_info);
                if (sidx == 0 || !is_readable_range((uintptr_t)&symtab[sidx], sizeof(Elf_Sym))) continue;
                uintptr_t fn = safe_lookup_hook_target(strtab, strsz, symtab[sidx].st_name);
                if (fn) hooked += (size_t)patch_got_slot(load_bias + (uintptr_t)r[i].r_offset, fn);
            }
        }
    }

    if (rela && relasz > 0 && is_readable_range(rela, (size_t)relasz)) {
        size_t cnt = relasz / sizeof(Elf_Rela);
        const Elf_Rela *r = (const Elf_Rela *)rela;
        for (size_t i = 0; i < cnt; i++) {
            if (!is_got_reloc_type((uint32_t)ELF_R_TYPE_ID(r[i].r_info))) continue;
            uint32_t sidx = (uint32_t)ELF_R_SYM_ID(r[i].r_info);
            if (sidx == 0 || !is_readable_range((uintptr_t)&symtab[sidx], sizeof(Elf_Sym))) continue;
            uintptr_t fn = safe_lookup_hook_target(strtab, strsz, symtab[sidx].st_name);
            if (fn) hooked += (size_t)patch_got_slot(load_bias + (uintptr_t)r[i].r_offset, fn);
        }
    }

    if (rel && relsz > 0 && is_readable_range(rel, (size_t)relsz)) {
        size_t cnt = relsz / sizeof(Elf_Rel);
        const Elf_Rel *r = (const Elf_Rel *)rel;
        for (size_t i = 0; i < cnt; i++) {
            if (!is_got_reloc_type((uint32_t)ELF_R_TYPE_ID(r[i].r_info))) continue;
            uint32_t sidx = (uint32_t)ELF_R_SYM_ID(r[i].r_info);
            if (sidx == 0 || !is_readable_range((uintptr_t)&symtab[sidx], sizeof(Elf_Sym))) continue;
            uintptr_t fn = safe_lookup_hook_target(strtab, strsz, symtab[sidx].st_name);
            if (fn) hooked += (size_t)patch_got_slot(load_bias + (uintptr_t)r[i].r_offset, fn);
        }
    }

    /* Direct APS2 decoder for DT_ANDROID_REL / DT_ANDROID_RELA */
    if (android_rela && android_relasz > 0) {
        hooked += hook_aps2_packed(android_rela, android_relasz, load_bias, strtab, strsz, symtab);
    }
    if (android_rel && android_relsz > 0) {
        hooked += hook_aps2_packed(android_rel, android_relsz, load_bias, strtab, strsz, symtab);
    }

    /* Fallback for Android packed relocations / BIND_NOW / DT_RELR in PT_GNU_RELRO / GOT */
    if ((has_android_packed || hooked == 0) && relro_vaddr != 0 &&
        relro_memsz >= sizeof(uintptr_t) && relro_memsz <= 32U * 1024U * 1024U && npairs > 0) {
        uintptr_t r_start = load_bias + relro_vaddr;
        uintptr_t r_end = r_start + relro_memsz;
        for (uintptr_t p = (r_start + sizeof(uintptr_t) - 1) & ~(sizeof(uintptr_t) - 1);
             p + sizeof(uintptr_t) <= r_end;
             p += sizeof(uintptr_t)) {
            if (!is_readable_range(p, sizeof(uintptr_t))) continue;
            uintptr_t cur = __atomic_load_n((uintptr_t *)p, __ATOMIC_RELAXED);
            for (size_t k = 0; k < npairs; k++) {
                if (pairs[k].orig_fn != 0 && cur == pairs[k].orig_fn) {
                    hooked += (size_t)patch_got_slot(p, pairs[k].hook_fn);
                    break;
                }
            }
        }
    }

    return hooked;
}

static void auto_resolve_libc_fns_if_needed(void) {
    if (g_ramdaemon_libc_fns[SH_FN_CLOCK_GETTIME] != 0) return;
    void *h = dlopen("libc.so", RTLD_NOLOAD);
    if (!h) h = dlopen("libc.so", RTLD_NOW);
    if (!h) return;
    g_ramdaemon_libc_fns[SH_FN_CLOCK_GETTIME] = (uintptr_t)dlsym(h, "clock_gettime");
    g_ramdaemon_libc_fns[SH_FN_GETTIMEOFDAY] = (uintptr_t)dlsym(h, "gettimeofday");
    g_ramdaemon_libc_fns[SH_FN_TIME] = (uintptr_t)dlsym(h, "time");
    g_ramdaemon_libc_fns[SH_FN_NANOSLEEP] = (uintptr_t)dlsym(h, "nanosleep");
    g_ramdaemon_libc_fns[SH_FN_USLEEP] = (uintptr_t)dlsym(h, "usleep");
    g_ramdaemon_libc_fns[SH_FN_CLOCK_NANOSLEEP] = (uintptr_t)dlsym(h, "clock_nanosleep");
    g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT] = (uintptr_t)dlsym(h, "pthread_cond_timedwait");
    g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT_MONO_NP] = (uintptr_t)dlsym(h, "pthread_cond_timedwait_monotonic_np");
    g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_CLOCKWAIT] = (uintptr_t)dlsym(h, "pthread_cond_clockwait");
    g_ramdaemon_libc_fns[SH_FN_SEM_TIMEDWAIT] = (uintptr_t)dlsym(h, "sem_timedwait");
    g_ramdaemon_libc_fns[SH_FN_SEM_CLOCKWAIT] = (uintptr_t)dlsym(h, "sem_clockwait");
    g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_TIMEDLOCK] = (uintptr_t)dlsym(h, "pthread_mutex_timedlock");
    g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_CLOCKLOCK] = (uintptr_t)dlsym(h, "pthread_mutex_clocklock");
    g_ramdaemon_libc_fns[SH_FN_TIMERFD_SETTIME] = (uintptr_t)dlsym(h, "timerfd_settime");
    g_ramdaemon_libc_fns[SH_FN_SYSCALL] = (uintptr_t)dlsym(h, "syscall");
    dlclose(h);
}

__attribute__((visibility("default"), used))
int time_sync_speed_init(void) {
    auto_resolve_libc_fns_if_needed();
    parse_self_maps(1);

    LibcPair pairs[SPEEDHACK_LIBC_FN_COUNT] = {
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_CLOCK_GETTIME],                  (uintptr_t)&clock_gettime },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_GETTIMEOFDAY],                   (uintptr_t)&gettimeofday },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_TIME],                           (uintptr_t)&time },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_NANOSLEEP],                      (uintptr_t)&nanosleep },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_USLEEP],                         (uintptr_t)&usleep },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_CLOCK_NANOSLEEP],                (uintptr_t)&clock_nanosleep },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT],         (uintptr_t)&sh_pthread_cond_timedwait },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_TIMEDWAIT_MONO_NP], (uintptr_t)&sh_pthread_cond_timedwait_mono_np },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_COND_CLOCKWAIT],         (uintptr_t)&sh_pthread_cond_clockwait },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_SEM_TIMEDWAIT],                  (uintptr_t)&sh_sem_timedwait },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_SEM_CLOCKWAIT],                  (uintptr_t)&sh_sem_clockwait },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_TIMEDLOCK],        (uintptr_t)&sh_pthread_mutex_timedlock },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_PTHREAD_MUTEX_CLOCKLOCK],        (uintptr_t)&sh_pthread_mutex_clocklock },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_TIMERFD_SETTIME],                (uintptr_t)&sh_timerfd_settime },
        { (uintptr_t)g_ramdaemon_libc_fns[SH_FN_SYSCALL],                        (uintptr_t)&sh_syscall },
    };

    size_t libs_touched = 0;
    for (size_t i = 0; i < g_lib_count; i++) {
        size_t n = hook_one_elf(g_libs[i].base, pairs, SPEEDHACK_LIBC_FN_COUNT);
        if (n > 0) libs_touched++;
    }

    if (libs_touched > 0) {
        __atomic_store_n(&g_ramdaemon_speed_ctrl.hooked_libs, (uint64_t)libs_touched, __ATOMIC_RELAXED);
    }
    __atomic_store_n(&g_ramdaemon_speed_ctrl.hooked_syms, (uint64_t)g_hook_count, __ATOMIC_RELAXED);
    return (int)g_hook_count;
}

__attribute__((visibility("default"), used))
int ramdaemon_speed_init(void) {
    return time_sync_speed_init();
}
