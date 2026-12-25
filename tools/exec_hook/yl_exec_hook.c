// 业务逻辑
#define _GNU_SOURCE
#include <ctype.h>
#include <dlfcn.h>
#include <stdarg.h>
#include <errno.h>
#include <fcntl.h>
#include <libgen.h>
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <time.h>
#include <sys/time.h>
#include <unistd.h>

extern char **environ;

#define AUDIT_DIR "/data/local/tmp/stellar_guard"
#define AUDIT_FILE AUDIT_DIR "/shizuku_exec.jsonl"

static int g_audit_fd = -1;
static long long g_last_open_try = 0;
static int g_inited = 0;

static int contains(const char *hay, const char *needle);
static int base_equals(const char *path, const char *name);
static int proc_ppid(pid_t pid);
static int proc_is_descendant(pid_t pid, pid_t root);

typedef int (*execve_fn)(const char *, char *const[], char *const[]);
typedef int (*execv_fn)(const char *, char *const[]);
typedef int (*execvpe_fn)(const char *, char *const[], char *const[]);
typedef int (*fexecve_fn)(int, char *const[], char *const[]);
typedef int (*posix_spawn_fn)(pid_t *, const char *, const posix_spawn_file_actions_t *,
                              const posix_spawnattr_t *, char *const[], char *const[]);

static execve_fn real_execve = NULL;
static execv_fn real_execv = NULL;
static execvpe_fn real_execvpe = NULL;
static fexecve_fn real_fexecve = NULL;
static posix_spawn_fn real_posix_spawn = NULL;
static posix_spawn_fn real_posix_spawnp = NULL;

static long long yl_now_ms(void) {
    struct timeval tv;
    if (gettimeofday(&tv, NULL) != 0) return 0;
    return (long long)tv.tv_sec * 1000LL + (long long)(tv.tv_usec / 1000);
}


typedef int (*open_fn)(const char *, int, ...);
static open_fn real_open;
typedef int (*openat_fn)(int, const char *, int, ...);
static openat_fn real_openat;

static int sys_open(const char *p, int flags, mode_t mode) {
    
    
    return (int)syscall(SYS_openat, AT_FDCWD, p, flags, mode);
}








static int read_proc_link(const char *path, char *out, size_t n) {
    ssize_t k = readlink(path, out, n - 1);
    if (k <= 0) return -1;
    out[k] = '\0';
    return 0;
}


static int collapse_path(const char *abs, char *out, size_t n) {
    if (n == 0) return -1;
    size_t w = 0;
    out[0] = '\0';
    const char *p = abs;
    while (*p) {
        while (*p == '/') p++;
        const char *seg = p;
        while (*p != '\0' && *p != '/') p++;
        size_t len = (size_t)(p - seg);
        if (len == 0) break;
        if (len == 1 && seg[0] == '.') continue;
        if (len == 2 && seg[0] == '.' && seg[1] == '.') {
            while (w > 0 && out[w - 1] != '/') w--;
            if (w > 0) w--;
            out[w] = '\0';
            continue;
        }
        if (w + len + 2 >= n) return -1;
        out[w++] = '/';
        memcpy(out + w, seg, len);
        w += len;
        out[w] = '\0';
    }
    if (w == 0) {
        if (n < 2) return -1;
        out[0] = '/';
        out[1] = '\0';
    }
    return 0;
}


static int resolve_target(int dirfd, const char *in, char *out, size_t n) {
    if (!in || !in[0] || !out || n < 2) return -1;
    char full[768];
    if (in[0] == '/') {
        int k = snprintf(full, sizeof(full), "%s", in);
        if (k < 0 || (size_t)k >= sizeof(full)) return -1;
    } else {
        char base[512];
        if (dirfd == AT_FDCWD) {
            if (read_proc_link("/proc/self/cwd", base, sizeof(base)) != 0) return -1;
        } else {
            char link[64];
            snprintf(link, sizeof(link), "/proc/self/fd/%d", dirfd);
            if (read_proc_link(link, base, sizeof(base)) != 0) return -1;
        }
        int k = snprintf(full, sizeof(full), "%s/%s", base, in);
        if (k < 0 || (size_t)k >= sizeof(full)) return -1;
    }
    return collapse_path(full, out, n);
}


static void ensure_audit_fd(void) {
    if (g_audit_fd >= 0) return;
    long long now = yl_now_ms();
    if (now - g_last_open_try < 5000LL) return;
    g_last_open_try = now;
    mkdir(AUDIT_DIR, 0755);
    g_audit_fd = sys_open(AUDIT_FILE, O_WRONLY | O_CREAT | O_APPEND, 0600);
}

static void write_raw(const char *path, const char *text) {
    int fd = sys_open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return;
    size_t len = strlen(text);
    ssize_t ignored = write(fd, text, len);
    (void)ignored;
    close(fd);
}



static void json_escape(const char *in, char *out, size_t n) {
    if (n == 0) return;
    size_t w = 0;
    out[0] = '\0';
    for (const char *p = in ? in : ""; *p && w + 2 < n; p++) {
        unsigned char c = (unsigned char)*p;
        if (c == '"' || c == '\\') {
            out[w++] = '\\';
            out[w++] = (char)c;
        } else if (c == '\n') {
            out[w++] = '\\';
            out[w++] = 'n';
        } else if (c < 0x20) {
            out[w++] = ' ';
        } else {
            out[w++] = (char)c;
        }
    }
    out[w] = '\0';
}


static void audit(const char *decision, const char *cmd) {
    ensure_audit_fd();
    if (g_audit_fd >= 0) {
        char esc[900];
        char buf[1024];
        json_escape(cmd, esc, sizeof(esc));
        int n = snprintf(buf, sizeof(buf),
                         "{\"ts\":\"%lld\",\"source\":\"shizuku-hook\",\"decision\":\"%s\",\"argv\":\"%s\"}\n",
                         yl_now_ms(), decision, esc);
        if (n > 0) {
            ssize_t ignored = write(g_audit_fd, buf, (size_t)n);
            (void)ignored;
        }
    }
}



#define DEDUPE_SLOTS 64
static unsigned long g_hash[DEDUPE_SLOTS];
static long long g_hash_at[DEDUPE_SLOTS];

static unsigned long djb2(const char *s) {
    unsigned long h = 5381;
    while (s && *s) h = ((h << 5) + h) + (unsigned char)(*s++);
    return h;
}


static int dedupe_ok(const char *cmd) {
    unsigned long h = djb2(cmd);
    int slot = (int)(h % DEDUPE_SLOTS);
    long long now = yl_now_ms();
    if (g_hash[slot] == h && now - g_hash_at[slot] < 60000LL) return 0;
    g_hash[slot] = h;
    g_hash_at[slot] = now;
    return 1;
}


static void audit_dedup(const char *decision, const char *cmd) {
    if (!dedupe_ok(cmd)) return;
    audit(decision, cmd);
}



typedef void *(*ipc_self_fn)(void);
typedef int (*ipc_uid_fn)(const void *);

