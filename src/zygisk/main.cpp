#include "zygisk.hpp"
#include "../speedhack_shared.h"

#include <android/log.h>
#include <fcntl.h>
#include <inttypes.h>
#include <pthread.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#define LOG_TAG "Zygisk-SysSync"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" {
    int time_sync_speed_init(void);
    extern SpeedControl g_time_sync_ctrl;
}

static bool is_target_package(const std::string &pkg, int uid) {
    // Only target user applications (uid >= 10000)
    if (uid < 10000) return false;

    // Filter out common system / core packages
    if (pkg.empty() ||
        pkg == "android" ||
        pkg.rfind("com.android.", 0) == 0 ||
        pkg.rfind("com.google.android.", 0) == 0 ||
        pkg == "com.topjohnwu.magisk" ||
        pkg == "me.bmax.apatch" ||
        pkg == "io.github.a13e300.ksuwebui" ||
        pkg == "com.ramdaemon.overlay") {
        return false;
    }

    // Check configuration file
    // 1. /data/adb/modules/sys_sync_service/packages.list
    // 2. /data/local/tmp/sys_sync_packages.list
    const char *cfg_paths[] = {
        "/data/adb/modules/sys_sync_service/packages.list",
        "/data/local/tmp/sys_sync_packages.list",
        nullptr
    };

    for (int i = 0; cfg_paths[i]; i++) {
        FILE *fp = fopen(cfg_paths[i], "re");
        if (fp) {
            char line[256];
            bool has_entries = false;
            while (fgets(line, sizeof(line), fp)) {
                char *p = line;
                while (*p && (*p == ' ' || *p == '\t')) p++;
                char *end = p + strlen(p) - 1;
                while (end > p && (*end == '\r' || *end == '\n' || *end == ' ' || *end == '\t')) {
                    *end = '\0';
                    end--;
                }
                if (*p == '\0' || *p == '#') continue;
                has_entries = true;
                if (strcmp(p, "*") == 0 || strcmp(p, "all") == 0) {
                    fclose(fp);
                    return true;
                }
                if (pkg == p || pkg.rfind(std::string(p) + ":", 0) == 0) {
                    fclose(fp);
                    return true;
                }
            }
            fclose(fp);
            if (has_entries) {
                // Config exists and has non-wildcard entries, and this package was not matched
                return false;
            }
        }
    }

    // Default if no config file exists or it's empty: allow user apps
    return true;
}

