#define _POSIX_C_SOURCE 200809L
#include "client.h"
#include "daemon.h"
#include <stdio.h>
#include <string.h>
#include <stddef.h>
#include <unistd.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/un.h>

static void set_client_sock_timeouts(int fd) {
    struct timeval snd_tv = { 5, 0 };
    struct timeval rcv_tv = { 60, 0 };
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &snd_tv, sizeof(snd_tv));
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &rcv_tv, sizeof(rcv_tv));
}

static socklen_t build_abstract_addr(struct sockaddr_un *addr, int pid) {
    memset(addr, 0, sizeof(*addr));
    addr->sun_family = AF_UNIX;
    addr->sun_path[0] = '\0';
    int name_len = snprintf(addr->sun_path + 1, sizeof(addr->sun_path) - 1,
                             "sys_ipc_svc_%d", pid);
    return (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + (size_t)name_len);
}

int client_send_command(int pid, const char *command_line) {
    int rc = daemon_ensure_running(pid);
    if (rc == -2) {
        fprintf(stderr, "PID %d khong ton tai (chua chay hoac da thoat) -- kiem tra lai\n", pid);
        return -1;
    }
    if (rc != 0) {
        fprintf(stderr, "Khong khoi dong duoc daemon cho pid %d\n", pid);
        return -1;
    }

    char token[64];
    if (daemon_get_token(pid, token, sizeof(token)) != 0) {
        fprintf(stderr, "Khong doc duoc token xac thuc cho pid %d\n", pid);
        return -1;
    }

    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) { perror("socket"); return -1; }
    set_client_sock_timeouts(fd);

    struct sockaddr_un addr;
    socklen_t addrlen = build_abstract_addr(&addr, pid);

    if (connect(fd, (struct sockaddr *)&addr, addrlen) != 0) {
        perror("connect toi daemon");
        close(fd);
        return -1;
    }

    char msg[600];
    int mlen = snprintf(msg, sizeof(msg), "%s\n%s", token, command_line);
    ssize_t written = write(fd, msg, (size_t)mlen);
    (void)written;
    shutdown(fd, SHUT_WR);

    char buf[8192];
    ssize_t n;
    while ((n = read(fd, buf, sizeof(buf))) > 0) {
        fwrite(buf, 1, (size_t)n, stdout);
    }

    close(fd);
    return 0;
}

int client_send_existing_command(int pid, const char *opt_token, const char *command_line) {
    char token_buf[64];
    const char *tok = opt_token;
    if (!tok || !tok[0]) {
        if (daemon_get_token(pid, token_buf, sizeof(token_buf)) != 0) {
            fprintf(stderr, "Khong doc duoc token xac thuc cho pid %d\n", pid);
            return -1;
        }
        tok = token_buf;
    }

    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) { perror("socket"); return -1; }
    set_client_sock_timeouts(fd);

    struct sockaddr_un addr;
    socklen_t addrlen = build_abstract_addr(&addr, pid);

    if (connect(fd, (struct sockaddr *)&addr, addrlen) != 0) {
        perror("connect toi daemon");
        close(fd);
        return -1;
    }

    char msg[4096];
    int mlen = snprintf(msg, sizeof(msg), "%s\n%s", tok, command_line);
    if (mlen < 0 || (size_t)mlen >= sizeof(msg)) {
        fprintf(stderr, "Lenh qua dai\n");
        close(fd);
        return -1;
    }

    size_t sent = 0;
    while (sent < (size_t)mlen) {
        ssize_t w = write(fd, msg + sent, (size_t)mlen - sent);
        if (w <= 0) break;
        sent += (size_t)w;
    }
    shutdown(fd, SHUT_WR);

    char buf[8192];
    ssize_t n;
    while ((n = read(fd, buf, sizeof(buf))) > 0) {
        fwrite(buf, 1, (size_t)n, stdout);
    }

    close(fd);
    return 0;
}
