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

// Doc danh sach vung nho cua PID tu KPM kernel (HMKPM_MAGIC_ENUM_VMAS -> HMKPM_MAGIC_ENUM_REGIONS).
// Khong doc /proc/<pid>/maps trong che do KPM. Goi mem_map_free() sau khi dung xong.
int mem_map_load(int pid, MemMap *out);

// Phien ban uu tien KPM_MAGIC_ENUM_VMAS; chi doc /proc/<pid>/maps neu kernel khong co BTF VMA
// (phuc vu Userspace Speed Engine tim ten thu vien .so khi thieu BTF hoac chua nap KPM).
int mem_map_load_named(int pid, MemMap *out);

void mem_map_free(MemMap *map);
void mem_map_print(const MemMap *map);

#endif