static ipc_self_fn g_ipc_self = NULL;
static ipc_uid_fn g_ipc_uid = NULL;

static int get_caller_uid(void) {
    if (!g_ipc_self || !g_ipc_uid) return -1;
    void *state = g_ipc_self();
    if (!state) return -1;
    return g_ipc_uid(state);
}











#define WL_FILE AUDIT_DIR "/command_whitelist.txt"
#define WL_ENV "YL_WHITELISTED=1"
#define WL_ENV_PREFIX "YL_WHITELISTED="

typedef int (*ipc_pid_fn)(const void *);
static ipc_pid_fn g_ipc_pid = NULL;

static int g_whitelisted = 0;
static long long g_wl_last_read = 0;
static int g_wl_loaded = 0;
static size_t g_wl_len = 0;

static char g_wl_buf[262144];

static void load_whitelist(void) {
    long long now = yl_now_ms();
    
    if (g_wl_loaded && now - g_wl_last_read < 2000LL) return;
    g_wl_loaded = 1;
    g_wl_last_read = now;
    int fd = sys_open(WL_FILE, O_RDONLY, 0);
    if (fd < 0) {
        g_wl_len = 0;
        return;
    }
    size_t total = 0;
    while (total < sizeof(g_wl_buf) - 1) {
        ssize_t n = read(fd, g_wl_buf + total, sizeof(g_wl_buf) - 1 - total);
        if (n <= 0) break;
        total += (size_t)n;
    }
    close(fd);
    if (total == 0) {
        g_wl_len = 0;
        return;
    }
    g_wl_buf[total] = '\0';
    g_wl_len = total;
}

static int whitelist_has(const char *pkg) {
    if (!pkg || !*pkg) return 0;
    load_whitelist();
    if (g_wl_len == 0) return 0;
    size_t pl = strlen(pkg);
    const char *p = g_wl_buf;
    while (*p) {
        const char *e = p;
        while (*e && *e != '\n' && *e != '\r') e++;
        const char *s = p;
        size_t len = (size_t)(e - p);
        while (len > 0 && (*s == ' ' || *s == '\t')) { s++; len--; }
        while (len > 0 && (s[len - 1] == ' ' || s[len - 1] == '\t')) len--;
        if (len == pl && memcmp(s, pkg, pl) == 0) return 1;
        p = (*e) ? e + 1 : e;
    }
    return 0;
}


static int caller_package(char *out, size_t n) {
    if (!out || n < 2 || !g_ipc_pid || !g_ipc_self) return 0;
    void *state = g_ipc_self();
    if (!state) return 0;
    int pid = g_ipc_pid(state);
    if (pid <= 0) return 0;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    int fd = sys_open(path, O_RDONLY, 0);
    if (fd < 0) return 0;
    char buf[256];
    ssize_t k = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (k <= 0) return 0;
    buf[k] = '\0';
    size_t len = strnlen(buf, (size_t)k);
    size_t i = 0;
    for (; i < len && i + 1 < n; i++) {
        if (buf[i] == ':') break;
        out[i] = buf[i];
    }
    out[i] = '\0';
    return i > 0 && strchr(out, '.') != NULL;
}

static int caller_is_whitelisted(void) {
    char pkg[256];
    if (!caller_package(pkg, sizeof(pkg))) return 0;
    return whitelist_has(pkg);
}

static int whitelist_active(void) {
    return g_whitelisted || caller_is_whitelisted();
}


static __thread int g_last_wl = 0;
static __thread char *g_env2[256];

static int env_has_wl(char *const envp[]) {
    if (!envp) return 0;
    for (int i = 0; envp[i] != NULL; i++) {
        if (strncmp(envp[i], WL_ENV_PREFIX, sizeof(WL_ENV_PREFIX) - 1) == 0) return 1;
    }
    return 0;
}

static char **exec_env(char *const envp[], int add_wl) {
    int n = 0;
    if (envp) {
        for (int i = 0; envp[i] != NULL; i++) {
            if (strncmp(envp[i], WL_ENV_PREFIX, sizeof(WL_ENV_PREFIX) - 1) == 0) continue;
            if (n >= 254) return (char **)envp;   
            g_env2[n++] = envp[i];
        }
    }
    if (add_wl) g_env2[n++] = (char *)WL_ENV;
    g_env2[n] = NULL;
    return g_env2;
}



static const char *risk_level(const char *cmd) {
    static const char *critical_words[] = {
            "pm uninstall", "pm disable", "pm suspend", "pm clear", "pm unsuspend",
            "settings put", "appops set", "reboot", "com.youlong.hd",
            "youlong", "stellar_guard", "shizuku_server", "stellar_server", NULL
    };
    for (int i = 0; critical_words[i] != NULL; i++) {
        if (contains(cmd, critical_words[i])) return "critical";
    }
    static const char *high_words[] = {
            "pm install", "am force-stop", "am kill", "chmod", "chown",
            "setprop", "mount", "rm ", "mv ", "cp ", NULL
    };
    for (int i = 0; high_words[i] != NULL; i++) {
        if (contains(cmd, high_words[i])) return "high";
    }
    return "medium";
}



static int guard_alive(void) {
    struct stat st;
    if (stat(AUDIT_DIR "/guard_heartbeat", &st) != 0) return 0;
    long long now = yl_now_ms();
    long long mt = (long long)st.st_mtime * 1000LL;
    return (now - mt) < 15000LL;
}


static void verb_of(const char *cmd, char *out, size_t n) {
    out[0] = '\0';
    if (!cmd) return;
    int words = 0;
    size_t used = 0;
    for (const char *p = cmd; *p; p++) {
        if (*p == ' ') {
            words++;
            if (words >= 2) break;
        }
        char c = *p;
        
        if (c == '"' || c == '\\') c = '_';
        if (used + 1 < n) out[used++] = c;
    }
    out[used] = '\0';
}


#define RECENT_SLOTS 32
static int g_recent_uid[RECENT_SLOTS];
static unsigned long g_recent_verb[RECENT_SLOTS];
static int g_recent_allow[RECENT_SLOTS];
static long long g_recent_at[RECENT_SLOTS];

static void remember_decision(int uid, unsigned long verb, int allow) {
    int slot = (int)((verb + (unsigned long)uid) % RECENT_SLOTS);
    g_recent_uid[slot] = uid;
    g_recent_verb[slot] = verb;
    g_recent_allow[slot] = allow;
    g_recent_at[slot] = yl_now_ms();
}


static int recall_decision(int uid, unsigned long verb) {
    int slot = (int)((verb + (unsigned long)uid) % RECENT_SLOTS);
    if (g_recent_uid[slot] != uid || g_recent_verb[slot] != verb) return -1;
    if (yl_now_ms() - g_recent_at[slot] > 30000LL) return -1;
    return g_recent_allow[slot];
}









static void request_notice(const char *decision, const char *cmd) {
    char path[160];
    char esc[900];
    char body[1200];
    json_escape(cmd, esc, sizeof(esc));
    snprintf(path, sizeof(path), AUDIT_DIR "/notice_req_%lld.json", yl_now_ms());
    snprintf(body, sizeof(body),
             "{\"decision\":\"%s\",\"argv\":\"%s\"}\n", decision, esc);
    write_raw(path, body);
}





