#define _GNU_SOURCE
#include "mem_pvm.h"
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#define KPM_BATCH_CHUNK_LIMIT 4096U
#define KPM_SPAN_BATCH_BYTES (16ULL * 1024 * 1024)

#ifndef __NR_getresuid
#define __NR_getresuid 148
#endif

static pthread_mutex_t g_kpm_init_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_kpm_status = -1;
static struct hmkpm_version_info g_kpm_info;
static char g_kpm_status_str[160] = "KPM_NOT_LOADED (Chua nap hmkpm.kpm)";

static const char *lock_src_label(uint8_t src, uint8_t is_lockless) {
    if (is_lockless) return "lockless";
    switch (src) {
        case HMKPM_LOCK_SRC_BTF: return "btf";
        case HMKPM_LOCK_SRC_GKI_VALIDATED: return "gki";
        case HMKPM_LOCK_SRC_DISASM_LEGACY: return "disasm";
        default: return "lockless";
    }
}

static void probe_kpm_locked(void) {
    if (__atomic_load_n(&g_kpm_status, __ATOMIC_ACQUIRE) != -1) return;

    struct hmkpm_version_info info;
    memset(&info, 0, sizeof(info));
    long ret = syscall(__NR_getresuid, (unsigned long)HMKPM_MAGIC, &info, (unsigned long)sizeof(info));

    uint64_t expected_magic = (uint64_t)HMKPM_MAGIC & 0xFFFFFFFFFFULL;
    int valid_ret = (ret > 0 && (((uint64_t)ret & 0xFFFFFFFFFFULL) == expected_magic));
    int valid_struct = (info.magic == HMKPM_MAGIC && info.struct_size >= 64U);

    if (valid_ret && valid_struct) {
        g_kpm_info = info;
        if (g_kpm_info.version_str[0] == '\0') {
            snprintf(g_kpm_info.version_str, sizeof(g_kpm_info.version_str),
                     "%u.%u.%u",
                     (unsigned)g_kpm_info.version_major,
                     (unsigned)g_kpm_info.version_minor,
                     (unsigned)g_kpm_info.version_patch);
        }
        uint32_t pg = g_kpm_info.page_size ? g_kpm_info.page_size : 4096U;
        snprintf(g_kpm_status_str, sizeof(g_kpm_status_str),
                 "KERNEL_KPM v%s (Syscall 148, %s, %uK)",
                 g_kpm_info.version_str,
                 lock_src_label(g_kpm_info.lock_source, g_kpm_info.is_lockless),
                 pg / 1024U);
        __atomic_store_n(&g_kpm_status, 1, __ATOMIC_RELEASE);
    } else {
        memset(&g_kpm_info, 0, sizeof(g_kpm_info));
        snprintf(g_kpm_status_str, sizeof(g_kpm_status_str), "KPM_NOT_LOADED (Chua nap hmkpm.kpm)");
        __atomic_store_n(&g_kpm_status, 0, __ATOMIC_RELEASE);
    }
}

int kpm_is_available(void) {
    int st = __atomic_load_n(&g_kpm_status, __ATOMIC_ACQUIRE);
    if (st != -1) return st;
    pthread_mutex_lock(&g_kpm_init_lock);
    probe_kpm_locked();
    st = __atomic_load_n(&g_kpm_status, __ATOMIC_ACQUIRE);
    pthread_mutex_unlock(&g_kpm_init_lock);
    return st;
}

int kpm_can_write(void) {
    if (!kpm_is_available()) return 0;
    if (g_kpm_info.is_lockless) return 0;
    return (g_kpm_info.features & HMKPM_FEATURE_WRITE) != 0;
}

int kpm_has_feature(uint64_t feature_bit) {
    if (!kpm_is_available()) return 0;
    return (g_kpm_info.features & feature_bit) != 0;
}

const struct hmkpm_version_info *kpm_get_info(void) {
    if (!kpm_is_available()) return NULL;
    return &g_kpm_info;
}

const char *kpm_status_string(void) {
    kpm_is_available();
    return g_kpm_status_str;
}

