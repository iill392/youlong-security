// 守护逻辑
package com.youlong.hd;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;






public final class PhoenixBinderGuard {

    private static final String TAG = "PhoenixBinderGuard";
    public static final String AUTHORITY = "com.youlong.hd.phoenix_guard";

    private PhoenixBinderGuard() {}

    public static String execute(Context context, String command, String clientPkg) {
        if (command == null) return "";
        try {
            
            
            
            
            String virusCaller = clientPkg;
            if (virusCaller == null || virusCaller.isEmpty()) {
                try {
                    virusCaller = AdSkipService.getForegroundPkg();
                } catch (Throwable ignored) {
                }
            }
            
            String wlPkg = (clientPkg != null && !clientPkg.isEmpty()) ? clientPkg : null;
            if (isWhitelistedApp(context, wlPkg)) {
                CommandAudit.record(context, "binder", wlPkg, command, null, "ALLOW_WHITELIST");
                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    String out = StellarUtils.runCommand(command, 30000);
                    return out == null ? "" : out;
                }
                return "";
            }
            if (virusCaller != null && !virusCaller.isEmpty()
                    && CommandAudit.isBlacklistedApp(context, virusCaller)) {
                Log.w(TAG, "病毒库应用尝试执行命令，已强行阻止: "
                        + virusCaller + " :: " + command);
                CommandAudit.record(context, "binder", virusCaller, command, null, "DENY_VIRUSDB");
                CommandAudit.showVirusBlocked(context, virusCaller, command);
                return "该软件已被病毒库判定为病毒，禁止执行任何命令。【游龙安全护盾】\n";
            }
            roro.stellar.server.service.process.policy.ScriptFacts facts =
                    CommandAudit.review(command);
            
            
            if (PhoenixProbeService.isOwnInternalStarterCommand(command)) {
                Log.i(TAG, "放行本应用内置特权启动命令: " + command);
                CommandAudit.record(context, "binder", clientPkg, command, facts,
                        "ALLOW_STARTER");
                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    String out = StellarUtils.runCommand(command, 30000);
                    return out == null ? "" : out;
                }
                return "";
            }
            boolean hard = CommandAudit.hardBlock(facts, command);
            
            if (PhoenixProbeService.isScriptExecutionCommand(command)) {
                Log.w(TAG, "硬拒绝脚本执行命令: " + command + " from=" + clientPkg);
                CommandAudit.record(context, "binder", clientPkg, command, facts,
                        "DENY_SCRIPT_EXEC");
                try {
                    PhoenixCommandGuardOverlay.notifyBlocked(context, command,
                            "命令指向脚本文件，已直接拦截（本机禁止通过命令执行脚本）");
                } catch (Throwable ignored) {
                }
                return "游龙安全护盾：命令指向脚本文件，已被直接拦截，不执行任何脚本\n";
            }
            boolean dangerous = (PhoenixProbeService.isDangerousCommand(command)
                    || CommandAudit.isDangerous(facts))
                    
                    
                    
                    
                    && !PhoenixProbeService.isReadOnlyCommand(command);
            if (hard) {
                Log.w(TAG, "硬拒绝（策略/编码/受保护目标）: " + command
                        + " " + CommandAudit.summarize(facts));
                CommandAudit.record(context, "binder", clientPkg, command, facts, "DENY_HARD");
                return "Operation not permitted by YouLong Shield: " + command + "\n";
            }
            if (dangerous) {
                boolean allow = PhoenixCommandGuard.confirm(context, clientPkg,
                        (clientPkg == null || clientPkg.isEmpty() ? "未知应用" : clientPkg)
                                + " 想执行：" + command, true);
                CommandAudit.record(context, "binder", clientPkg, command, facts,
                        allow ? "ALLOW" : "DENY");
                if (!allow) {
                    Log.w(TAG, "Binder 危险命令被拒绝: " + command);
                    return "Operation not permitted by YouLong Shield: " + command + "\n";
                }
            } else {
                CommandAudit.record(context, "binder", clientPkg, command, facts, "ALLOW_READONLY");
            }
            if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                String out = StellarUtils.runCommand(command, 30000);
                return out == null ? "" : out;
            }
        } catch (Throwable tr) {
            Log.w(TAG, "Binder 执行异常", tr);
        }
        return "";
    }

    private static boolean isWhitelistedApp(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return false;
        try {
            String raw = ctx.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getString("whitelist_pkgs", "");
            if (raw == null || raw.isEmpty()) return false;
            for (String p : raw.split(",")) {
                if (p.trim().equals(pkg)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static Bundle executeBundle(Context context, Bundle in) {
        Bundle out = new Bundle();
        out.putString("result", execute(context, in == null ? null : in.getString("command"), null));
        return out;
    }
}
