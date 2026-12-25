// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class WhitelistAuditRegressionTest {
    private static String read(String relative) throws Exception {
        File f = new File(relative);
        if (!f.isFile()) f = new File("../" + relative);
        if (!f.isFile()) f = new File("app/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static int count(String source, String needle) {
        int n = 0, i = 0;
        while ((i = source.indexOf(needle, i)) >= 0) { n++; i += needle.length(); }
        return n;
    }

    @Test
    public void inflightContentScanAndPersistedMatchesCannotRetainWhitelistedPackage() throws Exception {
        String auto = read("app/src/main/java/com/youlong/hd/VirusAutoScanner.java");
        assertTrue("both periodic and single-package workers must recheck whitelist before recording a hit",
                count(auto, "if (isWhitelisted(app, hit.pkg)) return;") == 1
                        && count(auto, "if (isWhitelisted(app, pkg)) return;") >= 1);
        assertTrue("periodic refresh must dismiss an old locker alert containing newly whitelisted app",
                auto.contains("PhoenixCommandGuardOverlay.dismissLockerBlockedContainingWhitelist(ctx)"));
        String db = read("app/src/main/java/com/youlong/hd/VirusContentDb.java");
        assertTrue(db.contains("public static void pruneWhitelisted(Context ctx)"));
        assertTrue(db.contains("if (VirusAutoScanner.isWhitelisted(ctx, name)) {"));
        assertTrue(db.contains("if (VirusAutoScanner.isWhitelisted(ctx, pkg)) return false;"));
        assertTrue(db.contains("if (VirusAutoScanner.isWhitelisted(ctx, p)) continue;"));
        assertTrue("saving whitelist must prune old matched records",
                read("app/src/main/java/com/youlong/hd/WhitelistActivity.java").contains("VirusContentDb.pruneWhitelisted(context)"));
        assertTrue("stale manual-scan card must not uninstall a newly whitelisted package",
                read("app/src/main/java/com/youlong/hd/MainActivity.java").contains(
                        "if (VirusAutoScanner.isWhitelisted(MainActivity.this, target)) {"));
    }

    @Test
    public void virusPopupsCallbacksAndDailyForceStopRecheckWhitelistLive() throws Exception {
        String s = read("app/src/main/java/com/youlong/hd/ProtectService.java");
        assertTrue(s.contains("private List<String> filterVirusAllowedTargets(List<String> pkgs)"));
        int noSh = s.indexOf("private void showVirusNoShizukuConfirm(");
        int button = s.indexOf("runSystemUninstall(stillAllowed)", noSh);
        assertTrue("no-Shizuku continue button must filter targets again", button > noSh);
        int runSys = s.indexOf("private void runSystemUninstall(");
        assertTrue(s.substring(runSys, runSys + 800).contains("VirusAutoScanner.isWhitelisted(ProtectService.this, p)"));
        assertTrue("done overlay and fallback must filter ok/failed lists",
                count(s, "List<String> okAllowed = filterVirusAllowedTargets(ok);") == 2);
        assertTrue("existing virus window must be tracked and dismissed on whitelist change",
                s.contains("dismissWhitelistedVirusPopupIfNeeded()") && s.contains("virusPopupPkgs"));
        int loop = s.indexOf("private void startUninstallForceStopLoop(");
        int loopEnd = s.indexOf("\n    private ", loop + 10);
        String loopBody = s.substring(loop, loopEnd > loop ? loopEnd : s.length());
        assertFalse("daily uninstall must not sweep every third-party app", loopBody.contains("pm list packages -3"));
        assertTrue("loop must skip targets added to synced whitelist while running",
                loopBody.contains("grep -Fxq") && loopBody.contains("command_whitelist.txt 2>/dev/null && continue"));
        int freeze = s.indexOf("private void freezeSuspectApp(");
        assertTrue(s.substring(freeze, freeze + 180).contains("isProtectedFinalPkg(pkg)"));
    }

    @Test
    public void protectedPredicateRestoresWhitelistForExtremeAndFinalModes() throws Exception {
        String s = read("app/src/main/java/com/youlong/hd/ProtectService.java");
        int p = s.indexOf("private boolean isProtectedFinalPkg(");
        int end = s.indexOf("\n    }", p);
        String body = s.substring(p, end);
        assertTrue(body.contains("VirusAutoScanner.isWhitelisted(this, name)"));
        assertTrue(body.contains("isWhitelisted(name)"));
    }

    @Test
    public void embeddedStellarPolicyHasNoWhitelistedYulongException() throws Exception {
        String policy = read("embedded/server/src/main/kotlin/roro/stellar/server/service/process/policy/PolicyEngine.kt");
        assertFalse(policy.contains("命中 youlong 关键字，指令白名单不放行"));
        assertFalse(policy.contains("val hasYulong"));
        assertTrue(policy.contains("analysis = \"该应用在指令拦截白名单中，所有命令免拦截、免确认放行。\""));
        String ic = read("embedded/server/src/main/kotlin/roro/stellar/server/service/process/CommandInterceptor.kt");
        assertTrue(ic.indexOf("if (CommandWhitelist.contains(callerPackage))") > 0);
        assertTrue(ic.indexOf("if (CommandWhitelist.contains(callerPackage))") < ic.indexOf("val lower = flat.lowercase()"));
        assertFalse(ic.contains("白名单应用免审放行"));
        String sf = read("embedded/server/src/main/kotlin/roro/stellar/server/service/process/policy/ScriptFileInspector.kt");
        assertFalse(sf.contains("脚本文件包含 youlong"));
        assertTrue(sf.contains("if (whitelisted) return Inspection.Text(file, \"\")"));
        String pm = read("embedded/server/src/main/kotlin/roro/stellar/server/service/process/ProcessManager.kt");
        assertTrue(pm.contains("if (commandWhitelisted) return  // 指令白名单应用不审查脚本"));
        String sh = read("embedded/server/src/main/kotlin/roro/stellar/server/shizuku/ShizukuServiceIntercept.kt");
        assertFalse(sh.contains("DENY_SHIZUKU_YOULONG"));
        assertFalse(sh.contains("touchesYoulong"));
        assertTrue(sh.contains("if (dangerousTarget && !callingWhitelisted)"));
        assertTrue(sh.contains("callback.getPackagesForUid(callingUid)") && sh.contains("packages?.size == 1 && CommandWhitelist.contains(pkg)"));
    }

    @Test
    public void nativeHookHasNoKeywordDenyAndReadsFullWhitelist() throws Exception {
        String c = read("tools/exec_hook/yl_exec_hook.c");
        assertFalse(c.contains("DENY_YOULONG_WL"));
        assertFalse(c.contains("contains_youlong_kw"));
        assertFalse(c.contains("contains_ci"));
        assertTrue(c.contains("static char g_wl_buf[262144];"));
        assertTrue(c.contains("while (total < sizeof(g_wl_buf) - 1)"));
        assertTrue(c.contains("audit_dedup(\"ALLOW_WHITELIST_KILL\", comm);"));
        assertTrue(c.contains("if (whitelist_active()) {\n            audit_dedup(\"ALLOW_WHITELIST_WRITE\", path);"));
    }

    @Test
    public void hostSecondaryChannelsCloseSpoofingAndRemainingBypasses() throws Exception {
        String binder = read("app/src/main/java/com/youlong/hd/PhoenixBinderGuard.java");
        assertTrue(binder.contains("String wlPkg = (clientPkg != null && !clientPkg.isEmpty()) ? clientPkg : null;"));
        assertFalse(binder.contains("? clientPkg : virusCaller"));
        String probe = read("app/src/main/java/com/youlong/hd/PhoenixProbeService.java");
        assertTrue(probe.contains("Set<Integer> sharedUids = new HashSet<>();"));
        assertTrue(probe.contains("map.remove(id);") && probe.contains("sharedUids.add(id);"));
        String fake = read("app/src/main/java/com/youlong/hd/FakeRootBroker.java");
        assertTrue(fake.contains("if (pkg != null && VirusAutoScanner.isWhitelisted(c, pkg))"));
        assertTrue(fake.contains("ALLOW_NO_ROOT_FAIL"));
        String noRoot = read("app/src/main/java/com/youlong/hd/noroot/NoRootGuard.java");
        assertTrue(noRoot.contains("ownerPackageOfPath(p)") && noRoot.contains("VirusAutoScanner.isWhitelisted(c, owner)"));
        String watch = read("app/src/main/java/com/youlong/hd/ShizukuProcessWatcher.java");
        assertTrue(watch.contains("serverOwnerPackage(p[3])") && watch.contains("VirusAutoScanner.isWhitelisted(context, owner)"));
        assertTrue(watch.contains("echo \\\"$c|$s|$n|$sc\\\""));
    }
}
