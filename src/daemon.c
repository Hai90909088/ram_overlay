#define _POSIX_C_SOURCE 200809L
#include "daemon.h"
#include "daemon_state.h"
#include "scanner.h"
#include "mem_pvm.h"
#include "freeze.h"
#include "freeze_sig.h"
#include "watch.h"
#include "speed_ctrl.h"
#include <ctype.h>
#include <dirent.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <inttypes.h>
#include <unistd.h>
#include <signal.h>
#include <errno.h>
#include <time.h>
#include <stddef.h>
#include <sys/time.h>
#include <sys/wait.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/stat.h>
#include <poll.h>
#include <fcntl.h>

static void daemon_close_extra_fds(void) {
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

#define MAX_TOKENS 16
#define RECV_BUF 4096
#define SHUTDOWN_CMD "__shutdown__"
#define TOKEN_BYTES 16 // -> 32 ky tu hex
#define MAILBOX_POLL_MS 20

// Mailbox bang file trong thu muc lam viec (thu muc files cua app): app
// ghi .sys_sync_req_<pid> (token\nlenh), daemon doc roi xoa, tra ket qua
// vao .sys_sync_resp_<pid>. Dung khi app KHONG duoc phep connect() toi
// socket cua domain root (SELinux chan connectto untrusted_app -> magisk).
static void mailbox_paths(int pid, char *req, char *resp_tmp, char *resp, size_t sz) {
    snprintf(req, sz, ".sys_sync_req_%d", pid);
    snprintf(resp_tmp, sz, ".sys_sync_resp_%d.tmp", pid);
    snprintf(resp, sz, ".sys_sync_resp_%d", pid);
}

// Tra 1 neu doc duoc 1 request (va xoa file request), 0 neu khong co.
static int mailbox_read_request(const char *req_path, char *buf, size_t bufsz, size_t *total) {
    if (access(req_path, F_OK) != 0) return 0;
    FILE *f = fopen(req_path, "r");
    unlink(req_path);
    if (!f) return 0;
    *total = fread(buf, 1, bufsz - 1, f);
    fclose(f);
    buf[*total] = '\0';
    return 1;
}

static void finish_request(int from_mailbox, int client_fd,
                           const char *resp_tmp, const char *resp_path) {
    if (from_mailbox) {
        chmod(resp_tmp, 0644);
        rename(resp_tmp, resp_path);
    } else {
        close(client_fd);
    }
}

// Socket dung ABSTRACT NAMESPACE (Linux): khong phai file, khong bi
// gioi han theo quyen thu muc/UID cua tung app -- can thiet de 1 app
// Android khac (UID rieng, VD app overlay Compose) ket noi duoc toi
// day, thay vi bi Android sandbox chan khi dung socket file thuong
// trong thu muc rieng cua Termux.
static socklen_t build_abstract_addr(struct sockaddr_un *addr, int pid) {
    memset(addr, 0, sizeof(*addr));
    addr->sun_family = AF_UNIX;
    addr->sun_path[0] = '\0'; // byte NUL dau tien = danh dau abstract namespace
    int name_len = snprintf(addr->sun_path + 1, sizeof(addr->sun_path) - 1,
                             "sys_ipc_svc_%d", pid);
    return (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + (size_t)name_len);
}

static void token_path(int pid, char *out, size_t outsz) {
    snprintf(out, outsz, ".sys_sync_token_%d", pid);
}

static void generate_token_hex(char *out_hex /* >= TOKEN_BYTES*2+1 */) {
    unsigned char raw[TOKEN_BYTES];
    FILE *f = fopen("/dev/urandom", "rb");
    int ok = 0;
    if (f) {
        ok = (fread(raw, 1, TOKEN_BYTES, f) == TOKEN_BYTES);
        fclose(f);
    }
    if (!ok) {
        srand((unsigned)time(NULL) ^ (unsigned)getpid());
        for (int i = 0; i < TOKEN_BYTES; i++) raw[i] = (unsigned char)rand();
    }
    for (int i = 0; i < TOKEN_BYTES; i++) snprintf(out_hex + i * 2, 3, "%02x", raw[i]);
}

// Ghi token vao file rieng cua Termux (chi UID cua Termux doc duoc binh
// thuong) -- client.c (chay tu Termux) tu doc file nay, KHONG can nguoi
// dung go token thu cong cho CLI. App Android khac (UID khac) khong doc
// duoc file nay -- nguoi dung phai tu 'cat' token va dan vao app 1 lan.
static void save_token(int pid, const char *token_hex) {
    char path[128];
    token_path(pid, path, sizeof(path));
    FILE *f = fopen(path, "w");
    if (f) {
        fprintf(f, "%s\n", token_hex);
        fclose(f);
        chmod(path, 0600);
    }
}

static int tokenize(char *line, char *tokens[], int max_tokens) {
    int n = 0;
    char *p = strtok(line, " \t\r\n");
    while (p && n < max_tokens) {
        tokens[n++] = p;
        p = strtok(NULL, " \t\r\n");
    }
    return n;
}

static int freeze_type_priority(uint64_t addr, ValueType t) {
    if ((addr & 1ULL) != 0) {
        switch (t) {
            case VAL_I8: case VAL_U8: return 100;
            case VAL_I16: case VAL_U16: case VAL_F16: return 80;
            case VAL_I32: case VAL_U32: case VAL_F32: return 60;
            case VAL_OBSCURED_INT: case VAL_OBSCURED_FLOAT: return 50;
            case VAL_F64: return 30;
            case VAL_I64: case VAL_U64: return 20;
            default: return 10;
        }
    } else if ((addr & 3ULL) != 0) {
        switch (t) {
            case VAL_I16: case VAL_U16: case VAL_F16: return 100;
            case VAL_I8: case VAL_U8: return 80;
            case VAL_I32: case VAL_U32: case VAL_F32: return 60;
            case VAL_OBSCURED_INT: case VAL_OBSCURED_FLOAT: return 50;
            case VAL_F64: return 30;
            case VAL_I64: case VAL_U64: return 20;
            default: return 10;
        }
    } else {
        switch (t) {
            case VAL_I32: case VAL_U32: case VAL_F32: return 100;
            case VAL_OBSCURED_INT: case VAL_OBSCURED_FLOAT: return 90;
            case VAL_I16: case VAL_U16: case VAL_F16: return 70;
            case VAL_I8: case VAL_U8: return 60;
            case VAL_F64: return 50;
            case VAL_I64: case VAL_U64: return 40;
            default: return 10;
        }
    }
}

static long long daemon_now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000LL + (long long)(ts.tv_nsec / 1000000L);
}

