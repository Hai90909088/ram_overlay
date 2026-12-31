#define _GNU_SOURCE
#include "ptrace_inject.h"
#include "proc_maps.h"
#include "mem_pvm.h"

#include <ctype.h>
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/ptrace.h>
#include <sys/uio.h>
#include <sys/user.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#if defined(__aarch64__)
#ifndef NT_PRSTATUS
#define NT_PRSTATUS 1
#endif
#ifndef NT_ARM_SYSTEM_CALL
#define NT_ARM_SYSTEM_CALL 0x404
#endif
typedef struct user_regs_struct arch_regs_t;
#elif defined(__arm__)
#include <asm/ptrace.h>
typedef struct pt_regs arch_regs_t;
#elif defined(__x86_64__)
#ifndef NT_PRSTATUS
#define NT_PRSTATUS 1
#endif
typedef struct user_regs_struct arch_regs_t;
#else
#error "Unsupported CPU architecture for ptrace_inject"
#endif

static int remote_read(int pid, uint64_t addr, void *buf, size_t len) {
    if (len == 0) return 0;
    if (mem_read_pvm((pid_t)pid, addr, buf, len) == (ssize_t)len) return 0;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDONLY);
    if (fd >= 0) {
        size_t done = 0;
        while (done < len) {
            ssize_t r = pread(fd, (char *)buf + done, len - done, (off_t)(addr + done));
            if (r < 0 && errno == EINTR) continue;
            if (r <= 0) break;
            done += (size_t)r;
        }
        close(fd);
        if (done == len) return 0;
    }

    unsigned char *dst = (unsigned char *)buf;
    size_t off = 0;
    size_t wsz = sizeof(long);
    while (off < len) {
        uint64_t cur = addr + off;
        uint64_t aligned = cur & ~((uint64_t)wsz - 1ULL);
        size_t lead = (size_t)(cur - aligned);
        errno = 0;
        long word = ptrace(PTRACE_PEEKDATA, (pid_t)pid, (void *)(uintptr_t)aligned, NULL);
        if (errno != 0) return -1;
        size_t take = wsz - lead;
        if (take > len - off) take = len - off;
        memcpy(dst + off, ((const unsigned char *)&word) + lead, take);
        off += take;
    }
    return 0;
}

static int remote_write(int pid, uint64_t addr, const void *buf, size_t len) {
    if (mem_write_pvm((pid_t)pid, addr, buf, len) == (ssize_t)len) return 0;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDWR);
    if (fd < 0) return -1;
    ssize_t w = pwrite(fd, buf, len, (off_t)addr);
    close(fd);
    if (w == (ssize_t)len) return 0;

    const unsigned char *src = (const unsigned char *)buf;
    size_t off = 0;
    size_t wsz = sizeof(long);
    while (off < len) {
        long word = 0;
        size_t chunk = len - off;
        if (chunk > wsz) chunk = wsz;
        if (chunk < wsz) {
            errno = 0;
            word = ptrace(PTRACE_PEEKDATA, (pid_t)pid, (void *)(uintptr_t)(addr + off), NULL);
            if (errno != 0) return -1;
        }
        memcpy(&word, src + off, chunk);
        if (ptrace(PTRACE_POKEDATA, (pid_t)pid, (void *)(uintptr_t)(addr + off), (void *)word) != 0) {
            return -1;
        }
        off += wsz;
    }
    return 0;
}

static int get_regs(int pid, arch_regs_t *regs) {
#if defined(__aarch64__) || defined(__x86_64__)
    struct iovec iov = { regs, sizeof(*regs) };
    return ptrace(PTRACE_GETREGSET, (pid_t)pid, (void *)(uintptr_t)NT_PRSTATUS, &iov);
#elif defined(__arm__)
    return ptrace(PTRACE_GETREGS, (pid_t)pid, NULL, regs);
#endif
}

static int set_regs(int pid, const arch_regs_t *regs) {
#if defined(__aarch64__) || defined(__x86_64__)
    struct iovec iov = { (void *)regs, sizeof(*regs) };
    return ptrace(PTRACE_SETREGSET, (pid_t)pid, (void *)(uintptr_t)NT_PRSTATUS, &iov);
#elif defined(__arm__)
    return ptrace(PTRACE_SETREGS, (pid_t)pid, NULL, (void *)regs);
#endif
}

#if defined(__aarch64__)
static void clear_arm64_syscall(int pid) {
    int sysno = -1;
    struct iovec iov = { &sysno, sizeof(sysno) };
    (void)ptrace(PTRACE_SETREGSET, (pid_t)pid, (void *)(uintptr_t)NT_ARM_SYSTEM_CALL, &iov);
}
#endif

static uint64_t regs_get_pc(const arch_regs_t *r) {
#if defined(__aarch64__)
    return (uint64_t)r->pc;
#elif defined(__arm__)
    return (uint64_t)(uint32_t)r->uregs[15];
#elif defined(__x86_64__)
    return (uint64_t)r->rip;
#endif
}

static uint64_t regs_get_ret(const arch_regs_t *r) {
#if defined(__aarch64__)
    return (uint64_t)r->regs[0];
#elif defined(__arm__)
    return (uint64_t)(uint32_t)r->uregs[0];
#elif defined(__x86_64__)
    return (uint64_t)r->rax;
#endif
}

static int read_tracer_pid(int pid) {
    char path[64], buf[1024];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0) return 0;
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return 0;
    buf[n] = '\0';
    const char *p = strstr(buf, "TracerPid:");
    if (!p) return 0;
    return atoi(p + 10);
}

static int ptrace_attach_wait(int pid, char *errbuf, size_t errsz) {
    if (ptrace(PTRACE_ATTACH, (pid_t)pid, NULL, NULL) != 0) {
        int saved_err = errno;
        int tracer = read_tracer_pid(pid);
        if (tracer > 0 && tracer != (int)getpid()) {
            snprintf(errbuf, errsz,
                     "Khong the tang toc (TracerPid=%d)",
                     tracer);
        } else {
            snprintf(errbuf, errsz, "ptrace attach PID %d that bai (errno=%d: %s)",
                     pid, saved_err, strerror(saved_err));
        }
        return -1;
    }
    int status = 0;
    for (;;) {
        pid_t w = waitpid((pid_t)pid, &status, __WALL);
        if (w < 0) {
            if (errno == EINTR) continue;
            snprintf(errbuf, errsz, "waitpid PID %d loi (errno=%d)", pid, errno);
            ptrace(PTRACE_DETACH, (pid_t)pid, NULL, NULL);
            return -1;
        }
        if (WIFSTOPPED(status)) {
            int sig = WSTOPSIG(status);
            if (sig == SIGSTOP) break;
            if (ptrace(PTRACE_CONT, (pid_t)pid, NULL, (void *)(uintptr_t)sig) != 0) {
                snprintf(errbuf, errsz, "ptrace cont doi SIGSTOP loi (errno=%d)", errno);
                ptrace(PTRACE_DETACH, (pid_t)pid, NULL, NULL);
                return -1;
            }
            continue;
        }
        if (WIFEXITED(status) || WIFSIGNALED(status)) {
            snprintf(errbuf, errsz, "Tien trinh %d da thoat trong luc attach", pid);
            return -1;
        }
    }
    return 0;
}

