// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;


public class SelfDefenseGuardTest {

    private static String script() throws Exception {
        File f = new File("src/main/res/raw/self_defense_script");
        if (!f.isFile()) f = new File("app/src/main/res/raw/self_defense_script");
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static String selfDefenseSource() throws Exception {
        File f = new File("src/main/java/com/youlong/hd/SelfDefense.java");
        if (!f.isFile()) f = new File("app/src/main/java/com/youlong/hd/SelfDefense.java");
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static String probeSource() throws Exception {
        File f = new File("src/main/java/com/youlong/hd/PhoenixProbeService.java");
        if (!f.isFile()) f = new File("app/src/main/java/com/youlong/hd/PhoenixProbeService.java");
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void scriptUsesOnlyNeutralGuardPathsAndCleanEnvironment() throws Exception {
        String s = script();
        assertFalse("script must be LF-only for /system/bin/sh", s.contains("\r"));
        assertTrue(s.startsWith("#!/system/bin/sh\n"));
        assertTrue(s.contains("ND=/data/local/tmp/.sysd"));
        assertTrue(s.contains("SELF=\"$ND/gd\""));
        assertTrue(s.contains("SELF=\"$ND/gk\""));
        assertTrue("spawned guards must drop package-identifying variables",
                s.contains("setsid env -u CLASSPATH -u YL_SERVER_NAME"));
        assertFalse("guards must keep BOOTCLASSPATH so libstellar can start sysd", s.contains("env -i"));
        assertFalse("guards must never obey the forgeable external stop marker", s.contains("stellar_user_stopped"));
        assertFalse("sample shell must not be able to make guards self-exit", s.contains("user stopped; guard exit"));
        assertFalse("manual stop must never be auto-cleared by the guard", s.contains("cleared stale stop flag"));
        assertFalse("version restarts belong to the App layer only", s.contains("version mismatch"));
        assertFalse("must not guard the old non-neutral server", s.contains("youlong_server"));
        assertFalse("must not manage another app's stellar_server process", s.contains("pidof stellar_server"));
        assertFalse("old external watchdog path must not come back", s.contains("self_defense.sh"));
        assertFalse("old neutral name is already in the sample kill list", s.contains("sysguard"));
        assertTrue("must actively counter hit lockers before restart", s.contains("repel"));
        assertTrue(s.contains("locker_pkgs.txt"));
        assertFalse("stale app heartbeat must never kill/restart a healthy sysd",
                s.contains("restart privileged service to re-bind"));
        assertTrue("peer liveness must use pid files, not /proc cmdline scans", s.contains("role_alive"));
        assertTrue("sysd liveness must use its own PID marker", s.contains("get_sysd_pid"));
        assertTrue(s.contains("STALE_APP"));
        assertTrue("App-visible lease must carry the guard PID", s.contains("echo $$ >\"$EXT_HB\""));
        assertTrue("heartbeat must keep old first-line t= compatibility",
                s.contains("{ read -r HBTS; read -r HBPID; }"));
        assertTrue("healthy guards must sleep 5s", s.contains("sleep 5"));
        assertTrue("degraded guards must slow down to 3s", s.contains("sleep 3"));
        assertFalse("guards must never auto-open the manager UI", s.contains(".youlong.MainActivity"));
        assertFalse("no LAST_UI fallback state", s.contains("LAST_UI"));
        assertTrue("failed sysd starts must back off exponentially", s.contains("START_GAP"));
        assertTrue("guard must prefer the current APK's native libstellar.so",
                s.contains("run_lib=\"$cand\"") && s.contains("/lib/$abi/libstellar.so"));
        assertTrue("heavy revive commands only when app process is gone",
                s.contains("app_now=$(pidof") && s.contains("if [ -z \"$app_now\" ]"));
        assertFalse("hot loop must not run ps|awk every tick", s.contains("ps -A -o PID,ARGS"));
        assertTrue(s.contains(".ga.pid"));
        assertTrue(s.contains(".gb.pid"));
        assertFalse("no transient-child cmdline reads that can hang on vivo", s.contains("list_guard_pids"));
        assertFalse(s.contains("is_our_proc"));
    }

    @Test
    public void deployCommandIsIdempotentAndCleansLegacyWatchers() {
        String c = SelfDefense.buildGuardDeployCommand("/storage/emulated/0/Android/data/com.youlong.hd/files/g.stage", "0123abcd");
        assertFalse(c.contains("\n"));
        assertTrue(c.contains("A=\"$ND/gd\"; B=\"$ND/gk\""));
        assertTrue(c.contains("WANT='0123abcd'"));
        assertTrue(c.contains("gd.sha"));
        assertTrue(c.contains("self_defense[.]sh"));
        assertTrue(c.contains("youlong_phoenix_wd"));
        assertTrue(c.contains("/data/local/tmp/[.]sysd/wd"));
        assertTrue(c.contains("/system/bin/setsid env -u CLASSPATH -u YL_SERVER_NAME"));
        assertTrue(c.contains("/system/bin/sh \"$A\" A"));
        assertTrue(c.contains("/system/bin/sh \"$B\" B"));
        assertTrue(c.contains(".ga.pid"));
        assertTrue(c.contains(".gb.pid"));
        assertTrue("cleanup must kill guard process groups and orphan tr", c.contains("kill -9 -\"$p\""));
        assertFalse(c.contains("youlong_server"));
    }

    @Test
    public void userStopCleanupNeverOverridesReactivation() throws Exception {
        String j = selfDefenseSource();
        assertFalse("last_launch_method must not participate in stop-state clearing",
                j.contains("isReactivationInProgress"));
        assertFalse("time-based auto-clear can erase an explicit stop", j.contains("60_000L"));
        assertTrue("user stop must be app-private and authenticated", j.contains("markAuthorizedUserStop"));
        assertTrue(j.contains("user_stop_auth"));
        assertTrue("reactivation must clear private stop before launching sysd",
                j.contains("markAuthorizedReactivation")
                        && probeSource().contains("markAuthorizedReactivation(this)"));
        assertFalse("cleanup must never blindly kill whichever sysd PID exists one second later",
                j.contains("P=$(pidof sysd"));
        String settings = managerSource("StellarSettings.kt");
        assertTrue("manager owns explicit stop-state clear", settings.contains("fun clearUserStop(context: Context)"));
        assertTrue("manager exposes unified stop-state query", settings.contains("fun isUserStopped(context: Context)"));
        assertTrue("opening activation screen is an explicit reactivation",
                managerSource("ui/features/manager/StarterScreen.kt").contains("StellarSettings.clearUserStop(context)"));
        assertTrue("background ADB recovery must refuse a stopped service before and after waiting",
                count(managerSource("startup/worker/AdbStartWorker.kt"),
                        "StellarSettings.isUserStopped(applicationContext)") >= 2);
        assertTrue("automatic receiver recovery must refuse a stopped service",
                managerSource("receiver/StellarReceiver.kt").contains("StellarSettings.isUserStopped(context)"));
        assertTrue("self-starter service must refuse a stopped service before and after discovery",
                count(managerSource("startup/service/SelfStarterService.kt"),
                        "StellarSettings.isUserStopped(this)") >= 2);
        String health = source("src/main/java/com/youlong/hd/StellarHealth.java");
        assertTrue("health recovery must respect the unified stop state",
                health.contains("SelfDefense.isUserStopped(context)"));
        String restart = source("src/main/java/com/youlong/hd/ServerRestartManager.java");
        assertTrue("version restart must respect the unified stop state before waiting and before killing",
                count(restart, "SelfDefense.isUserStopped(context)") >= 2);
        String protect = source("src/main/java/com/youlong/hd/ProtectService.java");
        assertFalse("ProtectService must not auto-expire a user stop based on last_launch_method",
                protect.contains("clearStopFlagIfReactivated"));
        assertTrue("keep-alive must use the unified stop state",
                source("src/main/java/com/youlong/hd/KeepAliveReceiver.java").contains("SelfDefense.isUserStopped(ctx)"));
    }

    private static String source(String rel) throws Exception {
        File f = new File(rel);
        if (!f.isFile()) f = new File("app/" + rel);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static String managerSource(String rel) throws Exception {
        String path = "embedded/manager/src/main/kotlin/roro/stellar/manager/" + rel;
        File f = new File("../" + path);
        if (!f.isFile()) f = new File(path);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) n++;
        return n;
    }

    @Test
    public void appSideWatchdogIsHeartbeatDrivenAndThrottled() throws Exception {
        String j = selfDefenseSource();
        assertTrue(j.contains("areGuardHeartbeatsFresh"));
        assertTrue(j.contains(".gd_alive"));
        assertTrue(j.contains(".gb_alive"));
        assertTrue(j.contains("GUARD_HB_STALE_MS"));
        assertTrue(j.contains("DEPLOY_AUDIT_MS"));
        assertTrue(j.contains("DEPLOY_RETRY_MS"));
        assertTrue("App must verify the lease PID in /proc", j.contains("guardPidAlive"));
        assertTrue(j.contains("DEPLOY_RETRY_MS = 750L"));
        assertTrue("fast lease watcher must exist", j.contains("ensureFastWatcher"));
        assertTrue(j.contains("SelfDefenseLeaseWatch"));
        assertTrue(j.contains("sleepMs = 1000L"));
        assertTrue("stopped state must back off to 5s", j.contains("sleepMs = 5000L"));
        assertTrue(j.contains("Thread.sleep(20L)"));
        String p = probeSource();
        assertTrue("heartbeat must put pid on the second line for old-guard compatibility",
                p.contains("\\npid="));
        assertTrue("external STOP_PROBE must require the in-memory UI token", p.contains("UI_STOP_TOKEN"));
        assertTrue(p.contains("拒绝未授权的 STOP_PROBE"));
        assertTrue(j.contains("cachedScriptHash"));
        assertTrue(j.contains("cleanScriptBytes"));
    }

    @Test
    public void concurrentActivationGateIsVisibleToVersionRestart() throws Exception {
        String starter = managerSource("ui/features/manager/StarterScreen.kt");
        String restart = source("src/main/java/com/youlong/hd/ServerRestartManager.java");
        assertTrue("activation timestamp must be written to shield_prefs, the same store ServerRestartManager reads",
                starter.contains("putLong(\"activation_started_at\", now)"));
        assertTrue(restart.contains("getLong(\"activation_started_at\", 0L)"));
        String selfDefense = selfDefenseSource();
        assertTrue("background ADB token must not clear user stop without a fresh explicit activation gate",
                selfDefense.contains("stellar_activation_in_progress")
                        && selfDefense.contains("now - activationStartedAt <= 120_000L"));
        assertTrue("user stop must clear any stale activation gate",
                selfDefense.contains("remove(\"activation_started_at\")"));
    }

    @Test
    public void stopIntentIsCommittedBeforeServerExit() throws Exception {
        String home = managerSource("ui/features/home/HomeScreen.kt");
        String settings = managerSource("StellarSettings.kt");
        String selfDefense = selfDefenseSource();
        String probe = probeSource();
        assertTrue("manager must expose an atomic explicit-stop writer", settings.contains("fun markUserStopped(context: Context)"));
        int commitStop = home.indexOf("StellarSettings.markUserStopped(context)");
        int cancelWork = home.indexOf("AdbStartWorker.cancel(context)", commitStop + 1);
        assertTrue("markUserStopped must exist in the stop confirmation", commitStop >= 0);
        assertTrue("explicit stop must cancel pending automatic work with the same intent",
                cancelWork > commitStop);
        assertFalse("UI thread must not exit the Binder before the guards are cleaned up",
                home.contains("Stellar.exit()"));
        assertTrue("probe must synchronously clean guards while Binder is alive, then exit",
                selfDefense.contains("stopForUserAndExit")
                        && selfDefense.contains("USER_STOPPED")
                        && selfDefense.contains("Stellar.INSTANCE.exit()")
                        && probe.contains("SelfDefense.stopForUserAndExit(this)"));
    }

    @Test
    public void stopLatchIsClearedOnlyByAuthoritativeExplicitActivation() throws Exception {
        String starter = managerSource("ui/features/manager/StarterScreen.kt");
        int startProcess = starter.indexOf("private fun startProcess()");
        int busy = starter.indexOf("setActivationBusy(context, true)", startProcess);
        int success = starter.indexOf("private fun setSuccess()", startProcess);
        int clear = starter.indexOf("StellarSettings.clearUserStop(context)", success);
        assertTrue("startProcess must exist", startProcess >= 0);
        assertTrue("activation start must open the explicit gate", busy > startProcess);
        assertFalse("failed or pending activation must not clear the stop latch",
                starter.substring(startProcess, success).contains("clearUserStop"));
        assertTrue("stop latch clears only when setSuccess is reached", success > busy && clear > success);
        assertTrue("explicit activation gate must suspend unified stop checks until success/failure",
                managerSource("StellarSettings.kt").contains("now - started <= 120_000L")
                        && selfDefenseSource().contains("isExplicitActivationInProgress(app)"));
        String homeVm = managerSource("ui/features/home/HomeViewModel.kt");
        int restart = homeVm.indexOf("fun restartService()");
        int ping = homeVm.indexOf("if (!Stellar.pingBinder()) {", restart);
        int clearInRestart = homeVm.indexOf("StellarSettings.clearUserStop(application)", restart);
        assertTrue("restart without live Binder must not clear the stop latch as a side effect",
                restart >= 0 && ping > restart && clearInRestart > ping);
        assertTrue("restart button must enter the explicit activation flow when Binder is absent",
                homeVm.contains("ManagerActivity.createStarterIntent(")
                        && homeVm.contains("application.startActivity(intent)"));
    }
}
