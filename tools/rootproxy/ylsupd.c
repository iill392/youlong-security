// 业务逻辑
#define _GNU_SOURCE
#include <stdarg.h>
#include <stddef.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <signal.h>
#include <dirent.h>
#include <sys/ptrace.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/uio.h>
#include <sys/wait.h>
#include <sys/prctl.h>

#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>

#if defined(__aarch64__)
#include <asm/ptrace.h>
#elif defined(__arm__)
#include <asm/ptrace.h>
#ifndef ARM_r7
#define ARM_r7 uregs[7]
#endif
#elif defined(__x86_64__)
#include <sys/user.h>
#endif




#define YL_VERSION "ylsupd 2.1 (ROUND62)"
__attribute__((used)) static const char YL_MARK[] = "YLSUPD4 delete guardian";

#define DEF_QUEUE "/data/local/tmp/youlong/q"
#define DEF_POLICY_FILE "/data/adb/youlong/delete_policy"
#define DEF_ALLOW_FILE "/data/adb/youlong/delete_allow.txt"
#define DEF_AUDIT "/data/adb/youlong/delete.log"
#define DEF_TIMEOUT_S 20
#define ASK_ACK_MS 3000

#ifndef PTRACE_GET_SYSCALL_INFO
#define PTRACE_GET_SYSCALL_INFO 0x420e
#endif
#ifndef PTRACE_EVENT_SECCOMP
#define PTRACE_EVENT_SECCOMP 7
#endif
#ifndef SECCOMP_RET_TRACE
#define SECCOMP_RET_TRACE 0x7ff00000U
#endif
#ifndef __WALL
#define __WALL 0x40000000
#endif
#ifndef AT_FDCWD
#define AT_FDCWD (-100)
#endif


struct yl_syscall_info {
    uint8_t op;
    uint8_t pad[3];
    uint32_t arch;
    uint64_t instruction_pointer;
    uint64_t stack_pointer;
    union {
        struct {
            uint64_t nr;
            uint64_t args[6];
        } entry;
        struct {
            int64_t rval;
            uint8_t is_error;
        } exit;
        struct {
            uint64_t nr;
            uint64_t args[6];
            uint32_t ret_data;
        } seccomp;
    };
};
#define YL_SC_OP_ENTRY 1
#define YL_SC_OP_EXIT 2
#define YL_SC_OP_SECCOMP 3




#if defined(__aarch64__)
#define YL_ARCH AUDIT_ARCH_AARCH64
#define YL_ARCH_NAME "arm64-v8a"
#define SC_UNLINKAT 35
#define SC_RENAMEAT 38
#define SC_TRUNCATE 45
#define SC_FTRUNCATE 46
#define SC_RENAMEAT2 276
#define SC_OPENAT 56


#define SC_UNLINK 0
#define SC_RMDIR 0
#define SC_RENAME 0
#define HAS_UNLINK 0
#define HAS_RMDIR 0
#define HAS_RENAME 0
static const int DEL_NR[] = {SC_UNLINKAT, SC_RENAMEAT, SC_TRUNCATE, SC_FTRUNCATE, SC_RENAMEAT2};
#elif defined(__arm__)
#define YL_ARCH AUDIT_ARCH_ARM
#define YL_ARCH_NAME "armeabi-v7a"
#define SC_UNLINK 10
#define SC_RENAME 38
#define SC_RMDIR 40
#define SC_TRUNCATE 92
#define SC_FTRUNCATE 93
#define SC_RENAMEAT 329
#define SC_UNLINKAT 330
#define SC_RENAMEAT2 382
#define SC_OPENAT 322
#define SC_OPEN 5
#define SC_CREAT 8
#define HAS_UNLINK 1
#define HAS_RMDIR 1
#define HAS_RENAME 1
static const int DEL_NR[] = {SC_UNLINK, SC_RENAME, SC_RMDIR, SC_TRUNCATE, SC_FTRUNCATE,
                             SC_RENAMEAT, SC_UNLINKAT, SC_RENAMEAT2};
#elif defined(__x86_64__)
#define YL_ARCH AUDIT_ARCH_X86_64
#define YL_ARCH_NAME "x86_64"
#define SC_TRUNCATE 76
#define SC_FTRUNCATE 77
#define SC_RENAME 82
#define SC_RMDIR 84
#define SC_UNLINK 87
#define SC_UNLINKAT 263
#define SC_RENAMEAT 264
#define SC_RENAMEAT2 316
#define SC_OPENAT 257
#define SC_OPEN 2
#define SC_CREAT 85
#define HAS_UNLINK 1
#define HAS_RMDIR 1
#define HAS_RENAME 1
static const int DEL_NR[] = {SC_TRUNCATE, SC_FTRUNCATE, SC_RENAME, SC_RMDIR, SC_UNLINK,
                             SC_UNLINKAT, SC_RENAMEAT, SC_RENAMEAT2};
#else
#error "unsupported arch"
#endif
#define DEL_NR_COUNT ((int) (sizeof(DEL_NR) / sizeof(DEL_NR[0])))




#if defined(__x86_64__)
#define HAS_COMPAT 1
#define COMPAT_ARCH AUDIT_ARCH_I386
static const int COMPAT_DEL_NR[] = {10 , 38 , 40 ,
                                    92 , 93 ,
                                    301 , 302 ,
                                    353 };
#elif defined(__aarch64__)
#define HAS_COMPAT 1
#define COMPAT_ARCH AUDIT_ARCH_ARM
static const int COMPAT_DEL_NR[] = {10, 38, 40, 92, 93, 329, 330, 382};
#else
#define HAS_COMPAT 0
#define COMPAT_ARCH 0
static const int COMPAT_DEL_NR[] = {0};
#endif
#define COMPAT_DEL_NR_COUNT ((int) (sizeof(COMPAT_DEL_NR) / sizeof(COMPAT_DEL_NR[0])))




