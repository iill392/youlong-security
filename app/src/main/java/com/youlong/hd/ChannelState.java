// 业务逻辑
package com.youlong.hd;

import android.content.Context;
import android.os.Process;






















public final class ChannelState {

    public static final String STELLAR_READY = "STELLAR_READY";
    public static final String NEEDS_STELLAR = "NEEDS_STELLAR";
    public static final String NO_ROOT_NO_STELLAR = "NO_ROOT_NO_STELLAR";

    
    private static final String ROOT_HB = "/data/local/tmp/youlong/q/.root_hb";
    private static final long ROOT_HB_STALE_MS = 15_000L;

    private ChannelState() {
    }

    
    public static boolean rootBrokerAlive() {
        try {
            java.io.File f = new java.io.File(ROOT_HB);
            if (!f.exists()) return false;
            return System.currentTimeMillis() - f.lastModified() <= ROOT_HB_STALE_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static String detect() {
        
        try {
            if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                String out = StellarUtils.runCommand("true", 2000);
                if (out != null) return STELLAR_READY;
            }
        } catch (Throwable ignored) {
        }
        
        try {
            if (Process.myUid() >= 10000) return NEEDS_STELLAR;
        } catch (Throwable ignored) {
        }
        
        return NO_ROOT_NO_STELLAR;
    }

    
    public static String title(String state) {
        if (STELLAR_READY.equals(state)) return "防护已就绪";
        if (NEEDS_STELLAR.equals(state)) return "未在保护：需要先运行 Stellar";
        return "未在保护：没有可用的特权通道";
    }

    
    public static String desc(String state) {
        if (STELLAR_READY.equals(state)) return "";
        if (NEEDS_STELLAR.equals(state)) {
            return "本机没有 root，普通应用无法自己拉起内置特权（系统只允许 root/adb 身份启动）。"
                    + "请打开 Stellar 后再试；在此之前，危险命令一律被阻断，但不会弹确认框。";
        }
        return "既没有运行中的 Stellar，也没有 root 通道，所有危险命令都会被直接阻断。";
    }

    
    public static String json() {
        String state = detect();
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("state", state);
            o.put("title", title(state));
            o.put("desc", desc(state));
            o.put("root_broker", rootBrokerAlive());
            return o.toString();
        } catch (Throwable t) {
            return "{\"state\":\"" + state + "\"}";
        }
    }

    




    private static volatile String lastReported = null;

    public static void reportIfChanged(Context ctx) {
        try {
            String state = detect();
            if (state.equals(lastReported)) return;
            lastReported = state;
            RuntimeEventLog.log(ctx, "CHANNEL", state
                    + " root_broker=" + rootBrokerAlive()
                    + " uid=" + Process.myUid());
            CommandAudit.record(ctx, "device", null,
                    "channel_state " + state, null, "CHANNEL_STATE",
                    null, null, "unknown", -1);
        } catch (Throwable ignored) {
        }
    }
}
