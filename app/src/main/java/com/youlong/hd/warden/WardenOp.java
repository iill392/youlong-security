// 策略逻辑
package com.youlong.hd.warden;

import java.util.ArrayList;
import java.util.List;

















public final class WardenOp {

    
    public enum Kind {
        
        DIRECT_DENY,
        
        ASK
    }

    
    public enum Risk {
        EXTREME(4, "极高"),
        HIGH(3, "高"),
        MEDIUM(2, "中"),
        LOW(1, "低");

        public final int level;
        public final String text;

        Risk(int level, String text) {
            this.level = level;
            this.text = text;
        }
    }

    
    public final String code;
    public final Kind kind;
    public final Risk risk;
    
    public final String action;
    
    public final String target;
    
    public final String impact;
    
    public final String reversible;
    
    public final List<String> signals;

    public WardenOp(String code, Kind kind, Risk risk, String action, String target,
                    String impact, String reversible, List<String> signals) {
        this.code = code == null ? "UNKNOWN" : code;
        this.kind = kind == null ? Kind.ASK : kind;
        this.risk = risk == null ? Risk.MEDIUM : risk;
        this.action = action == null ? "执行命令" : action;
        this.target = target == null ? "" : target;
        this.impact = impact == null ? "" : impact;
        this.reversible = reversible == null ? "" : reversible;
        this.signals = signals == null ? new ArrayList<>() : signals;
    }

    
    public boolean needsSecondConfirm() {
        return kind == Kind.DIRECT_DENY || risk == Risk.EXTREME || risk == Risk.HIGH;
    }

    
    public boolean isDirectDeny() {
        return kind == Kind.DIRECT_DENY;
    }

    



    public String details() {
        StringBuilder sb = new StringBuilder();
        sb.append("操作：").append(action).append('\n');
        if (!target.isEmpty()) sb.append("目标：").append(target).append('\n');
        if (!impact.isEmpty()) sb.append("影响：").append(impact).append('\n');
        if (!reversible.isEmpty()) sb.append("可逆性：").append(reversible).append('\n');
        sb.append("风险：").append(risk.text);
        return sb.toString();
    }

    
    public String summary() {
        return code + "[" + risk.text + "] " + action
                + (target.isEmpty() ? "" : " → " + target);
    }
}
