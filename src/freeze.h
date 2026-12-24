#ifndef FREEZE_H
#define FREEZE_H

#include "scanner.h" // ValueType, value_type_size, parse_value, print_value

typedef struct {
    uint64_t addr;
    ValueType type;
    unsigned char value[16];
} FreezeEntry;

typedef struct {
    FreezeEntry *items;
    size_t count;
    size_t capacity;
} FreezeList;

int freeze_list_load(const char *path, FreezeList *out);
int freeze_list_save(const FreezeList *list, const char *path);
void freeze_list_free(FreezeList *list);

// Neu (addr, type) da co trong danh sach, cap nhat value thay vi them trung.
int freeze_list_add(FreezeList *list, uint64_t addr, ValueType type, const unsigned char *value);
int freeze_list_remove(FreezeList *list, uint64_t addr);
int freeze_list_remove_typed(FreezeList *list, uint64_t addr, ValueType type);

// Daemonize dung chuan (double-fork) va chay vong lap nen: cu ~50ms ghi
// lai toan bo danh sach freeze; cu ~1s doc lai file danh sach tu dia de
// nhan add/remove moi ma khong can 'freeze stop' + 'freeze start' lai.
// Ham nay return 0 O TIEN TRINH GOC (con da tach nen chay doc lap);
// khong bao gio return trong tien trinh nen.
int freeze_start(int pid);

// Dong moi fd ke thua va noi stdio vao /dev/null (dung cho tien trinh nen).
void close_extra_fds(void);

// Gui SIGTERM cho tien trinh nen dang chay (doc pid tu file .pid).
int freeze_stop(int pid);

// Kiem tra co dang chay khong (0 = dang chay, -1 = khong).
int freeze_status(int pid, int *out_pid);

#endif
