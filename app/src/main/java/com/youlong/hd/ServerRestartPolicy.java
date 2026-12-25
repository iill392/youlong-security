// 策略逻辑
package com.youlong.hd;


public final class ServerRestartPolicy {
    private ServerRestartPolicy() {
    }

    public static boolean launchConfirmed(String marker, int appVersion, String probeOutput) {
        return marker != null
                && marker.trim().equals(String.valueOf(appVersion))
                && probeOutput != null
                && probeOutput.contains("yl_server_ok");
    }

    public static boolean inRepairCooldown(long now, long cooldownUntil) {
        return cooldownUntil > now;
    }
}
