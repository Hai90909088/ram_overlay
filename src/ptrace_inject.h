#ifndef RAMDAEMON_PTRACE_INJECT_H
#define RAMDAEMON_PTRACE_INJECT_H

#include <stddef.h>
#include <stdint.h>

/*
 * Injects a shared library (`so_path`) into a running process (`pid`) via ptrace
 * without restarting the process or setting wrap.<pkg>.
 * If `init_sym` is non-NULL, resolves `init_sym` via dlsym and calls it after dlopen.
 * Returns 0 on success, -1 on error (writes reason into `errbuf`).
 */
int ptrace_inject_so(int pid, const char *so_path, const char *init_sym,
                     char *errbuf, size_t errsz);

/*
 * Calls a zero-argument exported symbol `int sym(void)` inside an already-mapped
 * shared library (matched by `so_substr` in /proc/<pid>/maps) via ptrace.
 * Returns 0 on success, -1 on error.
 */
int ptrace_call_loaded_sym(int pid, const char *so_substr, const char *sym_name,
                           char *errbuf, size_t errsz);

/*
 * Resolves an exported symbol inside a mapped shared library (matched by `so_substr`)
 * by parsing the remote ELF, without calling into the target. Returns 0 on success.
 */
int ptrace_resolve_export(int pid, const char *so_substr, const char *sym_name, uint64_t *out_addr);

#endif