#define REMOTE_CALL_TIMEOUT_MS 8000

static pid_t wait_stop_deadline(int pid, int *status, int timeout_ms) {
    struct timespec step = {0, 2000000L};
    int waited = 0;
    for (;;) {
        pid_t w = waitpid((pid_t)pid, status, __WALL | WNOHANG);
        if (w != 0) return w;
        if (waited >= timeout_ms) return 0;
        nanosleep(&step, NULL);
        waited += 2;
    }
}

static int is_fatal_crash_signal(int sig) {
    return sig == SIGSEGV || sig == SIGBUS || sig == SIGILL ||
           sig == SIGABRT || sig == SIGFPE || sig == SIGSYS ||
           sig == SIGTRAP;
}

static uint64_t untag_code_addr(uint64_t addr) {
#if defined(__aarch64__)
    return addr & 0x00FFFFFFFFFFFFFFULL;
#elif defined(__arm__)
    return addr & ~1ULL;
#else
    return addr;
#endif
}

static int is_addr_in_code(const MemMap *map, uint64_t addr) {
    if (!map || addr == 0) return 0;
    uint64_t check = untag_code_addr(addr);
    for (size_t i = 0; i < map->count; i++) {
        const MemRegion *r = &map->regions[i];
        if (check >= (uint64_t)r->start && check < (uint64_t)r->end && strchr(r->perms, 'x')) {
            return 1;
        }
    }
    return 0;
}

static int is_rw_range_covered(const MemMap *map, uint64_t start, uint64_t len) {
    if (!map || start == 0 || len == 0) return 0;
    uint64_t end = start + len;
    if (end < start) return 0;
    for (size_t i = 0; i < map->count; i++) {
        const MemRegion *r = &map->regions[i];
        if (strchr(r->perms, 'r') && strchr(r->perms, 'w') &&
            start >= (uint64_t)r->start && end <= (uint64_t)r->end) {
            return 1;
        }
    }
    return 0;
}

static uint64_t find_elf_export_in_remote_lib(int pid, uint64_t base, const char *sym_name);
static int read_remote_min_vaddr(int pid, uint64_t base, uint64_t *out_min_vaddr);

static int ptrace_remote_call(int pid, const char *fn_label, uint64_t func_addr,
                              const uint64_t *args, int nargs,
                              uint64_t scs_fallback, uint64_t stack_fallback,
                              uint64_t *out_ret, char *errbuf, size_t errsz) {
    const char *label = (fn_label && fn_label[0]) ? fn_label : "remote";
    if (func_addr == 0) {
        snprintf(errbuf, errsz, "Dia chi ham remote (%s) bang 0", label);
        return -1;
    }

    MemMap code_map;
    int have_map = (mem_map_load_named(pid, &code_map) == 0);
    if (have_map) {
        int in_code = is_addr_in_code(&code_map, func_addr);
        if (!in_code) {
            mem_map_free(&code_map);
            snprintf(errbuf, errsz,
                     "Dia chi ham remote %s (0x%" PRIx64 ") khong nam trong vung code cua PID %d",
                     label, func_addr, pid);
            return -1;
        }
    }

    arch_regs_t orig_regs, call_regs;
    if (get_regs(pid, &orig_regs) != 0) {
        if (have_map) mem_map_free(&code_map);
        snprintf(errbuf, errsz, "Khong doc duoc thanh ghi PID %d (errno=%d)", pid, errno);
        return -1;
    }
    memcpy(&call_regs, &orig_regs, sizeof(call_regs));

    (void)scs_fallback;
    (void)stack_fallback;
    const uint64_t sentinel = 0ULL;

#if defined(__aarch64__)
    for (int i = 0; i < nargs && i < 6; i++) {
        call_regs.regs[i] = args[i];
    }
    uint64_t clean_func = untag_code_addr(func_addr);
    uint64_t orig_sp = (uint64_t)orig_regs.sp;
    uint64_t target_sp = (stack_fallback != 0)
        ? (stack_fallback & ~0xFULL)
        : ((orig_sp - 256ULL) & ~0xFULL);
    call_regs.sp = target_sp;

    /* Use dedicated ARM64 Shadow Call Stack (x18) when provided, else verify writable */
    if (scs_fallback != 0) {
        call_regs.regs[18] = scs_fallback;
    } else {
        uint64_t cur_x18 = (uint64_t)orig_regs.regs[18];
        if (have_map && !is_rw_range_covered(&code_map, cur_x18, 2048ULL)) {
            if (orig_sp >= 16384ULL && is_rw_range_covered(&code_map, orig_sp - 8192ULL, 4096ULL)) {
                call_regs.regs[18] = (orig_sp - 8192ULL) & ~0xFULL;
            }
        }
    }

    call_regs.regs[30] = sentinel;
    call_regs.pc = clean_func;
    /* Clear PSTATE.BTYPE (10..11), IL (20), and SS (21) before branching */
    call_regs.pstate &= ~((3ULL << 10) | (1ULL << 20) | (1ULL << 21));
    clear_arm64_syscall(pid);
#elif defined(__arm__)
    for (int i = 0; i < nargs && i < 4; i++) {
        call_regs.uregs[i] = (long)(uint32_t)args[i];
    }
    uint32_t sp = ((uint32_t)orig_regs.uregs[13] - 256U) & ~7U;
    if (have_map && stack_fallback != 0 &&
        ((uint32_t)orig_regs.uregs[13] < 65536U ||
         !is_rw_range_covered(&code_map, (uint64_t)(uint32_t)orig_regs.uregs[13] - 32768ULL, 32768ULL))) {
        sp = (uint32_t)(stack_fallback & ~7ULL);
    }
    if (nargs > 4) {
        int extra = nargs - 4;
        sp = (sp - (uint32_t)(extra * 4)) & ~7U;
        for (int i = 4; i < nargs && i < 6; i++) {
            uint32_t v = (uint32_t)args[i];
            if (remote_write(pid, (uint64_t)(sp + (uint32_t)((i - 4) * 4)), &v, 4) != 0) {
                if (have_map) mem_map_free(&code_map);
                snprintf(errbuf, errsz, "Khong ghi duoc stack arg cho ARM32 (%s)", label);
                return -1;
            }
        }
    }
    call_regs.uregs[13] = (long)sp;
    call_regs.uregs[14] = (long)(uint32_t)sentinel;
    /* Clear ITSTATE bits [15:10] and [26:25] before setting ARM/Thumb mode */
    call_regs.uregs[16] &= ~((0x3FUL << 10) | (0x3UL << 25));
    if (func_addr & 1ULL) {
        call_regs.uregs[16] |= 0x20L;
        call_regs.uregs[15] = (long)(uint32_t)(func_addr & ~1ULL);
    } else {
        call_regs.uregs[16] &= ~0x20L;
        call_regs.uregs[15] = (long)(uint32_t)func_addr;
    }
#elif defined(__x86_64__)
    uint64_t a[6] = {0, 0, 0, 0, 0, 0};
    for (int i = 0; i < nargs && i < 6; i++) a[i] = args[i];
    call_regs.rdi = a[0];
    call_regs.rsi = a[1];
    call_regs.rdx = a[2];
    call_regs.rcx = a[3];
    call_regs.r8  = a[4];
    call_regs.r9  = a[5];
    call_regs.rax = 0;
    uint64_t rsp = ((orig_regs.rsp - 256ULL) & ~0xFULL) - 8ULL;
    if (have_map && stack_fallback != 0 &&
        (orig_regs.rsp < 65536ULL || !is_rw_range_covered(&code_map, orig_regs.rsp - 32768ULL, 32768ULL))) {
        rsp = (stack_fallback & ~0xFULL) - 8ULL;
    }
    if (remote_write(pid, rsp, &sentinel, sizeof(sentinel)) != 0) {
        if (have_map) mem_map_free(&code_map);
        snprintf(errbuf, errsz, "Khong ghi duoc return address x86_64 (%s)", label);
        return -1;
    }
    call_regs.rsp = rsp;
    call_regs.rip = func_addr;
#endif

    if (have_map) mem_map_free(&code_map);

    if (set_regs(pid, &call_regs) != 0) {
        snprintf(errbuf, errsz, "Khong ghi duoc thanh ghi PID %d cho %s (errno=%d)", pid, label, errno);
        return -1;
    }
    if (ptrace(PTRACE_CONT, (pid_t)pid, NULL, NULL) != 0) {
        set_regs(pid, &orig_regs);
        snprintf(errbuf, errsz, "ptrace PTRACE_CONT cho %s that bai (errno=%d)", label, errno);
        return -1;
    }

    int status = 0;
    int ok = 0;
    for (;;) {
        pid_t w = wait_stop_deadline(pid, &status, REMOTE_CALL_TIMEOUT_MS);
        if (w == 0) {
            kill((pid_t)pid, SIGSTOP);
            for (int k = 0; k < 100; k++) {
                w = wait_stop_deadline(pid, &status, 50);
                if (w != 0) break;
            }
            (void)set_regs(pid, &orig_regs);
            snprintf(errbuf, errsz, "Lenh tiem (%s) bi treo qua %d giay trong PID %d — thu lai hoac gan o nho TimeScale",
                     label, REMOTE_CALL_TIMEOUT_MS / 1000, pid);
            return -1;
        }
        if (w < 0) {
            if (errno == EINTR) continue;
            snprintf(errbuf, errsz, "waitpid trong remote_call %s loi (errno=%d)", label, errno);
            break;
        }
        if (WIFEXITED(status) || WIFSIGNALED(status)) {
            snprintf(errbuf, errsz, "Tien trinh %d bi thoat khi thuc thi %s", pid, label);
            return -1;
        }
        if (!WIFSTOPPED(status)) continue;

        int sig = WSTOPSIG(status);
        arch_regs_t cur_regs;
        if (get_regs(pid, &cur_regs) != 0) {
            snprintf(errbuf, errsz, "Khong doc duoc thanh ghi sau call %s", label);
            break;
        }
        uint64_t pc = regs_get_pc(&cur_regs);
        uint64_t pc_untagged = untag_code_addr(pc);

        if ((sig == SIGSEGV || sig == SIGTRAP || sig == SIGILL) &&
            (pc == sentinel || pc_untagged == sentinel)) {
            if (out_ret) *out_ret = regs_get_ret(&cur_regs);
            ok = 1;
            break;
        }

        if (!is_fatal_crash_signal(sig)) {
            int pass_sig = (sig == SIGSTOP) ? 0 : sig;
            if (ptrace(PTRACE_CONT, (pid_t)pid, NULL, (void *)(uintptr_t)pass_sig) != 0) {
                snprintf(errbuf, errsz, "ptrace continue sau signal %d (%s) loi", sig, label);
                break;
            }
            continue;
        }

        snprintf(errbuf, errsz,
                 "Ham remote %s dung bat thuong (sig=%d, pc=0x%" PRIx64 ", base=0x%" PRIx64 ", off=0x%" PRIx64 ")",
                 label, sig, pc, func_addr, pc_untagged - untag_code_addr(func_addr));
        break;
    }

    (void)set_regs(pid, &orig_regs);
    return ok ? 0 : -1;
}

