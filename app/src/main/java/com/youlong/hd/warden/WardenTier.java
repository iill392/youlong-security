// 策略逻辑
package com.youlong.hd.warden;
















public enum WardenTier {

    S0("S0", "仅审计", "只记录 root 请求，不能接管"),
    S1("S1", "路径接管", "经 su 的请求进审批；内嵌客户端可能绕过"),
    S2("S2", "完全接管", "入口全覆盖 + 管理器收权 + 策略收紧");

    public final String code;
    public final String label;
    public final String promise;

    WardenTier(String code, String label, String promise) {
        this.code = code;
        this.label = label;
        this.promise = promise;
    }

    public String desc() {
        return code + " " + label;
    }

    public static WardenTier fromCode(String code) {
        if (code != null) {
            for (WardenTier t : values()) {
                if (t.code.equalsIgnoreCase(code)) return t;
            }
        }
        return S0;
    }
}
