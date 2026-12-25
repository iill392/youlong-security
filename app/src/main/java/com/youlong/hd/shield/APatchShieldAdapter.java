// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;


public final class APatchShieldAdapter extends BaseShieldAdapter {

    @Override
    public String id() {
        return "apatch";
    }

    @Override
    public ShieldCapability probe(Context context) {
        boolean dir = ShieldShell.exists("/data/adb/ap")
                || ShieldShell.exists("/data/adb/apd");
        if (!dir) {
            return new ShieldCapability(id(), ShieldTier.L0, false, false,
                    false, false, false, "APatch not found");
        }
        String ver = ShieldShell.run(
                "(apd --version 2>/dev/null || /data/adb/ap/bin/apd --version 2>/dev/null)",
                5000).trim();
        return new ShieldCapability(id(), ShieldTier.L1,
                ShieldShell.exists(ShieldShell.SERVICE_D), false, false,
                false, false, "apatch probe: " + ver.replace('\n', ' '));
    }

    @Override
    public boolean apply(Context context, ShieldCapability capability) {
        if (!deployCore(context, capability)) return false;
        try {
            
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped", "0");
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped_note",
                    "APatch 收权接口未按版本核验，未改动管理器数据（S1）");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean restore(Context context) {
        return undeployCore(context);
    }
}
