// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;


public abstract class BaseShieldAdapter implements ShieldAdapter {

    @Override
    public boolean deployCore(Context context, ShieldCapability capability) {
        try {
            ShieldShell.ensureDirs();
            boolean ok = ShieldShell.writeExecutable(
                    ShieldShell.SERVICE_D + "/shield.sh", ShieldShell.serviceScript());
            ShieldShell.writeFile(ShieldShell.CONF + "/adapter", id());
            ShieldShell.writeFile(ShieldShell.CONF + "/tier", capability.tier.code);
            ShieldShell.writeFile(ShieldShell.CONF + "/capability.json", capability.toJson());
            ShieldShell.writeFile(ShieldShell.CONF + "/enabled_at",
                    String.valueOf(System.currentTimeMillis()));
            ShieldShell.run("chmod 0700 " + ShieldShell.DIR + " " + ShieldShell.CONF
                    + " " + ShieldShell.LOGS, 4000);
            ShieldShell.run("chmod 0755 " + ShieldShell.SERVICE_D
                    + "/shield.sh", 3000);
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean undeployCore(Context context) {
        try {
            ShieldShell.remove(ShieldShell.SERVICE_D + "/shield.sh");
            ShieldShell.remove(ShieldShell.CONF + "/adapter");
            ShieldShell.remove(ShieldShell.CONF + "/tier");
            ShieldShell.remove(ShieldShell.CONF + "/capability.json");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean health(Context context) {
        return ShieldShell.isRoot();
    }
}
