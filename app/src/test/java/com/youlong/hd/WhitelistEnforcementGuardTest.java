// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class WhitelistEnforcementGuardTest {
    private static String read(String relative) throws Exception {
        File f = new File("src/main/java/com/youlong/hd/" + relative);
        if (!f.isFile()) f = new File("app/src/main/java/com/youlong/hd/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static void assertInOrder(String source, String first, String second) {
        int a = source.indexOf(first);
        int b = source.indexOf(second);
        assertTrue("missing first marker: " + first, a >= 0);
        assertTrue("missing second marker: " + second, b >= 0);
        assertTrue("expected before: " + first + " < " + second, a < b);
    }

    @Test
    public void periodicLockerSweepPopupAndRearmAllHonorFreshWhitelist() throws Exception {
        String s = read("VirusAutoScanner.java");
        assertTrue(s.contains("WhitelistPolicy.parseCsv"));
        assertTrue(s.contains("public static boolean isWhitelisted(Context ctx, String pkg)"));
        assertTrue("neutralization itself must refuse a whitelisted package before force-stop",
                s.contains("if (isWhitelisted(ctx, pkg)) return;\n        try {"));
        assertTrue("5 秒 sweep must skip whitelisted entries",
                s.contains("!isWhitelisted(ctx, p)") && s.contains("sweepMatchedLockers"));
        assertTrue("rearm must not re-arm whitelisted lockers",
                s.contains("if (p != null && !p.isEmpty() && !isWhitelisted(ctx, p)) {"));
        assertTrue("foreground trigger must ignore whitelisted packages",
                s.contains("if (isWhitelisted(ctx, pkg)) return;\n            boolean locker"));
        assertTrue("content-hit neutralization must check whitelist first",
                s.contains("private static void requestNeutralize(Context ctx, String pkg) {\n        if (isWhitelisted(ctx, pkg)) return;"));
        assertTrue("forced hijack must check whitelist first",
                s.contains("if (isWhitelisted(ctx, pkg)) return;\n        try {\n            VirusContentDb.onPackageMatched"));
        assertTrue("periodic and scanner skip must use the same effective whitelist",
                s.contains("java.util.Set<String> whitelist = effectiveWhitelist(ctx);")
                        && s.contains("if (isWhitelisted(ctx, pkg)) return true;"));
    }

    @Test
    public void adbShellWhitelistIsUnconditionalAndRunsBeforeActivationOrKeywordReview() throws Exception {
        String s = read("PhoenixProbeService.java");
        int start = s.indexOf("private byte[] executeShell(");
        int end = s.indexOf("\n    private ", start + 10);
        assertTrue(start > 0 && end > start);
        String body = s.substring(start, end);
        int wl = body.indexOf("if (isWhitelistedPeer(peerPkg)) {");
        assertTrue("unconditional whitelist branch missing", wl > 0);
        assertFalse("whitelist must not be conditional on yulong target",
                body.contains("isWhitelistedPeer(peerPkg) &&"));
        int activation = body.indexOf("String activationBody = ownActivationScriptBody");
        assertTrue("whitelist must run before activation-script review", wl < activation);
        String branch = body.substring(wl, body.indexOf("// 2026-12-10", wl));
        assertFalse(branch.contains("commandTouchesYoulong"));
        assertFalse(branch.contains("virus"));
        assertTrue(branch.contains("ALLOW_WHITELIST"));
        assertTrue(branch.contains("StellarUtils.runCommand(command, 120000)"));
        int locker = s.indexOf("private boolean isLockerPeer(String pkg)");
        assertTrue(locker > 0);
        String lockerBody = s.substring(locker, s.indexOf("public static boolean isDangerousCommand", locker));
        assertTrue("whitelisted matched app must not be forced into locker deny path",
                lockerBody.indexOf("if (isWhitelistedPeer(pkg)) return false;") > 0
                        && lockerBody.indexOf("if (isWhitelistedPeer(pkg)) return false;")
                        < lockerBody.indexOf("pkg.equals(lockerTargetPkg)"));
    }

    @Test
    public void binderWhitelistNoLongerHasYulongDenyBranch() throws Exception {
        String s = read("PhoenixBinderGuard.java");
        assertFalse(s.contains("DENY_YOULONG_WL"));
        assertFalse(s.contains("commandTouchesYoulong"));
        assertFalse(s.contains("命令包含游龙关键词，已被拦截"));
        assertInOrder(s, "if (isWhitelistedApp(context, wlPkg)) {", "CommandAudit.isBlacklistedApp");
        int start = s.indexOf("if (isWhitelistedApp(context, wlPkg)) {");
        int end = s.indexOf("if (virusCaller != null", start);
        String branch = s.substring(start, end);
        assertTrue(branch.contains("ALLOW_WHITELIST"));
        assertTrue(branch.contains("StellarUtils.runCommand(command, 30000)"));
    }

    @Test
    public void rootBrokerWhitelistBypassesDeletePolicyAndAllCommandRules() throws Exception {
        String s = read("RootBrokerNotice.java");
        assertFalse(s.contains("commandTouchesYoulong"));
        assertFalse(s.contains("containsYoulongKeyword"));
        assertFalse(s.contains("白名单仅拦截游龙相关删除"));
        assertFalse(s.contains("isWhitelistedApp(ctx, pkg) &&"));
        int del = s.indexOf("private static void handleDelete(");
        int decide = s.indexOf("private static String decide(");
        assertTrue(del > 0 && decide > del);
        String deleteBody = s.substring(del, decide);
        assertInOrder(deleteBody, "if (isWhitelistedApp(ctx, attrPkg)) {", "if (path == null || path.trim().isEmpty())");
        int wl = deleteBody.indexOf("if (isWhitelistedApp(ctx, attrPkg)) {");
        String allow = deleteBody.substring(wl, deleteBody.indexOf("if (path == null", wl));
        assertTrue(allow.contains("\"ALLOW:\" + token"));
        assertTrue(allow.contains("ALLOW_DELETE_WHITELIST"));
        assertFalse("whitelisted delete must not enter DeletePolicy or popup",
                allow.contains("DeletePolicy") || allow.contains("DeleteApprovalOverlay"));

        String decideBody = s.substring(decide);
        assertInOrder(decideBody, "if (isWhitelistedApp(ctx, pkg)) {", "CommandAudit.review(cmd)");
        int dw = decideBody.indexOf("if (isWhitelistedApp(ctx, pkg)) {");
        String dbranch = decideBody.substring(dw, decideBody.indexOf("roro.stellar.server.service.process.policy.ScriptFacts facts", dw));
        assertTrue("all whitelisted command paths must return unconditional ALLOW",
                dbranch.contains("return PhoenixCommandGuard.ALLOW;"));
        assertFalse("no youlong condition may remain in whitelist branch",
                dbranch.contains("youlong") || dbranch.contains("游龙"));
    }

    @Test
    public void legacyRootBrokerReceivesWhitelistUidsAtEnableAndOnEveryChange() throws Exception {
        String proxy = read("RootProxy.java");
        assertTrue("broker bypass set must union known managers with user whitelist UIDs",
                proxy.contains("private static String brokerBypassUids(Context ctx)")
                        && proxy.contains("new String[]{managerUids(ctx), whitelistUids(ctx)}"));
        assertTrue("initial takeover must write the combined whitelist UIDs",
                proxy.contains("String mu = brokerBypassUids(ctx);"));
        int sync = proxy.indexOf("public static boolean syncWhitelistToBroker(Context ctx)");
        assertTrue(sync > 0);
        String syncBody = proxy.substring(sync, proxy.indexOf("\n    /**", sync + 10));
        assertTrue("takeover-active check must cover boot-start before prefs flag is written",
                syncBody.contains("if (!isTakeoverActive(ctx)) return false;"));
        assertTrue("known managers and user whitelist UIDs are unioned", syncBody.contains("brokerBypassUids(ctx)"));
        assertTrue(syncBody.contains("STATE_DIR + \"/manager_uid\""));
        assertTrue(syncBody.contains("ADB_DIR + \"/manager_uid\""));
        assertFalse("empty whitelist must still overwrite stale UID file", syncBody.contains("if (ids.isEmpty()) return false;"));
        assertTrue("shared UID packages must not be granted broker bypass",
                proxy.contains("owners.length == 1 && t.equals(owners[0])"));
        String wl = read("WhitelistActivity.java");
        int syncCall = wl.indexOf("RootProxy.syncWhitelistToBroker(context);");
        assertTrue("saving whitelist must immediately refresh root broker bypass UIDs", syncCall > 0);
        assertTrue("whitelist save still syncs Stellar command whitelist",
                wl.contains("StellarUtils.writeCommandWhitelist(content)"));
    }

    @Test
    public void automaticVirusDatabaseCycleSkipsWhitelistedAppsBeforeMatching() throws Exception {
        String s = read("ProtectService.java");
        int scan = s.indexOf("private void virusScanOnce()");
        int build = s.indexOf("private java.util.List<String[]> buildVirusScanAppList()", scan);
        assertTrue(scan > 0 && build > scan);
        String scanBody = s.substring(scan, build);
        assertInOrder(scanBody, "if (VirusAutoScanner.isWhitelisted(this, pkg)) {", "if (db.isCertain(pkg, label))");
        int skipAt = scanBody.indexOf("if (VirusAutoScanner.isWhitelisted(this, pkg)) {");
        String skipBlock = scanBody.substring(skipAt, scanBody.indexOf("if (isProtectedFinalPkg(pkg))", skipAt));
        assertTrue("whitelisted packages must not be matched and stale pending/handled state is cleared",
                skipBlock.contains("virusAutoPending.remove(pkg)")
                        && skipBlock.contains("virusHandledPkgs.remove(pkg)")
                        && skipBlock.contains("continue;"));

        int rebuild = s.indexOf("private void requestVirusAppListRebuild()", build);
        assertTrue(rebuild > build);
        String buildBody = s.substring(build, rebuild);
        assertInOrder(buildBody, "if (VirusAutoScanner.isWhitelisted(this, ai.packageName)) continue;",
                "out.add(new String[]{ai.packageName, label});");
        assertFalse("whitelisted packages must not even enter the automatic scan list",
                buildBody.indexOf("VirusAutoScanner.isWhitelisted") > buildBody.indexOf("out.add("));
    }

    @Test
    public void uninstallQueueAndAllVirusPopupsFilterWhitelistAgain() throws Exception {
        String s = read("ProtectService.java");
        int uninstall = s.indexOf("private void startVirusUninstall(");
        int showNo = s.indexOf("private void showVirusNoShizukuConfirm(", uninstall);
        String uninstallBody = s.substring(uninstall, showNo);
        assertInOrder(uninstallBody, "if (VirusAutoScanner.isWhitelisted(this, p)) {",
                "virusHandledPkgs.add(p);");
        assertInOrder(uninstallBody, "if (VirusAutoScanner.isWhitelisted(this, p)) {", "targets.add(p);");

        for (String marker : new String[]{
                "private void showVirusCertainConfirm(final List<String> certain,",
                "private void showVirusAskOverlay(final java.util.List<String[]> suspect)",
                "private void showVirusAskFallback(final java.util.List<String[]> suspect)"
        }) {
            int start = s.indexOf(marker);
            assertTrue("popup method missing: " + marker, start > 0);
            String tail = s.substring(start, Math.min(s.length(), start + 900));
            int wl = tail.indexOf("VirusAutoScanner.isWhitelisted(this,");
            assertTrue("popup must filter whitelist before display: " + marker, wl > 0);
            assertFalse("popup must return when filtered list is empty: " + marker,
                    !tail.contains("if (allowed.isEmpty()) return;"));
        }
    }

    @Test
    public void manualVirusScannerAlsoOmitsWhitelistedPackagesFromScan() throws Exception {
        String s = read("VirusScanner.java");
        int scan = s.indexOf("public static String scan(Context ctx)");
        int content = s.indexOf("final boolean contentReady = false", scan);
        assertTrue(scan > 0 && content > scan);
        String body = s.substring(scan, content);
        assertInOrder(body, "if (VirusAutoScanner.isWhitelisted(ctx, e.pkg)) continue;", "scanned++;");
        assertInOrder(body, "if (VirusAutoScanner.isWhitelisted(ctx, e.pkg)) continue;", "db.isCertain(e.pkg, label)");
        int collect = s.indexOf("private static Map<String, AppEntry> collectInstalledApps(");
        int toJson = s.indexOf("private static JSONArray toJson(", collect);
        String collector = s.substring(collect, toJson);
        assertTrue("both installed-app and launcher sources must skip whitelist",
                collector.split(java.util.regex.Pattern.quote("VirusAutoScanner.isWhitelisted(ctx,"), -1).length - 1 >= 2);
    }
}
