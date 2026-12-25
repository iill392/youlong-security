// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class AntiFormatRemovedGuardTest {
    private static File file(String relative) {
        File f = new File(relative);
        return f.exists() ? f : new File("app/" + relative);
    }

    private static String read(String relative) throws Exception {
        File f = new File(relative);
        if (!f.isFile()) f = new File("app/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void antiFormatUiEntryAndModuleUpgradeWidgetsAreGone() throws Exception {
        String html = read("src/main/assets/index.html");
        for (String removed : new String[]{
                "防格机", "rootProxyRow2", "rootProxyDesc2", "rootProxyToggle", "rootProxyToggle2",
                "rootModuleState", "rootModuleUpgradeNow", "showRootModeChooser", "setRootProxyMode",
                "requestRootStateRefresh", "onRootProxyResult", "onRootProxyChoice",
                "onRootActiveChanged", "syncRootProxySwitch", "bindRootEntry",
                "autoEngineCard", "promax-group"
        }) {
            assertFalse("anti-format UI remnant: " + removed, html.contains(removed));
        }
        assertTrue("gold-dragon tab and database refresh must remain", html.contains("金龙引擎")
                && html.contains("vdbRefreshBtn"));
        assertTrue("privileged-entry and permission-engine UI must remain",
                html.contains("privilegedEntryCard") && html.contains("a11yKeepToggle"));
    }

    @Test
    public void bundledModulesInstallerAndDisclaimerAreRemoved() throws Exception {
        assertFalse("bundled anti-format module directory must not exist",
                file("src/main/assets/rootmodules").exists());
        assertFalse("legacy v2 module template must not be bundled",
                file("src/main/assets/rootmodule").exists());
        assertFalse("legacy v2 temporary-root scripts must not be bundled",
                file("src/main/assets/roottemp").exists());
        assertFalse(file("src/main/java/com/youlong/hd/shield/RootModuleInstaller.java").exists());
        assertFalse(file("src/main/java/com/youlong/hd/shield/ModuleUpgradePolicy.java").exists());

        String activity = read("src/main/java/com/youlong/hd/MainActivity.java");
        for (String removed : new String[]{
                "RootModuleInstaller", "ModuleUpgradePolicy", "showRootModeChooser", "showRootReadDisclaimer",
                "showModuleInstallChoice", "autoInstallModule", "manualInstallModule",
                "requestRootModuleState", "requestRootModuleUpgrade", "onRootModuleState",
                "setRootProxyMode", "rootUiSync", "LEGACY_ROOT_UI_POLLING", "isRootProxyActive",
                "isRootProxyOn", "getRootProxyState", "requestRootStateRefresh"
        }) {
            assertFalse("removed anti-format native bridge remnant: " + removed, activity.contains(removed));
        }
    }

    @Test
    public void internalRootMediationUsedByOtherGuardsRemains() {
        for (String needed : new String[]{
                "src/main/java/com/youlong/hd/RootProxy.java",
                "src/main/java/com/youlong/hd/RootProxyService.java",
                "src/main/java/com/youlong/hd/SelfDefense.java",
                "src/main/java/com/youlong/hd/shield/YlgateModule.java"
        }) {
            assertTrue("shared internal engine must remain: " + needed, file(needed).isFile());
        }
    }
}