static struct {
    const char *queue;
    const char *policy_file;
    const char *allow_file;
    const char *audit;
    const char *policy;
    const char *parent;   
    int timeout_s;
    int force_mode;   
    int strict;       
    int probe;
    char **cmd;
} O = {DEF_QUEUE, DEF_POLICY_FILE, DEF_ALLOW_FILE, DEF_AUDIT, NULL, NULL,
       DEF_TIMEOUT_S, 0, 0, 0, NULL};

static int g_child_status = 0;
static pid_t g_main_child = -1;

static int g_msg_printed = 0;


static int g_danger_decision = 0;   

static pid_t g_tids[256];
static int g_tidn = 0;

static void track_tid(pid_t t) {
    for (int i = 0; i < g_tidn; i++) if (g_tids[i] == t) return;
    if (g_tidn < (int) (sizeof(g_tids) / sizeof(g_tids[0]))) g_tids[g_tidn++] = t;
}

static void untrack_tid(pid_t t) {
    for (int i = 0; i < g_tidn; i++) {
        if (g_tids[i] == t) { g_tids[i] = g_tids[--g_tidn]; return; }
    }
}




static long now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

static void msleep(long ms) {
    struct timespec ts;
    ts.tv_sec = ms / 1000;
    ts.tv_nsec = (ms % 1000) * 1000000L;
    nanosleep(&ts, NULL);
}

static const char B64C[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

static void b64enc(const unsigned char *in, size_t n, char *out) {
    size_t i = 0, o = 0;
    while (i + 2 < n) {
        unsigned v = (in[i] << 16) | (in[i + 1] << 8) | in[i + 2];
        out[o++] = B64C[(v >> 18) & 63];
        out[o++] = B64C[(v >> 12) & 63];
        out[o++] = B64C[(v >> 6) & 63];
        out[o++] = B64C[v & 63];
        i += 3;
    }
    if (i < n) {
        unsigned v = in[i] << 16;
        out[o++] = B64C[(v >> 18) & 63];
        if (i + 1 < n) {
            v |= in[i + 1] << 8;
            out[o++] = B64C[(v >> 12) & 63];
            out[o++] = B64C[(v >> 6) & 63];
        } else {
            out[o++] = B64C[(v >> 12) & 63];
            out[o++] = '=';
        }
        out[o++] = '=';
    }
    out[o] = 0;
}

static int write_all(int fd, const void *buf, size_t n) {
    const char *p = (const char *) buf;
    while (n) {
        ssize_t w = write(fd, p, n);
        if (w < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        p += w;
        n -= (size_t) w;
    }
    return 0;
}

static int write_atomic(const char *path, const char *s, mode_t mode) {
    char tmp[520];
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, mode);
    if (fd < 0) return -1;
    int rc = write_all(fd, s, strlen(s));
    close(fd);
    if (rc != 0) {
        unlink(tmp);
        return -1;
    }
    if (rename(tmp, path) != 0) {
        unlink(tmp);
        return -1;
    }
    return 0;
}

static int read_file(const char *path, char *buf, size_t cap) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    ssize_t n = read(fd, buf, cap - 1);
    close(fd);
    if (n < 0) return -1;
    buf[n] = 0;
    return (int) n;
}

static void audit_line(const char *fmt, ...) {
    if (!O.audit || !*O.audit) return;
    int fd = open(O.audit, O_WRONLY | O_CREAT | O_APPEND, 0600);
    if (fd < 0) return;
    char line[2048];
    int n = snprintf(line, sizeof(line), "%ld ylsupd ", (long) time(NULL));
    va_list ap;
    va_start(ap, fmt);
    n += vsnprintf(line + n, sizeof(line) - (size_t) n - 2, fmt, ap);
    va_end(ap);
    if (n < 0) n = 0;
    if (n < (int) sizeof(line) - 1) line[n++] = '\n';
    write_all(fd, line, (size_t) n);
    close(fd);
}




static void proc_cmdline(pid_t pid, char *out, size_t cap) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0) { out[0] = 0; return; }
    ssize_t n = read(fd, out, cap - 1);
    close(fd);
    if (n <= 0) { out[0] = 0; return; }
    for (ssize_t i = 0; i < n - 1; i++) if (out[i] == 0) out[i] = ' ';
    while (n > 0 && (out[n - 1] == ' ' || out[n - 1] == 0)) out[--n] = 0;
    out[n] = 0;
}

static int proc_uid(pid_t pid) {
    char path[64], buf[2048];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    if (read_file(path, buf, sizeof(buf)) <= 0) return -1;
    char *p = strstr(buf, "\nUid:");
    if (!p) return -1;
    int uid = -1;
    if (sscanf(p + 5, "%d", &uid) != 1) return -1;
    return uid;
}

static int fd_dirname(pid_t pid, long dirfd, char *out, size_t cap) {
    char path[128];
    if (dirfd == AT_FDCWD) snprintf(path, sizeof(path), "/proc/%d/cwd", pid);
    else snprintf(path, sizeof(path), "/proc/%d/fd/%ld", pid, dirfd);
    ssize_t n = readlink(path, out, cap - 1);
    if (n <= 0) return -1;
    out[n] = 0;
    return 0;
}

static int read_tracee_str(pid_t pid, unsigned long addr, char *out, size_t cap) {
    if (!addr) return -1;
    struct iovec local;
    struct iovec remote;
    local.iov_base = out;
    local.iov_len = cap - 1;
    remote.iov_base = (void *) addr;
    remote.iov_len = cap - 1;
    ssize_t n = syscall(SYS_process_vm_readv, pid, &local, 1, &remote, 1, 0);
    if (n <= 0) {
        char path[64];
        snprintf(path, sizeof(path), "/proc/%d/mem", pid);
        int fd = open(path, O_RDONLY);
        if (fd < 0) return -1;
        n = pread(fd, out, cap - 1, (off_t) addr);
        close(fd);
        if (n <= 0) return -1;
    }
    out[n] = 0;
    return 0;
}

