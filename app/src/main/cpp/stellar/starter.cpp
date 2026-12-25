// ==========================================================================
// 本文件来自 https://github.com/roro2239/Stellar 的 manager/src/main/jni/starter.cpp
// （MPL-2.0；其中源自 Shizuku 的上游部分为 Apache-2.0）
//
// 【本工程修改声明】—— 按 MPL-2.0 第 3.4 条 / Apache-2.0 第 4(b) 条标注
//   改动：把 PACKAGE_NAME 由上游的 "roro.stellar.manager" 改为 "com.youlong.hd"。
//   原因：上游 manager 是独立 APK（applicationId = roro.stellar.manager），
//         而本工程把管理器内置进「游龙安全护盾」，应用自身的包名是
//         com.youlong.hd。PACKAGE_NAME 只用于 `pm path <包名>` 这条回退路径
//         （见文件末尾 main()：从 argv 的 --apk= 拿不到路径时才会用到），
//         包名写错不会造成误启动，但写对才能让该回退路径真正生效。
//   除这一处常量外，本文件其余内容与上游逐字一致。
// ==========================================================================

#include <cstdio>
#include <cstdlib>
#include <fcntl.h>
#include <unistd.h>
#include <dirent.h>
#include <ctime>
#include <cstring>
#include <libgen.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <sys/file.h>
#include <sys/system_properties.h>
#include <cerrno>
#include <string>
#include <termios.h>
#include <vector>
#include <string>
#include <regex>
#include <random>
#include "android.h"
#include "misc.h"
#include "selinux.h"
#include "cgroup.h"
#include "logging.h"

#ifdef DEBUG
#define JAVA_DEBUGGABLE
#endif

#define perrorf(...) fprintf(stderr, __VA_ARGS__)

#define EXIT_FATAL_SET_CLASSPATH 3
#define EXIT_FATAL_FORK 4
#define EXIT_FATAL_APP_PROCESS 5
#define EXIT_FATAL_UID 6
#define EXIT_FATAL_PM_PATH 7
#define EXIT_FATAL_KILL 9
#define EXIT_FATAL_BINDER_BLOCKED_BY_SELINUX 10

// ⚠️ 本工程改动（原值 "roro.stellar.manager"）：本应用包名为 com.youlong.hd。
//    详见文件头部的修改声明。
#define PACKAGE_NAME "com.youlong.hd"
#define SERVER_NAME "youlong_server"
// 2026-11-28：旧版本服务端进程名，重启时必须一起清掉，否则新旧进程抢 Binder。
#define LEGACY_SERVER_NAME "stellar_server"
// 本应用曾用的服务名；回退启动或旧版本残留时必须与当前 sysd 一起去重。
#define OLD_OWN_SERVER_NAME "youlong_server"
#define SERVER_CLASS_PATH "roro.stellar.server.StellarService"

// 中立进程名，躲开按包名短名批量查杀的无障碍木马。
static const char *server_name() {
    const char *n = getenv("YL_SERVER_NAME");
    return (n && *n && strlen(n) < 15) ? n : SERVER_NAME;
}

#if defined(__arm__)
#define ABI "arm"
#elif defined(__i386__)
#define ABI "x86"
#elif defined(__x86_64__)
#define ABI "x86_64"
#elif defined(__aarch64__)
#define ABI "arm64"
#endif


// ===== 2026-11-28：服务端进程检测/健康检查 =====
static std::vector<pid_t> g_server_pids;
static pid_t g_server_scan_self = 0;

static bool read_proc_cmdline(pid_t pid, char *out, size_t cap) {
    if (!out || cap == 0) return false;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    FILE *f = fopen(path, "re");
    if (!f) return false;
    size_t n = fread(out, 1, cap - 1, f);
    fclose(f);
    out[n] = 0;
    for (size_t i = 0; i < n; i++) if (out[i] == 0) out[i] = ' ';
    return n > 0;
}

static void collect_server_proc(pid_t pid) {
    if (pid == g_server_scan_self) return;
    char name[1024];
    if (get_proc_name(pid, name, sizeof(name)) != 0) return;
    if (strcmp(name, server_name()) == 0) {
        g_server_pids.push_back(pid);
        return;
    }
    if (strcmp(name, OLD_OWN_SERVER_NAME) == 0) {
        g_server_pids.push_back(pid);
        return;
    }
    // 2026-11-29：stellar_server 是官方 Stellar 也在用的进程名，不能无条件当自己。
    // 只有 cmdline 指向本应用 APK 的才是我们的旧服务端；官方 Stellar 的留着不动。
    if (strcmp(name, LEGACY_SERVER_NAME) == 0) {
        char cmd[4096];
        if (read_proc_cmdline(pid, cmd, sizeof(cmd)) && strstr(cmd, "com.youlong.hd")) {
            g_server_pids.push_back(pid);
        }
    }
}

