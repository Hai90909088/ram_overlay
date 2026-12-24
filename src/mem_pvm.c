#define _GNU_SOURCE
#include "mem_pvm.h"
#include "mem_io.h"
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>

#define RAMDAEMON_KPM_MAGIC 0x52444B50UL
#define RD_OP_PING  0U
#define RD_OP_READ  1U
#define RD_OP_WRITE 2U
#define RD_KPM_MAX_CHUNK (128U * 1024U)

static int g_kpm_state = -1; /* -1: chua probe, 0: khong co, 1: san sang */

int mem_kpm_available(void) {
    int st = __atomic_load_n(&g_kpm_state, __ATOMIC_RELAXED);
    if (st != -1) return st;

    const char *disable = getenv("RAMDAEMON_NO_KPM");
    if (disable && disable[0] == '1') {
        __atomic_store_n(&g_kpm_state, 0, __ATOMIC_RELAXED);
        return 0;
    }

    long r = syscall(__NR_prctl, (unsigned long)RAMDAEMON_KPM_MAGIC,
                     (unsigned long)RD_OP_PING << 32, 0UL, 0UL, 0UL);
    st = (r == (long)RAMDAEMON_KPM_MAGIC) ? 1 : 0;
    __atomic_store_n(&g_kpm_state, st, __ATOMIC_RELAXED);
    return st;
}

static ssize_t kpm_rw_chunks(pid_t pid, uint64_t addr, void *buf, size_t len, int is_write) {
    size_t done = 0;
    uint32_t op = is_write ? RD_OP_WRITE : RD_OP_READ;
    uint64_t cmd_pid = ((uint64_t)op << 32) | (uint32_t)pid;

    while (done < len) {
        size_t chunk = len - done;
        if (chunk > RD_KPM_MAX_CHUNK) chunk = RD_KPM_MAX_CHUNK;

        long n = syscall(__NR_prctl,
                         (unsigned long)RAMDAEMON_KPM_MAGIC,
                         (unsigned long)cmd_pid,
                         (unsigned long)(addr + done),
                         (unsigned long)((uintptr_t)((char *)buf + done)),
                         (unsigned long)chunk);
        if (n < 0) {
            if (errno == EINTR) continue;
            return done > 0 ? (ssize_t)done : -1;
        }
        if (n == 0) break;
        done += (size_t)n;
        if ((size_t)n < chunk) break;
    }
    return (ssize_t)done;
}

// An toan duoi typical Linux IOV_MAX (1024) -- gioi han "duoi" nay de neu
// 1 dia chi giua batch bi loi, phan "mat" toi da chi 256 candidate thay
// vi ca ngan.
#define IOV_BATCH 256
#define PAGE_MASK_4K (~4095ULL)

ssize_t mem_read_pvm(pid_t pid, uint64_t addr, void *buf, size_t len) {
    struct iovec local = { buf, len };
    struct iovec remote = { (void *)(uintptr_t)addr, len };
    ssize_t r = process_vm_readv(pid, &local, 1, &remote, 1, 0);
    if (r > 0) return r;
    if (mem_kpm_available()) {
        return kpm_rw_chunks(pid, addr, buf, len, 0);
    }
    return r;
}

ssize_t mem_write_pvm(pid_t pid, uint64_t addr, const void *buf, size_t len) {
    struct iovec local = { (void *)(uintptr_t)buf, len };
    struct iovec remote = { (void *)(uintptr_t)addr, len };
    ssize_t r = process_vm_writev(pid, &local, 1, &remote, 1, 0);
    if (r > 0) return r;
    if (mem_kpm_available()) {
        return kpm_rw_chunks(pid, addr, (void *)buf, len, 1);
    }
    return r;
}

static inline int same_4k_page(uint64_t addr, size_t len, uint64_t page_base) {
    if (len == 0) return 0;
    uint64_t p0 = addr & PAGE_MASK_4K;
    uint64_t p1 = (addr + len - 1) & PAGE_MASK_4K;
    return p0 == page_base && p1 == page_base;
}

static inline uint64_t single_page_base(uint64_t addr, size_t len) {
    if (len == 0) return UINT64_MAX;
    uint64_t p0 = addr & PAGE_MASK_4K;
    uint64_t p1 = (addr + len - 1) & PAGE_MASK_4K;
    return (p0 == p1) ? p0 : UINT64_MAX;
}