static void make_abs(pid_t pid, long dirfd, const char *rel, char *out, size_t cap) {
    if (rel[0] == '/') {
        snprintf(out, cap, "%s", rel);
        return;
    }
    char base[400];
    if (fd_dirname(pid, dirfd, base, sizeof(base)) != 0) {
        snprintf(out, cap, "%s", rel);
        return;
    }
    snprintf(out, cap, "%s/%s", base, rel);
}

static void normalize(const char *in, char *out, size_t cap) {
    char tmp[512];
    snprintf(tmp, sizeof(tmp), "%s", in);
    char *parts[128];
    int n = 0;
    int abs = tmp[0] == '/';
    char *save = NULL;
    for (char *tok = strtok_r(tmp, "/", &save); tok && n < 128;
         tok = strtok_r(NULL, "/", &save)) {
        if (!*tok || !strcmp(tok, ".")) continue;
        if (!strcmp(tok, "..")) {
            if (n > 0) n--;
            continue;
        }
        parts[n++] = tok;
    }
    size_t o = 0;
    out[0] = 0;
    if (abs && o + 1 < cap) out[o++] = '/';
    for (int i = 0; i < n; i++) {
        size_t l = strlen(parts[i]);
        if (i && o + 1 < cap) out[o++] = '/';
        if (o + l >= cap) break;
        memcpy(out + o, parts[i], l);
        o += l;
    }
    out[o] = 0;
    if (o == 0) {
        out[0] = '/';
        out[1] = 0;
    }
}








static int path_has_prefix(const char *path, const char *pre) {
    size_t n = strlen(pre);
    if (strncmp(path, pre, n) != 0) return 0;
    return path[n] == 0 || path[n] == '/';
}

static int is_danger_delete(const char *path) {
    if (!path || path[0] != '/') return 0;
    if (!strcmp(path, "/")) return 1;
    if (!strcmp(path, "/data")) return 1;
    
    if (path_has_prefix(path, "/sdcard")) return 0;
    if (path_has_prefix(path, "/storage")) return 0;
    if (path_has_prefix(path, "/mnt/sdcard")) return 0;
    if (path_has_prefix(path, "/data/local/tmp")) return 0;
    if (path_has_prefix(path, "/data/media")) return 0;
    if (path_has_prefix(path, "/data/local")) return 0;
    static const char *DANGER[] = {
            "/system", "/system_ext", "/vendor", "/product", "/odm", "/apex",
            "/sbin", "/cache", "/metadata", "/persist", "/efs", "/firmware",
            "/modem", "/boot", "/recovery", "/dev/block", "/dev/mapper",
            "/data/adb", "/data/system", "/data/app", "/data/data", "/data/misc",
            "/data/user", "/data/user_de", "/data/property", "/data/dalvik-cache",
            "/data/apex", "/data/tombstones", "/data/anr", "/data/resource-cache",
            "/data/vendor", "/data/odm",
    };
    for (size_t i = 0; i < sizeof(DANGER) / sizeof(DANGER[0]); i++) {
        if (path_has_prefix(path, DANGER[i])) return 1;
    }
    
    if (!strncmp(path, "/data/", 6)) return 1;
    return 0;
}


static int is_danger_write(const char *path) {
    if (!path || path[0] != '/') return 0;
    if (path_has_prefix(path, "/sdcard")) return 0;
    if (path_has_prefix(path, "/storage")) return 0;
    if (path_has_prefix(path, "/mnt/sdcard")) return 0;
    if (path_has_prefix(path, "/data/local/tmp")) return 0;
    if (path_has_prefix(path, "/data/media")) return 0;
    static const char *DANGER[] = {
            "/system", "/system_ext", "/vendor", "/product", "/odm", "/apex",
            "/sbin", "/boot", "/recovery", "/metadata", "/persist", "/efs",
            "/firmware", "/modem", "/data/adb", "/data/system", "/data/misc",
            "/data/property", "/data/app", "/data/data", "/data/dalvik-cache",
    };
    for (size_t i = 0; i < sizeof(DANGER) / sizeof(DANGER[0]); i++) {
        if (path_has_prefix(path, DANGER[i])) return 1;
    }
    return 0;
}



static int resolve_for_check(const char *path, char *out, size_t cap) {
    char *r = realpath(path, NULL);
    if (r) {
        snprintf(out, cap, "%s", r);
        free(r);
        return 1;
    }
    char tmp[520];
    snprintf(tmp, sizeof(tmp), "%s", path);
    char *slash = strrchr(tmp, '/');
    if (!slash) return 0;
    *slash = 0;
    if (!tmp[0]) snprintf(tmp, sizeof(tmp), "/");
    char *d = realpath(tmp, NULL);
    if (!d) return 0;
    snprintf(out, cap, "%s/%s", d, slash + 1);
    free(d);
    return 1;
}




static const char *BUILTIN_ALLOW[] = {
        "/dev/null",
        "/dev/zero",
        "/proc/",
        "/sys/",
        "/data/local/tmp/youlong/",
        "/data/adb/youlong/",
};

static int allow_prefix(const char *path) {
    for (size_t i = 0; i < sizeof(BUILTIN_ALLOW) / sizeof(BUILTIN_ALLOW[0]); i++) {
        if (!strncmp(path, BUILTIN_ALLOW[i], strlen(BUILTIN_ALLOW[i]))) return 1;
    }
    static char buf[8192];
    static long loaded = -1000;
    long now = (long) time(NULL);
    if (now - loaded > 5) {
        loaded = now;
        int fd = open(O.allow_file, O_RDONLY);
        buf[0] = 0;
        if (fd >= 0) {
            ssize_t n = read(fd, buf, sizeof(buf) - 1);
            close(fd);
            if (n > 0) buf[n] = 0;
        }
    }
    char *p = buf;
    while (p && *p) {
        char *e = strchr(p, '\n');
        if (e) *e = 0;
        size_t l = strlen(p);
        while (l && (p[l - 1] == '\r' || p[l - 1] == ' ' || p[l - 1] == '\t')) p[--l] = 0;
        if (l && p[0] != '#' && !strncmp(path, p, l)) return 1;
        p = e ? e + 1 : NULL;
    }
    return 0;
}