static long long next_req_id(void) {
    long long id = yl_now_ms() << 20;
    int fd = open("/dev/urandom", O_RDONLY);
    if (fd >= 0) {
        unsigned char b[4];
        ssize_t n = read(fd, b, sizeof(b));
        close(fd);
        if (n == 4) {
            long long r = ((long long)b[0] << 24) | ((long long)b[1] << 16)
                          | ((long long)b[2] << 8) | (long long)b[3];
            return id ^ r;
        }
    }
    static unsigned long counter = 0;
    return id ^ (id >> 7) ^ (long long)(++counter);
}






static int ask_user(const char *cmd) {
    char req[160];
    char resp[160];
    long long id = next_req_id();
    snprintf(req, sizeof(req), AUDIT_DIR "/notice_req_%lld.json", id);
    snprintf(resp, sizeof(resp), AUDIT_DIR "/notice_resp_%lld.json", id);

    int uid = get_caller_uid();
    char verb[64];
    verb_of(cmd, verb, sizeof(verb));
    unsigned long vhash = djb2(verb);

    
    
    
    int recent = uid >= 0 ? recall_decision(uid, vhash) : -1;
    if (recent == 1) {
        audit("ALLOW_CACHED", cmd);
        return 1;
    }
    if (recent == 0) {
        audit("DENY_CACHED", cmd);
        return 0;
    }

    char body[1200];
    char esc[900];
    json_escape(cmd, esc, sizeof(esc));
    snprintf(body, sizeof(body),
             "{\"id\":\"%lld\",\"kind\":\"confirm\",\"uid\":\"%d\",\"pkg\":\"\","
             "\"verb\":\"%s\",\"riskLevel\":\"%s\",\"decision\":\"ASK_HOOK\",\"argv\":\"%s\"}\n",
             id, uid, verb, risk_level(cmd), esc);
    write_raw(req, body);
    audit("ASK_HOOK", cmd);

    
    
    if (!guard_alive()) {
        unlink(req);
        audit("DENY_NO_GUARD", cmd);
        return 0;
    }

    for (int i = 0; i < 100; i++) {   
        struct timespec ts;
        ts.tv_sec = 0;
        ts.tv_nsec = 200 * 1000 * 1000L;
        nanosleep(&ts, NULL);

        int fd = open(resp, O_RDONLY);
        if (fd >= 0) {
            char buf[32];
            ssize_t n = read(fd, buf, sizeof(buf) - 1);
            close(fd);
            unlink(resp);
            if (n > 0) {
                buf[n] = '\0';
                if (strncmp(buf, "ALWAYS", 6) == 0) {
                    
                    if (uid >= 0) remember_decision(uid, vhash, 1);
                    audit("ALLOW_ALWAYS", cmd);
                    return 1;
                }
                if (strncmp(buf, "ALLOW", 5) == 0) {
                    if (uid >= 0) remember_decision(uid, vhash, 1);
                    audit("ALLOW_CONFIRMED", cmd);
                    return 1;
                }
            }
            if (uid >= 0) remember_decision(uid, vhash, 0);
            audit("DENY_CONFIRMED", cmd);
            return 0;
        }
    }
    if (uid >= 0) remember_decision(uid, vhash, 0);
    audit("DENY_TIMEOUT", cmd);
    return 0;
}




static void join_argv(char *const argv[], char *out, size_t out_size) {
    out[0] = '\0';
    if (!argv || !argv[0]) return;
    size_t used = 0;
    const char *base = strrchr(argv[0], '/');
    base = base ? base + 1 : argv[0];
    size_t len = strlen(base);
    if (len + 1 >= out_size) return;
    memcpy(out, base, len);
    used = len;
    out[used] = '\0';
    for (int i = 1; argv[i] != NULL && i < 16; i++) {
        size_t l = strlen(argv[i]);
        if (used + l + 2 >= out_size) break;
        out[used++] = ' ';
        memcpy(out + used, argv[i], l);
        used += l;
        out[used] = '\0';
    }
}



static int is_stellar_daemon_cleanup(const char *cmd) {
    if (!cmd) return 0;
    if (contains(cmd, "youlong") || contains(cmd, "stellar_guard")
        || contains(cmd, "com.youlong.hd")) return 0;
    const char *p = cmd;
    while (*p == ' ' || *p == '\t') p++;
    if (strncmp(p, "killall", 7) == 0 && (p[7] == ' ' || p[7] == '\t')) p += 7;
    else if (strncmp(p, "pkill", 5) == 0 && (p[5] == ' ' || p[5] == '\t')) p += 5;
    else return 0;
    const char *target = NULL;
    size_t tlen = 0;
    while (*p) {
        while (*p == ' ' || *p == '\t') p++;
        if (!*p) break;
        const char *st = p;
        while (*p && *p != ' ' && *p != '\t') p++;
        size_t len = (size_t)(p - st);
        if (len == 0 || st[0] == '-') continue;
        target = st;
        tlen = len;
        break;
    }
    if (!target) return 0;
    if (!((tlen == 14 && strncmp(target, "stellar_daemon", 14) == 0)
            || (tlen == 15 && strncmp(target, "stellar_service", 15) == 0)
            || (tlen == 15 && strncmp(target, "stellar_starter", 15) == 0))) {
        return 0;
    }
    
    while (1) {
        while (*p == ' ' || *p == '\t') p++;
        if (!*p) return 1;
        if (strncmp(p, "2>/dev/null", 11) == 0) { p += 11; continue; }
        if (strncmp(p, ">/dev/null", 10) == 0) { p += 10; continue; }
        if (strncmp(p, "2>&1", 4) == 0) { p += 4; continue; }
        if (strncmp(p, "||", 2) == 0) {
            p += 2;
            while (*p == ' ' || *p == '\t') p++;
            if (strncmp(p, "true", 4) == 0 && (p[4] == '\0' || p[4] == ' ' || p[4] == '\t')) { p += 4; continue; }
            if (*p == ':') { p++; continue; }
            return 0;
        }
        if (*p == ';') {
            p++;
            while (*p == ' ' || *p == '\t') p++;
            if (strncmp(p, "true", 4) == 0 && (p[4] == '\0' || p[4] == ' ' || p[4] == '\t')) { p += 4; continue; }
            if (*p == ':') { p++; continue; }
            return 0;
        }
        return 0;
    }
}