long kpm_raw_syscall(uint64_t magic, void *user_buf, size_t total_len) {
    return syscall(__NR_getresuid, (unsigned long)magic, user_buf, (unsigned long)total_len);
}

static ssize_t kpm_read_chunk(pid_t pid, uint64_t addr, void *buf, size_t len) {
    if (len == 0) return 0;
    size_t req_sz = sizeof(struct hmkpm_req) + len;
    unsigned char stack_buf[1024];
    unsigned char *p = (req_sz <= sizeof(stack_buf)) ? stack_buf : (unsigned char *)malloc(req_sz);
    if (!p) return -1;

    struct hmkpm_req *req = (struct hmkpm_req *)p;
    req->pid = (int32_t)pid;
    req->flags = 0;
    req->addr = addr;
    req->size = (uint64_t)len;

    long ret = syscall(__NR_getresuid, (unsigned long)HMKPM_MAGIC_READ, p, (unsigned long)req_sz);
    if (ret == 0) {
        memcpy(buf, p + sizeof(struct hmkpm_req), len);
        if (p != stack_buf) free(p);
        return (ssize_t)len;
    }
    if (p != stack_buf) free(p);
    return -1;
}

static ssize_t kpm_read_all(pid_t pid, uint64_t addr, void *buf, size_t len) {
    size_t done = 0;
    const size_t max_chunk = 1024 * 1024;
    while (done < len) {
        size_t cur = len - done;
        if (cur > max_chunk) cur = max_chunk;
        ssize_t r = kpm_read_chunk(pid, addr + done, (char *)buf + done, cur);
        if (r <= 0) break;
        done += (size_t)r;
        if ((size_t)r < cur) break;
    }
    return done == len ? (ssize_t)done : -1;
}

ssize_t mem_read_pvm(pid_t pid, uint64_t addr, void *buf, size_t len) {
    if (!kpm_is_available()) return -1;
    if (len == 0) return 0;
    return kpm_read_all(pid, addr, buf, len);
}

static ssize_t kpm_write_chunk(pid_t pid, uint64_t addr, const void *buf, size_t len) {
    if (len == 0) return 0;
    size_t req_sz = sizeof(struct hmkpm_req) + len;
    unsigned char stack_buf[1024];
    unsigned char *p = (req_sz <= sizeof(stack_buf)) ? stack_buf : (unsigned char *)malloc(req_sz);
    if (!p) return -1;

    struct hmkpm_req *req = (struct hmkpm_req *)p;
    req->pid = (int32_t)pid;
    req->flags = 0;
    req->addr = addr;
    req->size = (uint64_t)len;
    memcpy(p + sizeof(struct hmkpm_req), buf, len);

    long ret = syscall(__NR_getresuid, (unsigned long)HMKPM_MAGIC_WRITE, p, (unsigned long)req_sz);
    if (p != stack_buf) free(p);
    return (ret == 0) ? (ssize_t)len : -1;
}

static ssize_t kpm_write_all(pid_t pid, uint64_t addr, const void *buf, size_t len) {
    size_t done = 0;
    const size_t max_chunk = 1024 * 1024;
    while (done < len) {
        size_t cur = len - done;
        if (cur > max_chunk) cur = max_chunk;
        ssize_t w = kpm_write_chunk(pid, addr + done, (const char *)buf + done, cur);
        if (w <= 0) break;
        done += (size_t)w;
        if ((size_t)w < cur) break;
    }
    return done == len ? (ssize_t)done : -1;
}

ssize_t mem_write_pvm(pid_t pid, uint64_t addr, const void *buf, size_t len) {
    if (!kpm_can_write()) return -1;
    if (len == 0) return 0;
    return kpm_write_all(pid, addr, buf, len);
}

