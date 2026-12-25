// 业务逻辑
#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/prctl.h>
#include <sys/time.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
#include <sys/wait.h>

#define QDIR "/data/local/tmp/youlong/q"



#define SHELL_DIR "/data/adb/youlong/shells"


__attribute__((used)) static const char YL_MARK[] = "YLRP4 ylsu gate v1";
#define MAX_CMD (256 * 1024)
#define MAX_STDIN (1024 * 1024)
#define MAX_OUT (4 * 1024 * 1024)


#define WAIT_MS (62 * 1000)












#define HB_FILE QDIR "/.root_hb"
#define HB_STALE_MS (20 * 1000L)

#define DEGRADED_FILE QDIR "/.degraded"

static const char B64[] =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

static void b64enc(const unsigned char *in, size_t n, char *out) {
    size_t i = 0, o = 0;
    while (i + 2 < n) {
        unsigned v = (in[i] << 16) | (in[i + 1] << 8) | in[i + 2];
        out[o++] = B64[(v >> 18) & 63];
        out[o++] = B64[(v >> 12) & 63];
        out[o++] = B64[(v >> 6) & 63];
        out[o++] = B64[v & 63];
        i += 3;
    }
    if (i < n) {
        unsigned v = in[i] << 16;
        out[o++] = B64[(v >> 18) & 63];
        if (i + 1 < n) {
            v |= in[i + 1] << 8;
            out[o++] = B64[(v >> 12) & 63];
            out[o++] = B64[(v >> 6) & 63];
        } else {
            out[o++] = B64[(v >> 12) & 63];
            out[o++] = '=';
        }
        out[o++] = '=';
    }
    out[o] = 0;
}

static int b64val(int c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '+') return 62;
    if (c == '/') return 63;
    return -1;
}

static size_t b64dec(const char *in, unsigned char *out, size_t cap) {
    unsigned acc = 0;
    int bits = 0;
    size_t o = 0;
    for (const char *p = in; *p; p++) {
        if (*p == '=') break;
        int v = b64val((unsigned char) *p);
        if (v < 0) continue;
        acc = (acc << 6) | (unsigned) v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (o < cap) out[o++] = (unsigned char) ((acc >> bits) & 0xFF);
        }
    }
    return o;
}

static int write_all(int fd, const void *buf, size_t n) {
    const char *p = (const char *) buf;
    while (n > 0) {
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

static int write_text(const char *path, const char *s) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return -1;
    int r = write_all(fd, s, strlen(s));
    close(fd);
    return r;
}

static long read_file(const char *path, char *buf, size_t cap) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    size_t o = 0;
    while (o + 1 < cap) {
        ssize_t r = read(fd, buf + o, cap - 1 - o);
        if (r < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (r == 0) break;
        o += (size_t) r;
    }
    close(fd);
    buf[o] = 0;
    return (long) o;
}

static long now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long) ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}



static void die(const char *msg);

static long wall_ms(void) {
    struct timeval tv;
    gettimeofday(&tv, NULL);
    return (long) tv.tv_sec * 1000 + tv.tv_usec / 1000;
}

static long file_mtime_ms(const char *path) {
    struct stat st;
    if (stat(path, &st) < 0) return -1;
    return (long) st.st_mtime * 1000;
}


static int broker_alive(void) {
    long mt = file_mtime_ms(HB_FILE);
    if (mt < 0) return 0;
    return (wall_ms() - mt) <= HB_STALE_MS;
}



static int is_our_gate(const char *path) {
    char buf[512];
    long n = read_file(path, buf, sizeof(buf) - 1);
    if (n <= 0) return 0;
    return strstr(buf, "YLRP4") != NULL || strstr(buf, "YLRP3") != NULL;
}


static void degraded_note(const char *why) {
    int fd = open(DEGRADED_FILE, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        char buf[512];
        int n = snprintf(buf, sizeof(buf), "%ld %s\n", (long) time(NULL), why);
        if (n > 0) write_all(fd, buf, (size_t) n);
        close(fd);
    }
}

