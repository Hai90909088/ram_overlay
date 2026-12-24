#ifndef FREEZE_SIG_H
#define FREEZE_SIG_H

#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
#include "scanner.h"

// Capture combined static (.so + offset / .bss), full 48B context fingerprint,
// tight 24B core fingerprint, and live value for a target address.
// excl_csv optionally lists sibling frozen ranges as "0xaddr:len,..." to mask out.
int freeze_sig_capture(int pid, uint64_t addr, ValueType type, const char *excl_csv, FILE *out);

// Resolve a previously captured signature against the current process memory.
// Priority 1: static lib.so + offset.
// Priority 2: full 48B exact context fingerprint.
// Priority 3: tight 24B core exact fingerprint.
// Priority 4: tolerant fuzzy 48B fallback.
// Priority 5: expanded region fallback across anon/cpp_alloc/java_heap.
int freeze_sig_resolve(int pid, uint32_t reg_mask, const char *lib_name,
                       uint64_t lib_off, size_t target_off, uint32_t align,
                       const char *pat_str, size_t core_toff, const char *core_pat,
                       size_t max_hits, FILE *out);

// Read the current live value at addr formatted as a single token ("LIVE_OK <val>").
int freeze_sig_read(int pid, uint64_t addr, ValueType type, FILE *out);

// Search for a twin/mirror address matching live_val_str (with optional +/-1 tolerance),
// scored against tight core_pat, returning only the single highest-scoring match.
int freeze_sig_twin_resolve(int pid, uint32_t reg_mask, ValueType type,
                            const char *live_val_str, int allow_pm1,
                            size_t core_toff, uint32_t align,
                            const char *core_pat, uint64_t excl_addr, FILE *out);

// Verify that [addr, addr + len) is mapped readable+writable and readable right now.
int freeze_sig_check_rw(int pid, uint64_t addr, size_t len, FILE *out);

#endif
