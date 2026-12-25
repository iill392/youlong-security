// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;


public final class GenericShieldAdapter extends BaseShieldAdapter {

    @Override
    public String id() {
        return "generic";
    }

    @Override
    public ShieldCapability probe(Context context) {
        boolean root = ShieldShell.isRoot();
        boolean su = ShieldShell.exists("/system/bin/su")
                || ShieldShell.exists("/system/xbin/su")
                || ShieldShell.exists("/data/local/tmp/su")
                || ShieldShell.exists("/data/adb/ksu/bin/su")
                || ShieldShell.exists("/debug_ramdisk/su");
        boolean boot = ShieldShell.exists(ShieldShell.SERVICE_D);
        if (!root || !su) {
            return new ShieldCapability(id(), ShieldTier.L0, boot, false,
                    false, false, false, "no usable su");
        }
        return new ShieldCapability(id(), ShieldTier.L1, boot, false,
                false, true, false,
                "bind-mount su shim + broker; L1, 无法从管理器层关闭其它 root 入口");
    }

    @Override
    public boolean apply(Context context, ShieldCapability capability) {
        
        if (!deployCore(context, capability)) return false;
        try {
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped", "0");
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped_note",
                    "Generic（无已知管理器接口）：只能做路径接管（S1）");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean restore(Context context) {
        boolean ok = undeployCore(context);
        try {
            com.youlong.hd.RootProxy.disable(context);
        } catch (Throwable ignored) {
        }
        return ok;
    }

    @Override
    public boolean health(Context context) {
        try {
            return ShieldShell.isRoot()
                    && "active".equals(com.youlong.hd.RootProxy.readStatus());
        } catch (Throwable t) {
            return false;
        }
    }
}