int mem_batch_read(pid_t pid, int fallback_fd,
                    const uint64_t *addrs, size_t len_each,
                    unsigned char *out, int *ok, size_t count) {
    size_t done = 0;
    struct iovec local[IOV_BATCH];
    struct iovec remote[IOV_BATCH];

    while (done < count) {
        size_t batch = (count - done) < IOV_BATCH ? (count - done) : IOV_BATCH;
        for (size_t i = 0; i < batch; i++) {
            local[i].iov_base = out + (done + i) * len_each;
            local[i].iov_len = len_each;
            remote[i].iov_base = (void *)(uintptr_t)addrs[done + i];
            remote[i].iov_len = len_each;
        }

        size_t pos = 0;
        while (pos < batch) {
            int rem = (int)(batch - pos);
            ssize_t n = process_vm_readv(pid, local + pos, rem, remote + pos, rem, 0);
            if (n > 0) {
                size_t full = (size_t)n / len_each;
                for (size_t j = 0; j < full; j++) {
                    ok[done + pos + j] = 1;
                }
                pos += full;
                if (pos >= batch) break;

                // Phan tu tai `pos` bi EFAULT hoac qua ranh gioi page loi
                ok[done + pos] = 0;
                uint64_t bad_page = single_page_base(addrs[done + pos], len_each);
                pos++;
                while (pos < batch && bad_page != UINT64_MAX &&
                       same_4k_page(addrs[done + pos], len_each, bad_page)) {
                    ok[done + pos] = 0;
                    pos++;
                }
                continue;
            }

            if (n < 0 && errno == EINTR) continue;

            if (n == 0 || (n < 0 && errno == EFAULT)) {
                ok[done + pos] = 0;
                uint64_t bad_page = single_page_base(addrs[done + pos], len_each);
                pos++;
                while (pos < batch && bad_page != UINT64_MAX &&
                       same_4k_page(addrs[done + pos], len_each, bad_page)) {
                    ok[done + pos] = 0;
                    pos++;
                }
                continue;
            }

            // Chi fallback sang KPM / /proc/pid/mem neu syscall process_vm_readv khong kha dung
            if (mem_kpm_available()) {
                for (; pos < batch; pos++) {
                    ssize_t r = kpm_rw_chunks(pid, addrs[done + pos],
                                             out + (done + pos) * len_each, len_each, 0);
                    ok[done + pos] = (r == (ssize_t)len_each);
                }
            } else if (fallback_fd >= 0) {
                for (; pos < batch; pos++) {
                    ssize_t r = mem_read(fallback_fd, addrs[done + pos],
                                         out + (done + pos) * len_each, len_each);
                    ok[done + pos] = (r == (ssize_t)len_each);
                }
            } else {
                for (; pos < batch; pos++) ok[done + pos] = 0;
            }
            break;
        }

        done += batch;
    }
    return 0;
}

int mem_batch_read_mixed(pid_t pid, int fallback_fd,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *out16, int *ok, size_t count) {
    size_t done = 0;
    struct iovec local[IOV_BATCH];
    struct iovec remote[IOV_BATCH];

    while (done < count) {
        size_t batch = (count - done) < IOV_BATCH ? (count - done) : IOV_BATCH;
        for (size_t i = 0; i < batch; i++) {
            local[i].iov_base = out16 + (done + i) * 16;
            local[i].iov_len = lens[done + i];
            remote[i].iov_base = (void *)(uintptr_t)addrs[done + i];
            remote[i].iov_len = lens[done + i];
        }

        size_t pos = 0;
        while (pos < batch) {
            int rem = (int)(batch - pos);
            ssize_t n = process_vm_readv(pid, local + pos, rem, remote + pos, rem, 0);
            if (n > 0) {
                size_t bytes = (size_t)n;
                while (pos < batch && bytes >= lens[done + pos]) {
                    ok[done + pos] = 1;
                    bytes -= lens[done + pos];
                    pos++;
                }
                if (pos >= batch) break;

                ok[done + pos] = 0;
                uint64_t bad_page = single_page_base(addrs[done + pos], lens[done + pos]);
                pos++;
                while (pos < batch && bad_page != UINT64_MAX &&
                       same_4k_page(addrs[done + pos], lens[done + pos], bad_page)) {
                    ok[done + pos] = 0;
                    pos++;
                }
                continue;
            }

            if (n < 0 && errno == EINTR) continue;

            if (n == 0 || (n < 0 && errno == EFAULT)) {
                ok[done + pos] = 0;
                uint64_t bad_page = single_page_base(addrs[done + pos], lens[done + pos]);
                pos++;
                while (pos < batch && bad_page != UINT64_MAX &&
                       same_4k_page(addrs[done + pos], lens[done + pos], bad_page)) {
                    ok[done + pos] = 0;
                    pos++;
                }
                continue;
            }

            if (mem_kpm_available()) {
                for (; pos < batch; pos++) {
                    size_t l = lens[done + pos];
                    ssize_t r = kpm_rw_chunks(pid, addrs[done + pos],
                                             out16 + (done + pos) * 16, l, 0);
                    ok[done + pos] = (r == (ssize_t)l);
                }
            } else if (fallback_fd >= 0) {
                for (; pos < batch; pos++) {
                    size_t l = lens[done + pos];
                    ssize_t r = mem_read(fallback_fd, addrs[done + pos],
                                         out16 + (done + pos) * 16, l);
                    ok[done + pos] = (r == (ssize_t)l);
                }
            } else {
                for (; pos < batch; pos++) ok[done + pos] = 0;
            }
            break;
        }

        done += batch;
    }
    return 0;
}
