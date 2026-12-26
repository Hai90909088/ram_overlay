#define _POSIX_C_SOURCE 200809L
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <unistd.h>
#include <inttypes.h>
#include <stdint.h>
#include <ctype.h>
#include <dirent.h>
#include <fcntl.h>
#include <signal.h>
#include <time.h>
#include "proc_maps.h"
#include "mem_pvm.h"
#include "proc_list.h"
#include "scanner.h"
#include "freeze.h"
#include "daemon.h"
#include "client.h"

static void usage(const char *prog) {
    fprintf(stderr,
        "Dung:\n"
        "  %s --pkg <ten.package> maps\n"
        "  %s --pid <pid> maps\n"
        "  %s --pid <pid> read <hex_addr> <so_byte>\n"
        "  %s --pid <pid> write <hex_addr> <gia_tri_int32>\n"
        "\n"
        "  %s --pid <pid> scan <type> <value>      (i8/u8/i16/u16/i32/u32/i64/u64/f32/f64)\n"
        "  %s --pid <pid> scan <type> all          (khong biet gia tri goc)\n"
        "  %s --pid <pid> next <value>\n"
        "  %s --pid <pid> next --changed|--unchanged|--increased|--decreased\n"
        "  %s --pid <pid> results\n"
        "  %s --pid <pid> undo\n"
        "  %s --pid <pid> daemon start|stop|status\n"
        "\n"
        "  %s --pid <pid> freeze add <hex_addr> <type> <value>\n"
        "  %s --pid <pid> freeze remove <hex_addr>\n"
        "  %s --pid <pid> freeze list\n"
        "  %s --pid <pid> freeze start\n"
        "  %s --pid <pid> freeze stop\n",
        prog, prog, prog, prog, prog, prog, prog, prog,
        prog, prog, prog, prog, prog, prog, prog, prog);
}

static int ends_with_str(const char *s, const char *suffix) {
    size_t sl = strlen(s);
    size_t sufl = strlen(suffix);
    return sl >= sufl && strcmp(s + sl - sufl, suffix) == 0;
}

static int is_ramdaemon_proc(int pid) {
    char path[64], buf[512];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    int fd = open(path, O_RDONLY);
    if (fd >= 0) {
        ssize_t n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n > 0) {
            buf[n] = '\0';
            if (strstr(buf, "com.ramdaemon.overlay") != NULL || strstr(buf, "app_process") != NULL) {
                return 0;
            }
            if (ends_with_str(buf, "libsys_sync.so") || ends_with_str(buf, "/sys_sync") || strcmp(buf, "sys_sync") == 0 ||
                ends_with_str(buf, "libramdaemon.so") || ends_with_str(buf, "/ramdaemon") || strcmp(buf, "ramdaemon") == 0) {
                return 1;
            }
        }
    }
    snprintf(path, sizeof(path), "/proc/%d/exe", pid);
    ssize_t rl = readlink(path, buf, sizeof(buf) - 1);
    if (rl > 0) {
        buf[rl] = '\0';
        if (strstr(buf, "app_process") != NULL) {
            return 0;
        }
        if (ends_with_str(buf, "libsys_sync.so") || ends_with_str(buf, "/sys_sync") || strcmp(buf, "sys_sync") == 0 ||
            ends_with_str(buf, "libramdaemon.so") || ends_with_str(buf, "/ramdaemon") || strcmp(buf, "ramdaemon") == 0) {
            return 1;
        }
    }
    return 0;
}

static int cmd_cleanup_stale(void) {
    DIR *d = opendir("/proc");
    if (!d) {
        printf("CLEANED_PROCS=0\n");
        return 0;
    }
    int self = (int)getpid();
    int pids[128];
    int count = 0;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        if (!isdigit((unsigned char)ent->d_name[0])) continue;
        int p = atoi(ent->d_name);
        if (p <= 1 || p == self) continue;
        if (is_ramdaemon_proc(p) && count < 128) {
            pids[count++] = p;
        }
    }
    closedir(d);

    int killed = 0;
    for (int i = 0; i < count; i++) {
        if (kill((pid_t)pids[i], SIGTERM) == 0) killed++;
    }
    if (count > 0) {
        struct timespec ts = { 0, 120L * 1000 * 1000 }; // 120ms
        nanosleep(&ts, NULL);
        for (int i = 0; i < count; i++) {
            if (kill((pid_t)pids[i], 0) == 0) {
                kill((pid_t)pids[i], SIGKILL);
            }
        }
    }
    printf("CLEANED_PROCS=%d\n", killed);
    return 0;
}