static void handle_command(int pid, ScanState *state, char *line, FILE *out) {
    char *tokens[MAX_TOKENS];
    int n = tokenize(line, tokens, MAX_TOKENS);
    if (n == 0) { fprintf(out, "Lenh rong\n"); return; }

    const char *cmd = tokens[0];

    if (strcmp(cmd, "set_regions") == 0) {
        if (n < 2) { fprintf(out, "Dung: set_regions <mask>\n"); return; }
        uint32_t mask = (uint32_t)strtoul(tokens[1], NULL, 0);
        state->region_mask = mask;
        fprintf(out, "Da dat vung nho mask=0x%x\n", mask);

    } else if (strcmp(cmd, "regions_info") == 0) {
        static const char *names[9] = {
            "anon", "cpp_alloc", "cpp_bss", "cpp_data",
            "java_heap", "stack", "ashmem", "native_libs", "files"
        };
        uint64_t sizes[9];
        regions_get_sizes(pid, sizes);
        for (int i = 0; i < 9; i++) {
            fprintf(out, "%s %" PRIu64 "\n", names[i], sizes[i]);
        }

    } else if (strcmp(cmd, "scan") == 0) {
        if (n < 3) { fprintf(out, "Dung: scan <type> <value|all>\n"); return; }
        ValueType types[16];
        size_t ntypes = 0;
        char type_buf[256];
        snprintf(type_buf, sizeof(type_buf), "%s", tokens[1]);
        char *saveptr = NULL;
        char *tok = strtok_r(type_buf, ",", &saveptr);
        while (tok && ntypes < 16) {
            ValueType vt;
            if (parse_type(tok, &vt) != 0) {
                fprintf(out, "Type khong hop le: %s\n", tok);
                return;
            }
            types[ntypes++] = vt;
            tok = strtok_r(NULL, ",", &saveptr);
        }
        if (ntypes == 0) { fprintf(out, "Thieu type\n"); return; }

        if (strcmp(tokens[2], "all") == 0) {
            if (!kpm_is_available()) {
                fprintf(out, "Scan loi: chua nap hmkpm.kpm trong APatch -> KPM\n");
                return;
            }
            long long t0 = daemon_now_ms();
            Snapshot snap;
            if (scan_unknown_regions(pid, types[0], state->region_mask, &snap) != 0) {
                fprintf(out, "Scan loi\n");
                return;
            }
            long long dt = daemon_now_ms() - t0;
            size_t total_bytes = 0;
            for (size_t i = 0; i < snap.count; i++) total_bytes += snap.regions[i].len;
            size_t rc = snap.count;
            state_set_snapshot(state, &snap);
            fprintf(out,
                "Da chup snapshot %.1f MB (%zu vung, %d luong, %lld ms)\n"
                "Doi gia tri THAT SU thay doi trong app/game roi chay:\n"
                "  next --changed | next --increased | next --decreased | next --unchanged\n",
                total_bytes / (1024.0 * 1024.0), rc, scanner_thread_count(), dt);
        } else {
            if (!kpm_is_available()) {
                fprintf(out, "Scan loi: chua nap hmkpm.kpm trong APatch -> KPM\n");
                return;
            }
            unsigned char values[16][16];
            for (size_t i = 0; i < ntypes; i++) {
                parse_value(types[i], tokens[2], values[i]);
            }
            long long t0 = daemon_now_ms();
            ScanResult res;
            int capped = scan_first_ex(pid, types, ntypes, state->region_mask, values, &res);
            if (capped < 0) { fprintf(out, "Scan loi\n"); return; }
            long long dt = daemon_now_ms() - t0;
            size_t count = res.count;
            state_set_candidates(state, &res);
            fprintf(out, "Tim thay %zu ket qua (%d luong, %lld ms)%s\n", count,
                    scanner_thread_count(), dt,
                    capped ? " (da cham gioi han, hay scan lai voi gia tri cu the hon)" : "");
        }

    } else if (strcmp(cmd, "next") == 0) {
        if (n < 2) {
            fprintf(out, "Dung: next <value> | next --changed|--unchanged|--increased|--decreased\n");
            return;
        }
        if (state->kind == DSTATE_EMPTY) {
            fprintf(out, "Chua co scan nao -- chay 'scan' truoc\n");
            return;
        }

        CompareType cmp;
        int have_value = 0;
        const char *arg = tokens[1];

        if (strcmp(arg, "--changed") == 0) cmp = CMP_CHANGED;
        else if (strcmp(arg, "--unchanged") == 0) cmp = CMP_UNCHANGED;
        else if (strcmp(arg, "--increased") == 0) cmp = CMP_INCREASED;
        else if (strcmp(arg, "--decreased") == 0) cmp = CMP_DECREASED;
        else {
            cmp = CMP_EXACT;
            have_value = 1;
        }

        if (!kpm_is_available()) {
            fprintf(out, "Loi so sanh: chua nap hmkpm.kpm trong APatch -> KPM\n");
            return;
        }
        if (state->kind == DSTATE_SNAPSHOT) {
            unsigned char exact_buf[16];
            if (have_value) parse_value(state->snap.type, arg, exact_buf);
            long long t0 = daemon_now_ms();
            ScanResult res;
            size_t remaining = 0;
            int switched = scan_unknown_next_filter(
                pid, &state->snap, cmp, have_value ? exact_buf : NULL, &res, &remaining);
            if (switched < 0) { fprintf(out, "Loi so sanh\n"); return; }
            long long dt = daemon_now_ms() - t0;
            if (switched == 1) {
                size_t count = res.count;
                state_set_candidates(state, &res);
                fprintf(out, "Con lai %zu ket qua (%d luong, %lld ms)\n", count,
                        scanner_thread_count(), dt);
            } else {
                fprintf(out, "Con lai %zu ket qua (%d luong, %lld ms — tiep tuc 'next' de thu hep)\n",
                        remaining, scanner_thread_count(), dt);
            }
        } else {
            if (state->cands.count == 0) {
                fprintf(out,
                    "CANH BAO: danh sach candidate lan truoc dang la 0 -- next tiep se van la 0.\n"
                    "Dung 'undo' de lui lai, hoac 'scan' de lam lai tu dau.\n");
            }
            long long t0 = daemon_now_ms();
            ScanResult res;
            if (scan_next_str(pid, &state->cands, cmp, have_value ? arg : NULL, &res) != 0) {
                fprintf(out, "Loi so sanh (yeu cau KPM)\n");
                return;
            }
            long long dt = daemon_now_ms() - t0;
            size_t count = res.count;
            state_set_candidates(state, &res);
            fprintf(out, "Con lai %zu ket qua (%d luong, %lld ms)\n", count,
                    scanner_thread_count(), dt);
        }

    } else if (strcmp(cmd, "results") == 0) {
        if (state->kind == DSTATE_EMPTY) { fprintf(out, "Chua co scan nao\n"); return; }
        if (state->kind == DSTATE_SNAPSHOT) {
            if (!state->snap.has_filtered) {
                size_t total = 0;
                for (size_t i = 0; i < state->snap.count; i++) total += state->snap.regions[i].len;
                fprintf(out,
                    "Dang o dang snapshot (%.1f MB, %s), chua loc.\n"
                    "Doi gia tri thay doi that trong app roi 'next --changed' "
                    "(hoac --increased/--decreased/--unchanged)\n",
                    total / (1024.0 * 1024.0), value_type_name(state->snap.type));
                return;
            }
            size_t total_valid = snapshot_count_valid(&state->snap);
            Candidate sample[150];
            size_t show = snapshot_collect_sample(&state->snap, sample, 150);
            uint64_t addrs[150];
            size_t lens[150];
            unsigned char bufs[150 * 16];
            int ok[150];
            for (size_t i = 0; i < show; i++) {
                addrs[i] = sample[i].addr;
                lens[i] = value_type_size(sample[i].type);
            }
            if (show > 0) {
                mem_batch_read_mixed((pid_t)pid, -1, addrs, lens, bufs, ok, show);
            }
            for (size_t i = 0; i < show; i++) {
                ValueType ct = sample[i].type;
                fprintf(out, "0x%" PRIx64 "  ", sample[i].addr);
                if (ok[i]) print_value(out, ct, bufs + i * 16);
                else print_value(out, ct, sample[i].last_value);
                fprintf(out, "  %s\n", value_type_name(ct));
            }
            if (total_valid > show) fprintf(out, "... va %zu ket qua khac\n", total_valid - show);
            fprintf(out, "-- tong %zu ket qua\n", total_valid);
            return;
        }

        size_t show = state->cands.count < 150 ? state->cands.count : 150;
        uint64_t addrs[150];
        size_t lens[150];
        unsigned char bufs[150 * 16];
        int ok[150];
        for (size_t i = 0; i < show; i++) {
            addrs[i] = state->cands.items[i].addr;
            lens[i] = value_type_size(state->cands.items[i].type);
        }
        if (show > 0) {
            mem_batch_read_mixed((pid_t)pid, -1, addrs, lens, bufs, ok, show);
        }
        for (size_t i = 0; i < show; i++) {
            ValueType ct = state->cands.items[i].type;
            fprintf(out, "0x%" PRIx64 "  ", state->cands.items[i].addr);
            if (ok[i]) print_value(out, ct, bufs + i * 16);
            else fprintf(out, "?");
            fprintf(out, "  %s\n", value_type_name(ct));
        }
        if (state->cands.count > show) fprintf(out, "... va %zu ket qua khac\n", state->cands.count - show);
        fprintf(out, "-- tong %zu ket qua\n", state->cands.count);

    } else if (strcmp(cmd, "write") == 0) {
        if (n < 4) { fprintf(out, "Dung: write <hex_addr> <type> <value>\n"); return; }
        if (!kpm_can_write()) {
            fprintf(out, "Ghi that bai: chua nap hmkpm.kpm hoac KPM dang o che do chi doc\n");
            return;
        }
        uint64_t addr = strtoull(tokens[1], NULL, 16);
        ValueType type;
        if (parse_type(tokens[2], &type) != 0) { fprintf(out, "Type khong hop le: %s\n", tokens[2]); return; }
        if (write_typed_value(pid, addr, type, tokens[3]) == 0) {
            fprintf(out, "Da ghi %s = %s tai 0x%" PRIx64 "\n", value_type_name(type), tokens[3], addr);
        } else {
            fprintf(out, "Ghi that bai tai 0x%" PRIx64 "\n", addr);
        }

    } else if (strcmp(cmd, "write_first") == 0) {
        if (n < 3) { fprintf(out, "Dung: write_first <count> <value>\n"); return; }
        if (!kpm_can_write()) {
            fprintf(out, "Ghi that bai: chua nap hmkpm.kpm hoac KPM dang o che do chi doc\n");
            return;
        }
        size_t limit = (size_t)strtoul(tokens[1], NULL, 10);
        if (state->kind == DSTATE_SNAPSHOT && state->snap.has_filtered) {
            if (limit > 150) limit = 150;
            Candidate sample[150];
            size_t avail = snapshot_collect_sample(&state->snap, sample, limit);
            if (avail == 0) { fprintf(out, "Chua co ket qua nao de sua\n"); return; }
            uint64_t addrs[150];
            size_t lens[150];
            unsigned char vals16[150 * 16];
            int ok[150];
            memset(vals16, 0, avail * 16);
            size_t batch_cnt = 0;
            size_t batch_map[150];
            size_t ok_count = 0;
            for (size_t i = 0; i < avail; i++) {
                ValueType ct = sample[i].type;
                if (ct == VAL_OBSCURED_INT || ct == VAL_OBSCURED_FLOAT) {
                    if (write_typed_value(pid, sample[i].addr, ct, tokens[2]) == 0) ok_count++;
                } else {
                    size_t vsz = value_type_size(ct);
                    if (vsz > 16) vsz = 16;
                    addrs[batch_cnt] = sample[i].addr;
                    lens[batch_cnt] = vsz;
                    parse_value(ct, tokens[2], vals16 + batch_cnt * 16);
                    batch_map[batch_cnt] = i;
                    batch_cnt++;
                }
            }
            (void)batch_map;
            if (batch_cnt > 0 && mem_write_batch((pid_t)pid, addrs, lens, vals16, ok, batch_cnt) == 0) {
                for (size_t b = 0; b < batch_cnt; b++) if (ok[b]) ok_count++;
            }
            fprintf(out, "Da sua %zu/%zu ket qua dau tien thanh %s\n", ok_count, avail, tokens[2]);
            return;
        }
        if (state->kind != DSTATE_CANDIDATES || state->cands.count == 0) {
            fprintf(out, "Chua co ket qua nao de sua\n");
            return;
        }
        if (limit > state->cands.count) limit = state->cands.count;
        if (limit == 0) {
            fprintf(out, "Da sua 0/0 ket qua dau tien thanh %s\n", tokens[2]);
            return;
        }
        uint64_t *addrs = malloc(sizeof(uint64_t) * limit);
        size_t *lens = malloc(sizeof(size_t) * limit);
        unsigned char *vals16 = malloc(16 * limit);
        int *ok = malloc(sizeof(int) * limit);
        size_t ok_count = 0;
        if (addrs && lens && vals16 && ok) {
            size_t batch_cnt = 0;
            for (size_t i = 0; i < limit; i++) {
                ValueType ct = state->cands.items[i].type;
                if (ct == VAL_OBSCURED_INT || ct == VAL_OBSCURED_FLOAT) {
                    if (write_typed_value(pid, state->cands.items[i].addr, ct, tokens[2]) == 0) ok_count++;
                } else {
                    size_t vsz = value_type_size(ct);
                    if (vsz > 16) vsz = 16;
                    addrs[batch_cnt] = state->cands.items[i].addr;
                    lens[batch_cnt] = vsz;
                    parse_value(ct, tokens[2], vals16 + batch_cnt * 16);
                    batch_cnt++;
                }
            }
            if (batch_cnt > 0 && mem_write_batch((pid_t)pid, addrs, lens, vals16, ok, batch_cnt) == 0) {
                for (size_t b = 0; b < batch_cnt; b++) if (ok[b]) ok_count++;
            }
        } else {
            for (size_t i = 0; i < limit; i++) {
                if (write_typed_value(pid, state->cands.items[i].addr,
                                      state->cands.items[i].type, tokens[2]) == 0) {
                    ok_count++;
                }
            }
        }
        free(addrs); free(lens); free(vals16); free(ok);
        fprintf(out, "Da sua %zu/%zu ket qua dau tien thanh %s\n", ok_count, limit, tokens[2]);

    } else if (strcmp(cmd, "undo") == 0) {
        if (state_undo(state) != 0) { fprintf(out, "Khong co gi de undo\n"); return; }
        if (state->kind == DSTATE_CANDIDATES) fprintf(out, "Da khoi phuc %zu ket qua\n", state->cands.count);
        else fprintf(out, "Da khoi phuc ve dang snapshot\n");

    } else if (strcmp(cmd, "freeze_add") == 0) {
        if (n < 4) { fprintf(out, "Dung: freeze_add <hex_addr> <type> <value>\n"); return; }
        uint64_t addr = strtoull(tokens[1], NULL, 16);
        ValueType type;
        if (parse_type(tokens[2], &type) != 0) { fprintf(out, "Type khong hop le: %s\n", tokens[2]); return; }
        unsigned char value[16];
        parse_value(type, tokens[3], value);
        if (type == VAL_OBSCURED_INT || type == VAL_OBSCURED_FLOAT) {
            uint32_t target_bits = 0;
            memcpy(&target_bits, value, 4);
            uint32_t pair[2] = {0, 0};
            if (mem_read_pvm((pid_t)pid, addr, pair, 8) != 8 || pair[0] == 0) {
                pair[0] = 0x13572468u;
            }
            pair[1] = pair[0] ^ target_bits;
            memcpy(value, pair, 8);
        }

        char fpath[64];
        snprintf(fpath, sizeof(fpath), ".sys_sync_freeze_%d.bin", pid);
        FreezeList list;
        if (freeze_list_load(fpath, &list) != 0) memset(&list, 0, sizeof(list));
        freeze_list_add(&list, addr, type, value);
        freeze_list_save(&list, fpath);
        fprintf(out, "Da them 0x%" PRIx64 " vao danh sach freeze (%zu dia chi)\n", addr, list.count);
        freeze_list_free(&list);

    } else if (strcmp(cmd, "freeze_remove") == 0) {
        if (n < 2) { fprintf(out, "Dung: freeze_remove <hex_addr> [type]\n"); return; }
        uint64_t addr = strtoull(tokens[1], NULL, 16);
        ValueType rtype;
        int has_type = (n >= 3 && parse_type(tokens[2], &rtype) == 0);
        char fpath[64];
        snprintf(fpath, sizeof(fpath), ".sys_sync_freeze_%d.bin", pid);
        FreezeList list;
        if (freeze_list_load(fpath, &list) != 0) { fprintf(out, "Chua co danh sach freeze\n"); return; }
        int rc = has_type ? freeze_list_remove_typed(&list, addr, rtype)
                          : freeze_list_remove(&list, addr);
        if (rc == 0) {
            freeze_list_save(&list, fpath);
            fprintf(out, "Da xoa 0x%" PRIx64 " -- con lai %zu\n", addr, list.count);
        } else {
            fprintf(out, "Khong tim thay dia chi nay trong danh sach freeze\n");
        }
        freeze_list_free(&list);

    } else if (strcmp(cmd, "freeze_list") == 0) {
        char fpath[64];
        snprintf(fpath, sizeof(fpath), ".sys_sync_freeze_%d.bin", pid);
        FreezeList list;
        if (freeze_list_load(fpath, &list) != 0) { fprintf(out, "Danh sach freeze rong\n"); return; }
        size_t cnt = list.count;
        uint64_t *addrs = cnt ? malloc(sizeof(uint64_t) * cnt) : NULL;
        size_t *lens = cnt ? malloc(sizeof(size_t) * cnt) : NULL;
        unsigned char *bufs = cnt ? malloc(16 * cnt) : NULL;
        int *ok = cnt ? calloc(cnt, sizeof(int)) : NULL;
        if (addrs && lens && bufs && ok) {
            for (size_t i = 0; i < cnt; i++) {
                addrs[i] = list.items[i].addr;
                lens[i] = value_type_size(list.items[i].type);
            }
            mem_batch_read_mixed((pid_t)pid, -1, addrs, lens, bufs, ok, cnt);
        }
        for (size_t i = 0; i < cnt; i++) {
            fprintf(out, "0x%" PRIx64 "  ", list.items[i].addr);
            if (ok && ok[i]) {
                print_value(out, list.items[i].type, bufs + i * 16);
            } else {
                print_value(out, list.items[i].type, list.items[i].value);
            }
            fprintf(out, "  %s\n", value_type_name(list.items[i].type));
        }
        free(addrs);
        free(lens);
        free(bufs);
        free(ok);
        fprintf(out, "-- %zu dia chi (freeze=%s)\n", cnt,
                freeze_status(pid, NULL) == 0 ? "ON" : "OFF");
        freeze_list_free(&list);

    } else if (strcmp(cmd, "freeze_clear") == 0) {
        freeze_stop(pid);
        char fpath[64], ftmp[80];
        snprintf(fpath, sizeof(fpath), ".sys_sync_freeze_%d.bin", pid);
        snprintf(ftmp, sizeof(ftmp), "%s.tmp", fpath);
        unlink(ftmp);
        unlink(fpath);
        fprintf(out, "Da xoa toan bo danh sach freeze\n");

    } else if (strcmp(cmd, "freeze_copy_results") == 0) {
        // mode: 0 = auto/legacy, 1 = all (copy toan bo), 2 = same (chi copy gia tri cung o nho)
        int mode = 0;
        if (n >= 2) {
            if (strcmp(tokens[1], "all") == 0) mode = 1;
            else if (strcmp(tokens[1], "same") == 0 || strcmp(tokens[1], "same_addr") == 0) mode = 2;
        }

        Candidate picked[150];
        size_t picked_count = 0;
        size_t total_scanned = 0;
        size_t shared_addrs = 0;

        if (state->kind == DSTATE_CANDIDATES && state->cands.count > 0) {
            const Candidate *all_items = state->cands.items;
            size_t total = state->cands.count;
            if (mode == 2) {
                // Tim tat ca cac nhom cung dia chi (xuat hien >= 2 lan) tren toan bo danh sach
                // state->cands da duoc sap xep theo (addr, type) -> duyet tuyen tinh O(N),
                // giu du tat ca 2-5+ dong cung dia chi va bo qua cac o nho le 1 minh.
                total_scanned = total;
                size_t i = 0;
                while (i < total) {
                    uint64_t a = all_items[i].addr;
                    size_t j = i + 1;
                    while (j < total && all_items[j].addr == a) j++;
                    size_t run_len = j - i;
                    if (run_len >= 2) {
                        if (picked_count > 0 && picked_count + run_len > 150) {
                            break;
                        }
                        size_t take = run_len;
                        if (picked_count + take > 150) take = 150 - picked_count;
                        for (size_t k = 0; k < take; k++) {
                            picked[picked_count++] = all_items[i + k];
                        }
                        shared_addrs++;
                        if (picked_count >= 150) break;
                    }
                    i = j;
                }
                if (picked_count == 0) {
                    fprintf(out, "Khong co ket qua nao cung o nho de copy\n");
                    return;
                }
            } else {
                size_t show = total < 150 ? total : 150;
                total_scanned = show;
                for (size_t i = 0; i < show; i++) picked[picked_count++] = all_items[i];
            }
        } else if (state->kind == DSTATE_SNAPSHOT && state->snap.has_filtered) {
            Candidate snap_sample[150];
            size_t show = snapshot_collect_sample(&state->snap, snap_sample, 150);
            if (show == 0) {
                fprintf(out, "Chua co ket qua nao de copy\n");
                return;
            }
            total_scanned = show;
            if (mode == 2) {
                size_t freq[150];
                uint64_t seen_shared[150];
                for (size_t i = 0; i < show; i++) {
                    size_t cnt = 0;
                    for (size_t j = 0; j < show; j++) {
                        if (snap_sample[j].addr == snap_sample[i].addr) cnt++;
                    }
                    freq[i] = cnt;
                }
                for (size_t i = 0; i < show; i++) {
                    if (freq[i] < 2) continue;
                    uint64_t a = snap_sample[i].addr;
                    int already = 0;
                    for (size_t s = 0; s < shared_addrs; s++) {
                        if (seen_shared[s] == a) { already = 1; break; }
                    }
                    if (!already) seen_shared[shared_addrs++] = a;
                    picked[picked_count++] = snap_sample[i];
                }
                if (picked_count == 0) {
                    fprintf(out, "Khong co ket qua nao cung o nho de copy\n");
                    return;
                }
            } else {
                for (size_t i = 0; i < show; i++) picked[picked_count++] = snap_sample[i];
            }
        } else {
            fprintf(out, "Chua co ket qua nao de copy\n");
            return;
        }

        uint64_t read_addrs[150];
        size_t read_lens[150];
        unsigned char read_bufs[150 * 16];
        int read_ok[150];
        for (size_t i = 0; i < picked_count; i++) {
            read_addrs[i] = picked[i].addr;
            read_lens[i] = value_type_size(picked[i].type);
        }
        mem_batch_read_mixed((pid_t)pid, -1, read_addrs, read_lens, read_bufs, read_ok, picked_count);

        uint64_t u_addr[150];
        ValueType u_type[150];
        unsigned char u_val[150][16];
        size_t u_count = 0;

        if (mode == 1 || mode == 2) {
            // Copy day du cac muc da chon (mode 1: toan bo; mode 2: du tat ca dong cung dia chi)
            for (size_t i = 0; i < picked_count; i++) {
                size_t vsz = read_lens[i];
                u_addr[u_count] = picked[i].addr;
                u_type[u_count] = picked[i].type;
                memset(u_val[u_count], 0, 16);
                if (read_ok[i]) memcpy(u_val[u_count], read_bufs + i * 16, vsz);
                else memcpy(u_val[u_count], picked[i].last_value, vsz);
                u_count++;
            }
        } else {
            for (size_t i = 0; i < picked_count; i++) {
                uint64_t addr = picked[i].addr;
                ValueType ct = picked[i].type;
                size_t vsz = read_lens[i];
                unsigned char cur[16];
                memset(cur, 0, sizeof(cur));
                if (read_ok[i]) memcpy(cur, read_bufs + i * 16, vsz);
                else memcpy(cur, picked[i].last_value, vsz);

                ssize_t found = -1;
                for (size_t j = 0; j < u_count; j++) {
                    if (u_addr[j] == addr) { found = (ssize_t)j; break; }
                }
                if (found < 0) {
                    u_addr[u_count] = addr;
                    u_type[u_count] = ct;
                    memcpy(u_val[u_count], cur, 16);
                    u_count++;
                } else if (freeze_type_priority(addr, ct) > freeze_type_priority(addr, u_type[found])) {
                    u_type[found] = ct;
                    memcpy(u_val[found], cur, 16);
                }
            }
        }

        char fpath[64];
        snprintf(fpath, sizeof(fpath), ".sys_sync_freeze_%d.bin", pid);
        FreezeList list;
        if (freeze_list_load(fpath, &list) != 0) memset(&list, 0, sizeof(list));

        size_t copied = 0;
        for (size_t k = 0; k < u_count; k++) {
            if (freeze_list_add(&list, u_addr[k], u_type[k], u_val[k]) == 0) {
                copied++;
            }
        }
        freeze_list_save(&list, fpath);
        if (mode == 2) {
            fprintf(out, "Da copy %zu gia tri cung o nho (%zu dia chi, loc tu %zu ket qua) sang Editor (%zu tong)\n",
                    copied, shared_addrs, total_scanned, list.count);
        } else if (mode == 1) {
            fprintf(out, "Da copy toan bo %zu gia tri sang Editor (%zu tong)\n", copied, list.count);
        } else if (u_count < total_scanned) {
            fprintf(out, "Da copy %zu o nho (gom tu %zu ket qua) sang Editor (%zu tong)\n",
                    copied, total_scanned, list.count);
        } else {
            fprintf(out, "Da copy %zu gia tri sang Editor (%zu tong)\n", copied, list.count);
        }
        freeze_list_free(&list);

    } else if (strcmp(cmd, "freeze_edit_all") == 0) {
        if (n < 2) { fprintf(out, "Dung: freeze_edit_all <value>\n"); return; }
        if (!kpm_can_write()) {
            fprintf(out, "Ghi that bai: chua nap hmkpm.kpm hoac KPM dang o che do chi doc\n");
            return;
        }
        char fpath[64];
        snprintf(fpath, sizeof(fpath), ".sys_sync_freeze_%d.bin", pid);
        FreezeList list;
        if (freeze_list_load(fpath, &list) != 0 || list.count == 0) {
            freeze_list_free(&list);
            fprintf(out, "Danh sach freeze rong\n");
            return;
        }
        size_t cnt = list.count;
        uint64_t *addrs = malloc(sizeof(uint64_t) * cnt);
        size_t *lens = malloc(sizeof(size_t) * cnt);
        unsigned char *vals16 = malloc(16 * cnt);
        int *ok = calloc(cnt, sizeof(int));
        size_t ok_count = 0;

        for (size_t i = 0; i < cnt; i++) {
            ValueType ct = list.items[i].type;
            unsigned char val[16];
            parse_value(ct, tokens[1], val);
            if (ct == VAL_OBSCURED_INT || ct == VAL_OBSCURED_FLOAT) {
                uint32_t target_bits = 0;
                memcpy(&target_bits, val, 4);
                uint32_t pair[2] = {0, 0};
                if (mem_read_pvm((pid_t)pid, list.items[i].addr, pair, 8) != 8 || pair[0] == 0) {
                    pair[0] = 0x13572468u;
                }
                pair[1] = pair[0] ^ target_bits;
                memcpy(val, pair, 8);
            }
            size_t vsz = value_type_size(ct);
            if (vsz > sizeof(list.items[i].value)) vsz = sizeof(list.items[i].value);
            memset(list.items[i].value, 0, sizeof(list.items[i].value));
            memcpy(list.items[i].value, val, vsz);

            if (addrs && lens && vals16 && ok) {
                addrs[i] = list.items[i].addr;
                lens[i] = vsz;
                memset(vals16 + i * 16, 0, 16);
                memcpy(vals16 + i * 16, val, vsz);
            } else {
                if (mem_write_pvm((pid_t)pid, list.items[i].addr, val, vsz) == (ssize_t)vsz) {
                    ok_count++;
                }
            }
        }
        if (addrs && lens && vals16 && ok) {
            if (mem_write_batch((pid_t)pid, addrs, lens, vals16, ok, cnt) == 0) {
                for (size_t i = 0; i < cnt; i++) if (ok[i]) ok_count++;
            }
        }
        free(addrs); free(lens); free(vals16); free(ok);
        freeze_list_save(&list, fpath);
        fprintf(out, "Da sua %zu/%zu muc trong Editor thanh %s\n", ok_count, cnt, tokens[1]);
        freeze_list_free(&list);

    } else if (strcmp(cmd, "freeze_start") == 0) {
        if (!kpm_can_write()) {
            fprintf(out, "Khong bat duoc Freeze: chua nap hmkpm.kpm hoac KPM chi doc\n");
        } else if (freeze_start(pid) == 0) {
            fprintf(out, "Freeze dang chay nen\n");
        } else {
            fprintf(out, "Freeze co the da chay roi, hoac loi khoi dong\n");
        }

    } else if (strcmp(cmd, "watch") == 0) {
        if (n < 3) { fprintf(out, "Dung: watch <type> <hex_addr>\n"); return; }
        ValueType wt;
        if (parse_type(tokens[1], &wt) != 0) { fprintf(out, "Type khong hop le: %s\n", tokens[1]); return; }
        uint64_t waddr = strtoull(tokens[2], NULL, 16);
        if (watch_add(pid, wt, waddr) == 0) fprintf(out, "Dang theo doi 0x%" PRIx64 "\n", waddr);
        else fprintf(out, "Khong them duoc theo doi\n");

    } else if (strcmp(cmd, "watch_stop") == 0) {
        watch_stop(pid);
        fprintf(out, "Da dung theo doi\n");

    } else if (strcmp(cmd, "freeze_stop") == 0) {
        if (freeze_stop(pid) == 0) fprintf(out, "Da dung freeze\n");
        else fprintf(out, "Khong co freeze nao dang chay\n");

    } else if (strcmp(cmd, "freeze_sig_capture") == 0) {
        if (n < 3) { fprintf(out, "SIG_ERR Dung: freeze_sig_capture <hex_addr> <type> [excl_csv]\n"); return; }
        uint64_t addr = strtoull(tokens[1], NULL, 16);
        ValueType stype;
        if (parse_type(tokens[2], &stype) != 0) {
            fprintf(out, "SIG_ERR Type khong hop le: %s\n", tokens[2]);
            return;
        }
        const char *excl_csv = (n >= 4) ? tokens[3] : NULL;
        freeze_sig_capture(pid, addr, stype, excl_csv, out);

    } else if (strcmp(cmd, "freeze_sig_check") == 0) {
        if (n < 2) { fprintf(out, "CHECK_OK 0\n"); return; }
        uint64_t addr = strtoull(tokens[1], NULL, 16);
        size_t len = (n >= 3) ? (size_t)strtoul(tokens[2], NULL, 10) : 4;
        freeze_sig_check_rw(pid, addr, len, out);

    } else if (strcmp(cmd, "freeze_sig_resolve") == 0) {
        if (n < 7) {
            fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
            return;
        }
        uint32_t reg_mask = (uint32_t)strtoul(tokens[1], NULL, 0);
        const char *lib_name = tokens[2];
        uint64_t lib_off = strtoull(tokens[3], NULL, 0);
        size_t target_off = (size_t)strtoul(tokens[4], NULL, 10);
        uint32_t align = (uint32_t)strtoul(tokens[5], NULL, 10);
        const char *pat_str = tokens[6];
        size_t core_toff = 0;
        const char *core_pat = "-";
        size_t max_hits = 6;
        if (n >= 9) {
            core_toff = (size_t)strtoul(tokens[7], NULL, 10);
            core_pat = tokens[8];
            if (n >= 10) max_hits = (size_t)strtoul(tokens[9], NULL, 10);
        } else if (n >= 8) {
            max_hits = (size_t)strtoul(tokens[7], NULL, 10);
        }
        freeze_sig_resolve(pid, reg_mask, lib_name, lib_off, target_off, align,
                           pat_str, core_toff, core_pat, max_hits, out);

    } else if (strcmp(cmd, "freeze_sig_read") == 0) {
        if (n < 3) { fprintf(out, "LIVE_ERR\n"); return; }
        uint64_t addr = strtoull(tokens[1], NULL, 16);
        ValueType stype;
        if (parse_type(tokens[2], &stype) != 0) { fprintf(out, "LIVE_ERR\n"); return; }
        freeze_sig_read(pid, addr, stype, out);

    } else if (strcmp(cmd, "freeze_sig_twin_resolve") == 0) {
        if (n < 9) {
            fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
            return;
        }
        uint32_t reg_mask = (uint32_t)strtoul(tokens[1], NULL, 0);
        ValueType stype;
        if (parse_type(tokens[2], &stype) != 0) {
            fprintf(out, "RESOLVED mode=none count=0 addrs=-\n");
            return;
        }
        const char *live_val_str = tokens[3];
        int allow_pm1 = atoi(tokens[4]) != 0 ? 1 : 0;
        size_t core_toff = (size_t)strtoul(tokens[5], NULL, 10);
        uint32_t align = (uint32_t)strtoul(tokens[6], NULL, 10);
        const char *core_pat = tokens[7];
        uint64_t excl_addr = strtoull(tokens[8], NULL, 16);
        freeze_sig_twin_resolve(pid, reg_mask, stype, live_val_str, allow_pm1,
                                core_toff, align, core_pat, excl_addr, out);

    } else if (strcmp(cmd, "speed_enable") == 0) {
        if (n < 2) { fprintf(out, "SPEED_ERR Dung: speed_enable <so_path> [sleep=0|1]\n"); return; }
        int hook_sleep = (n >= 3) ? (atoi(tokens[2]) != 0 ? 1 : 0) : state->speed.sleep_hook;
        SpeedStatusInfo info;
        char err[256];
        if (speed_ctrl_live_enable(pid, &state->speed, tokens[1], hook_sleep, &info, err, sizeof(err)) == 0) {
            fprintf(out,
                "SPEED_OK clock=%d bound=%d rate=%.4g sleep=%d libs=%" PRIu64 " hooks=%" PRIu64 " calls=%" PRIu64 " bound_addr=0x%" PRIx64 " bound_base=%.6g\n",
                info.clock_active, info.bound_active, info.rate, info.sleep_hook,
                info.hooked_libs, info.hooked_syms, info.calls_count,
                info.bound_addr, info.bound_base);
        } else {
            fprintf(out, "SPEED_ERR %s\n", err);
        }

    } else if (strcmp(cmd, "speed_set") == 0) {
        if (n < 2) { fprintf(out, "SPEED_ERR Dung: speed_set <rate> [sleep=0|1]\n"); return; }
        double rate = strtod(tokens[1], NULL);
        int hook_sleep = (n >= 3) ? (atoi(tokens[2]) != 0 ? 1 : 0) : state->speed.sleep_hook;
        SpeedStatusInfo info;
        char err[256];
        if (speed_ctrl_set_rate(pid, &state->speed, rate, hook_sleep, &info, err, sizeof(err)) == 0) {
            fprintf(out,
                "SPEED_OK clock=%d bound=%d rate=%.4g sleep=%d libs=%" PRIu64 " hooks=%" PRIu64 " calls=%" PRIu64 " bound_addr=0x%" PRIx64 " bound_base=%.6g\n",
                info.clock_active, info.bound_active, info.rate, info.sleep_hook,
                info.hooked_libs, info.hooked_syms, info.calls_count,
                info.bound_addr, info.bound_base);
        } else {
            fprintf(out, "SPEED_ERR %s\n", err);
        }

    } else if (strcmp(cmd, "speed_status") == 0) {
        SpeedStatusInfo info;
        speed_ctrl_get_status(pid, &state->speed, &info);
        fprintf(out,
            "SPEED_STATUS clock=%d bound=%d rate=%.4g sleep=%d libs=%" PRIu64 " hooks=%" PRIu64 " calls=%" PRIu64 " bound_addr=0x%" PRIx64 " bound_base=%.6g\n",
            info.clock_active, info.bound_active, info.rate, info.sleep_hook,
            info.hooked_libs, info.hooked_syms, info.calls_count,
            info.bound_addr, info.bound_base);

    } else if (strcmp(cmd, "speed_bind") == 0) {
        if (n < 2) { fprintf(out, "SPEED_ERR Dung: speed_bind <hex_addr> [type=f32] [base_val]\n"); return; }
        uint64_t baddr = strtoull(tokens[1], NULL, 16);
        ValueType btype = VAL_F32;
        if (n >= 3 && parse_type(tokens[2], &btype) != 0) {
            fprintf(out, "SPEED_ERR Type khong hop le: %s\n", tokens[2]);
            return;
        }
        int has_base = (n >= 4);
        double base_val = has_base ? strtod(tokens[3], NULL) : 1.0;
        char err[256];
        if (speed_ctrl_bind_addr(pid, &state->speed, baddr, btype, base_val, has_base, err, sizeof(err)) == 0) {
            fprintf(out, "SPEED_BIND_OK addr=0x%" PRIx64 " type=%s base=%.6g\n",
                    state->speed.bound_addr, value_type_name(state->speed.bound_type), state->speed.bound_base);
        } else {
            fprintf(out, "SPEED_ERR %s\n", err);
        }

    } else if (strcmp(cmd, "speed_unbind") == 0) {
        speed_ctrl_unbind_addr(&state->speed);
        fprintf(out, "SPEED_UNBIND_OK\n");

    } else if (strcmp(cmd, "speed_reset") == 0) {
        SpeedStatusInfo info;
        char err[256];
        if (speed_ctrl_reset(pid, &state->speed, &info, err, sizeof(err)) == 0) {
            fprintf(out,
                "SPEED_OK clock=%d bound=%d rate=%.4g sleep=%d libs=%" PRIu64 " hooks=%" PRIu64 " calls=%" PRIu64 " bound_addr=0x%" PRIx64 " bound_base=%.6g\n",
                info.clock_active, info.bound_active, info.rate, info.sleep_hook,
                info.hooked_libs, info.hooked_syms, info.calls_count,
                info.bound_addr, info.bound_base);
        } else {
            fprintf(out, "SPEED_ERR %s\n", err);
        }

    } else if (strcmp(cmd, "speed_disable") == 0) {
        SpeedStatusInfo info;
        char err[256];
        if (speed_ctrl_disable(pid, &state->speed, &info, err, sizeof(err)) == 0) {
            fprintf(out,
                "SPEED_OK clock=%d bound=%d rate=%.4g sleep=%d libs=%" PRIu64 " hooks=%" PRIu64 " calls=%" PRIu64 " bound_addr=0x%" PRIx64 " bound_base=%.6g\n",
                info.clock_active, info.bound_active, info.rate, info.sleep_hook,
                info.hooked_libs, info.hooked_syms, info.calls_count,
                info.bound_addr, info.bound_base);
        } else {
            fprintf(out, "SPEED_ERR %s\n", err);
        }

    } else if (strcmp(cmd, "reset") == 0) {
        state_reset(state);
        fprintf(out, "Da xoa scan state\n");

    } else if (strcmp(cmd, "version") == 0) {
        fprintf(out, "sys_sync v3.8 engine=%s pthread_%dt\n",
                kpm_status_string(),
                scanner_thread_count());

    } else if (strcmp(cmd, "engine_status") == 0) {
        if (kpm_is_available()) {
            fprintf(out, "ENGINE_OK mode=KERNEL_KPM fsnotify=%d desc=%s\n",
                    kpm_fsnotify_is_active(), kpm_status_string());
        } else {
            fprintf(out, "ENGINE_ERR mode=KPM_NOT_LOADED desc=%s\n", kpm_status_string());
        }

    } else if (strcmp(cmd, "ping") == 0) {
        fprintf(out, "pong\n");

    } else {
        fprintf(out, "Lenh khong hop le: %s\n", cmd);
    }
}

