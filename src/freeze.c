#define _POSIX_C_SOURCE 200809L
#include "freeze.h"
#include "mem_pvm.h"
#include <ctype.h>
#include <dirent.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <signal.h>
#include <sys/wait.h>
#include <time.h>

void close_extra_fds(void) {
    int devnull = open("/dev/null", O_RDWR);
    if (devnull >= 0) {
        dup2(devnull, STDIN_FILENO);
        dup2(devnull, STDOUT_FILENO);
        dup2(devnull, STDERR_FILENO);
        if (devnull > STDERR_FILENO) close(devnull);
    }
    DIR *d = opendir("/proc/self/fd");
    if (d) {
        int dfd = dirfd(d);
        int to_close[1024];
        int n = 0;
        struct dirent *ent;
        while ((ent = readdir(d)) != NULL) {
            if (!isdigit((unsigned char)ent->d_name[0])) continue;
            int fd = atoi(ent->d_name);
            if (fd > STDERR_FILENO && fd != dfd && n < 1024) {
                to_close[n++] = fd;
            }
        }
        closedir(d);
        for (int i = 0; i < n; i++) {
            close(to_close[i]);
        }
    } else {
        for (int fd = 3; fd < 1024; fd++) close(fd);
    }
}

#define FREEZE_MAGIC 0x465A4C53u // "FZLS"
#define TICK_MS 50                // 50ms/lan ghi
#define RELOAD_EVERY_N_TICKS 20   // ~1s/lan doc lai danh sach tu dia

static void sleep_ms(long ms) {
    struct timespec ts;
    ts.tv_sec = ms / 1000;
    ts.tv_nsec = (ms % 1000) * 1000000L;
    nanosleep(&ts, NULL);
}

int freeze_list_load(const char *path, FreezeList *out) {
    out->items = NULL;
    out->count = 0;
    out->capacity = 0;

    FILE *f = fopen(path, "rb");
    if (!f) return -1;

    uint32_t magic;
    if (fread(&magic, sizeof(magic), 1, f) != 1 || magic != FREEZE_MAGIC) { fclose(f); return -1; }

    size_t count;
    if (fread(&count, sizeof(count), 1, f) != 1) { fclose(f); return -1; }

    if (count > 0) {
        out->items = malloc(sizeof(FreezeEntry) * count);
        if (!out->items || fread(out->items, sizeof(FreezeEntry), count, f) != count) {
            fclose(f);
            free(out->items);
            out->items = NULL;
            return -1;
        }
    }
    out->count = out->capacity = count;
    fclose(f);
    return 0;
}

int freeze_list_save(const FreezeList *list, const char *path) {
    // Ghi ra file tam roi rename() -- rename() la atomic tren cung 1
    // filesystem, tranh vong lap freeze (dang doc file nay moi ~1s) doc
    // phai file dang ghi do dang.
    char tmp[220];
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);

    FILE *f = fopen(tmp, "wb");
    if (!f) return -1;
    uint32_t magic = FREEZE_MAGIC;
    fwrite(&magic, sizeof(magic), 1, f);
    fwrite(&list->count, sizeof(list->count), 1, f);
    fwrite(list->items, sizeof(FreezeEntry), list->count, f);
    fclose(f);

    rename(tmp, path);
    return 0;
}

void freeze_list_free(FreezeList *list) {
    free(list->items);
    list->items = NULL;
    list->count = list->capacity = 0;
}

int freeze_list_add(FreezeList *list, uint64_t addr, ValueType type, const unsigned char *value) {
    size_t sz = value_type_size(type);
    if (sz > sizeof(list->items[0].value)) sz = sizeof(list->items[0].value);
    for (size_t i = 0; i < list->count; i++) {
        if (list->items[i].addr == addr && list->items[i].type == type) {
            memset(list->items[i].value, 0, sizeof(list->items[i].value));
            memcpy(list->items[i].value, value, sz);
            return 0;
        }
    }
    if (list->count == list->capacity) {
        size_t newcap = list->capacity ? list->capacity * 2 : 16;
        FreezeEntry *tmp = realloc(list->items, sizeof(FreezeEntry) * newcap);
        if (!tmp) return -1;
        list->items = tmp;
        list->capacity = newcap;
    }
    FreezeEntry *e = &list->items[list->count++];
    e->addr = addr;
    e->type = type;
    memset(e->value, 0, sizeof(e->value));
    memcpy(e->value, value, sz);
    return 0;
}

int freeze_list_remove(FreezeList *list, uint64_t addr) {
    for (size_t i = 0; i < list->count; i++) {
        if (list->items[i].addr == addr) {
            if (i + 1 < list->count) {
                memmove(&list->items[i], &list->items[i + 1],
                        sizeof(FreezeEntry) * (list->count - i - 1));
            }
            list->count--;
            return 0;
        }
    }
    return -1;
}

int freeze_list_remove_typed(FreezeList *list, uint64_t addr, ValueType type) {
    for (size_t i = 0; i < list->count; i++) {
        if (list->items[i].addr == addr && list->items[i].type == type) {
            if (i + 1 < list->count) {
                memmove(&list->items[i], &list->items[i + 1],
                        sizeof(FreezeEntry) * (list->count - i - 1));
            }
            list->count--;
            return 0;
        }
    }
    return -1;
}