static void *ipc_server_thread(void *arg) {
    (void)arg;
    pid_t pid = getpid();

    // Create an abstract Unix domain socket: \0sys_sync_speed_<pid>
    int server_fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (server_fd < 0) {
        LOGE("Failed to create abstract socket");
        return nullptr;
    }

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    char sock_name[64];
    snprintf(sock_name, sizeof(sock_name), "sys_sync_speed_%d", (int)pid);
    size_t name_len = strlen(sock_name);
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, sock_name, name_len);
    socklen_t addr_len = sizeof(sa_family_t) + 1 + name_len;

    if (bind(server_fd, (struct sockaddr *)&addr, addr_len) < 0) {
        LOGE("Failed to bind abstract socket: %s", sock_name);
        close(server_fd);
        return nullptr;
    }

    if (listen(server_fd, 4) < 0) {
        LOGE("Failed to listen on abstract socket");
        close(server_fd);
        return nullptr;
    }

    LOGI("SysSync Zygisk IPC server listening on @%s", sock_name);

    while (true) {
        int client_fd = accept4(server_fd, nullptr, nullptr, SOCK_CLOEXEC);
        if (client_fd < 0) {
            if (errno == EINTR) continue;
            break;
        }

        char buf[256];
        ssize_t n = read(client_fd, buf, sizeof(buf) - 1);
        if (n > 0) {
            buf[n] = '\0';
            while (n > 0 && (buf[n - 1] == '\r' || buf[n - 1] == '\n' || buf[n - 1] == ' ')) {
                buf[--n] = '\0';
            }

            char resp[256];
            memset(resp, 0, sizeof(resp));

            if (strncmp(buf, "speed_set ", 10) == 0 || strncmp(buf, "SET_SPEED ", 10) == 0) {
                const char *val_str = buf + 10;
                double rate = strtod(val_str, nullptr);
                int sleep_flag = 1;
                const char *sp = strchr(val_str, ' ');
                if (sp) sleep_flag = atoi(sp + 1) != 0 ? 1 : 0;

                if (rate < 0.01) rate = 0.01;
                if (rate > 1000.0) rate = 1000.0;

                g_time_sync_ctrl.speed = rate;
                g_time_sync_ctrl.flags = SPEEDHACK_FLAG_ENABLED | (sleep_flag ? SPEEDHACK_FLAG_SLEEP : 0);
                if (rate < 0.9999 || rate > 1.0001) {
                    g_time_sync_ctrl.ever_activated = 1;
                }
                g_time_sync_ctrl.seq += 1;

                snprintf(resp, sizeof(resp), "SPEED_OK rate=%.4g sleep=%d seq=%" PRIu64 "\n",
                         g_time_sync_ctrl.speed, sleep_flag, g_time_sync_ctrl.seq);
            } else if (strcmp(buf, "speed_status") == 0 || strcmp(buf, "GET_STATUS") == 0) {
                snprintf(resp, sizeof(resp),
                         "SPEED_STATUS clock=1 bound=0 rate=%.4g sleep=%d libs=%" PRIu64 " hooks=%" PRIu64 " calls=%" PRIu64 "\n",
                         g_time_sync_ctrl.speed,
                         (g_time_sync_ctrl.flags & SPEEDHACK_FLAG_SLEEP) ? 1 : 0,
                         g_time_sync_ctrl.hooked_libs,
                         g_time_sync_ctrl.hooked_syms,
                         g_time_sync_ctrl.calls_count);
            } else if (strcmp(buf, "rehook") == 0 || strcmp(buf, "REHOOK") == 0) {
                int count = time_sync_speed_init();
                snprintf(resp, sizeof(resp), "REHOOK_OK hooks=%d\n", count);
            } else if (strcmp(buf, "ping") == 0 || strcmp(buf, "PING") == 0) {
                snprintf(resp, sizeof(resp), "PONG\n");
            } else {
                snprintf(resp, sizeof(resp), "ERR Unknown command\n");
            }

            write(client_fd, resp, strlen(resp));
        }
        close(client_fd);
    }

    close(server_fd);
    return nullptr;
}

static void *hook_worker_thread(void *arg) {
    (void)arg;
    LOGI("SysSync Zygisk postAppSpecialize: initial hook");
    time_sync_speed_init();

    // Start abstract socket server
    pthread_t ipc_th;
    pthread_create(&ipc_th, nullptr, ipc_server_thread, nullptr);
    pthread_detach(ipc_th);

    // Periodically re-hook during startup so late-loaded game engines (Unity, Unreal, Cocos) get hooked
    for (int i = 0; i < 10; i++) {
        sleep(2);
        time_sync_speed_init();
    }
    return nullptr;
}

class SysSyncZygiskModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        this->api = api;
        this->env = env;
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs *args) override {
        const char *process_name = nullptr;
        if (args->nice_name) {
            process_name = env->GetStringUTFChars(args->nice_name, nullptr);
        }

        std::string pkg = process_name ? process_name : "";
        if (process_name) {
            env->ReleaseStringUTFChars(args->nice_name, process_name);
        }

        if (!is_target_package(pkg, args->uid)) {
            // Not targeted: unload module library from this process
            api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            is_targeted = false;
            return;
        }

        is_targeted = true;
        LOGI("SysSync targeted app detected: %s (uid=%d)", pkg.c_str(), args->uid);
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs *args) override {
        (void)args;
        if (!is_targeted) return;

        pthread_t th;
        pthread_create(&th, nullptr, hook_worker_thread, nullptr);
        pthread_detach(th);
    }

private:
    zygisk::Api *api = nullptr;
    JNIEnv *env = nullptr;
    bool is_targeted = false;
};

REGISTER_ZYGISK_MODULE(SysSyncZygiskModule)