static int is_readonly_filter(const char *cmd) {
    if (!cmd) return 0;
    if (strncmp(cmd, "grep ", 5) == 0) {
        if (contains(cmd, " -r") || contains(cmd, " -R") || contains(cmd, " --recursive")
            || contains(cmd, " -f") || contains(cmd, " --file")
            || contains(cmd, ";") || contains(cmd, "|") || contains(cmd, "`")
            || contains(cmd, "$(") || contains(cmd, ">") || contains(cmd, "<")) {
            return 0;
        }
        char buf[512];
        snprintf(buf, sizeof(buf), "%s", cmd);
        char *save = NULL;
        char *tok = strtok_r(buf, " \t", &save);
        tok = strtok_r(NULL, " \t", &save);
        while (tok) {
            if (tok[0] == '/') {
                if (!(strncmp(tok, "/data/local/tmp/", 16) == 0
                        || strncmp(tok, "/proc/", 6) == 0
                        || strncmp(tok, "/sys/", 5) == 0
                        || strncmp(tok, "/dev/", 5) == 0)) {
                    return 0;
                }
            }
            tok = strtok_r(NULL, " \t", &save);
        }
        return 1;
    }
    if (strncmp(cmd, "awk ", 4) == 0) {
        if (contains(cmd, "system") || contains(cmd, "getline")
            || contains(cmd, "|") || contains(cmd, ">") || contains(cmd, ";")
            || contains(cmd, "`") || contains(cmd, "$(")) {
            return 0;
        }
        return contains(cmd, "print") ? 1 : 0;
    }
    return 0;
}

static int is_readonly(const char *cmd) {
    if (is_readonly_filter(cmd)) return 1;
    static const char *prefixes[] = {
            "id", "whoami", "cat ", "ls ", "ls", "getprop", "dumpsys ",
            "pidof ", "pm list ", "pm path ", "ps", "stat ", "df ", "date",
            "cmd package list ", "cmd package path ", "cmd package resolve-activity ", "cmd activity get-",
            "uname", "test ", "echo ",
            
            
            
            
            "head", "wc", "sort", "uniq", "cut ", "tr ", NULL
    };
    for (int i = 0; prefixes[i] != NULL; i++) {
        size_t n = strlen(prefixes[i]);
        if (strncmp(cmd, prefixes[i], n) == 0) {
            
            if (n <= 3 && cmd[n] != '\0' && cmd[n] != ' ') continue;
            return 1;
        }
    }
    return 0;
}


static int is_protected_attack(const char *cmd) {
    static const char *self_targets[] = {
            "shizuku_server", "stellar_server", "com.youlong.hd",
            "youlong_", "stellar_guard", NULL
    };
    static const char *kill_words[] = {
            "kill", "pkill", "killall", "stop ", "am force-stop", "am kill", NULL
    };
    static const char *write_words[] = {
            "settings put", "pm disable", "pm enable", "pm suspend", "pm unsuspend",
            "appops", "chmod", "chown", "mount", "setprop", "cp ", "mv ", "rm ",
            "tee ", "truncate", ">", "dd ", "sed -i", "sed --in-place", "awk ",
            "install ", "gawk -i", "ln ", "chattr", "rename ", "setenforce", NULL
    };
    int hits_self = 0;
    for (int i = 0; self_targets[i] != NULL; i++) {
        if (contains(cmd, self_targets[i])) { hits_self = 1; break; }
    }
    if (!hits_self) return 0;
    for (int i = 0; kill_words[i] != NULL; i++) {
        if (contains(cmd, kill_words[i])) return 1;
    }
    for (int i = 0; write_words[i] != NULL; i++) {
        if (contains(cmd, write_words[i])) return 1;
    }
    if (contains(cmd, "/data/local/tmp") &&
        (contains(cmd, ".so") || contains(cmd, "stellar_guard") || contains(cmd, "youlong"))) {
        return 1;
    }
    return 0;
}






static int is_shell_name(const char *n) {
    if (!n) return 0;
    return strcmp(n, "sh") == 0 || strcmp(n, "bash") == 0 || strcmp(n, "mksh") == 0
           || strcmp(n, "dash") == 0 || strcmp(n, "ash") == 0;
}

static int is_bare_shell(char *const argv[]) {
    if (!argv || !argv[0]) return 0;
    const char *b = strrchr(argv[0], '/');
    b = b ? b + 1 : argv[0];
    int isShell = is_shell_name(b);
    if (!isShell && (strcmp(b, "toybox") == 0 || strcmp(b, "toolbox") == 0)) {
        
        if (argv[1] && is_shell_name(argv[1])) isShell = 1;
        else return 0;
    }
    if (!isShell) return 0;
    for (int i = 1; argv[i] != NULL && i < 16; i++) {
        
        if (strncmp(argv[i], "-c", 2) == 0) return 0;
    }
    return 1;
}




static const char *shell_c_literal(char *const argv[]) {
    if (!argv || !argv[0]) return NULL;
    int start = 0;
    
    
    while (argv[start]
           && (base_equals(argv[start], "setsid") || base_equals(argv[start], "nohup"))) {
        start++;
    }
    if (!argv[start]) return NULL;
    const char *b = strrchr(argv[start], '/');
    b = b ? b + 1 : argv[start];
    int isShell = is_shell_name(b)
                  || strcmp(b, "toybox") == 0 || strcmp(b, "toolbox") == 0;
    if (!isShell) return NULL;
    for (int i = start + 1; argv[i] != NULL && i < 16; i++) {
        if (strcmp(argv[i], "-c") == 0 && argv[i + 1] != NULL) return argv[i + 1];
        if (strncmp(argv[i], "-c", 2) == 0 && argv[i][2] != '\0') return argv[i] + 2;
    }
    return NULL;
}



static int g_is_server = 0;




static int g_activation = 0;



static int parent_is_server(void) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", (int)getppid());
    int fd = open(path, O_RDONLY);
    if (fd < 0) return 0;
    char buf[512];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return 0;
    buf[n] = '\0';
    return contains(buf, "--nice-name=");
}


static int is_activation_lifecycle(char *const argv[]) {
    int argc = 0;
    if (!argv) return 0;
    while (argv[argc] != NULL && argc < 8) argc++;
    if (argc < 2) return 0;
    const char *a0 = argv[0] ? argv[0] : "";
    if (base_equals(a0, "killall")) {
        
        const char *target = NULL;
        if (argc == 2 && argv[1]) {
            target = argv[1];
        } else if (argc == 3 && argv[1] && strcmp(argv[1], "-9") == 0 && argv[2]) {
            target = argv[2];
        } else {
            return 0;
        }
        return strcmp(target, "stellar_daemon") == 0
                || strcmp(target, "stellar_server") == 0
                || strcmp(target, "shizuku_server") == 0;
    }
    if (base_equals(a0, "kill")) {
        
        if (argc < 3 || !argv[1] || strcmp(argv[1], "-9") != 0) return 0;
        for (int i = 2; i < argc; i++) {
            if (!argv[i] || !argv[i][0]) return 0;
            for (const char *p = argv[i]; *p; p++) {
                if (*p < '0' || *p > '9') return 0;
            }
        }
        return 1;
    }
    if (base_equals(a0, "sleep")) {
        
        if (argc != 2 || !argv[1]) return 0;
        int digit = 0;
        for (const char *p = argv[1]; *p; p++) {
            if (*p >= '0' && *p <= '9') { digit = 1; continue; }
            if (*p == '.') continue;
            return 0;
        }
        return digit;
    }
    return 0;
}