static void current_policy(char *out, size_t cap) {
    if (O.policy && *O.policy) {
        snprintf(out, cap, "%s", O.policy);
        return;
    }
    char b[64];
    b[0] = 0;
    for (int i = 0; i < 3; i++) {
        if (read_file(O.policy_file, b, sizeof(b)) > 0) break;
        msleep(10);
    }
    b[strcspn(b, "\r\n")] = 0;
    if (!strcmp(b, "allow")) snprintf(out, cap, "allow");
    else if (!strcmp(b, "ask")) snprintf(out, cap, "ask");
    else if (!strcmp(b, "deny")) snprintf(out, cap, "deny");
    else snprintf(out, cap, "smart");   
}






static void kill_tree(pid_t root) {
    if (root <= 1) return;
    enum { MAXP = 4096 };
    static pid_t pids[MAXP];
    static pid_t ppids[MAXP];
    static unsigned char mark[MAXP];
    int n = 0;
    DIR *d = opendir("/proc");
    if (d) {
        struct dirent *e;
        while ((e = readdir(d)) != NULL && n < MAXP) {
            if (e->d_name[0] < '0' || e->d_name[0] > '9') continue;
            char pbuf[64];
            snprintf(pbuf, sizeof(pbuf), "/proc/%s/stat", e->d_name);
            int fd = open(pbuf, O_RDONLY);
            if (fd < 0) continue;
            char b[512];
            ssize_t r = read(fd, b, sizeof(b) - 1);
            close(fd);
            if (r <= 0) continue;
            b[r] = 0;
            char *rp = strrchr(b, ')');
            if (!rp) continue;
            int ppid = 0;
            if (sscanf(rp + 1, " %*c %d", &ppid) != 1) continue;
            pids[n] = (pid_t)atoi(b);
            ppids[n] = (pid_t)ppid;
            n++;
        }
        closedir(d);
    }
    memset(mark, 0, sizeof(mark));
    for (int i = 0; i < n; i++) if (pids[i] == root) mark[i] = 1;
    int changed = 1;
    while (changed) {
        changed = 0;
        for (int i = 0; i < n; i++) {
            if (mark[i]) continue;
            for (int j = 0; j < n; j++) {
                if (mark[j] && ppids[i] == pids[j]) { mark[i] = 1; changed = 1; break; }
            }
        }
    }
    
    for (int i = 0; i < n; i++) {
        if (mark[i] && pids[i] != root) kill(pids[i], SIGKILL);
    }
    kill(root, SIGKILL);
}




static int is_self_path(const char *path) {
    if (!path) return 0;
    static const char *PFX[] = {
        "/data/adb/youlong/", "/data/adb/modules/youlong_gate/",
        "/data/adb/ksu/", "/data/adb/magisk/",
        "/data/local/tmp/youlong/", "/data/local/tmp/stellar",
        "/data/data/com.youlong.hd/", "/data/user/0/com.youlong.hd/",
        "/sdcard/Android/data/com.youlong.hd/",
        "/storage/emulated/0/Android/data/com.youlong.hd/"
    };
    for (size_t i = 0; i < sizeof(PFX)/sizeof(PFX[0]); i++) {
        if (!strncmp(path, PFX[i], strlen(PFX[i]))) return 1;
    }
    if (strstr(path, "youlong") || strstr(path, "stellar")) return 1;
    return 0;
}

static int ask_broker(pid_t pid, const char *op, const char *path, const char *src) {
    char id[96];
    static unsigned seq = 0;
    snprintf(id, sizeof(id), "%ld-%d-%u", (long) time(NULL), (int) getpid(), ++seq);
    char p[520], b64[4096];

    snprintf(p, sizeof(p), "%s/%s.mode", O.queue, id);
    if (write_atomic(p, "delete", 0600) != 0) return 0;
    
    
    if (O.parent && *O.parent) {
        snprintf(p, sizeof(p), "%s/%s.dpar", O.queue, id);
        write_atomic(p, O.parent, 0600);
    }
    snprintf(p, sizeof(p), "%s/%s.dop", O.queue, id);
    write_atomic(p, op, 0600);
    if (src && *src) {
        b64enc((const unsigned char *) src, strlen(src), b64);
        snprintf(p, sizeof(p), "%s/%s.dsrc", O.queue, id);
        write_atomic(p, b64, 0600);
    }
    b64enc((const unsigned char *) path, strlen(path), b64);
    snprintf(p, sizeof(p), "%s/%s.req", O.queue, id);
    if (write_atomic(p, b64, 0600) != 0) return 0;  

    char f[520];
    long deadline = now_ms() + ASK_ACK_MS;
    int acked = 0;
    while (now_ms() < deadline) {
        snprintf(f, sizeof(f), "%s/%s.ack", O.queue, id);
        if (access(f, F_OK) == 0) { acked = 1; break; }
        msleep(50);
    }
    if (!acked) {
        snprintf(f, sizeof(f), "%s/%s.req", O.queue, id);
        unlink(f);
        snprintf(f, sizeof(f), "%s/%s.mode", O.queue, id);
        unlink(f);
        audit_line("pid=%d ask=no-ack op=%s path=%s", (int) pid, op, path);
        return 0;
    }
    deadline = now_ms() + (long) O.timeout_s * 1000L;
    int allow = 0;
    while (now_ms() < deadline) {
        snprintf(f, sizeof(f), "%s/%s.resp", O.queue, id);
        char resp[512];
        if (read_file(f, resp, sizeof(resp)) >= 0) {
            if (!strncmp(resp, "OK", 2)) allow = 1;
            break;
        }
        msleep(100);
    }
    const char *sufs[] = {".req", ".mode", ".dop", ".dsrc", ".resp", ".ack",
                          ".out", ".err", ".rc"};
    for (size_t i = 0; i < sizeof(sufs) / sizeof(sufs[0]); i++) {
        snprintf(f, sizeof(f), "%s/%s%s", O.queue, id, sufs[i]);
        unlink(f);
    }
    return allow;
}