int main(int argc, char **argv) {
    if (argc >= 2 && strcmp(argv[1], "cleanup") == 0) {
        return cmd_cleanup_stale();
    }
    if (argc >= 2 && strcmp(argv[1], "ps") == 0) {
        print_process_list();
        return 0;
    }
    if (argc >= 3 && strcmp(argv[1], "findpid") == 0) {
        int found = find_pid_by_name(argv[2]);
        if (found > 0) {
            printf("PID=%d\n", found);
            return 0;
        }
        return 1;
    }
    if (argc >= 2 && strcmp(argv[1], "engine") == 0) {
        printf("ENGINE=%s\n", kpm_status_string());
        return 0;
    }

    if (argc < 4) { usage(argv[0]); return 1; }

    int pid = -1;
    int argi = 1;

    if (strcmp(argv[argi], "--pkg") == 0) {
        pid = find_pid_by_name(argv[argi + 1]);
        if (pid < 0) {
            fprintf(stderr, "Khong tim thay process: %s\n", argv[argi + 1]);
            return 1;
        }
        fprintf(stderr, "Tim thay pid=%d cho %s\n", pid, argv[argi + 1]);
        argi += 2;
    } else if (strcmp(argv[argi], "--pid") == 0) {
        pid = atoi(argv[argi + 1]);
        argi += 2;
    } else {
        usage(argv[0]);
        return 1;
    }

    if (argi >= argc) { usage(argv[0]); return 1; }
    const char *cmd = argv[argi];

    if (strcmp(cmd, "maps") == 0) {
        MemMap map;
        if (mem_map_load(pid, &map) != 0) return 1;
        mem_map_print(&map);
        fprintf(stderr, "-- %zu regions\n", map.count);
        mem_map_free(&map);

    } else if (strcmp(cmd, "read") == 0) {
        if (argi + 2 >= argc) { usage(argv[0]); return 1; }
        uint64_t addr = strtoull(argv[argi + 1], NULL, 16);
        size_t len = (size_t)strtoul(argv[argi + 2], NULL, 10);

        unsigned char *buf = malloc(len);
        ssize_t n = mem_read_pvm((pid_t)pid, addr, buf, len);
        if (n < 0) {
            fprintf(stderr, "Doc that bai tai 0x%" PRIx64 " (errno=%d: %s)\n",
                    addr, errno, strerror(errno));
        } else {
            printf("Doc %zd byte tai 0x%" PRIx64 ": ", n, addr);
            for (ssize_t i = 0; i < n; i++) printf("%02x ", buf[i]);
            printf("\n");
            if (n == 4) {
                int32_t v;
                memcpy(&v, buf, 4);
                printf("  => int32 = %d\n", v);
            }
        }
        free(buf);

    } else if (strcmp(cmd, "write") == 0) {
        if (argi + 2 >= argc) { usage(argv[0]); return 1; }
        uint64_t addr = strtoull(argv[argi + 1], NULL, 16);
        int32_t val = (int32_t)strtol(argv[argi + 2], NULL, 10);

        ssize_t n = mem_write_pvm((pid_t)pid, addr, &val, sizeof(val));
        if (n == (ssize_t)sizeof(val)) {
            printf("Ghi OK tai 0x%" PRIx64 " = %d\n", addr, val);
        } else {
            fprintf(stderr, "Ghi that bai tai 0x%" PRIx64 " (errno=%d: %s)\n",
                    addr, errno, strerror(errno));
        }

    } else if (strcmp(cmd, "scan") == 0 || strcmp(cmd, "next") == 0 ||
               strcmp(cmd, "results") == 0 || strcmp(cmd, "undo") == 0) {
        char line[512];
        size_t off = 0;
        for (int i = argi; i < argc && off < sizeof(line) - 1; i++) {
            const char *tok = argv[i];
            int w = snprintf(line + off, sizeof(line) - off, "%s%s", (i > argi ? " " : ""), tok);
            if (w < 0) break;
            off += (size_t)w;
        }
        if (client_send_command(pid, line) != 0) return 1;

    } else if (strcmp(cmd, "sock") == 0) {
        if (argi + 2 >= argc) { usage(argv[0]); return 1; }
        const char *tok = argv[argi + 1];
        char line[4000];
        size_t off = 0;
        for (int i = argi + 2; i < argc && off < sizeof(line) - 1; i++) {
            const char *t = argv[i];
            int w = snprintf(line + off, sizeof(line) - off, "%s%s", (i > argi + 2 ? " " : ""), t);
            if (w < 0) break;
            off += (size_t)w;
        }
        if (client_send_existing_command(pid, tok, line) != 0) return 1;

    } else if (strcmp(cmd, "daemon") == 0) {
        if (argi + 1 >= argc) { usage(argv[0]); return 1; }
        const char *sub = argv[argi + 1];
        if (strcmp(sub, "start") == 0) {
            int rc = daemon_ensure_running(pid);
            if (rc == -2) {
                fprintf(stderr, "PID %d khong ton tai -- kiem tra lai (vd 'ps -A | grep <pid>')\n", pid);
            } else if (rc == 0) {
                char token[64];
                printf("Daemon dang chay cho pid %d\n", pid);
                if (daemon_get_token(pid, token, sizeof(token)) == 0) {
                    printf("Token xac thuc (dan vao app Android 1 lan): %s\n", token);
                }
            } else {
                fprintf(stderr, "Khong khoi dong duoc daemon\n");
            }
        } else if (strcmp(sub, "stop") == 0) {
            if (daemon_stop(pid) == 0) printf("Da dung daemon cho pid %d (mat scan state trong RAM)\n", pid);
            else fprintf(stderr, "Khong co daemon nao dang chay cho pid %d\n", pid);
        } else if (strcmp(sub, "status") == 0) {
            if (daemon_is_running(pid)) {
                char token[64];
                printf("Dang chay\n");
                if (daemon_get_token(pid, token, sizeof(token)) == 0) {
                    printf("Token xac thuc (dan vao app Android 1 lan): %s\n", token);
                }
            } else {
                printf("Khong chay\n");
            }
        } else {
            usage(argv[0]);
            return 1;
        }

    } else if (strcmp(cmd, "freeze") == 0) {
        if (argi + 1 >= argc) { usage(argv[0]); return 1; }
        const char *sub = argv[argi + 1];
        int fargi = argi + 2;

        char list_path[128];
        snprintf(list_path, sizeof(list_path), ".sys_sync_freeze_%d.bin", pid);

        if (strcmp(sub, "add") == 0) {
            if (fargi + 2 >= argc) { usage(argv[0]); return 1; }
            uint64_t addr = strtoull(argv[fargi], NULL, 16);
            ValueType type;
            if (parse_type(argv[fargi + 1], &type) != 0) {
                fprintf(stderr, "Type khong hop le: %s\n", argv[fargi + 1]);
                return 1;
            }
            unsigned char value[16];
            parse_value(type, argv[fargi + 2], value);

            FreezeList list;
            if (freeze_list_load(list_path, &list) != 0) memset(&list, 0, sizeof(list));
            freeze_list_add(&list, addr, type, value);
            freeze_list_save(&list, list_path);
            printf("Da them 0x%" PRIx64 " vao danh sach freeze (%zu dia chi)", addr, list.count);

            int running_pid;
            if (freeze_status(pid, &running_pid) == 0) printf(" -- freeze dang chay, se ap dung trong <=1s\n");
            else printf(" -- chua chay, dung 'freeze start' de bat dau\n");
            freeze_list_free(&list);

        } else if (strcmp(sub, "remove") == 0) {
            if (fargi >= argc) { usage(argv[0]); return 1; }
            uint64_t addr = strtoull(argv[fargi], NULL, 16);

            FreezeList list;
            if (freeze_list_load(list_path, &list) != 0) {
                fprintf(stderr, "Chua co danh sach freeze nao\n");
                return 1;
            }
            if (freeze_list_remove(&list, addr) != 0) {
                fprintf(stderr, "Khong tim thay 0x%" PRIx64 " trong danh sach freeze\n", addr);
            } else {
                freeze_list_save(&list, list_path);
                printf("Da xoa 0x%" PRIx64 " -- con lai %zu dia chi\n", addr, list.count);
            }
            freeze_list_free(&list);

        } else if (strcmp(sub, "list") == 0) {
            FreezeList list;
            if (freeze_list_load(list_path, &list) != 0) {
                printf("Danh sach freeze rong\n");
            } else {
                for (size_t i = 0; i < list.count; i++) {
                    printf("0x%" PRIx64 "  ", list.items[i].addr);
                    print_value(stdout, list.items[i].type, list.items[i].value);
                    printf("\n");
                }
                printf("-- %zu dia chi", list.count);
                int running_pid;
                if (freeze_status(pid, &running_pid) == 0) printf(" (dang chay, pid nen=%d)\n", running_pid);
                else printf(" (CHUA chay)\n");
                freeze_list_free(&list);
            }

        } else if (strcmp(sub, "start") == 0) {
            if (freeze_start(pid) == 0) {
                printf("Freeze dang chay nen cho pid %d (~50ms/lan ghi, tu nap lai danh sach ~1s/lan)\n", pid);
            }

        } else if (strcmp(sub, "stop") == 0) {
            if (freeze_stop(pid) == 0) printf("Da dung freeze cho pid %d\n", pid);
            else fprintf(stderr, "Khong co freeze nao dang chay cho pid %d\n", pid);

        } else {
            usage(argv[0]);
            return 1;
        }

    } else {
        usage(argv[0]);
        return 1;
    }

    return 0;
}