static int is_own_children_kill(char *const argv[], int argc) {
    if (argc < 3 || !argv[0] || !argv[1]) return 0;
    if (!base_equals(argv[0], "kill")) return 0;
    if (strcmp(argv[1], "-9") != 0) return 0;
    for (int i = 2; i < argc; i++) {
        if (!argv[i] || !argv[i][0]) return 0;
        for (const char *p = argv[i]; *p; p++) {
            if (*p < '0' || *p > '9') return 0;
        }
        if (!proc_is_descendant((pid_t)atoi(argv[i]), getpid())) return 0;
    }
    return 1;
}

static void detect_identity(void) {
    char buf[1024];
    int fd = open("/proc/self/cmdline", O_RDONLY);
    if (fd < 0) return;
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return;
    buf[n] = '\0';
    if (strstr(buf, "--nice-name=shizuku_server") != NULL) g_is_server = 1;
    
    
    if (strstr(buf, "--nice-name=stellar_server") != NULL) g_is_server = 1;
    if (strstr(buf, "--nice-name=youlong_server") != NULL) g_is_server = 1;
    
    
    
    
    char *tok = buf;
    while (tok < buf + n) {
        if (strncmp(tok, "--nice-name=", 12) == 0) {
            g_is_server = 1;
            break;
        }
        size_t len = strlen(tok);
        tok += len + 1;
    }
}





static int is_user_service(const char *cmd) {
    if (!g_is_server) return 0;
    if (strncmp(cmd, "app_process", 11) == 0) return 1;
    return contains(cmd, "app_process") && contains(cmd, "--nice-name=");
}


static int is_dangerous(const char *cmd) {
    static const char *needles[] = {
            "pm uninstall", "pm disable", "pm suspend", "pm clear", "pm install",
            "pm grant", "pm revoke", "settings put", "appops set", "reboot",
            "rm -rf", "rm -r ", "chmod ", "chown ", "mount ", "setprop ",
            "com.youlong.hd", "kill ", "killall ", "am force-stop", "am kill",
            NULL
    };
    for (int i = 0; needles[i] != NULL; i++) {
        if (contains(cmd, needles[i])) return 1;
    }
    return 0;
}













static int contains(const char *hay, const char *needle) {
    return hay && needle && strstr(hay, needle) != NULL;
}

static int base_equals(const char *path, const char *name) {
    if (!path) return 0;
    const char *b = strrchr(path, '/');
    b = b ? b + 1 : path;
    return strcmp(b, name) == 0;
}

static int arg_count(char *const argv[]) {
    int n = 0;
    if (!argv) return 0;
    while (argv[n] != NULL && n < 32) n++;
    return n;
}



static int is_starter_chain(char *const argv[], int argc) {
    if (argc <= 0) return 0;
    int start = 0;
    while (start < argc && argv[start]
           && (base_equals(argv[start], "setsid") || base_equals(argv[start], "nohup"))) {
        start++;
    }
    if (start >= argc || !argv[start]) return 0;
    const char *lib = argv[start];
    if (!base_equals(lib, "libshizuku.so")) return 0;
    if (!contains(lib, "moe.shizuku.privileged.api")) return 0;
    if (!contains(lib, "libshizuku.so")) return 0;
    for (int i = start + 1; i < argc; i++) {
        if (argv[i] && strncmp(argv[i], "--apk=", 6) == 0) {
            return contains(argv[i] + 6, "moe.shizuku.privileged.api");
        }
    }
    
    return argc - start == 1;
}



static int is_server_entry(char *const argv[], int argc) {
    if (argc < 3) return 0;
    int start = 0;
    while (start < argc && argv[start]
           && (base_equals(argv[start], "setsid") || base_equals(argv[start], "nohup"))) {
        start++;
    }
    if (argc - start < 3) return 0;
    if (!base_equals(argv[start], "app_process")) return 0;
    if (!argv[argc - 1] ||
        strcmp(argv[argc - 1], "rikka.shizuku.server.ShizukuService") != 0) {
        return 0;
    }
    int hasClassPath = 0, hasLibPath = 0, hasNiceName = 0;
    for (int i = start; i < argc; i++) {
        const char *a = argv[i];
        if (!a) continue;
        if (strncmp(a, "-Djava.class.path=", sizeof("-Djava.class.path=") - 1) == 0) {
            if (!contains(a, "moe.shizuku.privileged.api")) return 0;
            hasClassPath = 1;
        } else if (strncmp(a, "-Dshizuku.library.path=", sizeof("-Dshizuku.library.path=") - 1) == 0) {
            hasLibPath = 1;
        } else if (strcmp(a, "--nice-name=shizuku_server") == 0) {
            hasNiceName = 1;
        }
    }
    return hasClassPath && hasLibPath && hasNiceName;
}








static int is_base64_decode(char *const argv[], int argc) {
    if (argc < 2 || argc > 3) return 0;
    if (!base_equals(argv[0], "base64") && !base_equals(argv[0], "toybox")) return 0;
    for (int i = 1; i < argc; i++) {
        if (!argv[i]) continue;
        if (strcmp(argv[i], "-d") == 0 || strcmp(argv[i], "--decode") == 0) return 1;
        if (strcmp(argv[i], "base64") == 0 && i + 1 < argc && argv[i + 1] &&
            (strcmp(argv[i + 1], "-d") == 0 || strcmp(argv[i + 1], "--decode") == 0)) return 1;
    }
    return 0;
}



static int is_activation_shell(char *const argv[], int argc) {
    if (argc != 4) return 0;
    const char *a0 = argv[0] ? argv[0] : "";
    if (!base_equals(a0, "sh") && !base_equals(a0, "mksh") && !base_equals(a0, "ash")
        && !base_equals(a0, "bash")) return 0;
    if (!argv[1] || strcmp(argv[1], "-s") != 0) return 0;
    const char *pkg = argv[2];
    const char *apk = argv[3];
    if (!pkg || !apk) return 0;
    if (strchr(pkg, '/') || !strchr(pkg, '.')) return 0;
    if (!contains(apk, "/data/app/") || !contains(apk, ".apk")) return 0;
    return 1;
}



static int is_stellar_server_entry(char *const argv[], int argc) {
    if (argc < 3) return 0;
    int start = 0;
    
    while (start < argc && argv[start]
           && (base_equals(argv[start], "setsid") || base_equals(argv[start], "nohup"))) {
        start++;
    }
    if (argc - start < 3) return 0;
    const char *a0 = argv[start] ? argv[start] : "";
    if (!base_equals(a0, "app_process") && !base_equals(a0, "app_process64")
        && !base_equals(a0, "app_process32")) return 0;
    if (!argv[argc - 1] ||
        strcmp(argv[argc - 1], "roro.stellar.server.StellarService") != 0) return 0;
    int hasNice = 0;
    for (int i = start; i < argc; i++) {
        const char *a = argv[i];
        if (!a) continue;
        if (strncmp(a, "--nice-name=", 12) == 0) hasNice = 1;
        if (strncmp(a, "-Djava.class.path=", 18) == 0) {
            if (!contains(a + 18, "/data/app/") || !contains(a + 18, ".apk")) return 0;
        }
    }
    if (!hasNice) return 0;
    const char *cp = getenv("CLASSPATH");
    if (cp && cp[0]) {
        
        
        
        if (!contains(cp, "/data/app/") || !contains(cp, ".apk")) return 0;
    }
    return 1;
}







