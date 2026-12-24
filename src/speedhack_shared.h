#ifndef TIME_SYNC_SHARED_H
#define TIME_SYNC_SHARED_H

#include <stdint.h>

#define SPEEDHACK_MAGIC          0x54494D4553594E43ULL /* "TIMESYNC" */
#define SPEEDHACK_MAGIC_LEGACY   0x524D445350454544ULL /* "RMDSPEED" */
#define SPEEDHACK_VERSION        5u

#define SPEEDHACK_FLAG_ENABLED   (1u << 0)
#define SPEEDHACK_FLAG_SLEEP     (1u << 1)

#define SPEEDHACK_MIN_RATE       0.05
#define SPEEDHACK_MAX_RATE       1000.0

#define SPEEDHACK_LIBC_FN_COUNT  15

enum {
    SH_FN_CLOCK_GETTIME = 0,
    SH_FN_GETTIMEOFDAY,
    SH_FN_TIME,
    SH_FN_NANOSLEEP,
    SH_FN_USLEEP,
    SH_FN_CLOCK_NANOSLEEP,
    SH_FN_PTHREAD_COND_TIMEDWAIT,
    SH_FN_PTHREAD_COND_TIMEDWAIT_MONO_NP,
    SH_FN_PTHREAD_COND_CLOCKWAIT,
    SH_FN_SEM_TIMEDWAIT,
    SH_FN_SEM_CLOCKWAIT,
    SH_FN_PTHREAD_MUTEX_TIMEDLOCK,
    SH_FN_PTHREAD_MUTEX_CLOCKLOCK,
    SH_FN_TIMERFD_SETTIME,
    SH_FN_SYSCALL
};

typedef struct {
    uint64_t magic;
    uint32_t version;
    uint32_t flags;
    double   speed;
    uint64_t seq;
    uint64_t hooked_libs;
    uint64_t hooked_syms;
    uint64_t calls_count;
    uint32_t ever_activated; /* 0 until enabled -> pure direct-syscall bypass */
    uint32_t reserved0;
} SpeedControl;

#endif