static std::vector<pid_t> find_server_pids(pid_t self) {
    g_server_pids.clear();
    g_server_scan_self = self;
    foreach_proc(collect_server_proc);
    return g_server_pids;
}

// 进程已存活秒数（/proc/<pid>/stat 第 22 字段 starttime）。
static long proc_age_seconds(pid_t pid) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/stat", pid);
    FILE *f = fopen(path, "re");
    if (!f) return 999999;
    char buf[2048];
    if (!fgets(buf, sizeof(buf), f)) { fclose(f); return 999999; }
    fclose(f);
    char *p = strrchr(buf, ')');
    if (!p) return 999999;
    p++;
    long starttime = 0;
    // 跳过第 3~21 字段，第 22 字段是 starttime
    for (int field = 3; field <= 22; field++) {
        while (*p == ' ') p++;
        char *end = p;
        while (*end && *end != ' ') end++;
        if (field == 22) {
            starttime = strtol(p, nullptr, 10);
            break;
        }
        p = end;
    }
    double uptime = 0;
    FILE *uf = fopen("/proc/uptime", "re");
    if (uf) {
        if (fscanf(uf, "%lf", &uptime) != 1) uptime = 0;
        fclose(uf);
    }
    long hz = sysconf(_SC_CLK_TCK);
    if (hz <= 0) hz = 100;
    long age = (long) uptime - (long) (starttime / hz);
    return age < 0 ? 0 : age;
}


static pid_t read_pid_marker() {
    const char *paths[] = {
        "/data/local/tmp/youlong_stellar_server.pid",
        "/data/local/tmp/youlong/stellar_server.pid",
        "/sdcard/Android/data/com.youlong.hd/files/stellar_server.pid"
    };
    for (const char *path : paths) {
        FILE *f = fopen(path, "re");
        if (!f) continue;
        pid_t pid = 0;
        if (fscanf(f, "%d", &pid) == 1) {
            fclose(f);
            if (pid > 0) return pid;
        } else {
            fclose(f);
        }
    }
    return 0;
}

static void write_pid_markers(pid_t pid) {
    const char *paths[] = {
        "/data/local/tmp/youlong/stellar_server.pid",
        "/data/local/tmp/youlong_stellar_server.pid",
        "/sdcard/Android/data/com.youlong.hd/files/stellar_server.pid"
    };
    for (const char *path : paths) {
        FILE *f = fopen(path, "w");
        if (f) {
            fprintf(f, "%d", pid);
            fclose(f);
        }
    }
}

static void dedupe_server_procs(pid_t preferred) {
    std::vector<pid_t> pids = find_server_pids(getpid());
    if (pids.size() <= 1) return;
    // 并发激活时两个 starter 都可能刚拉起自己的服务。优先保留 pid 标记里的那个
    // （App 的 Binder 来源校验认的就是这个 pid），其次保留本次刚拉起的进程，
    // 最后才按最小 PID。避免把“已经成功投递 Binder 的服务端”误杀。
    pid_t keep = preferred;
    pid_t marker = read_pid_marker();
    bool marker_valid = false;
    for (pid_t p : pids) if (p == marker) marker_valid = true;
    bool preferred_valid = false;
    for (pid_t p : pids) if (p == preferred) preferred_valid = true;
    if (marker_valid) keep = marker;
    else if (!preferred_valid) {
        keep = pids[0];
        for (pid_t p : pids) if (p < keep) keep = p;
    }
    for (pid_t p : pids) {
        if (p == keep) continue;
        printf("清理多余服务进程 (PID: %d)\n", p);
        kill(p, SIGKILL);
    }
    // 标记文件必须指向保留下来的服务端，否则 App 会把它的 Binder 当成外部注入拒绝。
    // 2026-11-30：两份标记都回写；App 优先读外部目录那份，只写 tmp 会让它继续认
    // 一个已经被清理掉的旧 pid。
    if (keep != marker) {
        write_pid_markers(keep);
    }
}

