// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;








public final class KsuShieldAdapter extends BaseShieldAdapter {

    @Override
    public String id() {
        return "kernelsu";
    }

    @Override
    public ShieldCapability probe(Context context) {
        String ver = ShieldShell.run(
                "(ksud --version 2>/dev/null || /data/adb/ksud --version 2>/dev/null)",
                5000).trim();
        boolean found = ver.matches("(?s).*[0-9]+\\.[0-9]+.*") && !ver.startsWith("ERROR");
        boolean dir = ShieldShell.exists("/data/adb/ksu");
        if (!found && !dir) {
            return new ShieldCapability(id(), ShieldTier.L0, false, false,
                    false, false, false, "KernelSU not found");
        }
        boolean profile = ShieldShell.run("/data/adb/ksud profile 2>&1", 5000)
                .toLowerCase().contains("profile");
        boolean serviceD = ShieldShell.exists(ShieldShell.SERVICE_D);
        
        
        String allowlist = ShieldShell.run(
                "[ -f /data/adb/ksu/.allowlist ] && stat -c %s /data/adb/ksu/.allowlist "
                        + "2>/dev/null || echo none", 4000).trim();
        
        return new ShieldCapability(id(), ShieldTier.L1, serviceD, false,
                profile, false, profile,
                "ksud=" + ver.replace('\n', ' ') + "; profile=" + profile
                        + "; allowlist=" + allowlist
                        + "; 无全局 su Disabled，L2 需 live policy 验证");
    }

    @Override
    public boolean apply(Context context, ShieldCapability capability) {
        if (!deployCore(context, capability)) return false;
        try {
            ShieldShell.writeFile(ShieldShell.CONF + "/ksud_version",
                    ShieldShell.run("/data/adb/ksud --version 2>/dev/null", 4000));
            
            
            ShieldShell.writeFile(ShieldShell.CONF + "/ksu_mode",
                    capability.profileEngine ? "profile" : "wrapper");
            
            
            
            
            
            
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped", "0");
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped_note",
                    "KernelSU allowlist 是二进制 .allowlist，无核验写规范，未改动（S1）");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean restore(Context context) {
        return undeployCore(context);
    }

    @Override
    public boolean health(Context context) {
        return ShieldShell.isRoot()
                && ShieldShell.exists("/data/adb/ksu");
    }
}
