#include "proc_list.h"
#include <dirent.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include <unistd.h>

int find_pid_by_name(const char *name) {
    if (!name || !name[0]) return -1;
    size_t name_len = strlen(name);

    DIR *d = opendir("/proc");
    if (!d) return -1;

    struct dirent *ent;
    int found = -1;
    int sub_found = -1;
    while ((ent = readdir(d)) != NULL) {
        if (!isdigit((unsigned char)ent->d_name[0])) continue;
        int pid = atoi(ent->d_name);
        if (pid <= 1) continue;

        char path[64];
        snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
        int fd = open(path, O_RDONLY);
        if (fd < 0) continue;

        char cmdline[512];
        ssize_t n = read(fd, cmdline, sizeof(cmdline) - 1);
        close(fd);
        if (n <= 0) continue;
        cmdline[n] = '\0';

        // cmdline phan cach boi NUL; token dau tien la ten process
        // (== ten package doi voi app Android). Cat bo khoang trang thua neu co.
        size_t len = strlen(cmdline);
        while (len > 0 && (cmdline[len - 1] == ' ' || cmdline[len - 1] == '\t' ||
                           cmdline[len - 1] == '\r' || cmdline[len - 1] == '\n')) {
            cmdline[--len] = '\0';
        }

        if (strcmp(cmdline, name) == 0) {
            found = pid;
            break;
        }
        if (sub_found < 0 && len > name_len &&
            strncmp(cmdline, name, name_len) == 0 && cmdline[name_len] == ':') {
            sub_found = pid;
        }
    }
    closedir(d);
    return found >= 0 ? found : sub_found;
}
