#define _POSIX_C_SOURCE 200809L
#include "mem_io.h"
#include <unistd.h>
#include <errno.h>

ssize_t mem_read(int mem_fd, uint64_t addr, void *buf, size_t len) {
    size_t done = 0;
    while (done < len) {
        ssize_t n = pread(mem_fd, (char *)buf + done, len - done, (off_t)(addr + done));
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1; // vd EIO tai vung guard page -- binh thuong, bo qua vung nay
        }
        if (n == 0) break;
        done += (size_t)n;
    }
    return (ssize_t)done;
}