static const char *path_basename(const char *p) {
    if (!p) return "";
    const char *sl = strrchr(p, '/');
    return sl ? sl + 1 : p;
}

static int find_self_path_and_base(uintptr_t addr, char *out, size_t outsz, uintptr_t *out_base) {
    if (!addr || !out || outsz == 0) return -1;
    out[0] = '\0';
    if (out_base) *out_base = 0;

    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return -1;

    char line[1024];
    int found = 0;
    while (fgets(line, sizeof(line), f)) {
        uint64_t st = 0, en = 0, off = 0;
        char perms[8] = {0}, dev[16] = {0}, path[512] = {0};
        unsigned long ino = 0;
        int m = sscanf(line, "%" SCNx64 "-%" SCNx64 " %4s %" SCNx64 " %11s %lu %511[^\n]",
                       &st, &en, perms, &off, dev, &ino, path);
        if (m >= 7 && (uint64_t)addr >= st && (uint64_t)addr < en && path[0] == '/') {
            snprintf(out, outsz, "%s", path);
            found = 1;
            break;
        }
    }
    if (!found) {
        fclose(f);
        return -1;
    }

    rewind(f);
    uintptr_t best_off0 = 0;
    uintptr_t best_any = 0;
    while (fgets(line, sizeof(line), f)) {
        uint64_t st = 0, en = 0, off = 0;
        char perms[8] = {0}, dev[16] = {0}, path[512] = {0};
        unsigned long ino = 0;
        int m = sscanf(line, "%" SCNx64 "-%" SCNx64 " %4s %" SCNx64 " %11s %lu %511[^\n]",
                       &st, &en, perms, &off, dev, &ino, path);
        if (m >= 7 && strchr(perms, 'r') && strcmp(path, out) == 0) {
            if (off == 0 && (best_off0 == 0 || (uintptr_t)st < best_off0)) {
                best_off0 = (uintptr_t)st;
            }
            if (best_any == 0 || (uintptr_t)st < best_any) {
                best_any = (uintptr_t)st;
            }
        }
    }
    fclose(f);
    if (out_base) *out_base = best_off0 ? best_off0 : best_any;
    return 0;
}