static int get_sc_info(pid_t pid, struct yl_syscall_info *si) {
    memset(si, 0, sizeof(*si));
    long rc = ptrace(PTRACE_GET_SYSCALL_INFO, pid, (void *) (long) sizeof(*si), si);
    return rc > 0 ? 0 : -1;
}

static int set_syscall_nr_minus1(pid_t pid) {
#if defined(__aarch64__)
    struct user_pt_regs regs;
    struct iovec iov;
    iov.iov_base = &regs;
    iov.iov_len = sizeof(regs);
    if (ptrace(PTRACE_GETREGSET, pid, (void *) NT_PRSTATUS, &iov) != 0) return -1;
    regs.regs[8] = (uint64_t) (-1);
    iov.iov_len = sizeof(regs);
    return ptrace(PTRACE_SETREGSET, pid, (void *) NT_PRSTATUS, &iov);
#elif defined(__arm__)
    struct pt_regs regs;
    if (ptrace(PTRACE_GETREGS, pid, NULL, &regs) != 0) return -1;
    regs.ARM_r7 = -1;
    return ptrace(PTRACE_SETREGS, pid, NULL, &regs);
#elif defined(__x86_64__)
    struct user_regs_struct regs;
    if (ptrace(PTRACE_GETREGS, pid, NULL, &regs) != 0) return -1;
    regs.orig_rax = (unsigned long long) (-1);
    return ptrace(PTRACE_SETREGS, pid, NULL, &regs);
#endif
}

static int is_delete_nr(long nr) {
    for (int i = 0; i < DEL_NR_COUNT; i++) if ((long) DEL_NR[i] == nr) return 1;
    return 0;
}


static int extract_path(pid_t pid, const struct yl_syscall_info *si,
                        char *path, size_t cap, char *op, size_t opcap) {
    long nr = (long) si->entry.nr;
    unsigned long a0 = (unsigned long) si->entry.args[0];
    unsigned long a1 = (unsigned long) si->entry.args[1];
    char rel[400];
    char abs[520];

    if (nr == SC_TRUNCATE) {
        if (read_tracee_str(pid, a0, rel, sizeof(rel)) != 0) return -1;
        make_abs(pid, AT_FDCWD, rel, abs, sizeof(abs));
        snprintf(op, opcap, "truncate");
    } else if (nr == SC_FTRUNCATE) {
        char fdpath[64];
        snprintf(fdpath, sizeof(fdpath), "/proc/%d/fd/%lu", (int) pid, a0);
        ssize_t n = readlink(fdpath, abs, sizeof(abs) - 1);
        if (n <= 0) return -1;
        abs[n] = 0;
        snprintf(op, opcap, "ftruncate");
    } else if (HAS_UNLINK && nr == SC_UNLINK) {
        if (read_tracee_str(pid, a0, rel, sizeof(rel)) != 0) return -1;
        make_abs(pid, AT_FDCWD, rel, abs, sizeof(abs));
        snprintf(op, opcap, "unlink");
    } else if (HAS_RMDIR && nr == SC_RMDIR) {
        if (read_tracee_str(pid, a0, rel, sizeof(rel)) != 0) return -1;
        make_abs(pid, AT_FDCWD, rel, abs, sizeof(abs));
        snprintf(op, opcap, "rmdir");
    } else if (HAS_RENAME && nr == SC_RENAME) {
        
        if (read_tracee_str(pid, a0, rel, sizeof(rel)) != 0) return -1;
        make_abs(pid, AT_FDCWD, rel, abs, sizeof(abs));
        snprintf(op, opcap, "rename");
    } else if (nr == SC_UNLINKAT) {
        
        if (read_tracee_str(pid, a1, rel, sizeof(rel)) != 0) return -1;
        make_abs(pid, (long) a0, rel, abs, sizeof(abs));
        snprintf(op, opcap, "unlinkat");
    } else if (nr == SC_RENAMEAT || nr == SC_RENAMEAT2) {
        if (read_tracee_str(pid, a1, rel, sizeof(rel)) != 0) return -1;
        make_abs(pid, (long) a0, rel, abs, sizeof(abs));
        snprintf(op, opcap, "renameat");
    } else {
        return -1;
    }
    if (!abs[0]) return -1;
    normalize(abs, path, cap);
    return 0;
}

static void deny_syscall(pid_t pid) {
    if (set_syscall_nr_minus1(pid) != 0) kill(pid, SIGKILL);  
}

static int is_open_nr(long nr) {
    if (nr == SC_OPENAT) return 1;
#if defined(SC_OPEN)
    if (nr == SC_OPEN) return 1;
#endif
#if defined(SC_CREAT)
    if (nr == SC_CREAT) return 1;
#endif
    return 0;
}

static void terminal_msg_once(void) {
    if (g_msg_printed) return;
    fprintf(stderr, "游龙安全护盾提醒：检测到危险指令，我们已阻止此威胁。\n");
    g_msg_printed = 1;
}

