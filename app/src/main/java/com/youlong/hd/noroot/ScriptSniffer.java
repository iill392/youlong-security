// 指令校验
package com.youlong.hd.noroot;

import com.youlong.hd.CommandAudit;
import com.youlong.hd.ScriptSandbox;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;












final class ScriptSniffer {

    static final int NOT_SCRIPT = 0;
    static final int SAFE = 1;
    static final int SUSPECT = 2;
    static final int BLOCK = 3;
    static final int LIBRARY = 4;

    static final long MAX_BYTES = 16L * 1024L * 1024L;
    private static final int HEAD = 8192;

    static final class Verdict {
        final int kind;
        final String reason;
        final int risk;
        final boolean lethal;

        Verdict(int kind, String reason, int risk, boolean lethal) {
            this.kind = kind;
            this.reason = reason;
            this.risk = risk;
            this.lethal = lethal;
        }
    }

    private ScriptSniffer() {
    }

    static byte[] readHead(File f, int max) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[max];
            int off = 0;
            while (off < max) {
                int n = in.read(buf, off, max - off);
                if (n <= 0) break;
                off += n;
            }
            if (off == max) return buf;
            byte[] out = new byte[off];
            System.arraycopy(buf, 0, out, 0, off);
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    static Verdict sniff(File f) {
        if (f == null || !f.isFile()) return new Verdict(NOT_SCRIPT, "", 0, false);
        long len;
        try {
            len = f.length();
        } catch (Throwable t) {
            return new Verdict(NOT_SCRIPT, "", 0, false);
        }
        if (len <= 2 || len > MAX_BYTES) return new Verdict(NOT_SCRIPT, "size", 0, false);

        byte[] head = readHead(f, HEAD);
        if (head == null || head.length == 0) return new Verdict(NOT_SCRIPT, "", 0, false);

        
        for (byte b : head) {
            if (b == 0) return new Verdict(NOT_SCRIPT, "binary", 0, false);
        }

        String text = new String(head, StandardCharsets.UTF_8);
        
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        boolean shebang = text.startsWith("#!");
        
        
        
        if (!shebang && !looksLikeShell(text) && !hasLethalHint(text)) {
            return new Verdict(NOT_SCRIPT, "not-shell", 0, false);
        }

        
        if (!shebang && countFunctionDefs(text) >= 3) {
            return new Verdict(LIBRARY, "库脚本（函数集合），不插头", 0, false);
        }

        
        try {
            if (CommandAudit.hardBlock(CommandAudit.review(text), text)) {
                return new Verdict(BLOCK, "命中硬拦截规则", 4, true);
            }
        } catch (Throwable ignored) {
        }

        
        try {
            ScriptSandbox.Report r = ScriptSandbox.analyze(f, f.getAbsolutePath());
            if (r != null) {
                String reason = r.title == null ? "" : r.title;
                if (r.lethal) return new Verdict(BLOCK, reason, r.risk, true);
                if (r.dangerous && r.risk >= 3) return new Verdict(BLOCK, reason, r.risk, r.lethal);
                
                if (r.dangerous) return new Verdict(SUSPECT, reason, r.risk, r.lethal);
            }
        } catch (Throwable ignored) {
        }

        return new Verdict(SAFE, "", 0, false);
    }

    
    private static final java.util.regex.Pattern LETHAL_HINT =
            java.util.regex.Pattern.compile(
                    "(?is)(rm\\s+-rf?\\s+/(data|userdata|sdcard|storage|system)"
                            + "|dd\\s+[^\\n]{0,200}of\\s*=\\s*/dev/block"
                            + "|mkfs|mke2fs|setenforce\\s+0|insmod\\s+)");

    private static boolean hasLethalHint(String text) {
        return LETHAL_HINT.matcher(text).find();
    }

    private static boolean looksLikeShell(String text) {        String s = text.toLowerCase(Locale.ROOT);
        int hits = 0;
        String[] keys = {
                "#!/", "\nif ", "then\n", "\nfi", "\nfor ", "\ndo", "\ndone",
                "\ncase ", "esac", "$(", "&&", "||", "`",
                "\necho ", "\nrm ", "\ncp ", "\nmv ", "\ncat ",
                "\npm ", "\nam ", "\nsettings ", "\nchmod ", "\ndd ", "\nmkfs",
                "\nmount ", "\nkill", "\nsu ", "\nsh ", "\nbusybox"
        };
        for (String k : keys) {
            if (s.contains(k)) hits++;
            if (hits >= 4) return true;
        }
        return false;
    }

    private static int countFunctionDefs(String text) {
        int n = 0;
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.startsWith("#") || t.isEmpty()) continue;
            if (t.startsWith("function ")) { n++; continue; }
            int p = t.indexOf("()");
            if (p > 0 && p < 64 && (t.indexOf('{') < 0 || t.indexOf('{') > p)) {
                String name = t.substring(0, p).trim();
                if (!name.isEmpty() && name.matches("[A-Za-z_][A-Za-z0-9_]*")) n++;
            }
        }
        return n;
    }
}
