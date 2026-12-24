#include "proc_list.h"
#include <ctype.h>
#include <dirent.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static int read_proc_status_alive_rss(int pid, long *rss_kb_out) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;

    char buf[4096];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return -1;
    buf[n] = '\0';

    long rss_kb = 0;
    int alive = 1;
    char *p = buf;
    while (p && *p) {
        char *eol = strchr(p, '\n');
        if (eol) *eol = '\0';

        if (strncmp(p, "State:", 6) == 0) {
            const char *s = p + 6;
            while (*s == ' ' || *s == '\t') s++;
            if (*s == 'Z' || *s == 'X' || *s == 'x') {
                alive = 0;
                break;
            }
        } else if (strncmp(p, "VmRSS:", 6) == 0) {
            const char *s = p + 6;
            while (*s == ' ' || *s == '\t') s++;
            long v = strtol(s, NULL, 10);
            if (v > 0) rss_kb = v;
        }

        if (!eol) break;
        p = eol + 1;
    }

    if (!alive) return -1;
    if (rss_kb_out) *rss_kb_out = rss_kb;
    return 0;
}

static int read_proc_cmdline(int pid, char *out, size_t out_sz) {
    if (!out || out_sz < 2) return -1;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;

    ssize_t n = read(fd, out, out_sz - 1);
    close(fd);
    if (n <= 0) return -1;
    out[n] = '\0';

    // cmdline phan cach boi NUL; cat khoang trang dau/cuoi token dau tien
    size_t len = strlen(out);
    size_t start = 0;
    while (start < len && (out[start] == ' ' || out[start] == '\t' ||
                           out[start] == '\r' || out[start] == '\n')) {
        start++;
    }
    if (start > 0) {
        len -= start;
        memmove(out, out + start, len + 1);
    }
    while (len > 0 && (out[len - 1] == ' ' || out[len - 1] == '\t' ||
                       out[len - 1] == '\r' || out[len - 1] == '\n')) {
        out[--len] = '\0';
    }
    return len > 0 ? 0 : -1;
}

static int is_better_candidate(int pid, long rss_kb, int best_pid, long best_rss) {
    if (best_pid < 0) return 1;
    if (rss_kb != best_rss) return rss_kb > best_rss;
    return pid > best_pid;
}

int find_pid_by_name(const char *name) {
    if (!name || !name[0]) return -1;
    size_t name_len = strlen(name);
    int self_pid = (int)getpid();

    DIR *d = opendir("/proc");
    if (!d) return -1;

    struct dirent *ent;
    int exact_pid = -1;
    long exact_rss = -1;
    int arg_pid = -1;
    long arg_rss = -1;
    int sub_pid = -1;
    long sub_rss = -1;

    while ((ent = readdir(d)) != NULL) {
        if (!isdigit((unsigned char)ent->d_name[0])) continue;
        int pid = atoi(ent->d_name);
        if (pid <= 1 || pid == self_pid) continue;

        char cmdline[512];
        if (read_proc_cmdline(pid, cmdline, sizeof(cmdline)) != 0) continue;

        size_t len = strlen(cmdline);
        int tier = 0;
        if (strcmp(cmdline, name) == 0) {
            tier = 1;
        } else if (len > name_len && strncmp(cmdline, name, name_len) == 0 &&
                   (cmdline[name_len] == ' ' || cmdline[name_len] == '/')) {
            tier = 2;
        } else if (len > name_len && strncmp(cmdline, name, name_len) == 0 &&
                   (cmdline[name_len] == ':' || cmdline[name_len] == '.')) {
            tier = 3;
        }
        if (tier == 0) continue;

        long rss_kb = 0;
        if (read_proc_status_alive_rss(pid, &rss_kb) != 0) continue;

        if (tier == 1) {
            if (is_better_candidate(pid, rss_kb, exact_pid, exact_rss)) {
                exact_pid = pid;
                exact_rss = rss_kb;
            }
        } else if (tier == 2) {
            if (is_better_candidate(pid, rss_kb, arg_pid, arg_rss)) {
                arg_pid = pid;
                arg_rss = rss_kb;
            }
        } else {
            if (is_better_candidate(pid, rss_kb, sub_pid, sub_rss)) {
                sub_pid = pid;
                sub_rss = rss_kb;
            }
        }
    }
    closedir(d);

    if (exact_pid >= 0) return exact_pid;
    if (arg_pid >= 0) return arg_pid;
    return sub_pid;
}

void print_process_list(void) {
    DIR *d = opendir("/proc");
    if (!d) return;

    int self_pid = (int)getpid();
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        if (!isdigit((unsigned char)ent->d_name[0])) continue;
        int pid = atoi(ent->d_name);
        if (pid <= 1 || pid == self_pid) continue;

        char cmdline[512];
        if (read_proc_cmdline(pid, cmdline, sizeof(cmdline)) != 0) continue;
        if (cmdline[0] == '[') continue;

        long rss_kb = 0;
        if (read_proc_status_alive_rss(pid, &rss_kb) != 0) continue;

        for (char *c = cmdline; *c; c++) {
            if (*c == '\t' || *c == '\n' || *c == '\r') *c = ' ';
        }
        printf("%d\t%ld\t%s\n", pid, rss_kb, cmdline);
    }
    closedir(d);
}
