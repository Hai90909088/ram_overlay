#define _GNU_SOURCE
#include "mem_pvm.h"
#include "mem_io.h"
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <fcntl.h>
#include <stdio.h>
#include <unistd.h>

// An toan duoi typical Linux IOV_MAX (1024) -- gioi han "duoi" nay de neu
// 1 dia chi giua batch bi loi, phan "mat" toi da chi 256 candidate thay
// vi ca ngan.
#define IOV_BATCH 256
#define PAGE_MASK_4K (~4095ULL)

ssize_t mem_read_pvm(pid_t pid, uint64_t addr, void *buf, size_t len) {
    struct iovec local = { buf, len };
    struct iovec remote = { (void *)(uintptr_t)addr, len };
    ssize_t ret = process_vm_readv(pid, &local, 1, &remote, 1, 0);
    if (ret == (ssize_t)len) return ret;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", (int)pid);
    int fd = open(path, O_RDONLY);
    if (fd >= 0) {
        ret = pread(fd, buf, len, (off_t)addr);
        close(fd);
    }
    return ret;
}

ssize_t mem_write_pvm(pid_t pid, uint64_t addr, const void *buf, size_t len) {
    struct iovec local = { (void *)(uintptr_t)buf, len };
    struct iovec remote = { (void *)(uintptr_t)addr, len };
    ssize_t ret = process_vm_writev(pid, &local, 1, &remote, 1, 0);
    if (ret == (ssize_t)len) return ret;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", (int)pid);
    int fd = open(path, O_WRONLY);
    if (fd >= 0) {
        ret = pwrite(fd, buf, len, (off_t)addr);
        close(fd);
    }
    return ret;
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

            // Fallback sang /proc/pid/mem neu process_vm_readv khong kha dung
            if (fallback_fd >= 0) {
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

            if (fallback_fd >= 0) {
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