static void mkid(char *id, size_t cap) {
    struct timeval tv;
    gettimeofday(&tv, NULL);
    snprintf(id, cap, "r%d_%ld_%d", (int) getpid(),
             (long) tv.tv_sec * 1000000L + tv.tv_usec,
             (int) (getpid() ^ (tv.tv_usec & 0xffff)));
}

static void cleanup(const char *id) {
    char p[256];
    const char *suf[] = {".req", ".req.tmp", ".mode", ".argv", ".stdin", ".resp",
                         ".out", ".err", ".cancel", ".pid", ".ans"};
    for (size_t i = 0; i < sizeof(suf) / sizeof(suf[0]); i++) {
        snprintf(p, sizeof(p), QDIR "/%s%s", id, suf[i]);
        unlink(p);
    }
}

static int read_stdin(char *buf, size_t cap) {
    if (isatty(0)) return -1;
    size_t o = 0;
    while (o < cap) {
        struct pollfd pfd = {0, POLLIN, 0};
        int pr = poll(&pfd, 1, 300);
        if (pr <= 0) break;
        ssize_t r = read(0, buf + o, cap - o);
        if (r < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (r == 0) break;
        o += (size_t) r;
    }
    return (int) o;
}

static int is_manager_uid(uid_t uid) {
    FILE *f = fopen("/data/local/tmp/youlong/manager_uid", "r");
    if (!f) return 0;
    char buf[512];
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    buf[n] = 0;
    char *p = buf;
    while (*p) {
        while (*p && isspace((unsigned char) *p)) p++;
        if (!*p) break;
        long v = strtol(p, &p, 10);
        if ((uid_t) v == uid) return 1;
    }
    return 0;
}




static int proc_uid_ppid(int pid, int *ppid_out) {
    char path[64], buf[512];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    FILE *f = fopen(path, "r");
    if (!f) return -1;
    int uid = -1, ppid = -1;
    while (fgets(buf, sizeof(buf), f)) {
        if (!strncmp(buf, "Uid:", 4)) {
            uid = (int) strtol(buf + 4, NULL, 10);
        } else if (!strncmp(buf, "PPid:", 5)) {
            ppid = (int) strtol(buf + 5, NULL, 10);
        }
    }
    fclose(f);
    if (ppid_out) *ppid_out = ppid;
    return uid;
}




static int has_app_ancestor(void) {
    int pid = (int) getpid();
    for (int i = 0; i < 8 && pid > 1; i++) {
        int ppid = -1;
        int uid = proc_uid_ppid(pid, &ppid);
        if (uid < 0) return 0;
        if (uid >= 10000) return 1;
        if (ppid <= 1 || ppid == pid) break;
        pid = ppid;
    }
    return 0;
}


static int has_manager_ancestor(void) {
    int pid = (int) getpid();
    for (int i = 0; i < 8 && pid > 1; i++) {
        int ppid = -1;
        int uid = proc_uid_ppid(pid, &ppid);
        if (uid < 0) return 0;
        if (is_manager_uid((uid_t) uid)) return 1;
        if (ppid <= 1 || ppid == pid) break;
        pid = ppid;
    }
    return 0;
}


static void shell_register(void) {
    mkdir(SHELL_DIR, 0700);
    char p[256];
    snprintf(p, sizeof(p), "%s/%d", SHELL_DIR, (int) getpid());
    int fd = open(p, O_CREAT | O_WRONLY | O_TRUNC, 0600);
    if (fd >= 0) close(fd);
    
    prctl(PR_SET_NAME, "ylsu_shell", 0, 0, 0);
}

static void shell_unregister(void) {
    char p[256];
    snprintf(p, sizeof(p), "%s/%d", SHELL_DIR, (int) getpid());
    unlink(p);
}


static const char *manager_real_path(void) {
    static char buf[512];
    FILE *f = fopen("/data/local/tmp/youlong/manager_real", "r");
    if (!f) return NULL;
    if (!fgets(buf, sizeof(buf), f)) {
        fclose(f);
        return NULL;
    }
    fclose(f);
    char *p = buf;
    while (*p && *p != '\n' && *p != '\r') p++;
    *p = 0;
    return buf[0] ? buf : NULL;
}

static const char *tool_name_for(const char *path) {
    if (strstr(path, "ksud") || strstr(path, "kernelsu") || strstr(path, "apatch"))
        return "ksud";
    return "magisk";
}

static void exec_path(char *path, int argc, char **argv, int prepend_su) {
    char **n = calloc((size_t) argc + 3, sizeof(char *));
    if (!n) return;
    int k = 0;
    
    n[k++] = (char *) tool_name_for(path);
    if (prepend_su) n[k++] = (char *) "su";
    for (int i = 1; i < argc; i++) n[k++] = argv[i];
    n[k] = NULL;
    execv(path, n);
    free(n);
}


static void exec_su_path(const char *path, int argc, char **argv) {
    char **n = calloc((size_t) argc + 1, sizeof(char *));
    if (!n) return;
    int k = 0;
    n[k++] = (char *) "su";
    for (int i = 1; i < argc; i++) n[k++] = argv[i];
    n[k] = NULL;
    execv(path, n);
    free(n);
}
__attribute__((unused)) static void exec_real_su(int argc, char **argv) {
    const char *mr = manager_real_path();
    if (mr && access(mr, X_OK) == 0 && !is_our_gate(mr)) {
        exec_path((char *) mr, argc, argv, 1);
    }
    const char *cand[] = {"/debug_ramdisk/magisk.real",
                          "/data/adb/magisk/magisk",
                          "/system_ext/bin/magisk", NULL};
    for (int c = 0; cand[c]; c++) {
        if (access(cand[c], X_OK) != 0 || is_our_gate(cand[c])) continue;
        exec_path((char *) cand[c], argc, argv, 1);
    }
    


    const char *sus[] = {"/debug_ramdisk/su", "/data/adb/magisk/su",
                         "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su",
                         "/system/bin/su", "/system/xbin/su", NULL};
    for (int s = 0; sus[s]; s++) {
        if (access(sus[s], X_OK) != 0 || is_our_gate(sus[s])) continue;
        exec_su_path(sus[s], argc, argv);
    }
}


static void exec_manager_direct(int argc, char **argv) {
    const char *mr = manager_real_path();
    if (mr && access(mr, X_OK) == 0) exec_path((char *) mr, argc, argv, 0);
    const char *cand[] = {"/debug_ramdisk/magisk.real",
                          "/data/adb/ksud.real", "/data/adb/ksud",
                          "/system_ext/bin/magisk", NULL};
    for (int c = 0; cand[c]; c++) {
        if (access(cand[c], X_OK) != 0) continue;
        exec_path((char *) cand[c], argc, argv, 0);
    }
}












static const char *base_name(const char *p) {
    const char *s = strrchr(p, '/');
    return s ? s + 1 : p;
}

static int is_shell_name(const char *p) {
    const char *b = base_name(p);
    return !strcmp(b, "sh") || !strcmp(b, "bash") || !strcmp(b, "ash")
           || !strcmp(b, "dash") || !strcmp(b, "mksh") || !strcmp(b, "ksh")
           || !strcmp(b, "zsh");
}


static int simple_tokens(char *buf, char *tok[], int max) {
    int n = 0;
    char *p = buf;
    while (*p && n < max) {
        while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
        if (!*p) break;
        char quote = 0;
        if (*p == '\'' || *p == '"') quote = *p++;
        tok[n++] = p;
        if (quote) {
            while (*p && *p != quote) p++;
            if (*p == quote) {
                *p = 0;
                p++;
            }
        } else {
            while (*p && *p != ' ' && *p != '\t' && *p != '\r' && *p != '\n') p++;
            if (*p) {
                *p = 0;
                p++;
            }
        }
    }
    return n;
}








static int is_shell_only(const char *cmd) {
    if (!cmd || !*cmd) return 0;
    size_t len = strlen(cmd);
    char buf[4096];
    if (len >= sizeof(buf)) return 0;
    memcpy(buf, cmd, len + 1);
    char *tok[32];
    int nt = simple_tokens(buf, tok, 32);
    int i = 0;
    
    while (i < nt) {
        const char *b = base_name(tok[i]);
        if (!strcmp(b, "exec") || !strcmp(b, "env")
            || !strcmp(b, "nohup") || !strcmp(b, "setsid")) {
            i++;
            continue;
        }
        break;
    }
    
    while (i < nt && tok[i][0] == '-') i++;
    while (i < nt && strchr(tok[i], '=')) i++;
    if (i >= nt || !is_shell_name(tok[i])) return 0;
    i++;
    int saw_s = 0;
    for (; i < nt; i++) {
        if (!strcmp(tok[i], "-s")) {
            saw_s = 1;
            continue;
        }
        if (!strcmp(tok[i], "-c") || !strcmp(tok[i], "--command")
            || !strncmp(tok[i], "-c", 2) || !strncmp(tok[i], "--command=", 10)) {
            return 0;
        }
        if (tok[i][0] == '-') continue;
        
        if (saw_s) continue;
        return 0;
    }
    return 1;
}

static int needs_quote(const char *s) {
    if (!s || !*s) return 1;
    for (const char *p = s; *p; p++) {
        unsigned char c = (unsigned char) *p;
        if (!(isalnum(c) || strchr("_-./:=@%+,", c))) return 1;
    }
    return 0;
}


static char *join_argv(int en, char **argv) {
    size_t cap = 8;
    for (int i = 0; i < en; i++) cap += strlen(argv[i]) * 4 + 8;
    char *out = malloc(cap);
    if (!out) return NULL;
    out[0] = 0;
    for (int i = 0; i < en; i++) {
        if (i) strcat(out, " ");
        if (!needs_quote(argv[i])) {
            strcat(out, argv[i]);
        } else {
            strcat(out, "'");
            for (const char *p = argv[i]; *p; p++) {
                if (*p == '\'') {
                    strcat(out, "'\\''");
                } else {
                    size_t l = strlen(out);
                    out[l] = *p;
                    out[l + 1] = 0;
                }
            }
            strcat(out, "'");
        }
    }
    return out;
}


static int write_text_atomic(const char *path, const char *s) {
    char tmp[300];
    if (snprintf(tmp, sizeof(tmp), "%s.tmp", path) >= (int) sizeof(tmp)) return -1;
    if (write_text(tmp, s) != 0) {
        unlink(tmp);
        return -1;
    }
    if (rename(tmp, path) != 0) {
        unlink(tmp);
        return -1;
    }
    return 0;
}


static void strip_ansi(char *s) {
    char *r = s;
    char *w = s;
    while (*r) {
        unsigned char c = (unsigned char) *r;
        if (c == 0x1b) {
            r++;
            if (*r == '[') {
                r++;
                while (*r && !(*r >= '@' && *r <= '~')) r++;
                if (*r) r++;
            } else if (*r == ']') {
                r++;
                while (*r && *r != '\a') r++;
                if (*r) r++;
            } else if (*r) {
                r++;
            }
        } else {
            *w++ = *r++;
        }
    }
    *w = 0;
}

static int interactive_loop(void) {
    char self[256];
    ssize_t sl = readlink("/proc/self/exe", self, sizeof(self) - 1);
    if (sl <= 0) return 1;
    self[sl] = 0;
    
    shell_register();
    

    setenv("YL_NESTED", "1", 1);
    setenv("YL_SHELL_CHILD", "1", 1);
    char line[4096];
    size_t len = 0;
    int last = 0;
    fputs("# ", stdout);
    fflush(stdout);
    for (;;) {
        char ch;
        ssize_t r = read(0, &ch, 1);
        if (r <= 0) break;
        if (ch == '\n' || len >= sizeof(line) - 1) {
            line[len] = 0;
            len = 0;
            strip_ansi(line);
            char *p = line;
            while (*p == ' ' || *p == '\t' || *p == '\r') p++;
            size_t n = strlen(p);
            while (n > 0 && (p[n - 1] == ' ' || p[n - 1] == '\t' || p[n - 1] == '\r')) p[--n] = 0;
            if (!*p || *p == '#') {
                fputs("# ", stdout);
                fflush(stdout);
                continue;
            }
            if (!strcmp(p, "exit") || !strcmp(p, "logout")) break;
            pid_t pid = fork();
            if (pid == 0) {
                

                int nul = open("/dev/null", O_RDONLY);
                if (nul >= 0) {
                    dup2(nul, STDIN_FILENO);
                    close(nul);
                }
                char *args[] = {self, "-c", p, NULL};
                execv(self, args);
                _exit(127);
            }
            if (pid > 0) {
                int st = 0;
                waitpid(pid, &st, 0);
                if (WIFEXITED(st)) last = WEXITSTATUS(st);
            }
            fputs("# ", stdout);
            fflush(stdout);
            continue;
        }
        line[len++] = ch;
    }
    shell_unregister();
    return last;
}
static void die(const char *msg) {
    fprintf(stderr, "%s\n", msg);
    _exit(1);
}

int main(int argc, char **argv) {
    umask(077);
    

    if (argc > 1 && !strcmp(argv[1], "--gate-check")) {
        printf("YLSU4 ylsu ""%s""\n", "gate-v2");
        return 0;
    }
    if (argc > 1 && !strcmp(argv[1], "--version")) {
        printf("YLSU4 ylsu gate-v2\n");
        return 0;
    }
    const char *bn = strrchr(argv[0], '/');
    bn = bn ? bn + 1 : argv[0];
    int mgr_tool = (!strcmp(bn, "magisk") || !strcmp(bn, "ksud"));
    

    if (getenv("YL_SHELL_CHILD")) mgr_tool = 0;

    if (mgr_tool) {
        


        if (is_manager_uid(getuid()) || has_manager_ancestor() ||
            (getuid() == 0 && !has_app_ancestor())) exec_manager_direct(argc, argv);
        

        if (argc > 1 && !strcmp(argv[1], "su")) {
            argv++;
            argc--;
        } else {
            die("游龙安全护盾：管理器命令已被拦截至审批（未执行）");
        }
    }
    

    if (!mgr_tool && argc > 1 &&
        (!strcmp(argv[1], "-v") || !strcmp(argv[1], "--version") ||
         !strcmp(argv[1], "-V"))) {
        printf("MAGISK\n");
        return 0;
    }
    




    
    if (access(QDIR, W_OK | X_OK) != 0) {
        degraded_note("queue_not_writable");
        die("游龙安全护盾：root 队列不可用，命令未执行（请打开 App 修复防护）");
    }
    

    if (!broker_alive()) {
        degraded_note("broker_missing_at_start");
    }

    int shell_mode = 1;
    const char *cmd = NULL;
    char **eargv = calloc((size_t) argc + 2, sizeof(char *));
    int en = 0;
    if (!eargv) die("ylsu: out of memory");

    for (int i = 1; i < argc; i++) {
        const char *a = argv[i];
        if (!cmd && en == 0 && !strcmp(a, "-c")) {
            if (i + 1 < argc) cmd = argv[++i];
            else die("su: option requires an argument -- c");
        } else if (!cmd && en == 0 && !strncmp(a, "-c", 2) && a[2]) {
            cmd = a + 2;
        } else if (!cmd && en == 0 && !strcmp(a, "--command")) {
            if (i + 1 < argc) cmd = argv[++i];
            else die("su: option requires an argument -- command");
        } else if (!cmd && en == 0 && !strncmp(a, "--command=", 10)) {
            cmd = a + 10;
        } else if (!cmd && en == 0 &&
                   (!strcmp(a, "-s") || !strcmp(a, "--shell") ||
                    !strcmp(a, "-u") || !strcmp(a, "--user") ||
                    !strcmp(a, "-g") || !strcmp(a, "--group") ||
                    !strcmp(a, "-G") || !strcmp(a, "--supplementary-groups") ||
                    !strcmp(a, "-t") || !strcmp(a, "--target-uid") ||
                    !strcmp(a, "--context"))) {
            if (i + 1 < argc) i++;
        } else if (!cmd && en == 0 && !strcmp(a, "--")) {
            shell_mode = 0;
            for (i++; i < argc; i++) eargv[en++] = argv[i];
        } else if (!cmd && en == 0 && a[0] == '-' && a[1]) {
            
        } else if (!cmd && en == 0 &&
                   (!strcmp(a, "0") || !strcmp(a, "root") ||
                    !strcmp(a, "shell") || !strcmp(a, "system"))) {
            
        } else if (!cmd && en == 0 && isdigit((unsigned char) a[0])) {
            
        } else if (!cmd) {
            shell_mode = 0;
            for (; i < argc; i++) eargv[en++] = argv[i];
        }
    }

    if (!shell_mode && en == 0) die("su: missing command");
    if (shell_mode && cmd && !*cmd) die("su: empty command");

    int nested = getenv("YL_NESTED") != NULL;
    int want_shell = (shell_mode && !cmd);
    if (!want_shell && shell_mode && cmd && !nested && is_shell_only(cmd)) {
        

        want_shell = 1;
    }
    if (want_shell) cmd = "__YL_ROOT_SHELL__";
    if (cmd && strlen(cmd) > MAX_CMD) die("su: command too long");

    char *disp = NULL;
    if (!shell_mode) {
        disp = join_argv(en, eargv);
        if (!disp) die("ylsu: out of memory");
        if (strlen(disp) > MAX_CMD) die("su: command too long");
    }
    

    if (!shell_mode && en > 0 && !nested && is_shell_only(disp)) {
        want_shell = 1;
        shell_mode = 1;
        cmd = "__YL_ROOT_SHELL__";
        free(disp);
        disp = NULL;
    }

    char id[128];
    mkid(id, sizeof(id));
    char path[256];
    char *b64 = NULL;
    size_t b64cap = 0;

    

    if (!want_shell) {
        char *sin = malloc(MAX_STDIN);
        if (sin) {
            int sn = read_stdin(sin, MAX_STDIN);
            if (sn > 0) {
                snprintf(path, sizeof(path), QDIR "/%s.stdin", id);
                int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
                if (fd >= 0) {
                    write_all(fd, sin, (size_t) sn);
                    close(fd);
                }
            }
            free(sin);
        }
    }

    

    {
        snprintf(path, sizeof(path), QDIR "/%s.pid", id);
        char pidbuf[32];
        int pn = snprintf(pidbuf, sizeof(pidbuf), "%d", (int) getpid());
        int pfd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
        if (pfd >= 0) {
            write_all(pfd, pidbuf, (size_t) pn);
            close(pfd);
        }
    }

    

    int ok = 0;
    snprintf(path, sizeof(path), QDIR "/%s.mode", id);
    if (shell_mode) {
        ok = (write_text(path, "shell") == 0);
    } else {
        ok = (write_text(path, "exec") == 0);
        if (ok) {
            snprintf(path, sizeof(path), QDIR "/%s.argv", id);
            int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
            if (fd < 0) {
                ok = 0;
            } else {
                for (int i = 0; i < en; i++) {
                    size_t n = strlen(eargv[i]);
                    char *b = malloc(n * 4 / 3 + 8);
                    if (!b) {
                        ok = 0;
                        break;
                    }
                    b64enc((const unsigned char *) eargv[i], n, b);
                    if (write_all(fd, b, strlen(b)) < 0
                        || write_all(fd, "\n", 1) < 0) {
                        ok = 0;
                    }
                    free(b);
                    if (!ok) break;
                }
                close(fd);
            }
        }
    }
    if (ok) {
        const char *reqcmd = shell_mode ? cmd : disp;
        b64cap = strlen(reqcmd) * 4 / 3 + 8;
        b64 = malloc(b64cap);
        if (!b64) die("ylsu: out of memory");
        b64enc((const unsigned char *) reqcmd, strlen(reqcmd), b64);
        snprintf(path, sizeof(path), QDIR "/%s.req", id);
        if (write_text_atomic(path, b64) != 0) ok = 0;
        free(b64);
        b64 = NULL;
    }
    if (disp) {
        free(disp);
        disp = NULL;
    }
    if (!ok) {
        cleanup(id);
        die("游龙安全护盾：root 队列不可写，命令未执行");
    }

    char resp[8192];
    long deadline = now_ms() + WAIT_MS;
    int got = 0;
    while (now_ms() < deadline) {
        snprintf(path, sizeof(path), QDIR "/%s.resp", id);
        if (access(path, R_OK) == 0) {
            if (read_file(path, resp, sizeof(resp)) >= 0) got = 1;
            break;
        }
        

        struct timespec ts = {0, 100 * 1000 * 1000};
        nanosleep(&ts, NULL);
    }
    if (!got) {
        cleanup(id);
        

        snprintf(path, sizeof(path), QDIR "/%s.cancel", id);
        write_text(path, "1");
        if (!broker_alive()) {
            
            degraded_note("broker_gone_at_timeout");
            die("游龙安全护盾：root 代理未就绪，命令未执行（防护正在自愈，请稍后重试）");
        }
        die("游龙安全护盾：确认超时（没有人点允许），命令未执行");
    }

    


    if (!strncmp(resp, "ASK ", 4)) {
        unsigned char askmsg[4096];
        size_t an = b64dec(resp + 4, askmsg, sizeof(askmsg) - 1);
        askmsg[an] = 0;
        if (an > 0) fprintf(stderr, "%s", (char *) askmsg);
        fflush(stderr);
        char ansline[64];
        


        FILE *tin = fopen("/dev/tty", "r");
        if (!tin) tin = stdin;
        if (!fgets(ansline, sizeof(ansline), tin)) ansline[0] = 0;
        if (tin != stdin) fclose(tin);
        snprintf(path, sizeof(path), QDIR "/%s.ans", id);
        write_text_atomic(path, (ansline[0] == 'y' || ansline[0] == 'Y') ? "y" : "n");
        
        deadline = now_ms() + WAIT_MS;
        got = 0;
        while (now_ms() < deadline) {
            snprintf(path, sizeof(path), QDIR "/%s.resp", id);
            if (access(path, R_OK) == 0) {
                if (read_file(path, resp, sizeof(resp)) >= 0
                    && strncmp(resp, "ASK ", 4) != 0) {
                    got = 1;
                    break;
                }
            }
            struct timespec ts2 = {0, 100 * 1000 * 1000};
            nanosleep(&ts2, NULL);
        }
        if (!got) {
            cleanup(id);
            die("游龙安全护盾：确认超时，命令未执行");
        }
    }

    if (want_shell && !strncmp(resp, "OK", 2)) {
        cleanup(id);
        
        
        return interactive_loop();
    }

    int rc = 1;
    if (!strncmp(resp, "DENY ", 5)) {
        unsigned char msg[4096];
        size_t n = b64dec(resp + 5, msg, sizeof(msg) - 1);
        msg[n] = 0;
        cleanup(id);
        if (n == 0) die("游龙安全护盾：已阻止此威胁（未执行）");
        fprintf(stderr, "%s\n", (char *) msg);
        return 1;
    }
    if (sscanf(resp, "OK %d", &rc) != 1) rc = 1;

    char *buf = malloc(MAX_OUT + 1);
    if (buf) {
        snprintf(path, sizeof(path), QDIR "/%s.out", id);
        long n = read_file(path, buf, MAX_OUT);
        if (n > 0) write_all(1, buf, (size_t) n);
        snprintf(path, sizeof(path), QDIR "/%s.err", id);
        n = read_file(path, buf, MAX_OUT);
        if (n > 0) write_all(2, buf, (size_t) n);
        free(buf);
    }
    cleanup(id);
    if (rc < 0) rc = 1;
    return rc & 0xFF;
}