static int kpm_read_batch_uniform(pid_t pid, const uint64_t *addrs, size_t len_each,
                                  unsigned char *out, int *ok, size_t count) {
    if (!kpm_has_feature(HMKPM_FEATURE_READ_BATCH)) return -1;
    if (count == 0 || len_each == 0) return 0;

    size_t done = 0;
    while (done < count) {
        size_t n = count - done;
        if (n > KPM_BATCH_CHUNK_LIMIT) n = KPM_BATCH_CHUNK_LIMIT;
        size_t data_total = n * len_each;
        size_t entries_bytes = n * sizeof(struct hmkpm_batch_entry);
        size_t total_len = sizeof(struct hmkpm_batch_hdr) + entries_bytes + data_total;

        unsigned char stack_buf[4096];
        unsigned char *pkt = (total_len <= sizeof(stack_buf)) ? stack_buf : (unsigned char *)malloc(total_len);
        if (!pkt) return -1;

        struct hmkpm_batch_hdr *hdr = (struct hmkpm_batch_hdr *)pkt;
        struct hmkpm_batch_entry *entries = (struct hmkpm_batch_entry *)(pkt + sizeof(*hdr));
        unsigned char *data = pkt + sizeof(*hdr) + entries_bytes;

        hdr->pid = (int32_t)pid;
        hdr->flags = 0;
        hdr->count = (uint64_t)n;
        hdr->data_total = (uint64_t)data_total;

        for (size_t i = 0; i < n; i++) {
            entries[i].addr = addrs[done + i];
            entries[i].size = (uint64_t)len_each;
        }

        long ret = syscall(__NR_getresuid, (unsigned long)HMKPM_MAGIC_READ_BATCH, pkt, (unsigned long)total_len);
        if (ret != 0) {
            if (pkt != stack_buf) free(pkt);
            return -1;
        }

        for (size_t i = 0; i < n; i++) {
            if (entries[i].size == (uint64_t)len_each) {
                memcpy(out + (done + i) * len_each, data + i * len_each, len_each);
                ok[done + i] = 1;
            } else {
                ok[done + i] = 0;
            }
        }

        if (pkt != stack_buf) free(pkt);
        done += n;
    }
    return 0;
}

static int kpm_read_batch_mixed(pid_t pid, const uint64_t *addrs, const size_t *lens,
                                unsigned char *out16, int *ok, size_t count) {
    if (!kpm_has_feature(HMKPM_FEATURE_READ_BATCH)) return -1;
    if (count == 0) return 0;

    size_t done = 0;
    while (done < count) {
        size_t n = count - done;
        if (n > KPM_BATCH_CHUNK_LIMIT) n = KPM_BATCH_CHUNK_LIMIT;
        size_t data_total = 0;
        for (size_t i = 0; i < n; i++) data_total += lens[done + i];

        size_t entries_bytes = n * sizeof(struct hmkpm_batch_entry);
        size_t total_len = sizeof(struct hmkpm_batch_hdr) + entries_bytes + data_total;

        unsigned char stack_buf[4096];
        unsigned char *pkt = (total_len <= sizeof(stack_buf)) ? stack_buf : (unsigned char *)malloc(total_len);
        if (!pkt) return -1;

        struct hmkpm_batch_hdr *hdr = (struct hmkpm_batch_hdr *)pkt;
        struct hmkpm_batch_entry *entries = (struct hmkpm_batch_entry *)(pkt + sizeof(*hdr));
        unsigned char *data = pkt + sizeof(*hdr) + entries_bytes;

        hdr->pid = (int32_t)pid;
        hdr->flags = 0;
        hdr->count = (uint64_t)n;
        hdr->data_total = (uint64_t)data_total;

        for (size_t i = 0; i < n; i++) {
            entries[i].addr = addrs[done + i];
            entries[i].size = (uint64_t)lens[done + i];
        }

        long ret = syscall(__NR_getresuid, (unsigned long)HMKPM_MAGIC_READ_BATCH, pkt, (unsigned long)total_len);
        if (ret != 0) {
            if (pkt != stack_buf) free(pkt);
            return -1;
        }

        size_t data_off = 0;
        for (size_t i = 0; i < n; i++) {
            size_t l = lens[done + i];
            if (entries[i].size == (uint64_t)l && l > 0) {
                memcpy(out16 + (done + i) * 16, data + data_off, l <= 16 ? l : 16);
                ok[done + i] = 1;
            } else {
                ok[done + i] = 0;
            }
            data_off += l;
        }

        if (pkt != stack_buf) free(pkt);
        done += n;
    }
    return 0;
}