static int is_stellar_native_launcher(char *const argv[], int argc) {
    if (argc < 1) return 0;
    int i = 0;
    while (i < argc && argv[i]
           && (base_equals(argv[i], "setsid") || base_equals(argv[i], "nohup"))) {
        i++;
    }
    if (i >= argc || !argv[i]) return 0;
    const char *p = argv[i];
    if (!contains(p, "/data/app/") || !contains(p, "/lib/")
        || !base_equals(p, "libstellar.so")) {
        return 0;
    }
    for (int j = i + 1; j < argc; j++) {
        const char *a = argv[j];
        if (!a) continue;
        if (strncmp(a, "--apk=", 6) == 0) {
            if (!contains(a + 6, "/data/app/") || !contains(a + 6, ".apk")) return 0;
        } else if (strcmp(a, "--restart") != 0) {
            return 0;
        }
    }
    return 1;
}


static int is_activation_starter_literal(const char *cmd) {
    if (!cmd) return 0;
    
    if (contains(cmd, "/data/app/") && contains(cmd, "/lib/")
        && contains(cmd, ".so")) {
        return 1;
    }
    
    if (contains(cmd, "app_process") || contains(cmd, "dalvikvm")) {
        if (contains(cmd, ".apk") || contains(cmd, "--nice-name=")
            || contains(cmd, "Service") || contains(cmd, "service")
            || contains(cmd, "Server") || contains(cmd, "server")
            || contains(cmd, "Daemon") || contains(cmd, "daemon")
            || contains(cmd, "Starter") || contains(cmd, "starter")) {
            return 1;
        }
    }
    return 0;
}


static int is_generic_activation_native_launcher(char *const argv[], int argc) {
    if (!g_activation || g_is_server || argc < 1) return 0;
    int i = 0;
    while (i < argc && argv[i]
           && (base_equals(argv[i], "setsid") || base_equals(argv[i], "nohup"))) {
        i++;
    }
    if (i >= argc || !argv[i]) return 0;
    const char *p = argv[i];
    if (contains(p, "/data/app/") && contains(p, "/lib/") && contains(p, ".so")) return 1;
    
    
    
    if (strncmp(p, "/data/local/tmp/", 16) == 0
        && !contains(p, "stellar_guard") && !contains(p, "youlong")) {
        return 1;
    }
    return 0;
}


static int is_generic_activation_app_process(char *const argv[], int argc) {
    if (!g_activation || g_is_server || argc < 3) return 0;
    int i = 0;
    while (i < argc && argv[i]
           && (base_equals(argv[i], "setsid") || base_equals(argv[i], "nohup"))) {
        i++;
    }
    if (i >= argc || !argv[i]) return 0;
    if (!base_equals(argv[i], "app_process") && !base_equals(argv[i], "app_process64")
        && !base_equals(argv[i], "app_process32")) return 0;
    int hasClasspath = 0, hasNice = 0;
    for (int j = i; j < argc; j++) {
        const char *a = argv[j];
        if (!a) continue;
        if (strncmp(a, "-Djava.class.path=", 19) == 0
            && contains(a + 19, "/data/app/") && contains(a + 19, ".apk")) {
            hasClasspath = 1;
        }
        if (strncmp(a, "--nice-name=", 12) == 0) hasNice = 1;
    }
    if (!hasClasspath) {
        const char *cp = getenv("CLASSPATH");
        if (cp && contains(cp, "/data/app/") && contains(cp, ".apk")) hasClasspath = 1;
    }
    return hasClasspath && hasNice;
}




static int is_activation_setup_command(const char *cmd, char *const argv[], int argc) {
    if (!cmd || !argv || argc < 1 || !argv[0]) return 0;
    static const char *allowed[] = {
            "sleep", "true", "echo", "printf", "pidof", "pgrep",
            "mkdir", "rmdir", "chmod", "chown", "chgrp", "cp", "mv", "rm", "ln", "touch",
            "kill", "killall", "pkill", "nohup", "setsid", NULL
    };
    int ok = 0;
    for (int i = 0; allowed[i] != NULL; i++) {
        if (base_equals(argv[0], allowed[i])) { ok = 1; break; }
    }
    if (!ok) return 0;
    if (contains(cmd, "/system") || contains(cmd, "/vendor")
        || contains(cmd, "/product") || contains(cmd, "/data/system")
        || contains(cmd, "/data/adb") || contains(cmd, "youlong")
        || contains(cmd, "stellar_guard") || contains(cmd, "com.youlong.hd")) {
        return 0;
    }
    return 1;
}




static void normalize_cmd(const char *in, char *out, size_t n) {
    out[0] = '\0';
    if (!in) return;
    if (strncmp(in, "cmd package ", 12) == 0) {
        snprintf(out, n, "pm %s", in + 12);
    } else if (strncmp(in, "cmd activity ", 13) == 0) {
        snprintf(out, n, "am %s", in + 13);
    } else {
        snprintf(out, n, "%s", in);
    }
}


static int check_and_audit(char *const argv[]) {
    char raw[384];
    char cmd[384];
    g_last_wl = 0;
    join_argv(argv, raw, sizeof(raw));
    
    const char *literal = shell_c_literal(argv);
    if (literal && literal[0] != '\0') {
        snprintf(raw, sizeof(raw), "%s", literal);
    }
    normalize_cmd(raw, cmd, sizeof(cmd));
    if (cmd[0] == '\0') return 0;

    g_last_wl = whitelist_active() ? 1 : 0;
    if (g_last_wl) {
        audit_dedup("ALLOW_WHITELIST", cmd);
        return 0;
    }

    
    
    if (g_activation && !g_is_server && literal && literal[0] != '\0'
        && is_activation_starter_literal(literal)) {
        audit_dedup("ALLOW_STARTER", literal);
        return 0;
    }

    
    
    
    if (g_activation && !g_is_server && !parent_is_server()
            && is_activation_lifecycle(argv)) {
        audit_dedup("ALLOW_ACTIVATION", cmd);
        return 0;
    }
    
    
    
    if (g_activation && !g_is_server && !parent_is_server()
            && !is_protected_attack(cmd)
            && is_activation_setup_command(cmd, argv, arg_count(argv))) {
        audit_dedup("ALLOW_ACTIVATION_SETUP", cmd);
        return 0;
    }
    if (is_protected_attack(cmd)) {
        audit_dedup("DENY_SELF_PROTECT", cmd);
        request_notice("DENY_SELF_PROTECT", cmd);
        return -1;
    }
    
    
    if (is_own_children_kill(argv, arg_count(argv))) {
        audit_dedup("ALLOW_KILL_CHILD", cmd);
        return 0;
    }
    if (is_user_service(cmd)) {
        audit_dedup("DENY_USER_SERVICE", cmd);
        request_notice("DENY_USER_SERVICE", cmd);
        return -1;
    }
    if (is_stellar_daemon_cleanup(cmd)) {
        audit_dedup("ALLOW_SERVICE_CLEANUP", cmd);
        return 0;
    }
    
    
    if (!g_is_server) {
        int argc = arg_count(argv);
        if (is_starter_chain(argv, argc) || is_server_entry(argv, argc)
                || is_stellar_server_entry(argv, argc)
                || is_stellar_native_launcher(argv, argc)
                || is_generic_activation_native_launcher(argv, argc)
                || is_generic_activation_app_process(argv, argc)
                || is_base64_decode(argv, argc)
                || is_activation_shell(argv, argc)) {
            audit_dedup("ALLOW_STARTER", cmd);
            return 0;
        }
    }
    
    
    if (is_bare_shell(argv)) {
        audit_dedup("DENY_INTERACTIVE_SHELL", cmd);
        request_notice("DENY_INTERACTIVE_SHELL", cmd);
        return -1;
    }
    if (is_readonly(cmd)) {
        audit_dedup("ALLOW_HOOK", cmd);
        return 0;
    }
    if (is_dangerous(cmd)) {
        
        
        if (ask_user(cmd) == 1) {
            return 0;
        }
        return -1;
    }
    
    audit_dedup("DENY_HOOK", cmd);
    request_notice("DENY_HOOK", cmd);
    return -1;
}