/* Returns 1 if valid ELF header, 0 if readable non-ELF, -1 if unreadable */
static int check_remote_elf_header(int pid, uint64_t addr) {
    unsigned char magic[4] = {0};
    if (remote_read(pid, addr, magic, 4) != 0) return -1;
    return (magic[0] == 0x7f && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F') ? 1 : 0;
}

static int is_remote_elf_header(int pid, uint64_t addr) {
    return check_remote_elf_header(pid, addr) == 1;
}

static int has_nearby_exec_segment(const MemMap *map, size_t idx) {
    if (!map || idx >= map->count) return 0;
    const MemRegion *r = &map->regions[idx];
    if (strchr(r->perms, 'x')) return 1;
    if (!r->pathname[0]) return 0;
    uint64_t base = (uint64_t)r->start;

    for (size_t j = idx + 1; j < map->count; j++) {
        const MemRegion *r2 = &map->regions[j];
        if ((uint64_t)r2->start < base) break;
        if ((uint64_t)r2->start - base > 32ULL * 1024 * 1024) break;
        if (r2->pathname[0] && strcmp(r2->pathname, r->pathname) == 0) {
            if (r2->offset == 0 && (uint64_t)r2->start > base) break;
            if (strchr(r2->perms, 'x')) return 1;
        }
    }

    if (r->offset > 0) {
        for (size_t j = idx; j-- > 0;) {
            const MemRegion *r2 = &map->regions[j];
            if ((uint64_t)r2->start > base) break;
            if (base - (uint64_t)r2->start > 32ULL * 1024 * 1024) break;
            if (r2->pathname[0] && strcmp(r2->pathname, r->pathname) == 0) {
                if (strchr(r2->perms, 'x')) return 1;
                if (r2->offset == 0) break;
            }
        }
    }
    return 0;
}

static void add_lib_cand(uint64_t *arr, int *cnt, int max_cnt, uint64_t val) {
    if (!val || *cnt >= max_cnt) return;
    for (int i = 0; i < *cnt; i++) {
        if (arr[i] == val) return;
    }
    arr[(*cnt)++] = val;
}

static int collect_remote_lib_candidates(const MemMap *map, const char *local_fname, int pid,
                                         uint64_t *out_bases, int max_bases) {
    if (!map || !local_fname || !local_fname[0] || !out_bases || max_bases <= 0) return 0;
    const char *base_name = path_basename(local_fname);

    /* ld-android.so is a virtual solib backed by linker64 / linker in /proc/<pid>/maps */
    const char *alt_base = NULL;
    if (strcmp(base_name, "ld-android.so") == 0) {
        alt_base = (sizeof(void *) == 8) ? "linker64" : "linker";
    }

    uint64_t exact_exec[8] = {0}, exact_noexec[8] = {0}, exact_unread[4] = {0};
    uint64_t base_exec[8]  = {0}, base_noexec[8]  = {0}, base_unread[4]  = {0};
    uint64_t alt_exec[8]   = {0}, alt_noexec[8]   = {0}, alt_unread[4]   = {0};
    int n_exact_exec = 0, n_exact_noexec = 0, n_exact_unread = 0;
    int n_base_exec  = 0, n_base_noexec  = 0, n_base_unread  = 0;
    int n_alt_exec   = 0, n_alt_noexec   = 0, n_alt_unread   = 0;

    for (size_t i = 0; i < map->count; i++) {
        const MemRegion *r = &map->regions[i];
        if (!strchr(r->perms, 'r')) continue;
        if (!r->pathname[0]) continue;
        uint64_t st = (uint64_t)r->start;
        const char *rb = path_basename(r->pathname);

        int match_kind = 0;
        if (strcmp(r->pathname, local_fname) == 0) {
            match_kind = 1;
        } else if (strcmp(rb, base_name) == 0) {
            match_kind = 2;
        } else if (alt_base && strcmp(rb, alt_base) == 0) {
            match_kind = 3;
        }
        if (!match_kind) continue;

        int has_exec = has_nearby_exec_segment(map, i);
        int hdr = check_remote_elf_header(pid, st);
        if (hdr == 1) {
            /* Only prioritize offset==0 ELF headers (or exec-backed headers) */
            if (match_kind == 1) {
                if (has_exec) add_lib_cand(exact_exec, &n_exact_exec, 8, st);
                else if (r->offset == 0) add_lib_cand(exact_noexec, &n_exact_noexec, 8, st);
            } else if (match_kind == 2) {
                if (has_exec) add_lib_cand(base_exec, &n_base_exec, 8, st);
                else if (r->offset == 0) add_lib_cand(base_noexec, &n_base_noexec, 8, st);
            } else {
                if (has_exec) add_lib_cand(alt_exec, &n_alt_exec, 8, st);
                else if (r->offset == 0) add_lib_cand(alt_noexec, &n_alt_noexec, 8, st);
            }
        } else if (hdr < 0 && r->offset == 0 && has_exec) {
            if (match_kind == 1) add_lib_cand(exact_unread, &n_exact_unread, 4, st);
            else if (match_kind == 2) add_lib_cand(base_unread, &n_base_unread, 4, st);
            else add_lib_cand(alt_unread, &n_alt_unread, 4, st);
        }
    }

    int total = 0;
    for (int i = 0; i < n_exact_exec; i++)   add_lib_cand(out_bases, &total, max_bases, exact_exec[i]);
    for (int i = 0; i < n_base_exec; i++)    add_lib_cand(out_bases, &total, max_bases, base_exec[i]);
    for (int i = 0; i < n_alt_exec; i++)     add_lib_cand(out_bases, &total, max_bases, alt_exec[i]);
    for (int i = 0; i < n_exact_unread; i++) add_lib_cand(out_bases, &total, max_bases, exact_unread[i]);
    for (int i = 0; i < n_base_unread; i++)  add_lib_cand(out_bases, &total, max_bases, base_unread[i]);
    for (int i = 0; i < n_alt_unread; i++)   add_lib_cand(out_bases, &total, max_bases, alt_unread[i]);
    for (int i = 0; i < n_exact_noexec; i++) add_lib_cand(out_bases, &total, max_bases, exact_noexec[i]);
    for (int i = 0; i < n_base_noexec; i++)  add_lib_cand(out_bases, &total, max_bases, base_noexec[i]);
    for (int i = 0; i < n_alt_noexec; i++)   add_lib_cand(out_bases, &total, max_bases, alt_noexec[i]);
    return total;
}

static uint64_t find_remote_lib_base(const MemMap *map, const char *local_fname, int pid) {
    uint64_t cands[16] = {0};
    int n = collect_remote_lib_candidates(map, local_fname, pid, cands, 16);
    return n > 0 ? cands[0] : 0;
}

static uint64_t resolve_remote_symbol_in_lib(int pid, const MemMap *map,
                                             const char *lib_name, const char *sym_name) {
    /* 1. Direct remote ELF symbol lookup inside target PID (avoids local/remote layout bias differences) */
    if (lib_name && lib_name[0]) {
        uint64_t cands[16] = {0};
        int nc = collect_remote_lib_candidates(map, lib_name, pid, cands, 16);
        for (int ci = 0; ci < nc; ci++) {
            uint64_t r_addr = find_elf_export_in_remote_lib(pid, cands[ci], sym_name);
            if (r_addr != 0 && is_addr_in_code(map, r_addr)) {
                return r_addr;
            }
        }
    }

    /* 2. Fallback via local dlsym + dladdr + exact ELF load_bias translation */
    void *fn = NULL;
    Dl_info info;
    memset(&info, 0, sizeof(info));

    if (lib_name) {
        void *h = dlopen(lib_name, RTLD_LAZY | RTLD_NOLOAD);
        if (!h) h = dlopen(lib_name, RTLD_LAZY);
        if (h) {
            void *cand = dlsym(h, sym_name);
            if (cand && dladdr(cand, &info) != 0 && info.dli_fname && info.dli_fbase &&
                !strstr(path_basename(info.dli_fname), "ramdaemon")) {
                fn = cand;
            }
        }
    }

    if (!fn) {
        void *cand = dlsym(RTLD_DEFAULT, sym_name);
        if (cand && dladdr(cand, &info) != 0 && info.dli_fname && info.dli_fbase &&
            !strstr(path_basename(info.dli_fname), "ramdaemon")) {
            fn = cand;
        }
    }
    if (!fn) return 0;

    char self_path[512] = {0};
    uintptr_t self_base = 0;
    const char *lookup_fname = info.dli_fname;
    if (find_self_path_and_base((uintptr_t)fn, self_path, sizeof(self_path), &self_base) == 0 && self_base != 0) {
        lookup_fname = self_path;
    } else if (find_self_path_and_base((uintptr_t)info.dli_fbase, self_path, sizeof(self_path), &self_base) == 0 && self_base != 0) {
        lookup_fname = self_path;
    }

    uint64_t cands[16] = {0};
    int nc = collect_remote_lib_candidates(map, lookup_fname, pid, cands, 16);
    if (nc == 0 && lookup_fname != info.dli_fname) {
        nc = collect_remote_lib_candidates(map, info.dli_fname, pid, cands, 16);
    }
    if (nc == 0) return 0;

    /* Try direct remote ELF lookup across all resolved candidates first */
    for (int ci = 0; ci < nc; ci++) {
        uint64_t direct_from_rbase = find_elf_export_in_remote_lib(pid, cands[ci], sym_name);
        if (direct_from_rbase != 0 && is_addr_in_code(map, direct_from_rbase)) {
            return direct_from_rbase;
        }
    }
    uint64_t rbase = cands[0];

    uintptr_t local_bias = (uintptr_t)info.dli_fbase;
    if (self_base != 0) {
        const unsigned char *eh_bytes = (const unsigned char *)self_base;
        if (eh_bytes[0] == 0x7f && eh_bytes[1] == 'E' && eh_bytes[2] == 'L' && eh_bytes[3] == 'F') {
#if defined(__aarch64__) || defined(__x86_64__)
            const Elf64_Ehdr *eh = (const Elf64_Ehdr *)self_base;
            const Elf64_Phdr *ph = (const Elf64_Phdr *)(self_base + eh->e_phoff);
#else
            const Elf32_Ehdr *eh = (const Elf32_Ehdr *)self_base;
            const Elf32_Phdr *ph = (const Elf32_Phdr *)(self_base + eh->e_phoff);
#endif
            uint64_t pmask = ~((uint64_t)getpagesize() - 1ULL);
            uint64_t self_min = UINT64_MAX;
            for (int i = 0; i < eh->e_phnum && i < 64; i++) {
                if (ph[i].p_type == PT_LOAD) {
                    uint64_t vp = ph[i].p_vaddr & pmask;
                    if (vp < self_min) self_min = vp;
                }
            }
            if (self_min != UINT64_MAX) {
                local_bias = self_base - (uintptr_t)self_min;
            }
        }
    }

    uint64_t r_min_vaddr = 0;
    if (read_remote_min_vaddr(pid, rbase, &r_min_vaddr) != 0) {
        r_min_vaddr = 0;
    }
    uint64_t r_load_bias = rbase - r_min_vaddr;
    uint64_t vaddr_off = (uint64_t)((uintptr_t)fn - local_bias);
    uint64_t cand_addr = r_load_bias + vaddr_off;
    return is_addr_in_code(map, cand_addr) ? cand_addr : 0;
}

static void collect_caller_candidates(int pid, const MemMap *map, const char *so_path,
                                      uint64_t out_cands[8], int *out_count) {
    uint64_t app_so = 0;
    uint64_t app_apk_elf = 0;
    uint64_t art_so = 0;
    uint64_t runtime_so = 0;
    uint64_t libc_so = 0;

    for (size_t i = 0; i < map->count; i++) {
        const MemRegion *r = &map->regions[i];
        if (!strchr(r->perms, 'r') || !strchr(r->perms, 'x')) continue;
        if (!r->pathname[0]) continue;
        if (strstr(r->pathname, "libclk.so") || strstr(r->pathname, "libtime_sync") || strstr(r->pathname, "libspeedhack")) continue;

        size_t plen = strlen(r->pathname);
        int is_so = (plen >= 3 && strcmp(r->pathname + plen - 3, ".so") == 0) ||
                    strstr(r->pathname, ".so!") != NULL;
        int is_apk = (plen >= 4 && strcmp(r->pathname + plen - 4, ".apk") == 0);
        int in_app_dir = (strncmp(r->pathname, "/data/app/", 10) == 0 ||
                          strncmp(r->pathname, "/data/data/", 11) == 0 ||
                          strncmp(r->pathname, "/data/user/", 11) == 0 ||
                          strncmp(r->pathname, "/mnt/expand/", 12) == 0);

        if (app_so == 0 && is_so && in_app_dir) {
            app_so = (uint64_t)r->start + 4ULL;
        }
        if (app_apk_elf == 0 && is_apk && in_app_dir) {
            unsigned char magic[4] = {0};
            if (remote_read(pid, (uint64_t)r->start, magic, 4) == 0 &&
                magic[0] == 0x7f && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F') {
                app_apk_elf = (uint64_t)r->start + 4ULL;
            }
        }
        if (art_so == 0 && strstr(r->pathname, "/libart.so")) {
            art_so = (uint64_t)r->start + 4ULL;
        }
        if (runtime_so == 0 && strstr(r->pathname, "/libandroid_runtime.so")) {
            runtime_so = (uint64_t)r->start + 4ULL;
        }
        if (libc_so == 0 && strstr(r->pathname, "/libc.so")) {
            libc_so = (uint64_t)r->start + 4ULL;
        }
    }

    int is_system_so = so_path && (
        strncmp(so_path, "/system/", 8) == 0 ||
        strncmp(so_path, "/apex/", 6) == 0 ||
        strncmp(so_path, "/vendor/", 8) == 0 ||
        strncmp(so_path, "/system_ext/", 12) == 0
    );

    int n = 0;
    if (is_system_so) {
        if (libc_so) out_cands[n++] = libc_so;
        if (art_so) out_cands[n++] = art_so;
        if (runtime_so) out_cands[n++] = runtime_so;
        if (app_so) out_cands[n++] = app_so;
        if (app_apk_elf) out_cands[n++] = app_apk_elf;
    } else {
        if (app_so) out_cands[n++] = app_so;
        if (app_apk_elf) out_cands[n++] = app_apk_elf;
        if (libc_so) out_cands[n++] = libc_so;
        if (art_so) out_cands[n++] = art_so;
        if (runtime_so) out_cands[n++] = runtime_so;
    }
    out_cands[n++] = 0ULL; /* g_anonymous_namespace */
    *out_count = n;
}

static int check_target_abi_matches(const MemMap *map, char *errbuf, size_t errsz) {
    int has_linker64 = 0;
    int has_linker32 = 0;
    for (size_t i = 0; i < map->count; i++) {
        const char *p = map->regions[i].pathname;
        if (!p[0]) continue;
        const char *b = path_basename(p);
        if (strcmp(b, "linker64") == 0 || strcmp(b, "app_process64") == 0) has_linker64 = 1;
        else if (strcmp(b, "linker") == 0 || strcmp(b, "app_process32") == 0) has_linker32 = 1;
    }
    if (sizeof(void *) == 8 && has_linker32 && !has_linker64) {
        snprintf(errbuf, errsz,
                 "App muc tieu la 32-bit, khong khop engine 64-bit — hay dung Gan o nho TimeScale");
        return -1;
    }
    if (sizeof(void *) == 4 && has_linker64 && !has_linker32) {
        snprintf(errbuf, errsz,
                 "App muc tieu la 64-bit, khong khop engine 32-bit — hay dung Gan o nho TimeScale");
        return -1;
    }
    return 0;
}

int ptrace_inject_so(int pid, const char *so_path, const char *init_sym,
                     char *errbuf, size_t errsz) {
    if (pid <= 1 || !so_path || !so_path[0]) {
        snprintf(errbuf, errsz, "Tham so inject khong hop le");
        return -1;
    }
    if (access(so_path, R_OK) != 0) {
        snprintf(errbuf, errsz, "Khong doc duoc thu vien %s", so_path);
        return -1;
    }

    MemMap map;
    if (mem_map_load_named(pid, &map) != 0) {
        snprintf(errbuf, errsz, "Khong doc duoc vung nho PID %d", pid);
        return -1;
    }
    if (check_target_abi_matches(&map, errbuf, errsz) != 0) {
        mem_map_free(&map);
        return -1;
    }

    if (ptrace_attach_wait(pid, errbuf, errsz) != 0) {
        mem_map_free(&map);
        return -1;
    }

    uint64_t r_mmap          = resolve_remote_symbol_in_lib(pid, &map, "libc.so", "mmap");
    uint64_t r_munmap        = resolve_remote_symbol_in_lib(pid, &map, "libc.so", "munmap");
    uint64_t r_loader_dlopen = resolve_remote_symbol_in_lib(pid, &map, "libdl.so", "__loader_dlopen");
    if (r_loader_dlopen == 0) {
        r_loader_dlopen = resolve_remote_symbol_in_lib(pid, &map, "ld-android.so", "__loader_dlopen");
    }
    uint64_t r_dlopen        = resolve_remote_symbol_in_lib(pid, &map, "libdl.so", "dlopen");
    uint64_t r_loader_dlsym  = resolve_remote_symbol_in_lib(pid, &map, "libdl.so", "__loader_dlsym");
    if (r_loader_dlsym == 0) {
        r_loader_dlsym = resolve_remote_symbol_in_lib(pid, &map, "ld-android.so", "__loader_dlsym");
    }
    uint64_t r_dlsym         = resolve_remote_symbol_in_lib(pid, &map, "libdl.so", "dlsym");
    uint64_t r_dlerror       = resolve_remote_symbol_in_lib(pid, &map, "libdl.so", "dlerror");

    uint64_t caller_cands[8] = {0};
    int caller_count = 0;
    collect_caller_candidates(pid, &map, so_path, caller_cands, &caller_count);

    if (r_mmap == 0 || r_munmap == 0 || (r_loader_dlopen == 0 && r_dlopen == 0) ||
        (r_loader_dlsym == 0 && r_dlsym == 0)) {
        uint64_t b_libc = find_remote_lib_base(&map, "libc.so", pid);
        uint64_t b_libdl = find_remote_lib_base(&map, "libdl.so", pid);
        uint64_t b_ld = find_remote_lib_base(&map, "ld-android.so", pid);
        mem_map_free(&map);
        ptrace(PTRACE_DETACH, (pid_t)pid, NULL, NULL);
        snprintf(errbuf, errsz,
                 "Khong tim duoc symbol he thong trong PID %d (mmap=0x%" PRIx64 ", munmap=0x%" PRIx64
                 ", ldlopen=0x%" PRIx64 ", dlopen=0x%" PRIx64 ", ldlsym=0x%" PRIx64 ", dlsym=0x%" PRIx64
                 ", libc=0x%" PRIx64 ", libdl=0x%" PRIx64 ", ld=0x%" PRIx64 ")",
                 pid, r_mmap, r_munmap, r_loader_dlopen, r_dlopen, r_loader_dlsym, r_dlsym,
                 b_libc, b_libdl, b_ld);
        return -1;
    }
    mem_map_free(&map);

    int rc = -1;
    uint64_t scratch = 0;
    const uint64_t scratch_sz = 131072ULL;

    uint64_t mmap_args[6] = {
        0ULL,
        scratch_sz,
        (uint64_t)(PROT_READ | PROT_WRITE),
        (uint64_t)(MAP_PRIVATE | MAP_ANONYMOUS),
        (uint64_t)(int64_t)-1,
        0ULL
    };
    if (ptrace_remote_call(pid, "mmap", r_mmap, mmap_args, 6, 0ULL, 0ULL, &scratch, errbuf, errsz) != 0) {
        goto detach;
    }
    if (scratch == 0 || scratch == (uint64_t)(int64_t)-1) {
        snprintf(errbuf, errsz, "mmap trong PID %d that bai", pid);
        scratch = 0;
        goto detach;
    }

    const uint64_t scs_buf = scratch + 0x2000ULL;
    const uint64_t stack_buf = scratch + (scratch_sz - 16ULL);

    size_t path_len = strlen(so_path) + 1;
    if (path_len > 2048 || remote_write(pid, scratch, so_path, path_len) != 0) {
        snprintf(errbuf, errsz, "Khong ghi duoc duong dan .so vao RAM PID %d", pid);
        goto cleanup_unmap;
    }

    uint64_t handle = 0;
    uint64_t used_caller = caller_cands[0];
    if (r_loader_dlopen != 0) {
        for (int ci = 0; ci < caller_count && handle == 0; ci++) {
            uint64_t dl_args[3] = { scratch, (uint64_t)RTLD_NOW, caller_cands[ci] };
            if (ptrace_remote_call(pid, "__loader_dlopen", r_loader_dlopen, dl_args, 3,
                                   scs_buf, stack_buf, &handle, errbuf, errsz) != 0) {
                goto cleanup_unmap;
            }
            if (handle != 0) used_caller = caller_cands[ci];
        }
    }
    if (handle == 0 && r_dlopen != 0) {
        uint64_t dl_args[2] = { scratch, (uint64_t)RTLD_NOW };
        if (ptrace_remote_call(pid, "dlopen", r_dlopen, dl_args, 2,
                               scs_buf, stack_buf, &handle, errbuf, errsz) != 0) {
            goto cleanup_unmap;
        }
    }

    if (handle == 0) {
        char dl_msg[256] = {0};
        if (r_dlerror != 0) {
            uint64_t err_ptr = 0;
            if (ptrace_remote_call(pid, "dlerror", r_dlerror, NULL, 0,
                                   scs_buf, stack_buf, &err_ptr, errbuf, errsz) == 0 && err_ptr != 0) {
                (void)remote_read(pid, err_ptr, dl_msg, sizeof(dl_msg) - 1);
                dl_msg[sizeof(dl_msg) - 1] = '\0';
            }
        }
        snprintf(errbuf, errsz, "dlopen(%s) trong PID %d that bai%s%s",
                 so_path, pid, dl_msg[0] ? ": " : "", dl_msg);
        goto cleanup_unmap;
    }

    if (init_sym && init_sym[0]) {
        size_t slen = strlen(init_sym) + 1;
        if (slen > 512 || remote_write(pid, scratch, init_sym, slen) != 0) {
            snprintf(errbuf, errsz, "Khong ghi duoc ten symbol %s", init_sym);
            goto cleanup_unmap;
        }
        uint64_t init_fn = 0;
        if (r_loader_dlsym != 0) {
            uint64_t ds_args[3] = { handle, scratch, used_caller };
            if (ptrace_remote_call(pid, "__loader_dlsym", r_loader_dlsym, ds_args, 3,
                                   scs_buf, stack_buf, &init_fn, errbuf, errsz) != 0) {
                goto cleanup_unmap;
            }
        }
        if (init_fn == 0 && r_dlsym != 0) {
            uint64_t ds_args[2] = { handle, scratch };
            if (ptrace_remote_call(pid, "dlsym", r_dlsym, ds_args, 2,
                                   scs_buf, stack_buf, &init_fn, errbuf, errsz) != 0) {
                goto cleanup_unmap;
            }
        }
        if (init_fn == 0) {
            snprintf(errbuf, errsz, "Khong tim thay symbol %s trong %s", init_sym, so_path);
            goto cleanup_unmap;
        }
        uint64_t init_ret = 0;
        if (ptrace_remote_call(pid, init_sym, init_fn, NULL, 0,
                               scs_buf, stack_buf, &init_ret, errbuf, errsz) != 0) {
            goto cleanup_unmap;
        }
    }

    rc = 0;

cleanup_unmap:
    if (scratch != 0) {
        char dummy_err[64];
        uint64_t unmap_args[2] = { scratch, scratch_sz };
        (void)ptrace_remote_call(pid, "munmap", r_munmap, unmap_args, 2, 0ULL, 0ULL,
                                 NULL, dummy_err, sizeof(dummy_err));
    }
detach:
    ptrace(PTRACE_DETACH, (pid_t)pid, NULL, NULL);
    return rc;
}

static uint32_t elf_gnu_hash(const char *s) {
    uint32_t h = 5381u;
    for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
        h = (h << 5) + h + *p;
    }
    return h;
}