static void protect_daemon_process(void) {
    signal(SIGPIPE, SIG_IGN);
    signal(SIGHUP, SIG_IGN);
    signal(SIGTTIN, SIG_IGN);
    signal(SIGTTOU, SIG_IGN);
    FILE *f = fopen("/proc/self/oom_score_adj", "w");
    if (f) {
        fprintf(f, "-900\n");
        fclose(f);
    }
}

void daemon_run(int pid) {
    protect_daemon_process();
    if (kpm_is_available()) {
        (void)kpm_fsnotify_enable_uid((uint32_t)getuid());
    }

    char token[TOKEN_BYTES * 2 + 1];
    generate_token_hex(token);
    save_token(pid, token);

    int server_fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (server_fd < 0) _exit(1);

    struct sockaddr_un addr;
    socklen_t addrlen = build_abstract_addr(&addr, pid);

    if (bind(server_fd, (struct sockaddr *)&addr, addrlen) != 0) _exit(1);
    if (listen(server_fd, 16) != 0) _exit(1);

    ScanState state;
    state_init(&state);
    int idle_ticks = 0;

    while (1) {
        char buf[RECV_BUF];
        size_t total = 0;
        int client_fd = -1;
        int from_mailbox = 0;
        char req_path[128], resp_tmp[128], resp_path[128];
        mailbox_paths(pid, req_path, resp_tmp, resp_path, sizeof(req_path));

        struct pollfd pfd = { server_fd, POLLIN, 0 };
        if (poll(&pfd, 1, MAILBOX_POLL_MS) > 0 && (pfd.revents & POLLIN)) {
            client_fd = accept(server_fd, NULL, NULL);
            if (client_fd < 0) continue;
        } else if (mailbox_read_request(req_path, buf, sizeof(buf), &total)) {
            from_mailbox = 1;
        } else {
            if (++idle_ticks >= 50) {
                idle_ticks = 0;
                char proc_alive[32];
                snprintf(proc_alive, sizeof(proc_alive), "/proc/%d", pid);
                if (access(proc_alive, F_OK) != 0) {
                    char tpath2[128];
                    token_path(pid, tpath2, sizeof(tpath2));
                    unlink(tpath2);
                    unlink(req_path);
                    unlink(resp_path);
                    state_reset(&state);
                    _exit(0);
                }
            }
            continue;
        }
        idle_ticks = 0;

        if (client_fd >= 0) {
            struct timeval tv = { 3, 0 };
            setsockopt(client_fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
            ssize_t r;
            while (total < sizeof(buf) - 1 &&
                   (r = read(client_fd, buf + total, sizeof(buf) - 1 - total)) > 0) {
                total += (size_t)r;
            }
            buf[total] = '\0';
        }

        // Giao thuc: dong dau tien la token xac thuc, phan con lai la lenh.
        FILE *out = from_mailbox ? fopen(resp_tmp, "w") : fdopen(dup(client_fd), "w");
        char *newline = strchr(buf, '\n');
        if (!out) {
            finish_request(from_mailbox, client_fd, resp_tmp, resp_path);
            continue;
        }
        if (!newline) {
            fprintf(out, "Thieu token xac thuc (giao thuc: <token>\\n<lenh>)\n");
            fclose(out);
            finish_request(from_mailbox, client_fd, resp_tmp, resp_path);
            continue;
        }
        *newline = '\0';
        const char *client_token = buf;
        char *command_line = newline + 1;

        if (strcmp(client_token, token) != 0) {
            fprintf(out, "Token khong dung -- tu choi lenh\n");
            fclose(out);
            finish_request(from_mailbox, client_fd, resp_tmp, resp_path);
            continue;
        }

        // Kiem tra target con song truoc MOI lenh -- neu da chet (thoat
        // game, bi kill...), tu dong dong daemon nay thay vi tiep tuc
        // chay "treo" (co the bi PID reuse cho tien trinh khac sau nay).
        char proc_check[32];
        snprintf(proc_check, sizeof(proc_check), "/proc/%d", pid);
        if (access(proc_check, F_OK) != 0) {
            fprintf(out, "Tien trinh muc tieu (pid %d) da thoat -- daemon tu dong dong.\n"
                         "Khoi dong lai game roi 'daemon start' voi pid moi.\n", pid);
            fclose(out);
            finish_request(from_mailbox, client_fd, resp_tmp, resp_path);
            char tpath2[128];
            token_path(pid, tpath2, sizeof(tpath2));
            unlink(tpath2);
            state_reset(&state);
            _exit(0);
        }

        if (strcmp(command_line, SHUTDOWN_CMD) == 0) {
            fclose(out);
            finish_request(from_mailbox, client_fd, resp_tmp, resp_path);
            char tpath[128];
            token_path(pid, tpath, sizeof(tpath));
            unlink(tpath);
            state_reset(&state);
            _exit(0);
        }

        if (command_line[0] == '\0') fprintf(out, "Lenh rong\n");
        else handle_command(pid, &state, command_line, out);
        fclose(out);
        finish_request(from_mailbox, client_fd, resp_tmp, resp_path);
    }
}

int daemon_is_running(int pid) {
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return 0;

    struct sockaddr_un addr;
    socklen_t addrlen = build_abstract_addr(&addr, pid);

    int ok = (connect(fd, (struct sockaddr *)&addr, addrlen) == 0);
    close(fd);
    return ok;
}

int daemon_ensure_running(int pid) {
    if (daemon_is_running(pid)) return 0;

    // Kiem tra tien trinh muc tieu con song TRUOC KHI tao daemon moi --
    // tranh mo 1 daemon "treo" cho pid da chet, vi PID co the bi he
    // thong tai su dung cho tien trinh KHAC sau nay, gay quet nham.
    char proc_path[32];
    snprintf(proc_path, sizeof(proc_path), "/proc/%d", pid);
    if (access(proc_path, F_OK) != 0) return -2;

    pid_t p1 = fork();
    if (p1 < 0) return -1;
    if (p1 > 0) {
        int status;
        waitpid(p1, &status, 0);
        for (int i = 0; i < 100; i++) {
            if (daemon_is_running(pid)) return 0;
            struct timespec ts = { 0, 20L * 1000 * 1000 }; // 20ms
            nanosleep(&ts, NULL);
        }
        return daemon_is_running(pid) ? 0 : -1;
    }

    if (setsid() < 0) _exit(1);
    signal(SIGHUP, SIG_IGN);
    pid_t p2 = fork();
    if (p2 < 0) _exit(1);
    if (p2 > 0) _exit(0);

    daemon_close_extra_fds();

    daemon_run(pid); // khong bao gio return
    _exit(0);
}

int daemon_get_token(int pid, char *out, size_t outsz) {
    char path[128];
    token_path(pid, path, sizeof(path));
    FILE *f = fopen(path, "r");
    if (!f) return -1;
    if (!fgets(out, (int)outsz, f)) { fclose(f); return -1; }
    fclose(f);
    size_t len = strlen(out);
    if (len && out[len - 1] == '\n') out[len - 1] = '\0';
    return 0;
}

int daemon_stop(int pid) {
    char token[TOKEN_BYTES * 2 + 1];
    if (daemon_get_token(pid, token, sizeof(token)) != 0) return -1;

    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;

    struct sockaddr_un addr;
    socklen_t addrlen = build_abstract_addr(&addr, pid);

    if (connect(fd, (struct sockaddr *)&addr, addrlen) != 0) { close(fd); return -1; }

    char msg[256];
    int mlen = snprintf(msg, sizeof(msg), "%s\n%s", token, SHUTDOWN_CMD);
    ssize_t written = write(fd, msg, (size_t)mlen);
    (void)written;
    shutdown(fd, SHUT_WR);
    close(fd);
    return 0;
}