int execve(const char *path, char *const argv[], char *const envp[]) {
    if (check_and_audit(argv) < 0) { errno = EPERM; return -1; }
    char **env2 = exec_env(envp, g_last_wl);
    return real_execve ? real_execve(path, argv, env2) : (errno = ENOSYS, -1);
}

int execv(const char *path, char *const argv[]) {
    if (check_and_audit(argv) < 0) { errno = EPERM; return -1; }
    if (g_last_wl || env_has_wl(environ)) {
        char **env2 = exec_env(environ, g_last_wl);
        if (real_execve) return real_execve(path, argv, env2);
    }
    return real_execv ? real_execv(path, argv) : (errno = ENOSYS, -1);
}

int execvpe(const char *file, char *const argv[], char *const envp[]) {
    if (check_and_audit(argv) < 0) { errno = EPERM; return -1; }
    char **env2 = exec_env(envp, g_last_wl);
    return real_execvpe ? real_execvpe(file, argv, env2) : (errno = ENOSYS, -1);
}

int fexecve(int fd, char *const argv[], char *const envp[]) {
    if (check_and_audit(argv) < 0) { errno = EPERM; return -1; }
    char **env2 = exec_env(envp, g_last_wl);
    return real_fexecve ? real_fexecve(fd, argv, env2) : (errno = ENOSYS, -1);
}

int posix_spawn(pid_t *pid, const char *path,
                const posix_spawn_file_actions_t *fa,
                const posix_spawnattr_t *attr,
                char *const argv[], char *const envp[]) {
    if (check_and_audit(argv) < 0) return EPERM;
    char **env2 = exec_env(envp, g_last_wl);
    return real_posix_spawn ? real_posix_spawn(pid, path, fa, attr, argv, env2) : ENOSYS;
}

int posix_spawnp(pid_t *pid, const char *file,
                 const posix_spawn_file_actions_t *fa,
                 const posix_spawnattr_t *attr,
                 char *const argv[], char *const envp[]) {
    if (check_and_audit(argv) < 0) return EPERM;
    char **env2 = exec_env(envp, g_last_wl);
    return real_posix_spawnp ? real_posix_spawnp(pid, file, fa, attr, argv, env2) : ENOSYS;
}












static char g_pkg[128];
static __thread int g_in_io_hook = 0;

typedef int (*kill_fn)(pid_t, int);
static kill_fn real_kill;
static kill_fn real_killpg;


static void parse_pkg(void) {
    const char *actPkg = getenv("YL_ACTIVATION_PKG");
    if (actPkg && actPkg[0] && strlen(actPkg) < sizeof(g_pkg)) {
        snprintf(g_pkg, sizeof(g_pkg), "%s", actPkg);
        return;
    }
    const char *cp = getenv("CLASSPATH");
    if (!cp || !cp[0]) return;
    char buf[256];
    snprintf(buf, sizeof(buf), "%s", cp);
    char *slash = strrchr(buf, '/');
    if (!slash) return;
    *slash = '\0';
    slash = strrchr(buf, '/');
    if (!slash) return;
    char *dir = slash + 1;
    char *dash = strrchr(dir, '-');
    if (dash) *dash = '\0';
    snprintf(g_pkg, sizeof(g_pkg), "%s", dir);
}


static int path_is_own(const char *path) {
    return g_pkg[0] && contains(path, g_pkg);
}


static int path_forbidden(const char *path) {
    static const char *bad[] = {
            "/system/", "/vendor/", "/product/", "/data/adb/",
            "/data/local/tmp/stellar_guard", "/data/local/tmp/youlong",
            "/data/data/com.youlong.hd", "/data/user/0/com.youlong.hd",
            "/sdcard/Android/data/com.youlong.hd",
            "/storage/emulated/0/Android/data/com.youlong.hd",
            "/data/local/tmp/", NULL
    };
    for (int i = 0; bad[i] != NULL; i++) {
        if (contains(path, bad[i])) {
            
            if (strcmp(bad[i], "/data/local/tmp/") == 0) {
                if (path_is_own(path)) continue;
                return 1;
            }
            return 1;
        }
    }
    return 0;
}

static int write_allowed(const char *path) {
    if (!path || !path[0]) return 1;
    if (whitelist_active()) {
        audit_dedup("ALLOW_WHITELIST_WRITE", path);
        return 1;
    }
    
    
    if (g_activation && !g_is_server && strncmp(path, "/data/local/tmp/", 16) == 0
        && !contains(path, "/stellar_guard") && !contains(path, "/youlong")) {
        return 1;
    }
    if (path_forbidden(path)) {
        audit_dedup("DENY_WRITE", path);
        request_notice("DENY_WRITE", path);
        return 0;
    }
    if (path_is_own(path)) return 1;
    if (contains(path, "/dev/") || contains(path, "/proc/") || contains(path, "/sys/")) return 1;
    audit_dedup("ALLOW_WRITE", path);
    return 1;
}


static int write_check(int dirfd, const char *path) {
    char real[512];
    if (resolve_target(dirfd, path, real, sizeof(real)) != 0) {
        if (whitelist_active()) {
            audit_dedup("ALLOW_WHITELIST_WRITE", path);
            return 1;
        }
        audit_dedup("DENY_WRITE", path);
        return 0;
    }
    return write_allowed(real);
}


static int proc_ppid(pid_t pid) {
    char path[64];
    char buf[512];
    snprintf(path, sizeof(path), "/proc/%d/stat", (int)pid);
    int fd = sys_open(path, O_RDONLY, 0);
    if (fd < 0) return -1;
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return -1;
    buf[n] = '\0';
    char *rp = strrchr(buf, ')');
    if (!rp) return -1;
    char *p = rp + 1;
    while (*p == ' ') p++;
    if (*p != '\0') p++;          
    while (*p == ' ') p++;
    return atoi(p);
}


