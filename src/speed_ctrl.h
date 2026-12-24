#ifndef RAMDAEMON_SPEED_CTRL_H
#define RAMDAEMON_SPEED_CTRL_H

#include <stddef.h>
#include <stdint.h>
#include "scanner.h"

typedef struct {
    uint64_t  ctrl_addr;
    uint64_t  bound_addr;
    ValueType bound_type;
    double    bound_base;
    int       has_bound;
    double    last_rate;
    int       sleep_hook;
} SpeedState;

typedef struct {
    int      clock_active;
    int      bound_active;
    int      sleep_hook;
    double   rate;
    uint64_t hooked_libs;
    uint64_t hooked_syms;
    uint64_t calls_count;
    uint64_t bound_addr;
    double   bound_base;
} SpeedStatusInfo;

void speed_state_init(SpeedState *st);

int speed_ctrl_set_rate(int pid, SpeedState *st, double rate, int hook_sleep,
                        SpeedStatusInfo *out_info, char *errbuf, size_t errsz);

int speed_ctrl_get_status(int pid, SpeedState *st, SpeedStatusInfo *out_info);

int speed_ctrl_bind_addr(int pid, SpeedState *st, uint64_t addr, ValueType type,
                         double base_val, int has_explicit_base,
                         char *errbuf, size_t errsz);

void speed_ctrl_unbind_addr(SpeedState *st);

int speed_ctrl_live_enable(int pid, SpeedState *st, const char *so_path, int hook_sleep,
                           SpeedStatusInfo *out_info, char *errbuf, size_t errsz);

int speed_ctrl_reset(int pid, SpeedState *st, SpeedStatusInfo *out_info,
                     char *errbuf, size_t errsz);

int speed_ctrl_disable(int pid, SpeedState *st, SpeedStatusInfo *out_info,
                       char *errbuf, size_t errsz);

#endif
