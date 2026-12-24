#ifndef PROC_LIST_H
#define PROC_LIST_H

// Tim pid song (bo qua Zombie/Dead) co /proc/<pid>/cmdline khop voi `name`.
// Uu tien exact match co VmRSS cao nhat -> `name arg` -> `name:sub`.
// Tra ve pid, hoac -1 neu khong tim thay.
int find_pid_by_name(const char *name);

// In danh sach tien trinh dang song ra stdout: `<pid>\t<rss_kb>\t<cmdline>\n`
void print_process_list(void);

#endif
