#ifndef WATCH_H
#define WATCH_H

#include "scanner.h" // ValueType

// Them 1 dia chi vao danh sach theo doi va dam bao tien trinh nen dang chay.
int watch_add(int pid, ValueType type, uint64_t addr);

// Dung tien trinh nen va xoa danh sach theo doi.
int watch_stop(int pid);

#endif
