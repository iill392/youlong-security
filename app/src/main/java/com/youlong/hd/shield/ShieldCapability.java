// 业务逻辑
package com.youlong.hd.shield;


public final class ShieldCapability {
    public final String adapterId;
    public final ShieldTier tier;
    public final boolean bootScript;
    public final boolean globalSuDisable;
    public final boolean execRestrict;
    public final boolean livePolicy;
    public final boolean profileEngine;
    public final String notes;

    public ShieldCapability(String adapterId, ShieldTier tier, boolean bootScript,
                            boolean globalSuDisable, boolean execRestrict,
                            boolean livePolicy, boolean profileEngine, String notes) {
        this.adapterId = adapterId;
        this.tier = tier;
        this.bootScript = bootScript;
        this.globalSuDisable = globalSuDisable;
        this.execRestrict = execRestrict;
        this.livePolicy = livePolicy;
        this.profileEngine = profileEngine;
        this.notes = notes == null ? "" : notes;
    }

    public String toJson() {
        return "{\"adapter\":\"" + esc(adapterId) + "\",\"tier\":\"" + tier.code
                + "\",\"boot\":" + bootScript + ",\"globalDisable\":" + globalSuDisable
                + ",\"execRestrict\":" + execRestrict + ",\"livePolicy\":" + livePolicy
                + ",\"profileEngine\":" + profileEngine + ",\"notes\":\""
                + esc(notes) + "\"}";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "");
    }
}