static int self_is_kill_tool(void) {
    char comm[32];
    int fd = sys_open("/proc/self/comm", O_RDONLY, 0);
    if (fd < 0) return 0;
    ssize_t n = read(fd, comm, sizeof(comm) - 1);
    close(fd);
    if (n <= 0) return 0;
    comm[n] = '\0';
    char *nl = strchr(comm, '\n');
    if (nl) *nl = '\0';
    return strcmp(comm, "kill") == 0 || strcmp(comm, "killall") == 0;
}


static int proc_is_descendant(pid_t pid, pid_t root) {
    if (pid <= 0 || root <= 0) return 0;
    pid_t cur = pid;
    for (int depth = 0; depth < 32; depth++) {
        pid_t pp = (pid_t)proc_ppid(cur);
        if (pp <= 0) return 0;
        if (pp == root) return 1;
        cur = pp;
    }
    return 0;
}










static int kill_allowed(pid_t pid) {
    if (pid <= 0) return 0;
    char path[64];
    char comm[64];
    comm[0] = '\0';
    snprintf(path, sizeof(path), "/proc/%d/comm", (int)pid);
    int fd = sys_open(path, O_RDONLY, 0);
    if (fd >= 0) {
        ssize_t n = read(fd, comm, sizeof(comm) - 1);
        close(fd);
        if (n > 0) comm[n] = '\0';
        char *nl = strchr(comm, '\n');
        if (nl) *nl = '\0';
    }
    if (contains(comm, "stellar")) return 1;
    if (whitelist_active()) {
        audit_dedup("ALLOW_WHITELIST_KILL", comm);
        return 1;
    }
    pid_t owner = self_is_kill_tool() ? getppid() : getpid();
    if (proc_is_descendant(pid, owner)) {
        audit_dedup("ALLOW_KILL_CHILD", comm);
        return 1;
    }
    audit_dedup("DENY_KILL", comm);
    request_notice("DENY_KILL", comm);
    return 0;
}

int open(const char *path, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    int writing = (flags & (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND)) != 0;
    if (writing && !g_in_io_hook) {
        g_in_io_hook = 1;
        
        int ok = write_check(AT_FDCWD, path);
        g_in_io_hook = 0;
        if (!ok) {
            errno = EACCES;
            return -1;
        }
    }
    return real_open ? real_open(path, flags, mode) : (errno = ENOSYS, -1);
}

int openat(int dirfd, const char *path, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    int writing = (flags & (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND)) != 0;
    if (writing && !g_in_io_hook) {
        g_in_io_hook = 1;
        
        int ok = write_check(dirfd, path);
        g_in_io_hook = 0;
        if (!ok) {
            errno = EACCES;
            return -1;
        }
    }
    return real_openat ? real_openat(dirfd, path, flags, mode) : (errno = ENOSYS, -1);
}

typedef FILE *(*fopen_fn)(const char *, const char *);
static fopen_fn real_fopen;
static fopen_fn real_fopen64;

static int mode_is_write(const char *mode) {
    for (const char *p = mode ? mode : ""; *p; p++) {
        if (*p == 'w' || *p == 'a' || *p == '+') return 1;
    }
    return 0;
}

FILE *fopen(const char *path, const char *mode) {
    if (mode_is_write(mode) && !g_in_io_hook) {
        g_in_io_hook = 1;
        int ok = write_check(AT_FDCWD, path);
        g_in_io_hook = 0;
        if (!ok) {
            errno = EACCES;
            return NULL;
        }
    }
    return real_fopen ? real_fopen(path, mode) : NULL;
}

FILE *fopen64(const char *path, const char *mode) {
    if (mode_is_write(mode) && !g_in_io_hook) {
        g_in_io_hook = 1;
        int ok = write_check(AT_FDCWD, path);
        g_in_io_hook = 0;
        if (!ok) {
            errno = EACCES;
            return NULL;
        }
    }
    return real_fopen64 ? real_fopen64(path, mode) : NULL;
}
int kill(pid_t pid, int sig) {
    if (!g_in_io_hook) {
        g_in_io_hook = 1;
        int ok = kill_allowed(pid);
        g_in_io_hook = 0;
        if (!ok) {
            errno = EPERM;
            return -1;
        }
    }
    return real_kill ? real_kill(pid, sig) : (errno = ENOSYS, -1);
}

int killpg(int pgrp, int sig) {
    if (!g_in_io_hook) {
        g_in_io_hook = 1;
        int ok = kill_allowed(pgrp);
        g_in_io_hook = 0;
        if (!ok) {
            errno = EPERM;
            return -1;
        }
    }
    return real_killpg ? real_killpg(pgrp, sig) : (errno = ENOSYS, -1);
}



__attribute__((constructor))
static void yl_hook_init(void) {
    if (g_inited) return;
    g_inited = 1;
    detect_identity();
    
    g_activation = (getenv("YL_ACTIVATION") != NULL) ? 1 : 0;
    
    g_whitelisted = (getenv("YL_WHITELISTED") != NULL) ? 1 : 0;
    mkdir(AUDIT_DIR, 0755);
    ensure_audit_fd();

    
    real_open = (open_fn)dlsym(RTLD_NEXT, "open");
    real_openat = (openat_fn)dlsym(RTLD_NEXT, "openat");
    real_kill = (kill_fn)dlsym(RTLD_NEXT, "kill");
    real_killpg = (kill_fn)dlsym(RTLD_NEXT, "killpg");
    real_fopen = (fopen_fn)dlsym(RTLD_NEXT, "fopen");
    real_fopen64 = (fopen_fn)dlsym(RTLD_NEXT, "fopen64");
    parse_pkg();

    real_execve = (execve_fn)dlsym(RTLD_NEXT, "execve");
    real_execv = (execv_fn)dlsym(RTLD_NEXT, "execv");
    real_execvpe = (execvpe_fn)dlsym(RTLD_NEXT, "execvpe");
    real_fexecve = (fexecve_fn)dlsym(RTLD_NEXT, "fexecve");
    real_posix_spawn = (posix_spawn_fn)dlsym(RTLD_NEXT, "posix_spawn");
    real_posix_spawnp = (posix_spawn_fn)dlsym(RTLD_NEXT, "posix_spawnp");

    
    g_ipc_self = (ipc_self_fn)dlsym(RTLD_DEFAULT, "_ZN7android14IPCThreadState4selfEv");
    g_ipc_uid = (ipc_uid_fn)dlsym(RTLD_DEFAULT, "_ZNK7android14IPCThreadState13getCallingUidEv");
    g_ipc_pid = (ipc_pid_fn)dlsym(RTLD_DEFAULT, "_ZNK7android14IPCThreadState13getCallingPidEv");

    char mark[128];
    snprintf(mark, sizeof(mark), "yl_hook loaded pid=%d ppid=%d", getpid(), getppid());
    audit("HOOK_LOADED", mark);
}
