// 业务逻辑
package com.youlong.hd.shield;


public enum ShieldTier {
    L0(0, "L0", "审计"),
    L1(1, "L1", "管控"),
    L2(2, "L2", "强制");

    public final int level;
    public final String code;
    public final String label;

    ShieldTier(int level, String code, String label) {
        this.level = level;
        this.code = code;
        this.label = label;
    }

    public static ShieldTier fromCode(String code) {
        if (code != null) {
            for (ShieldTier t : values()) {
                if (t.code.equalsIgnoreCase(code)) return t;
            }
        }
        return L0;
    }

    public String desc() {
        return code + " " + label;
    }
}