static int read_remote_min_vaddr(int pid, uint64_t base, uint64_t *out_min_vaddr) {
    if (base == 0 || !out_min_vaddr) return -1;
#if defined(__aarch64__) || defined(__x86_64__)
    typedef Elf64_Ehdr Ehdr;
    typedef Elf64_Phdr Phdr;
#else
    typedef Elf32_Ehdr Ehdr;
    typedef Elf32_Phdr Phdr;
#endif
    Ehdr eh;
    if (remote_read(pid, base, &eh, sizeof(eh)) != 0) return -1;
    if (memcmp(eh.e_ident, ELFMAG, SELFMAG) != 0 || eh.e_phnum == 0 || eh.e_phnum > 64) return -1;
    Phdr *phdrs = calloc(eh.e_phnum, sizeof(Phdr));
    if (!phdrs) return -1;
    if (remote_read(pid, base + eh.e_phoff, phdrs, (size_t)eh.e_phnum * sizeof(Phdr)) != 0) {
        free(phdrs);
        return -1;
    }
    uint64_t page_mask = ~((uint64_t)getpagesize() - 1ULL);
    uint64_t min_vaddr = UINT64_MAX;
    for (int i = 0; i < eh.e_phnum; i++) {
        if (phdrs[i].p_type == PT_LOAD) {
            uint64_t vp = phdrs[i].p_vaddr & page_mask;
            if (vp < min_vaddr) min_vaddr = vp;
        }
    }
    free(phdrs);
    if (min_vaddr == UINT64_MAX) return -1;
    *out_min_vaddr = min_vaddr;
    return 0;
}