static int handle_one(pid_t pid, const struct yl_syscall_info *si, int is_seccomp) {
    char path[520], op[32], src[512];

    
    
    
    
    
    if (is_open_nr((long) si->entry.nr)) {
        char rel[400], abs[520];
        int is_openat = ((long) si->entry.nr == SC_OPENAT);
        unsigned long pathp = is_openat
                ? (unsigned long) si->entry.args[1] : (unsigned long) si->entry.args[0];
        long dirfd = is_openat ? (long) si->entry.args[0] : AT_FDCWD;
        if (read_tracee_str(pid, pathp, rel, sizeof(rel)) != 0) return 0;
        make_abs(pid, dirfd, rel, abs, sizeof(abs));
        normalize(abs, path, sizeof(path));
        int deny_block = (strncmp(path, "/dev/block", 10) == 0 ||
                          strncmp(path, "/dev/mapper", 11) == 0);
        if (!deny_block) {
            struct stat st;
            if (stat(path, &st) == 0) {
                if (S_ISBLK(st.st_mode)) {
                    deny_block = 1;
                } else if (S_ISCHR(st.st_mode) && major(st.st_rdev) == 1 &&
                           (minor(st.st_rdev) == 1 || minor(st.st_rdev) == 2 ||
                            minor(st.st_rdev) == 4)) {
                    deny_block = 1;  
                }
            }
        }
        
        
        unsigned long wflags = 0;
        if (is_openat) {
            wflags = (unsigned long) si->entry.args[2];
        }
#ifdef SC_OPEN
        else if ((long) si->entry.nr == SC_OPEN) {
            wflags = (unsigned long) si->entry.args[1];
        }
#endif
#ifdef SC_CREAT
        else if ((long) si->entry.nr == SC_CREAT) {
            wflags = O_TRUNC;  
        }
#endif
        int deny_trunc = 0;
        if (!deny_block && O.strict && (wflags & O_TRUNC)) {
            struct stat st;
            if (stat(path, &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0) {
                deny_trunc = 1;
            }
        }
        if (deny_block || deny_trunc) {
            int uid = proc_uid(pid);
            proc_cmdline(pid, src, sizeof(src));
            audit_line("pid=%d uid=%d op=%s decision=DENY path=%s src=[%s]",
                       (int) pid, uid, deny_trunc ? "truncate_open" : "open_write", path, src);
            terminal_msg_once();
            return 1;
        }
        
        
        if (!(wflags & (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND))) return 0;
        int wdanger = is_danger_write(path);
        if (!wdanger) {
            char wreal[520];
            if (resolve_for_check(path, wreal, sizeof(wreal))) {
                wdanger = is_danger_write(wreal);
            }
        }
        if (!wdanger) return 0;
        if (is_self_path(path)) return 0;

        int wuid = proc_uid(pid);
        proc_cmdline(pid, src, sizeof(src));
        
        ask_broker(pid, "danger", path, src);
        audit_line("pid=%d uid=%d op=write policy=hard decision=DENY_HARD path=%s src=[%s]",
                   (int) pid, wuid, path, src);
        terminal_msg_once();
        kill_tree(pid);
        return 1;
    }

    if (extract_path(pid, si, path, sizeof(path), op, sizeof(op)) != 0) return 0;
    if (allow_prefix(path)) return 0;
    if (is_self_path(path)) return 0;

    int uid = proc_uid(pid);
    proc_cmdline(pid, src, sizeof(src));

    char pol[16];
    current_policy(pol, sizeof(pol));

    
    
    int danger = is_danger_delete(path);
    if (!danger) {
        
        char dreal[520];
        if (resolve_for_check(path, dreal, sizeof(dreal))) {
            danger = is_danger_delete(dreal);
        }
    }
    
    
    
    if (danger) {
        ask_broker(pid, "danger", path, src);
        audit_line("pid=%d uid=%d nr=%ld op=%s seccomp=%d policy=%s danger=1 decision=DENY_HARD path=%s src=[%s]",
                   (int) pid, uid, (long) si->entry.nr, op, is_seccomp, pol, path, src);
        terminal_msg_once();
        {
            char nf[520];
            snprintf(nf, sizeof(nf), "%s/../delete_notify", O.queue);
            int fd = open(nf, O_WRONLY | O_CREAT | O_APPEND, 0644);
            if (fd >= 0) {
                char line[760];
                int n = snprintf(line, sizeof(line), "%s\t%s\t%d\t%s\n", op, path, uid, src);
                if (n > 0) write_all(fd, line, (size_t) n);
                close(fd);
            }
        }
        kill_tree(pid);
        return 1;
    }

    int allow = 0;
    if (!strcmp(pol, "allow")) {
        allow = 1;
    } else if (!strcmp(pol, "deny")) {
        allow = 0;
    } else if (!strcmp(pol, "smart") && !danger) {
        allow = 1;
    } else if (g_danger_decision > 0) {
        allow = 1;
    } else if (g_danger_decision < 0) {
        allow = 0;
    } else {
        allow = ask_broker(pid, op, path, src);
        g_danger_decision = allow ? 1 : -1;
    }

    audit_line("pid=%d uid=%d nr=%ld op=%s seccomp=%d policy=%s danger=%d decision=%s path=%s src=[%s]",
               (int) pid, uid, (long) si->entry.nr, op, is_seccomp, pol, danger,
               allow ? "ALLOW" : "DENY", path, src);
    if (!allow) {
        
        
        
        
        terminal_msg_once();
        char nf[520];
        snprintf(nf, sizeof(nf), "%s/../delete_notify", O.queue);
        int fd = open(nf, O_WRONLY | O_CREAT | O_APPEND, 0644);
        if (fd >= 0) {
            char line[760];
            int n = snprintf(line, sizeof(line), "%s\t%s\t%d\t%s\n", op, path, uid, src);
            if (n > 0) write_all(fd, line, (size_t) n);
            close(fd);
        }
        return 1;
    }
    return 0;
}










static int install_filter(void) {
    
    struct sock_filter ins[128];
    int i = 0;
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_LD | BPF_W | BPF_ABS,
                                             (uint32_t) offsetof(struct seccomp_data, arch));
    int j_native = i;
    ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K,
                                             (uint32_t) YL_ARCH, 0, 0);
#if HAS_COMPAT
    int j_compat = i;
    ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K,
                                             (uint32_t) COMPAT_ARCH, 0, 0);
