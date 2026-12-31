#define _POSIX_C_SOURCE 200809L
#include "watch.h"
#include "freeze.h"
#include "mem_pvm.h"
#include <fcntl.h>
#include <inttypes.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define WATCH_MAX 64
#define WATCH_LIST_BYTES 8192
#define WATCH_OUT_BYTES 16384
#define WATCH_TICK_NS (5L * 1000 * 1000)
#define WATCH_RELOAD_TICKS 20

typedef struct {
    uint64_t addr;
    ValueType type;
    int has_value;
    unsigned char raw[16];
    char cur[64];
    char prev[64];
} WatchSlot;

static void list_path(int pid, char *out, size_t sz) {
    snprintf(out, sz, ".sys_sync_watch_%d.list", pid);
}

static void pid_path(int pid, char *out, size_t sz) {
    snprintf(out, sz, ".sys_sync_watch_%d.pid", pid);
}

static void out_path(int pid, char *out, size_t sz) {
    snprintf(out, sz, ".sys_sync_watchval_%d", pid);
}

static int read_file(const char *path, char *buf, size_t sz) {
    buf[0] = '\0';
    FILE *f = fopen(path, "r");
    if (!f) return -1;
    size_t n = fread(buf, 1, sz - 1, f);
    buf[n] = '\0';
    fclose(f);
    return 0;
}

// Ghi file tam roi rename() de app doc khong bao gio thay noi dung do dang.
static int write_atomic(const char *path, const char *data) {
    char tmp[256];
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    FILE *f = fopen(tmp, "w");
    if (!f) return -1;
    fputs(data, f);
    fclose(f);
    chmod(tmp, 0644);
    return rename(tmp, path);
}

static void format_value(ValueType t, const unsigned char *raw, char *out, size_t outsz) {
    char *p = NULL;
    size_t len = 0;
    FILE *f = open_memstream(&p, &len);
    if (!f) { out[0] = '\0'; return; }
    print_value(f, t, raw);
    fclose(f);
    snprintf(out, outsz, "%s", p);
    free(p);
}

static int line_present(const char *buf, const char *line) {
    size_t n = strlen(line);
    const char *p = buf;
    while (*p) {
        if (strncmp(p, line, n) == 0) return 1;
        const char *nl = strchr(p, '\n');
        if (!nl) break;
        p = nl + 1;
    }
    return 0;
}

static size_t count_lines(const char *buf) {
    size_t c = 0;
    for (const char *p = buf; *p; p++) if (*p == '\n') c++;
    return c;
}

// Danh sach dang: "<hex_addr> <TYPE>\n" moi dong.
static size_t parse_list(const char *buf, WatchSlot *slots) {
    size_t n = 0;
    const char *p = buf;
    while (*p && n < WATCH_MAX) {
        char addr_s[32], type_s[32];
        int matched = sscanf(p, "%31s %31s", addr_s, type_s);
        if (matched == 2) {
            ValueType vt;
            if (parse_type(type_s, &vt) == 0) {
                WatchSlot *s = &slots[n++];
                s->addr = strtoull(addr_s, NULL, 16);
                s->type = vt;
                s->has_value = 0;
                s->cur[0] = s->prev[0] = '\0';
            }
        }
        const char *nl = strchr(p, '\n');
        if (!nl) break;
        p = nl + 1;
    }
    return n;
}

static void sleep_ns(long ns) {
    struct timespec ts = { 0, ns };
    nanosleep(&ts, NULL);
}

