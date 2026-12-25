// 策略逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
















public final class ApprovalPolicy {

    private static final String PREFS = "shield_prefs";
    private static final String KEY_SANDBOX = "sandbox_enabled";
    
    private static final String KEY_SANDBOX_OFF_MIGRATED = "sandbox_off_v69";
    
    private static final String KEY_STRICT = "strict_mode";
    private static final String NOTICE_DIR = "youlong_notice";
    private static final String STRICT_FLAG = "strict";

    
    public static final String MSG_TERMINAL =
            "游龙安全护盾提醒：检测到危险指令，我们已阻止此威胁。";

    
    public static final String MSG_BLOCKED_TITLE = "已阻止此威胁";

    private ApprovalPolicy() {
    }

    
    
    

    
    public static boolean sandboxEnabled(Context c) {
        if (c == null) return false;
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!sp.getBoolean(KEY_SANDBOX_OFF_MIGRATED, false)) {
                sp.edit().putBoolean(KEY_SANDBOX, false)
                        .putBoolean(KEY_SANDBOX_OFF_MIGRATED, true).apply();
                return false;
            }
            return sp.getBoolean(KEY_SANDBOX, false);
        } catch (Throwable t) {
            return false;
        }
    }

    



    public static boolean sandboxAllowed(Context c) {
        
        return false;
    }

    public static void setSandboxEnabled(Context c, boolean on) {
        if (c == null) return;
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_SANDBOX, on).apply();
        } catch (Throwable ignored) {
        }
    }

    
    
    
    
    
    

    public static boolean strictEnabled(Context c) {
        if (c == null) return false;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_STRICT, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setStrictEnabled(Context c, boolean on) {
        if (c == null) return;
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_STRICT, on).apply();
        } catch (Throwable ignored) {
        }
        writeStrictFlag(c, on);
    }

    
    public static void syncStrictFlag(Context c) {
        writeStrictFlag(c, strictEnabled(c));
    }

    private static void writeStrictFlag(Context c, boolean on) {
        if (c == null) return;
        FileOutputStream fo = null;
        try {
            File d = new File(c.getFilesDir(), NOTICE_DIR);
            
            d.mkdirs();
            fo = new FileOutputStream(new File(d, STRICT_FLAG));
            fo.write((on ? "1" : "0").getBytes(StandardCharsets.UTF_8));
            fo.flush();
        } catch (Throwable ignored) {
        } finally {
            if (fo != null) try { fo.close(); } catch (Throwable ignored) {}
        }
    }

    
    
    

    





    public static boolean isEncryptedOrDynamic(String cmd) {
        if (cmd == null) return false;
        String c = cmd.toLowerCase(Locale.ROOT);
        
        
        
        if (c.contains("printf") && (c.contains("| sh") || c.contains("|sh")
                || c.contains("| bash") || c.contains("|bash"))) {
            return true;
        }
        if (c.contains("echo") && (c.contains("| sh") || c.contains("|sh")
                || c.contains("| bash") || c.contains("|bash"))
                && (c.contains("\\0") || c.contains("\\x") || c.contains("-e"))) {
            return true;
        }
        if (c.contains("printf '%b'") || c.contains("printf \"%b\"")) {
            return true;
        }
        
        roro.stellar.server.service.process.policy.ShellPayloadResolver.Result payload =
                roro.stellar.server.service.process.policy.ShellPayloadResolver.INSTANCE.resolve(cmd);
        if (payload.getDynamic()) return true;
        if (c.contains("base64 -d") || c.contains("base64 --decode")
                || c.contains("base64 -di")) {
            return true;
        }
        if (c.contains("xxd -r") || c.contains("openssl enc") || c.contains("openssl aes")
                || c.contains("gpg -d") || c.contains("gpg --decrypt")) {
            return true;
        }
        if (c.contains("eval ")) return true;
        
        if ((c.contains("| sh") || c.contains("|sh") || c.contains("| bash")
                || c.contains("|bash")) && (c.contains("base64") || c.contains("openssl")
                || c.contains("xxd") || c.contains("gpg") || c.contains("tr "))) {
            return true;
        }
        return false;
    }

    
    public static boolean isEncryptedScript(File f) {
        if (f == null || !f.isFile()) return false;
        try {
            return ScriptSandbox.isLargeOrEncrypted(f);
        } catch (Throwable t) {
            
            return true;
        }
    }
}