static uint64_t find_elf_export_in_remote_lib(int pid, uint64_t base, const char *sym_name) {
    if (base == 0 || !sym_name || !sym_name[0]) return 0;

#if defined(__aarch64__) || defined(__x86_64__)
    typedef Elf64_Ehdr Ehdr;
    typedef Elf64_Phdr Phdr;
    typedef Elf64_Dyn  Dyn;
    typedef Elf64_Sym  Sym;
#else
    typedef Elf32_Ehdr Ehdr;
    typedef Elf32_Phdr Phdr;
    typedef Elf32_Dyn  Dyn;
    typedef Elf32_Sym  Sym;
#endif

    Ehdr eh;
    if (remote_read(pid, base, &eh, sizeof(eh)) != 0) return 0;
    if (memcmp(eh.e_ident, ELFMAG, SELFMAG) != 0 || eh.e_phnum == 0 || eh.e_phnum > 64) return 0;

    Phdr *phdrs = calloc(eh.e_phnum, sizeof(Phdr));
    if (!phdrs) return 0;
    if (remote_read(pid, base + eh.e_phoff, phdrs, (size_t)eh.e_phnum * sizeof(Phdr)) != 0) {
        free(phdrs);
        return 0;
    }

    uint64_t page_mask = ~((uint64_t)getpagesize() - 1ULL);
    uint64_t min_vaddr = UINT64_MAX;
    uint64_t dyn_vaddr = 0;
    uint64_t dyn_sz = 0;
    for (int i = 0; i < eh.e_phnum; i++) {
        if (phdrs[i].p_type == PT_LOAD) {
            uint64_t vp = phdrs[i].p_vaddr & page_mask;
            if (vp < min_vaddr) min_vaddr = vp;
        } else if (phdrs[i].p_type == PT_DYNAMIC) {
            dyn_vaddr = phdrs[i].p_vaddr;
            dyn_sz = phdrs[i].p_memsz;
        }
    }
    free(phdrs);
    if (min_vaddr == UINT64_MAX || dyn_vaddr == 0 || dyn_sz == 0 || dyn_sz > 65536) return 0;

    uint64_t load_bias = base - min_vaddr;
    size_t ndyn = (size_t)(dyn_sz / sizeof(Dyn));
    Dyn *dyns = calloc(ndyn, sizeof(Dyn));
    if (!dyns) return 0;
    if (remote_read(pid, load_bias + dyn_vaddr, dyns, ndyn * sizeof(Dyn)) != 0) {
        free(dyns);
        return 0;
    }

    uint64_t strtab = 0, symtab = 0, strsz = 0;
    uint64_t hash_addr = 0, gnu_hash_addr = 0;
    for (size_t i = 0; i < ndyn; i++) {
        if (dyns[i].d_tag == DT_NULL) break;
        switch (dyns[i].d_tag) {
            case DT_STRTAB:   strtab = dyns[i].d_un.d_ptr; break;
            case DT_SYMTAB:   symtab = dyns[i].d_un.d_ptr; break;
            case DT_STRSZ:    strsz = dyns[i].d_un.d_val; break;
            case DT_HASH:     hash_addr = dyns[i].d_un.d_ptr; break;
            case DT_GNU_HASH: gnu_hash_addr = dyns[i].d_un.d_ptr; break;
            default: break;
        }
    }
    free(dyns);
    if (strtab == 0 || symtab == 0 || strsz == 0 || strsz > 2097152) return 0;

    if (strtab < base) strtab += load_bias;
    if (symtab < base) symtab += load_bias;
    if (hash_addr && hash_addr < base) hash_addr += load_bias;
    if (gnu_hash_addr && gnu_hash_addr < base) gnu_hash_addr += load_bias;

    char *strs = malloc((size_t)strsz + 1);
    if (!strs) return 0;
    if (remote_read(pid, strtab, strs, (size_t)strsz) != 0) {
        free(strs);
        return 0;
    }
    strs[strsz] = '\0';

    /* Fast O(1) DT_GNU_HASH lookup when available (handles libc.so and modern NDK libs) */
    if (gnu_hash_addr) {
        uint32_t gh[4] = {0, 0, 0, 0};
        if (remote_read(pid, gnu_hash_addr, gh, sizeof(gh)) == 0 &&
            gh[0] > 0 && gh[0] <= 65536 && gh[2] > 0 && gh[2] <= 65536) {
            uint32_t nbuckets = gh[0];
            uint32_t symoffset = gh[1];
            uint32_t bloom_size = gh[2];
            size_t bloom_word_sz = sizeof(uintptr_t);
            uint64_t buckets_addr = gnu_hash_addr + 16ULL + (uint64_t)bloom_size * bloom_word_sz;
            uint64_t chains_addr = buckets_addr + (uint64_t)nbuckets * 4ULL;

            uint32_t target_h = elf_gnu_hash(sym_name);
            uint32_t bucket_val = 0;
            if (remote_read(pid, buckets_addr + (uint64_t)(target_h % nbuckets) * 4ULL,
                            &bucket_val, sizeof(bucket_val)) == 0 &&
                bucket_val >= symoffset) {
                uint32_t idx = bucket_val;
                for (uint32_t guard = 0; guard < 1024; guard++, idx++) {
                    uint32_t chain_h = 0;
                    if (remote_read(pid, chains_addr + (uint64_t)(idx - symoffset) * 4ULL,
                                    &chain_h, sizeof(chain_h)) != 0) {
                        break;
                    }
                    if (((chain_h ^ target_h) & ~1u) == 0) {
                        Sym s;
                        if (remote_read(pid, symtab + (uint64_t)idx * sizeof(Sym), &s, sizeof(Sym)) == 0 &&
                            s.st_shndx != SHN_UNDEF && s.st_name < strsz && s.st_value != 0 &&
                            strcmp(strs + s.st_name, sym_name) == 0) {
                            free(strs);
                            return load_bias + (uint64_t)s.st_value;
                        }
                    }
                    if (chain_h & 1u) break;
                }
            }
        }
    }

    size_t nsyms = 1024;
    if (hash_addr) {
        uint32_t hdr[2] = {0, 0};
        if (remote_read(pid, hash_addr, hdr, sizeof(hdr)) == 0 && hdr[1] > 0 && hdr[1] <= 65536) {
            nsyms = hdr[1];
        }
    } else if (symtab < strtab) {
        size_t max_from_gap = (size_t)((strtab - symtab) / sizeof(Sym));
        if (max_from_gap > 0 && max_from_gap <= 65536) {
            nsyms = max_from_gap;
        }
    }

    uint64_t found = 0;
    for (size_t i = 0; i < nsyms; i++) {
        Sym s;
        if (remote_read(pid, symtab + i * sizeof(Sym), &s, sizeof(Sym)) != 0) break;
        if (s.st_name >= strsz) {
            if (i > 64) break;
            continue;
        }
        if (s.st_shndx != SHN_UNDEF && s.st_value != 0 && strcmp(strs + s.st_name, sym_name) == 0) {
            found = load_bias + (uint64_t)s.st_value;
            break;
        }
    }

    free(strs);
    return found;
}

