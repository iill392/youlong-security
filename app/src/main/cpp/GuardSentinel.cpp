// 守护逻辑
#include <jni.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>
#include <signal.h>
#include <fcntl.h>
#include <errno.h>
#include <string.h>


#define SENTINEL_MAIN_DEAD   "sentinel_main_dead"
#define SENTINEL_GUARD_DEAD  "sentinel_guard_dead"


static volatile pid_t s_child_pid = 0;

static volatile pid_t s_target_main_pid = -1;
static volatile pid_t s_target_guard_pid = -1;



static int pid_alive(pid_t pid) {
    if (pid <= 1) return 0;
    if (kill(pid, 0) == 0) return 1;
    return (errno == EPERM) ? 1 : 0;
}



static int reap_dead_child_nohang(void) {
    if (s_child_pid <= 0) return 1;
    int status;
    pid_t r;
    do {
        r = waitpid(s_child_pid, &status, WNOHANG);
    } while (r < 0 && errno == EINTR);
    if (r == s_child_pid || (r < 0 && errno == ECHILD)) {
        s_child_pid = 0;
        s_target_main_pid = -1;
        s_target_guard_pid = -1;
        return 1;
    }
    return 0;
}



static void kill_and_reap_child(void) {
    if (s_child_pid <= 0) return;
    pid_t old = s_child_pid;
    s_child_pid = 0;
    s_target_main_pid = -1;
    s_target_guard_pid = -1;
    kill(old, SIGKILL);
    int status;
    while (waitpid(old, &status, 0) < 0 && errno == EINTR) {
        
    }
}


static void join_path(char* out, size_t outsz, const char* dir, const char* name) {
    size_t i = 0, j = 0;
    if (dir) { while (dir[j] && i < outsz - 1) out[i++] = dir[j++]; }
    if (i > 0 && out[i - 1] != '/' && i < outsz - 1) out[i++] = '/';
    j = 0;
    if (name) { while (name[j] && i < outsz - 1) out[i++] = name[j++]; }
    out[i] = '\0';
}


static void touch_file(const char* path) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd >= 0) { (void)write(fd, "1", 1); close(fd); }
}


static void clear_file(const char* path) {
    (void)unlink(path);
}


JNIEXPORT jint JNICALL gs_startSentinel(JNIEnv* env, jobject thiz,
                                        jint mainPid, jint guardPid, jstring signalDir) {
    (void)thiz;
    const char* dir = (signalDir != NULL) ? env->GetStringUTFChars(signalDir, NULL) : NULL;
    char dirBuf[512];
    dirBuf[0] = '\0';
    if (dir != NULL) {
        strncpy(dirBuf, dir, sizeof(dirBuf) - 1);
        dirBuf[sizeof(dirBuf) - 1] = '\0';
        env->ReleaseStringUTFChars(signalDir, dir);
    }
    char mainPath[1024], guardPath[1024];
    join_path(mainPath, sizeof(mainPath), dirBuf, SENTINEL_MAIN_DEAD);
    join_path(guardPath, sizeof(guardPath), dirBuf, SENTINEL_GUARD_DEAD);

    
    
    if (!reap_dead_child_nohang()
            && s_child_pid > 0
            && (pid_t) mainPid == s_target_main_pid
            && (pid_t) guardPid == s_target_guard_pid) {
        return (jint) s_child_pid;
    }

    
    kill_and_reap_child();

    pid_t pid = fork();
    if (pid < 0) return -1;

    if (pid == 0) {
        
        setsid();
        
        int oomfd = open("/proc/self/oom_score_adj", O_WRONLY);
        if (oomfd >= 0) { (void)write(oomfd, "-1000", 5); close(oomfd); }
        for (;;) {
            int mainAlive = pid_alive((pid_t)mainPid);
            int guardAlive = pid_alive((pid_t)guardPid);
            if (!mainAlive) touch_file(mainPath); else clear_file(mainPath);
            if (!guardAlive) touch_file(guardPath); else clear_file(guardPath);
            
            if (!mainAlive && !guardAlive) break;
            sleep(2);
        }
        _exit(0);
    }

    
    s_child_pid = pid;
    s_target_main_pid = (pid_t) mainPid;
    s_target_guard_pid = (pid_t) guardPid;
    return (jint)pid;
}


JNIEXPORT void JNICALL gs_stopSentinel(JNIEnv* env, jobject thiz) {
    (void)env; (void)thiz;
    kill_and_reap_child();
}

static const JNINativeMethod kSentinelMethods[] = {
    { "nativeStartSentinel", "(IILjava/lang/String;)I", (void*)gs_startSentinel },
    { "nativeStopSentinel",  "()V",                     (void*)gs_stopSentinel },
};


extern "C" int register_guard_sentinel(JNIEnv* env) {
    jclass cls = env->FindClass("com/youlong/hd/GuardNative");
    if (cls == NULL) {
        env->ExceptionClear();
        return -1;
    }
    int rc = env->RegisterNatives(cls, kSentinelMethods,
                                  sizeof(kSentinelMethods) / sizeof(kSentinelMethods[0]));
    env->DeleteLocalRef(cls);
    return rc;
}