static void pid_file_path(int pid, char *out, size_t outsz) {
    snprintf(out, outsz, ".sys_sync_freeze_%d.pid", pid);
}

static void list_file_path(int pid, char *out, size_t outsz) {
    snprintf(out, outsz, ".sys_sync_freeze_%d.bin", pid);
}

int freeze_status(int pid, int *out_pid) {
    char pf_path[128];
    pid_file_path(pid, pf_path, sizeof(pf_path));

    FILE *pf = fopen(pf_path, "r");
    if (!pf) return -1;
    int daemon_pid;
    int ok = (fscanf(pf, "%d", &daemon_pid) == 1);
    fclose(pf);
    if (!ok) return -1;

    // kill(pid, 0): khong gui tin hieu that, chi kiem tra pid con song
    // va minh co quyen gui tin hieu toi no khong.
    if (kill(daemon_pid, 0) != 0) return -1;

    if (out_pid) *out_pid = daemon_pid;
    return 0;
}

int freeze_start(int pid) {
    if (!kpm_can_write()) {
        fprintf(stderr, "Chua nap hmkpm.kpm hoac KPM chi doc (lockless)\n");
        return -1;
    }
    int existing;
    if (freeze_status(pid, &existing) == 0) {
        fprintf(stderr, "Freeze da dang chay (pid nen=%d) -- 'freeze stop' truoc\n", existing);
        return -1;
    }

    char list_path[128], pf_path[128];
    list_file_path(pid, list_path, sizeof(list_path));
    pid_file_path(pid, pf_path, sizeof(pf_path));

    // Double-fork chuan Unix: con dau lam session leader roi thoat ngay,
    // chau (khong con la session leader) moi la tien trinh nen that su
    // -- dam bao khong bao gio "chiem lai" duoc terminal.
    pid_t p1 = fork();
    if (p1 < 0) { perror("fork"); return -1; }
    if (p1 > 0) {
        int status;
        waitpid(p1, &status, 0); // doi con dau (rat nhanh) de tranh zombie
        return 0; // tien trinh CLI goc: tra ve, chau da tach doc lap
    }

    // --- con dau ---
    if (setsid() < 0) _exit(1);
    pid_t p2 = fork();
    if (p2 < 0) _exit(1);
    if (p2 > 0) _exit(0); // con dau thoat, chau tro thanh orphan (init/subreaper nhan nuoi)

    // --- chau: tien trinh nen thuc su ---
    FILE *wpf = fopen(pf_path, "w");
    if (wpf) { fprintf(wpf, "%d\n", (int)getpid()); fclose(wpf); }

    close_extra_fds();

    FreezeList list;
    memset(&list, 0, sizeof(list));
    uint64_t *b_addrs = NULL;
    size_t *b_lens = NULL;
    unsigned char *b_vals = NULL;
    size_t b_cap = 0;
    int tick = 0;

    while (1) {
        if (tick % RELOAD_EVERY_N_TICKS == 0) {
            char proc_alive[32];
            snprintf(proc_alive, sizeof(proc_alive), "/proc/%d", pid);
            if (access(proc_alive, F_OK) != 0) {
                remove(pf_path);
                free(b_addrs); free(b_lens); free(b_vals);
                freeze_list_free(&list);
                _exit(0);
            }
            FreezeList fresh;
            if (freeze_list_load(list_path, &fresh) == 0) {
                freeze_list_free(&list);
                list = fresh;
                if (list.count > b_cap) {
                    size_t new_cap = list.count;
                    uint64_t *na = malloc(sizeof(uint64_t) * new_cap);
                    size_t *nl = malloc(sizeof(size_t) * new_cap);
                    unsigned char *nv = malloc(16 * new_cap);
                    if (na && nl && nv) {
                        free(b_addrs); free(b_lens); free(b_vals);
                        b_addrs = na; b_lens = nl; b_vals = nv;
                        b_cap = new_cap;
                    } else {
                        free(na); free(nl); free(nv);
                    }
                }
                if (b_addrs && b_lens && b_vals) {
                    for (size_t i = 0; i < list.count; i++) {
                        size_t sz = value_type_size(list.items[i].type);
                        if (sz > 16) sz = 16;
                        b_addrs[i] = list.items[i].addr;
                        b_lens[i] = sz;
                        memset(b_vals + i * 16, 0, 16);
                        memcpy(b_vals + i * 16, list.items[i].value, sz);
                    }
                }
            }
            // Neu load loi (vd file dang duoc ghi dung luc doc) -- giu
            // nguyen danh sach cu, thu lai o vong sau.
        }

        if (list.count > 0) {
            if (b_addrs && b_lens && b_vals && b_cap >= list.count) {
                mem_write_batch((pid_t)pid, b_addrs, b_lens, b_vals, NULL, list.count);
            } else {
                for (size_t i = 0; i < list.count; i++) {
                    size_t sz = value_type_size(list.items[i].type);
                    mem_write_pvm((pid_t)pid, list.items[i].addr, list.items[i].value, sz);
                }
            }
        }

        sleep_ms(TICK_MS);
        tick++;
    }
    // khong bao gio toi day
}

int freeze_stop(int pid) {
    int daemon_pid;
    if (freeze_status(pid, &daemon_pid) != 0) return -1;

    kill(daemon_pid, SIGTERM);

    char pf_path[128];
    pid_file_path(pid, pf_path, sizeof(pf_path));
    remove(pf_path);
    return 0;
}