static uint64_t find_loaded_lib_base_by_substr(int pid, const char *so_substr) {
    MemMap map;
    if (mem_map_load_named(pid, &map) != 0) return 0;
    uint64_t off0_exec = 0, any_exec = 0;
    uint64_t off0_noexec = 0, any_noexec = 0;
    for (size_t i = 0; i < map.count; i++) {
        const MemRegion *r = &map.regions[i];
        if (!strchr(r->perms, 'r')) continue;
        if (strstr(r->pathname, so_substr)) {
            uint64_t st = (uint64_t)r->start;
            if (!is_remote_elf_header(pid, st)) continue;
            if (has_nearby_exec_segment(&map, i)) {
                if (r->offset == 0 && (off0_exec == 0 || st < off0_exec)) off0_exec = st;
                if (any_exec == 0 || st < any_exec) any_exec = st;
            } else {
                if (r->offset == 0 && (off0_noexec == 0 || st < off0_noexec)) off0_noexec = st;
                if (any_noexec == 0 || st < any_noexec) any_noexec = st;
            }
        }
    }
    mem_map_free(&map);
    if (off0_exec) return off0_exec;
    if (any_exec) return any_exec;
    return off0_noexec ? off0_noexec : any_noexec;
}

int ptrace_call_loaded_sym(int pid, const char *so_substr, const char *sym_name,
                           char *errbuf, size_t errsz) {
    if (pid <= 1 || !so_substr || !sym_name) {
        snprintf(errbuf, errsz, "Tham so ptrace_call_loaded_sym khong hop le");
        return -1;
    }
    uint64_t lib_base = find_loaded_lib_base_by_substr(pid, so_substr);
    if (lib_base == 0) {
        snprintf(errbuf, errsz, "Thu vien %s chua duoc nap trong PID %d", so_substr, pid);
        return -1;
    }

    uint64_t fn_addr = find_elf_export_in_remote_lib(pid, lib_base, sym_name);
    if (fn_addr == 0) {
        snprintf(errbuf, errsz, "Khong tim thay symbol %s trong %s", sym_name, so_substr);
        return -1;
    }

    uint64_t scs_buf = find_elf_export_in_remote_lib(pid, lib_base, "g_time_sync_call_scs");
    if (scs_buf == 0) {
        scs_buf = find_elf_export_in_remote_lib(pid, lib_base, "g_ramdaemon_call_scs");
    }
    uint64_t stack_base = find_elf_export_in_remote_lib(pid, lib_base, "g_time_sync_call_stack");
    if (stack_base == 0) {
        stack_base = find_elf_export_in_remote_lib(pid, lib_base, "g_ramdaemon_call_stack");
    }
    uint64_t stack_buf = stack_base ? (stack_base + 4096ULL * sizeof(uint64_t) - 16ULL) : 0ULL;

    if (ptrace_attach_wait(pid, errbuf, errsz) != 0) {
        return -1;
    }
    uint64_t ret = 0;
    int rc = ptrace_remote_call(pid, sym_name, fn_addr, NULL, 0, scs_buf, stack_buf, &ret, errbuf, errsz);
    ptrace(PTRACE_DETACH, (pid_t)pid, NULL, NULL);
    return rc;
}

int ptrace_resolve_export(int pid, const char *so_substr, const char *sym_name, uint64_t *out_addr) {
    *out_addr = 0;
    uint64_t lib_base = find_loaded_lib_base_by_substr(pid, so_substr);
    if (lib_base == 0) return -1;
    *out_addr = find_elf_export_in_remote_lib(pid, lib_base, sym_name);
    return *out_addr ? 0 : -1;
}

