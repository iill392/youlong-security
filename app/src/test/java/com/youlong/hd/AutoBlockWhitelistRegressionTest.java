// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class AutoBlockWhitelistRegressionTest {
    private static String read(String relative) throws Exception {
        File f = new File("src/main/java/com/youlong/hd/" + relative);
        if (!f.isFile()) f = new File("app/src/main/java/com/youlong/hd/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static String between(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        assertTrue("missing start marker: " + startMarker, start >= 0);
        int end = source.indexOf(endMarker, start + startMarker.length());
        assertTrue("missing end marker: " + endMarker, end > start);
        return source.substring(start, end);
    }

    @Test
    public void warnPopupRefusesWhitelistedPackageBeforeOverlayHistoryOrNotification() throws Exception {
        String s = read("ProtectService.java");
        String prefix = between(s, "private void warnPopup(", "lastWarnPkg = pkg;");
        int wl = prefix.indexOf("VirusAutoScanner.isWhitelisted(this, pkg)");
        assertTrue("warnPopup must check the live whitelist first", wl >= 0);
        assertTrue("whitelisted package must return before lastWarn/overlay/history",
                prefix.indexOf("return;", wl) > wl);
    }

    @Test
    public void everyBlacklistTriggerSkipsWhitelistedAppFresh() throws Exception {
        String s = read("ProtectService.java");
        String fg = between(s, "AdSkipService.setForegroundChangeListener", "// ===== 新包安装检测 =====");
        int fgWl = fg.indexOf("VirusAutoScanner.isWhitelisted(this, fgPkg)");
        assertTrue("foreground callback must skip whitelisted packages",
                fgWl > 0 && fgWl < fg.indexOf("blacklistCache.contains(fgPkg)"));

        String install = between(s, "pkgRcvr = new BroadcastReceiver()", "// ===== 主循环");
        assertTrue("package-added callback must skip whitelisted packages",
                install.contains("VirusAutoScanner.isWhitelisted(ProtectService.this, p)"));

        String recent = between(s, "private void warnIfNotRecent(", "// ===== 加载白名单 =====");
        int recentWl = recent.indexOf("VirusAutoScanner.isWhitelisted(this, pkg)");
        assertTrue("central warning entry must re-check whitelist before warnPopup",
                recentWl > 0 && recentWl < recent.indexOf("warnPopup("));
    }

    @Test
    public void shieldWarnActivityDismissesAndNeverRescuesWhitelistedPackage() throws Exception {
        String s = read("ShieldWarnActivity.java");
        String create = between(s, "protected void onCreate(", "private void buildAndShowUI()");
        int initialWl = create.indexOf("if (!isVolumeRescue && VirusAutoScanner.isWhitelisted(this, suspectPkg))");
        assertTrue("new warning activity must close before rendering for whitelisted app", initialWl > 0);
        assertTrue(initialWl < create.indexOf("buildAndShowUI();"));
        assertTrue("existing warning must close as soon as whitelist changes",
                s.contains("registerOnSharedPreferenceChangeListener(whitelistListener)")
                        && s.contains("unregisterOnSharedPreferenceChangeListener(whitelistListener)")
                        && s.contains("\"whitelist_pkgs\".equals(key)"));

        String protect = between(s, "private boolean isProtectedApp(", "private boolean isSystemPkg(");
        assertTrue("protected check must include live user whitelist",
                protect.contains("VirusAutoScanner.isWhitelisted(this, pkg)"));
        assertFalse("protected check must not still say whitelist is ignored",
                protect.contains("白名单只豁免命令审批"));
    }

    @Test
    public void virusDatabaseUninstallPopupsRecheckWhitelistBeforeEveryPath() throws Exception {
        String s = read("ProtectService.java");
        for (String marker : new String[]{
                "private void showVirusCertainConfirm(final List<String> certain,",
                "private void showVirusAskOverlay(final java.util.List<String[]> suspect)",
                "private void showVirusAskFallback(final java.util.List<String[]> suspect)"
        }) {
            int start = s.indexOf(marker);
            assertTrue("missing popup entry: " + marker, start > 0);
            String body = s.substring(start, Math.min(s.length(), start + 1200));
            assertTrue("popup must filter whitelist before rendering: " + marker,
                    body.contains("VirusAutoScanner.isWhitelisted(this,"));
        }
        assertTrue("already-visible virus popup must be dismissed when whitelist changes",
                s.contains("dismissWhitelistedVirusPopupIfNeeded();"));
    }
}