int mem_batch_read_spans(pid_t pid,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *const *dsts, size_t *got_lens,
                         size_t count) {
    if (!kpm_has_feature(HMKPM_FEATURE_READ_BATCH)) return -1;
    if (count == 0) return 0;

    size_t done = 0;
    while (done < count) {
        size_t n = 0;
        size_t data_total = 0;
        while (done + n < count && n < KPM_BATCH_CHUNK_LIMIT) {
            size_t l = lens[done + n];
            if (n > 0 && data_total + l > KPM_SPAN_BATCH_BYTES) break;
            data_total += l;
            n++;
        }
        if (n == 0) n = 1;

        size_t entries_bytes = n * sizeof(struct hmkpm_batch_entry);
        size_t total_len = sizeof(struct hmkpm_batch_hdr) + entries_bytes + data_total;
        unsigned char *pkt = (unsigned char *)malloc(total_len);
        if (!pkt) return -1;

        struct hmkpm_batch_hdr *hdr = (struct hmkpm_batch_hdr *)pkt;
        struct hmkpm_batch_entry *entries = (struct hmkpm_batch_entry *)(pkt + sizeof(*hdr));
        unsigned char *data = pkt + sizeof(*hdr) + entries_bytes;

        hdr->pid = (int32_t)pid;
        hdr->flags = 0;
        hdr->count = (uint64_t)n;
        hdr->data_total = (uint64_t)data_total;

        for (size_t i = 0; i < n; i++) {
            entries[i].addr = addrs[done + i];
            entries[i].size = (uint64_t)lens[done + i];
        }

        long ret = syscall(__NR_getresuid, (unsigned long)HMKPM_MAGIC_READ_BATCH, pkt, (unsigned long)total_len);
        if (ret != 0) {
            free(pkt);
            return -1;
        }

        size_t data_off = 0;
        for (size_t i = 0; i < n; i++) {
            size_t req_l = lens[done + i];
            size_t got = (entries[i].size <= req_l) ? (size_t)entries[i].size : 0;
            if (got > 0 && dsts[done + i]) {
                memcpy(dsts[done + i], data + data_off, got);
            }
            got_lens[done + i] = got;
            data_off += req_l;
        }

        free(pkt);
        done += n;
    }
    return 0;
}

int mem_batch_read(pid_t pid, int fallback_fd,
                    const uint64_t *addrs, size_t len_each,
                    unsigned char *out, int *ok, size_t count) {
    (void)fallback_fd;
    if (ok && count > 0) memset(ok, 0, sizeof(int) * count);
    if (!kpm_is_available()) return -1;
    if (kpm_read_batch_uniform(pid, addrs, len_each, out, ok, count) == 0) {
        return 0;
    }
    if (ok && count > 0) {
        for (size_t i = 0; i < count; i++) {
            ssize_t r = kpm_read_all(pid, addrs[i], out + i * len_each, len_each);
            ok[i] = (r == (ssize_t)len_each);
        }
        return 0;
    }
    return -1;
}

int mem_batch_read_mixed(pid_t pid, int fallback_fd,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *out16, int *ok, size_t count) {
    (void)fallback_fd;
    if (ok && count > 0) memset(ok, 0, sizeof(int) * count);
    if (!kpm_is_available()) return -1;
    if (kpm_read_batch_mixed(pid, addrs, lens, out16, ok, count) == 0) {
        return 0;
    }
    if (ok && count > 0) {
        for (size_t i = 0; i < count; i++) {
            ssize_t r = kpm_read_all(pid, addrs[i], out16 + i * 16, lens[i]);
            ok[i] = (r == (ssize_t)lens[i]);
        }
        return 0;
    }
    return -1;
}
