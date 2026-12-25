// 策略逻辑
package com.youlong.hd;

import java.util.LinkedHashSet;
import java.util.Set;


public final class WhitelistPolicy {
    private WhitelistPolicy() {}

    public static Set<String> parseCsv(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String item : raw.split(",")) {
            String pkg = item == null ? "" : item.trim();
            if (!pkg.isEmpty()) out.add(pkg);
        }
        return out;
    }

    public static boolean contains(Set<String> whitelist, String pkg) {
        return whitelist != null && pkg != null && whitelist.contains(pkg.trim());
    }
}