#endif
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW);

    
    int native_start = i;
    ins[j_native].jt = (unsigned char) (native_start - j_native - 1);
    ins[j_native].jf = 0;
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_LD | BPF_W | BPF_ABS,
                                             (uint32_t) offsetof(struct seccomp_data, nr));
    for (int k = 0; k < DEL_NR_COUNT; k++) {
        ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K,
                                                 (uint32_t) DEL_NR[k], 0, 1);
        ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRACE);
    }
    
    ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K,
                                             (uint32_t) SC_OPENAT, 0, 4);
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_LD | BPF_W | BPF_ABS,
                                             (uint32_t) (offsetof(struct seccomp_data, args) + 2 * 8));
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_ALU | BPF_AND | BPF_K,
                                             (uint32_t) (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND));
    ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, 0, 1, 0);
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRACE);
#if defined(SC_OPEN)
    ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K,
                                             (uint32_t) SC_OPEN, 0, 4);
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_LD | BPF_W | BPF_ABS,
                                             (uint32_t) (offsetof(struct seccomp_data, args) + 1 * 8));
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_ALU | BPF_AND | BPF_K,
                                             (uint32_t) (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND));
    ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, 0, 1, 0);
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRACE);
#endif
#if defined(SC_CREAT)
    ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K,
                                             (uint32_t) SC_CREAT, 0, 1);
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRACE);
#endif
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW);

#if HAS_COMPAT
    
    int compat_start = i;
    ins[j_compat].jt = (unsigned char) (compat_start - j_compat - 1);
    ins[j_compat].jf = 0;
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_LD | BPF_W | BPF_ABS,
                                             (uint32_t) offsetof(struct seccomp_data, nr));
    for (int k = 0; k < COMPAT_DEL_NR_COUNT; k++) {
        ins[i++] = (struct sock_filter) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K,
                                                 (uint32_t) COMPAT_DEL_NR[k], 0, 1);
        ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K,
                                                 SECCOMP_RET_ERRNO | EPERM);
    }
    ins[i++] = (struct sock_filter) BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
#endif

    struct sock_fprog prog;
    prog.len = (unsigned short) i;
    prog.filter = ins;

    if (syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, 0, &prog) == 0) return 0;
    if (errno != EACCES) return -1;
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) return -1;
    return syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, 0, &prog);
}



static int start_child(void) {
    int pipefd[2];
    if (pipe(pipefd) != 0) return -1;
    pid_t pid = fork();
    if (pid < 0) return -1;
    if (pid == 0) {
        close(pipefd[0]);
        if (ptrace(PTRACE_TRACEME, 0, NULL, NULL) != 0) _exit(126);
        char st = 'P';
        if (O.force_mode != 2 && install_filter() == 0) st = 'S';
        else if (O.force_mode == 1) _exit(125);
        write_all(pipefd[1], &st, 1);
        close(pipefd[1]);
        raise(SIGSTOP);
        execvp(O.cmd[0], O.cmd);
        _exit(127);
    }
    close(pipefd[1]);
    char st = 0;
    if (read(pipefd[0], &st, 1) != 1) st = 'P';
    close(pipefd[0]);
    g_main_child = pid;
    track_tid(pid);

    int status = 0;
    if (waitpid(pid, &status, 0) < 0 || !WIFSTOPPED(status)) return -1;

    long opts = PTRACE_O_TRACEFORK | PTRACE_O_TRACEVFORK | PTRACE_O_TRACECLONE |
                PTRACE_O_TRACEEXEC | PTRACE_O_TRACEEXIT;
    if (st == 'S') opts |= PTRACE_O_TRACESECCOMP;
    if (ptrace(PTRACE_SETOPTIONS, pid, NULL, (void *) opts) != 0) {
        opts &= ~PTRACE_O_TRACESECCOMP;
        st = 'P';
        if (ptrace(PTRACE_SETOPTIONS, pid, NULL, (void *) opts) != 0) return -1;
    }
    ptrace(st == 'S' ? PTRACE_CONT : PTRACE_SYSCALL, pid, NULL, NULL);
    return st;
}

