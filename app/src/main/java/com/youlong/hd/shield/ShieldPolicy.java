// 策略逻辑
package com.youlong.hd.shield;

import java.util.Locale;


public final class ShieldPolicy {

    private ShieldPolicy() {}

    
    public static String classify(String command) {
        String s = command == null ? "" : command.toLowerCase(Locale.ROOT).trim();
        if (s.contains("dd ") && s.contains("/dev/block")) return "write_block_device";
        if (s.contains("mkfs") || s.contains("wipe ") || s.contains("format ")) return "wipe_data";
        if (s.contains("reboot") || s.contains("shutdown")) return "reboot";
        if (s.contains("mount ") || s.contains("umount ")) return "mount";
        if (s.contains("settings put") || s.contains("pm clear")
                || s.contains("pm uninstall")) return "modify_settings";
        if (s.contains("rm -rf /system") || s.contains(">/system")
                || s.contains("chmod ") && s.contains("/system")) return "modify_system";
        if (s.contains("base64 -d") && s.contains("| sh")) return "encoded_shell";
        if (s.endsWith(".sh") || s.contains(" sh ") || s.startsWith("sh ")) return "run_script";
        return "shell_command";
    }

    public static boolean highRisk(String op) {
        if (op == null) return true;
        switch (op) {
            case "write_block_device":
            case "wipe_data":
            case "modify_system":
            case "reboot":
            case "encoded_shell":
                return true;
            default:
                return false;
        }
    }

    public static String riskLabel(String op) {
        return highRisk(op) ? "高风险" : "中风险";
    }

    public static String approvalSummary(ShieldRequest r) {
        return "请求方：" + (r.requesterPkg.isEmpty() ? "未知" : r.requesterPkg)
                + "\n操作：" + r.op + "（" + riskLabel(r.op) + "）"
                + "\n对象：" + r.target
                + "\n时限：" + r.ttlSeconds + " 秒"
                + "\n原因：" + (r.reason.isEmpty() ? "未提供" : r.reason);
    }
}