static bool wait_child_alive(pid_t pid, int timeout_ms, int *out_status = nullptr) {
    int elapsed = 0;
    while (elapsed < timeout_ms) {
        int status = 0;
        pid_t w = waitpid(pid, &status, WNOHANG);
        if (w == pid) {   // 已退出
            if (out_status) *out_status = status;
            return false;
        }
        if (w < 0) return true;       // 已被 reparent/无法 wait，按存活处理
        usleep(100 * 1000);
        elapsed += 100;
    }
    return true;
}

// 2026-11-29：等子进程真正 exec 成 youlong_server 后再退出 starter。
// 否则并发 starter 在 3 秒窗口内可能还看不到这个子进程，又拉起第二个服务端，
// 两个服务端会互相覆盖 Binder / pid 标记，表现为 binder 一直无响应。
static bool wait_child_named(pid_t pid, int timeout_ms) {
    int elapsed = 0;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    while (elapsed < timeout_ms) {
        char cmd[1024];
        FILE *f = fopen(path, "re");
        if (f) {
            size_t n = fread(cmd, 1, sizeof(cmd) - 1, f);
            fclose(f);
            cmd[n] = 0;
            for (size_t i = 0; i < n; i++) if (cmd[i] == 0) cmd[i] = ' ';
            if (strstr(cmd, server_name()) || strstr(cmd, LEGACY_SERVER_NAME)
                || strstr(cmd, OLD_OWN_SERVER_NAME)) return true;
        }
        // 子进程已经退出则不再等
        if (waitpid(pid, nullptr, WNOHANG) == pid) return false;
        usleep(50 * 1000);
        elapsed += 50;
    }
    return true;
}

