// 特权逻辑
package com.youlong.hd;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;







public final class AdbPairingText {

    private static final Pattern SIX_DIGITS = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");

    private AdbPairingText() {
    }

    public static boolean isSystemPairingWindow(CharSequence packageName) {
        if (packageName == null) return false;
        String p = packageName.toString().trim().toLowerCase(Locale.ROOT);
        if (p.isEmpty()) return false;
        
        return "android".equals(p)
                || p.startsWith("com.android.settings")
                || "com.android.systemui".equals(p)
                || p.startsWith("com.android.systemui.");
    }

    
    public static String extractSystemCode(CharSequence packageName, CharSequence joinedText) {
        if (!isSystemPairingWindow(packageName) || joinedText == null) return null;
        String text = joinedText.toString();
        if (text.isEmpty()) return null;
        String lower = text.toLowerCase(Locale.ROOT);
        boolean pairWord = lower.contains("pair") || text.contains("配对");
        boolean adbHint = lower.contains("adb")
                || lower.contains("wireless debug")
                || lower.contains("wifi debug")
                || text.contains("无线调试")
                || lower.contains("pairing code")
                || text.contains("配对码");
        if (!pairWord || !adbHint) return null;
        
        String compact = text.replaceAll("(?<=\\d)[\\s\\u00A0]+(?=\\d)", "");
        Matcher m = SIX_DIGITS.matcher(compact);
        return m.find() ? m.group() : null;
    }
}
