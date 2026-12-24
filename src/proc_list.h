#ifndef PROC_LIST_H
#define PROC_LIST_H

// Tim pid co /proc/<pid>/cmdline trung khop chinh xac voi `name`.
// Voi app Android, cmdline thuong chinh la ten package.
// Tra ve pid, hoac -1 neu khong tim thay.
int find_pid_by_name(const char *name);

#endif