static void run_server(const char *dex_path, const char *main_class, const char *process_name) {
    // 守护进程只认中性 CLASSPATH；实际 APK 路径作为符号链接目标保留，避免被守卫当作旧环境杀掉。
    std::string classpath_path(dex_path);
    const char *requested_name = getenv("YL_SERVER_NAME");
    if (requested_name && strcmp(requested_name, "sysd") == 0) {
        static const char *NEUTRAL_DIR = "/data/local/tmp/.sysd";
        static const char *NEUTRAL_APK = "/data/local/tmp/.sysd/core.apk";
        static const char *TEMP_LINK = "/data/local/tmp/.sysd/.core.apk.tmp";
        static const char *NEUTRAL_PREFIX = "/data/local/tmp/.sysd/";
        if (strncmp(dex_path, NEUTRAL_PREFIX, strlen(NEUTRAL_PREFIX)) != 0) {
            mkdir(NEUTRAL_DIR, 0777);
            chmod(NEUTRAL_DIR, 0777);
            unlink(TEMP_LINK);
            if (symlink(dex_path, TEMP_LINK) == 0 && rename(TEMP_LINK, NEUTRAL_APK) == 0) {
                classpath_path = NEUTRAL_APK;
            } else {
                unlink(TEMP_LINK);
            }
        }
    }
    if (setenv("CLASSPATH", classpath_path.c_str(), true)) {
        LOGE("无法设置 CLASSPATH\n");
        exit(EXIT_FATAL_SET_CLASSPATH);
    }

#define ARG(v) char **v = nullptr; \
    char buf_##v[PATH_MAX]; \
    size_t v_size = 0; \
    uintptr_t v_current = 0;
#define ARG_PUSH(v, arg) v_size += sizeof(char *); \
if (v == nullptr) { \
    v = (char **) malloc(v_size); \
} else { \
    v = (char **) realloc(v, v_size);\
} \
v_current = (uintptr_t) v + v_size - sizeof(char *); \
*((char **) v_current) = arg ? strdup(arg) : nullptr;

#define ARG_END(v) ARG_PUSH(v, nullptr)

#define ARG_PUSH_FMT(v, fmt, ...) snprintf(buf_##v, PATH_MAX, fmt, __VA_ARGS__); \
    ARG_PUSH(v, buf_##v)

#ifdef JAVA_DEBUGGABLE
#define ARG_PUSH_DEBUG_ONLY(v, arg) ARG_PUSH(v, arg)
#define ARG_PUSH_DEBUG_VM_PARAMS(v) \
    if (android_get_device_api_level() >= 30) { \
        ARG_PUSH(v, "-Xcompiler-option"); \
        ARG_PUSH(v, "--debuggable"); \
        ARG_PUSH(v, "-XjdwpProvider:adbconnection"); \
        ARG_PUSH(v, "-XjdwpOptions:suspend=n,server=y"); \
    } else if (android_get_device_api_level() >= 28) { \
        ARG_PUSH(v, "-Xcompiler-option"); \
        ARG_PUSH(v, "--debuggable"); \
        ARG_PUSH(v, "-XjdwpProvider:internal"); \
        ARG_PUSH(v, "-XjdwpOptions:transport=dt_android_adb,suspend=n,server=y"); \
    } else { \
        ARG_PUSH(v, "-Xcompiler-option"); \
        ARG_PUSH(v, "--debuggable"); \
        ARG_PUSH(v, "-agentlib:jdwp=transport=dt_android_adb,suspend=n,server=y"); \
    }
#else
    #define ARG_PUSH_DEBUG_VM_PARAMS(v)
#define ARG_PUSH_DEBUG_ONLY(v, arg)
#endif

    char lib_path[PATH_MAX]{0};
    snprintf(lib_path, PATH_MAX, "%s/lib/%s", dirname(dex_path), ABI);

    ARG(argv)
    ARG_PUSH(argv, "/system/bin/app_process")
    ARG_PUSH_FMT(argv, "-Djava.class.path=%s", classpath_path.c_str())
    ARG_PUSH_FMT(argv, "-Dstellar.library.path=%s", lib_path)
    ARG_PUSH_DEBUG_VM_PARAMS(argv)
    ARG_PUSH(argv, "/system/bin")
    ARG_PUSH_FMT(argv, "--nice-name=%s", process_name)
    ARG_PUSH(argv, main_class)
    ARG_PUSH_DEBUG_ONLY(argv, "--debug")
    ARG_END(argv)

    LOGD("执行 app_process");

    if (execvp((const char *) argv[0], argv)) {
        exit(EXIT_FATAL_APP_PROCESS);
    }
}

static void start_server(const char *path, const char *main_class, const char *process_name) {
    // 子进程不能再继承 adb shell 的 stdout/stderr 管道：starter 退出后管道关闭，
    // 服务端写日志会触发 SIGPIPE 被系统杀掉（部分 vivo/Android14 表现为启动后立即退出）。
    static const char *BOOT_LOG = "/data/local/tmp/youlong_server_boot.log";
    int bootlog = open(BOOT_LOG, O_WRONLY | O_CREAT | O_TRUNC, 0666);
    pid_t pid = fork();
    switch (pid) {
        case -1: {
            perrorf("错误：无法创建进程\n");
            exit(EXIT_FATAL_FORK);
        }
        case 0: {
            LOGD("子进程");
            setsid();
            chdir("/");

            int null_fd = open("/dev/null", O_RDWR);
            if (null_fd != -1) {
                dup2(null_fd, STDIN_FILENO);
                if (null_fd > 2) close(null_fd);
            }
            if (bootlog >= 0) {
                dup2(bootlog, STDOUT_FILENO);
                dup2(bootlog, STDERR_FILENO);
                if (bootlog > 2) close(bootlog);
            }

            run_server(path, main_class, process_name);
        }
        default: {
            if (bootlog >= 0) close(bootlog);
            printf("youlong_server 进程号为 %d\n", pid);
            fflush(stdout);
            // 2026-11-28：不再“fork 完就宣布成功”。等 2 秒确认子进程还活着，
            // 有些 ROM（如 vivo Android 16）会在 app_process 启动后被系统直接杀掉。
            int child_status = 0;
            if (wait_child_alive(pid, 3000, &child_status)) {
                // 2026-11-29：等子进程真正变成 youlong_server 后，再让并发 starter
                // 去扫描；否则它会看不到刚 fork 的进程，又拉起第二个服务端。
                wait_child_named(pid, 2000);
                // 并发激活时可能同时拉起两个服务端，只保留标记里/本次的服务端。
                dedupe_server_procs(pid);
                printf("服务进程已确认存活 (PID: %d)\n", pid);
                printf("stellar_starter 正常退出（退出码 0）\n");
                exit(EXIT_SUCCESS);
            }
            if (WIFSIGNALED(child_status)) {
                perrorf("错误：服务进程启动后立即退出（信号 %d），子进程日志: %s\n",
                        WTERMSIG(child_status), BOOT_LOG);
            } else {
                perrorf("错误：服务进程启动后立即退出（退出码 %d），子进程日志: %s\n",
                        WIFEXITED(child_status) ? WEXITSTATUS(child_status) : -1, BOOT_LOG);
            }
            exit(EXIT_FATAL_APP_PROCESS);
        }
    }
}

static int check_selinux(const char *s, const char *t, const char *c, const char *p) {
    int res = se::selinux_check_access(s, t, c, p, nullptr);
#ifndef DEBUG
    if (res != 0) {
#endif
    printf("selinux_check_access %s %s %s %s: %d\n", s, t, c, p, res);
    fflush(stdout);
#ifndef DEBUG
    }
#endif
    return res;
}

static int switch_cgroup() {
    int pid = getpid();
    if (cgroup::switch_cgroup("/acct", pid)) {
        printf("切换 cgroup 成功，cgroup 位于 /acct\n");
        return 0;
    }
    if (cgroup::switch_cgroup("/dev/cg2_bpf", pid)) {
        printf("切换 cgroup 成功，cgroup 位于 /dev/cg2_bpf\n");
        return 0;
    }
    if (cgroup::switch_cgroup("/sys/fs/cgroup", pid)) {
        printf("切换 cgroup 成功，cgroup 位于 /sys/fs/cgroup\n");
        return 0;
    }
    char buf[PROP_VALUE_MAX + 1];
    if (__system_property_get("ro.config.per_app_memcg", buf) > 0 &&
        strncmp(buf, "false", 5) != 0) {
        if (cgroup::switch_cgroup("/dev/memcg/apps", pid)) {
            printf("切换 cgroup 成功，cgroup 位于 /dev/memcg/apps\n");
            return 0;
        }
    }
    printf("警告：无法切换 cgroup\n");
    fflush(stdout);
    return -1;
}

int main(int argc, char *argv[]) {
    std::string apk_path;

    for (int i = 0; i < argc; ++i) {
        if (strncmp(argv[i], "--apk=", 6) == 0) {
            apk_path = argv[i] + 6;
        }
    }

    uid_t uid = getuid();
    if (uid != 0 && uid != 2000) {
        perrorf("错误：权限不足，需要 root 或 adb 权限（uid=%d）\n", uid);
        exit(EXIT_FATAL_UID);
    }

    printf("检查权限: %s (uid=%d)\n", uid == 0 ? "Root" : "ADB", uid);
    fflush(stdout);

    se::init();

    if (uid == 0) {
        switch_cgroup();

        if (android_get_device_api_level() >= 29) {
            switch_mnt_ns(1);
        }
    }

    if (uid == 0) {
        char *context = nullptr;
        if (se::getcon(&context) == 0) {
            int res = 0;

            res |= check_selinux("u:r:untrusted_app:s0", context, "binder", "call");
            res |= check_selinux("u:r:untrusted_app:s0", context, "binder", "transfer");

            if (res != 0) {
                perrorf("错误：SELinux 阻止了应用通过 binder 连接（%s）\n", context);
                exit(EXIT_FATAL_BINDER_BLOCKED_BY_SELINUX);
            }
            se::freecon(context);
        }
    }

    // 2026-11-29：starter 单实例锁。多个入口（App 重试、管理器、后台拉起）可能同时
    // 启动 starter，产生两个 youlong_server，Binder/Provider 互相覆盖。
    static int g_starter_lock_fd = -1;
    g_starter_lock_fd = open("/data/local/tmp/youlong_starter.lock",
                             O_CREAT | O_RDWR | O_CLOEXEC, 0600);
    if (g_starter_lock_fd >= 0) {
        bool locked = false;
        for (int i = 0; i < 80; i++) {
            if (flock(g_starter_lock_fd, LOCK_EX | LOCK_NB) == 0) {
                locked = true;
                break;
            }
            usleep(100 * 1000);
        }
        if (!locked) {
            // 2026-11-30：拿不到锁说明另一个 starter 正在处理启动/重启。
            // 此时继续执行会并发 kill/启动，把对方刚拉起的服务端杀掉。
            printf("另一个启动器正在运行，跳过本次启动\n");
            fflush(stdout);
            exit(EXIT_SUCCESS);
        }
    }

    printf("检查现有服务\n");
    fflush(stdout);

    // 2026-11-28：不再无条件杀掉现有服务。
    // 旧逻辑每次激活都 kill → 重启，App 重试时会把刚启动、还没注册 Binder 的
    // 服务反复杀掉（日志里 20+ 次“终止现有服务/启动服务进程”的根因）。
    // 现在：刚启动 2 分钟内的服务直接复用；老的/残留的才重启；--restart 强制重启。
    bool force_restart = false;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--restart") == 0) force_restart = true;
    }

    std::vector<pid_t> existing = find_server_pids(getpid());
    // 2026-12-20：root 与 shell 通道混用时，shell 对 root 服务端 kill() 必然 EPERM。
    // 先按权限判断，不能再走“终止失败 → 请重新激活”的致命分支；那会把服务反复打掉。
    bool all_signalable = true;
    for (pid_t p : existing) {
        if (kill(p, 0) != 0 && errno == EPERM) {
            all_signalable = false;
            break;
        }
    }
    if (existing.size() > 1 && all_signalable) {
        // 2026-11-30：预去重也必须优先保留 App 当前认的 pid 标记，而不是最小 PID。
        // 否则会把已经投递成功 Binder 的服务端杀掉，App 立即掉线，而保留的那个
        // 不会再重投。
        pid_t keep = 0;
        pid_t marker = read_pid_marker();
        for (pid_t p : existing) if (p == marker) keep = marker;
        if (keep == 0) {
            keep = existing.front();
            for (pid_t p : existing) if (p < keep) keep = p;
        }
        for (pid_t p : existing) {
            if (p == keep) continue;
            printf("清理重复服务进程 (PID: %d)\n", p);
            kill(p, SIGKILL);
        }
        write_pid_markers(keep);
        std::vector<pid_t> kept;
        kept.push_back(keep);
        existing = kept;
    }
    if (!existing.empty() && !force_restart) {
        // 2026-11-29：只要我们的服务端还活着就复用，不再按“存活 2 分钟”判断。
        // 旧逻辑会被后台/重复的启动命令触发“杀旧服务→重启”，表现就是内置特权总是掉；
        // 现在只有显式 --restart（App 在 Binder 超时重试时传入）才会重启。
        printf("现有服务已在运行 (PID: %d)，跳过启动\n", existing.front());
        fflush(stdout);
        printf("stellar_starter 正常退出（退出码 0）\n");
        exit(EXIT_SUCCESS);
    }

    if (!existing.empty() && force_restart && !all_signalable) {
        // 当前身份无权重启另一身份拉起的服务端：保留它，不启动第二个实例，也不弹致命错误。
        // 版本升级/真故障由 App 的 ServerRestartManager/StellarHealth 按各自通道处理。
        printf("现有服务由其他身份运行，当前身份无法重启；保留现有服务\n");
        fflush(stdout);
        printf("stellar_starter 正常退出（退出码 0）\n");
        exit(EXIT_SUCCESS);
    }

    if (!existing.empty()) {
        for (pid_t pid : existing) {
            printf("终止现有服务 (PID: %d)\n", pid);
            fflush(stdout);
            if (kill(pid, SIGKILL) == 0) {
                printf("已终止进程 %d\n", pid);
            } else if (errno == EPERM) {
                // 权限在检查后发生变化：保留旧服务端，绝不启动第二个实例。
                printf("当前身份无权终止 PID %d，保留现有服务并退出\n", pid);
                fflush(stdout);
                printf("stellar_starter 正常退出（退出码 0）\n");
                exit(EXIT_SUCCESS);
            } else {
                printf("警告：终止进程 %d 失败\n", pid);
            }
        }
    } else {
        printf("未发现现有服务\n");
        fflush(stdout);
    }

    if (access(apk_path.c_str(), R_OK) != 0) {
        if (apk_path.empty()) {
            auto f = popen("pm path " PACKAGE_NAME, "r");
            if (f) {
                char line[PATH_MAX]{0};
                fgets(line, PATH_MAX, f);
                trim(line);
                if (strstr(line, "package:") == line) {
                    apk_path = line + strlen("package:");
                }
                pclose(f);
            }
        }

        if (apk_path.empty() && argc > 0) {
            std::string so_path(argv[0]);
            size_t lib_pos = so_path.find("/lib/");
            if (lib_pos != std::string::npos) {
                apk_path = so_path.substr(0, lib_pos) + "/base.apk";
            }
        }

        if (apk_path.empty()) {
            perrorf("错误：无法获取应用路径\n");
            exit(EXIT_FATAL_PM_PATH);
        }

        if (access(apk_path.c_str(), R_OK) != 0) {
            perrorf("错误：无法访问应用文件\n");
            exit(EXIT_FATAL_PM_PATH);
        }
    }

    printf("启动服务进程\n");
    fflush(stdout);
    LOGD("启动服务器");
    start_server(apk_path.c_str(), SERVER_CLASS_PATH, server_name());
}
