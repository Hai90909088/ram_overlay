#ifndef MEM_IO_H
#define MEM_IO_H

#include <stdint.h>
#include <sys/types.h>

ssize_t mem_read(int mem_fd, uint64_t addr, void *buf, size_t len);

#endif