static int supervise(int mode) {
    for (;;) {
        int status = 0;
        pid_t pid = waitpid(-1, &status, __WALL);
        if (pid < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (WIFEXITED(status)) {
            untrack_tid(pid);
            if (pid == g_main_child) { g_child_status = WEXITSTATUS(status); break; }
            continue;
        }
        if (WIFSIGNALED(status)) {
            untrack_tid(pid);
            if (pid == g_main_child) { g_child_status = 128 + WTERMSIG(status); break; }
            continue;
        }
        int sig = WSTOPSIG(status);
        int ev = (status >> 16) & 0xff;

        if (sig == SIGTRAP && ev == PTRACE_EVENT_SECCOMP) {
            struct yl_syscall_info si;
            if (get_sc_info(pid, &si) == 0 && si.op == YL_SC_OP_SECCOMP) {
                if (handle_one(pid, &si, 1)) deny_syscall(pid);
            }
            ptrace(PTRACE_CONT, pid, NULL, NULL);
            continue;
        }
        if (sig == SIGTRAP && ev != 0) {
            if (ev == PTRACE_EVENT_FORK || ev == PTRACE_EVENT_VFORK ||
                ev == PTRACE_EVENT_CLONE) {
                unsigned long newtid = 0;
                if (ptrace(PTRACE_GETEVENTMSG, pid, NULL, &newtid) == 0)
                    track_tid((pid_t) newtid);
            }
            ptrace(PTRACE_CONT, pid, NULL, NULL);
            continue;
        }
        if (sig == SIGTRAP) {
            if (mode == 'P') {
                struct yl_syscall_info si;
                if (get_sc_info(pid, &si) == 0 && si.op == YL_SC_OP_ENTRY) {
                    if ((is_delete_nr((long) si.entry.nr) || is_open_nr((long) si.entry.nr)) && handle_one(pid, &si, 0))
                        deny_syscall(pid);
                }
                ptrace(PTRACE_SYSCALL, pid, NULL, NULL);
            } else {
                ptrace(PTRACE_CONT, pid, NULL, NULL);
            }
            continue;
        }
        if (sig == SIGSTOP || sig == SIGTSTP || sig == SIGTTIN || sig == SIGTTOU) {
            ptrace(mode == 'P' ? PTRACE_SYSCALL : PTRACE_CONT, pid, NULL, NULL);
            continue;
        }
        ptrace(mode == 'P' ? PTRACE_SYSCALL : PTRACE_CONT, pid, NULL, (void *) (long) sig);
    }
    for (int i = 0; i < g_tidn; i++) ptrace(PTRACE_DETACH, g_tids[i], NULL, NULL);
    return g_child_status;
}




static int probe(void) {
    int pipefd[2];
    if (pipe(pipefd) != 0) return 1;
    pid_t pid = fork();
    if (pid == 0) {
        close(pipefd[0]);
        if (ptrace(PTRACE_TRACEME, 0, NULL, NULL) != 0) _exit(126);
        char st = install_filter() == 0 ? 'S' : 'P';
        write_all(pipefd[1], &st, 1);
        close(pipefd[1]);
        raise(SIGSTOP);
        syscall(SYS_unlinkat, AT_FDCWD, "/data/local/tmp/.ylsupd_probe_nonexistent", 0);
        _exit(0);
    }
    close(pipefd[1]);
    char st = 0;
    if (read(pipefd[0], &st, 1) != 1) st = 'P';
    close(pipefd[0]);
    int status = 0;
    waitpid(pid, &status, 0);
    long opts = PTRACE_O_TRACEFORK | PTRACE_O_TRACEVFORK | PTRACE_O_TRACECLONE |
                PTRACE_O_TRACEEXEC | PTRACE_O_TRACEEXIT;
    if (st == 'S') opts |= PTRACE_O_TRACESECCOMP;
    if (ptrace(PTRACE_SETOPTIONS, pid, NULL, (void *) opts) != 0) return 1;
    ptrace(st == 'S' ? PTRACE_CONT : PTRACE_SYSCALL, pid, NULL, NULL);

    int hit = 0;
    for (;;) {
        int s = 0;
        pid_t p = waitpid(-1, &s, __WALL);
        if (p < 0) break;
        if (WIFEXITED(s) || WIFSIGNALED(s)) {
            if (p == pid) break;
            continue;
        }
        int sig = WSTOPSIG(s);
        int ev = (s >> 16) & 0xff;
        if (sig == SIGTRAP && ev == PTRACE_EVENT_SECCOMP) {
            hit = 1;
            ptrace(PTRACE_CONT, p, NULL, NULL);
        } else if (sig == SIGTRAP && ev == 0) {
            if (st == 'P') {
                struct yl_syscall_info si;
                if (get_sc_info(p, &si) == 0 && si.op == YL_SC_OP_ENTRY &&
                    is_delete_nr((long) si.entry.nr)) hit = 1;
                ptrace(PTRACE_SYSCALL, p, NULL, NULL);
            } else {
                ptrace(PTRACE_CONT, p, NULL, NULL);
            }
        } else if (sig == SIGSTOP) {
            ptrace(st == 'P' ? PTRACE_SYSCALL : PTRACE_CONT, p, NULL, NULL);
        } else {
            ptrace(st == 'P' ? PTRACE_SYSCALL : PTRACE_CONT, p, NULL, (void *) (long) sig);
        }
    }
    printf("%s %s mode=%s delete_nr=%d hit=%d\n",
           hit ? "YLSUPD_OK" : "YLSUPD_FAIL", YL_ARCH_NAME,
           st == 'S' ? "seccomp" : "ptrace", DEL_NR_COUNT, hit);
    return hit ? 0 : 1;
}

static void usage(void) {
    fprintf(stderr,
            "usage: ylsupd [--queue D] [--policy deny|ask|allow|smart] [--policy-file F]\n"
            "              [--allow-file F] [--audit F] [--timeout S] [--parent ID]\n"
            "              [--mode auto|seccomp|ptrace] [--probe] [--version]\n"
            "              -- cmd args...\n");
}

int main(int argc, char **argv) {
    int i = 1;
    for (; i < argc; i++) {
        const char *a = argv[i];
        if (!strcmp(a, "--")) { i++; break; }
        if (!strcmp(a, "--probe")) { O.probe = 1; continue; }
        if (!strcmp(a, "--version")) { printf("%s\n", YL_VERSION); return 0; }
        if (!strcmp(a, "--queue") && i + 1 < argc) { O.queue = argv[++i]; continue; }
        if (!strcmp(a, "--strict")) { O.strict = 1; continue; }
        if (!strcmp(a, "--parent") && i + 1 < argc) { O.parent = argv[++i]; continue; }
            if (!strcmp(a, "--policy") && i + 1 < argc) { O.policy = argv[++i]; continue; }
        if (!strcmp(a, "--policy-file") && i + 1 < argc) { O.policy_file = argv[++i]; continue; }
        if (!strcmp(a, "--allow-file") && i + 1 < argc) { O.allow_file = argv[++i]; continue; }
        if (!strcmp(a, "--audit") && i + 1 < argc) { O.audit = argv[++i]; continue; }
        if (!strcmp(a, "--timeout") && i + 1 < argc) { O.timeout_s = atoi(argv[++i]); continue; }
        if (!strcmp(a, "--mode") && i + 1 < argc) {
            const char *m = argv[++i];
            if (!strcmp(m, "seccomp")) O.force_mode = 1;
            else if (!strcmp(m, "ptrace")) O.force_mode = 2;
            continue;
        }
        usage();
        return 2;
    }
    if (O.probe) return probe();
    if (i >= argc) { usage(); return 2; }
    O.cmd = &argv[i];

    int mode = start_child();
    if (mode < 0) {
        fprintf(stderr, "ylsupd: 启动监护失败: %s\n", strerror(errno));
        return 125;
    }
    return supervise(mode);
}