static void watcher_loop(int pid) {
    char lp[128], op[128];
    list_path(pid, lp, sizeof(lp));
    out_path(pid, op, sizeof(op));

    static WatchSlot slots[WATCH_MAX];
    size_t n = 0;
    char last_list[WATCH_LIST_BYTES] = "";
    int tick = 0;

    while (1) {
        if (tick % WATCH_RELOAD_TICKS == 0) {
            char proc_alive[32];
            snprintf(proc_alive, sizeof(proc_alive), "/proc/%d", pid);
            if (access(proc_alive, F_OK) != 0) break;

            char buf[WATCH_LIST_BYTES];
            read_file(lp, buf, sizeof(buf));
            if (strcmp(buf, last_list) != 0) {
                memcpy(last_list, buf, sizeof(last_list));
                n = parse_list(buf, slots);
            }
        }
        tick++;

        int dirty = 0;
        if (n > 0) {
            uint64_t addrs[WATCH_MAX];
            size_t lens[WATCH_MAX];
            unsigned char raw16[WATCH_MAX * 16];
            int ok[WATCH_MAX];

            for (size_t i = 0; i < n; i++) {
                addrs[i] = slots[i].addr;
                size_t vsz = value_type_size(slots[i].type);
                lens[i] = vsz <= 16 ? vsz : 16;
            }
            if (mem_batch_read_mixed((pid_t)pid, -1, addrs, lens, raw16, ok, n) == 0) {
                for (size_t i = 0; i < n; i++) {
                    if (!ok[i]) continue;
                    WatchSlot *s = &slots[i];
                    size_t vsz = lens[i];
                    const unsigned char *raw = raw16 + i * 16;

                    if (!s->has_value) {
                        memcpy(s->raw, raw, vsz);
                        format_value(s->type, raw, s->cur, sizeof(s->cur));
                        s->has_value = 1;
                        dirty = 1;
                        continue;
                    }
                    if (memcmp(s->raw, raw, vsz) != 0) {
                        memcpy(s->raw, raw, vsz);
                        memcpy(s->prev, s->cur, sizeof(s->prev));
                        format_value(s->type, raw, s->cur, sizeof(s->cur));
                        dirty = 1;
                    }
                }
            }
        }

        if (dirty) {
            static char out[WATCH_OUT_BYTES];
            size_t off = 0;
            out[0] = '\0';
            for (size_t i = 0; i < n; i++) {
                if (!slots[i].has_value) continue;
                int w = snprintf(out + off, sizeof(out) - off, "0x%" PRIx64 "\t%s\t%s\n",
                                 slots[i].addr, slots[i].cur, slots[i].prev);
                if (w < 0 || (size_t)w >= sizeof(out) - off) break;
                off += (size_t)w;
            }
            write_atomic(op, out);
        }

        sleep_ns(WATCH_TICK_NS);
    }

    remove(op);
}

static int watcher_running(int pid, int *out_pid) {
    char pp[128];
    pid_path(pid, pp, sizeof(pp));
    FILE *f = fopen(pp, "r");
    if (!f) return 0;
    int daemon_pid = 0;
    int ok = (fscanf(f, "%d", &daemon_pid) == 1);
    fclose(f);
    if (!ok || kill(daemon_pid, 0) != 0) return 0;
    if (out_pid) *out_pid = daemon_pid;
    return 1;
}

static void watch_start(int pid) {
    if (watcher_running(pid, NULL)) return;

    // Double-fork nhu freeze: tien trinh nen khong con gan voi daemon chinh.
    pid_t p1 = fork();
    if (p1 < 0) return;
    if (p1 > 0) {
        int status;
        waitpid(p1, &status, 0);
        return;
    }

    if (setsid() < 0) _exit(1);
    pid_t p2 = fork();
    if (p2 < 0) _exit(1);
    if (p2 > 0) _exit(0);

    char pp[128];
    pid_path(pid, pp, sizeof(pp));
    FILE *f = fopen(pp, "w");
    if (f) { fprintf(f, "%d\n", (int)getpid()); fclose(f); }

    close_extra_fds();
    watcher_loop(pid);
    remove(pp);
    _exit(0);
}

int watch_add(int pid, ValueType type, uint64_t addr) {
    if (!kpm_is_available()) return -1;
    char lp[128];
    list_path(pid, lp, sizeof(lp));

    static char buf[WATCH_LIST_BYTES];
    read_file(lp, buf, sizeof(buf));

    char line[96];
    snprintf(line, sizeof(line), "%" PRIx64 " %s\n", addr, value_type_name(type));
    if (line_present(buf, line)) {
        watch_start(pid);
        return 0;
    }
    if (count_lines(buf) >= WATCH_MAX) return -1;
    if (strlen(buf) + strlen(line) >= sizeof(buf)) return -1;
    strcat(buf, line);

    if (write_atomic(lp, buf) != 0) return -1;
    watch_start(pid);
    return 0;
}

int watch_stop(int pid) {
    int daemon_pid = 0;
    if (watcher_running(pid, &daemon_pid)) kill(daemon_pid, SIGTERM);

    char path[128];
    pid_path(pid, path, sizeof(path));
    remove(path);
    list_path(pid, path, sizeof(path));
    remove(path);
    out_path(pid, path, sizeof(path));
    remove(path);
    return 0;
}
