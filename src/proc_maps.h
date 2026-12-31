#ifndef PROC_MAPS_H
#define PROC_MAPS_H

#include <stdint.h>
#include <stddef.h>

typedef struct {
    uint64_t start;
    uint64_t end;
    char perms[5];       // vd: "rwxp"
    uint64_t offset;
    char dev[12];
    unsigned long inode;
    char pathname[256];  // "" neu la anon mapping
} MemRegion;

typedef struct {
    MemRegion *regions;
    size_t count;
    size_t capacity;
} MemMap;

// Doc /proc/<pid>/maps vao MemMap. Goi mem_map_free() sau khi dung xong.
int mem_map_load(int pid, MemMap *out);
void mem_map_free(MemMap *map);
void mem_map_print(const MemMap *map);

#endif
