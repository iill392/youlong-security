// 守护逻辑
package com.youlong.hd.noroot;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;











final class HeadGuard {

    static final String MARK = "# YLGUARD-BLOCK v1";
    static final String END_MARK = "# ===== 以下是原始内容，未做任何修改 =====";

    static final long MAX_READ = 16L * 1024L * 1024L;
    static final long MAX_APPLY = 4L * 1024L * 1024L;

    private HeadGuard() {
    }

    
    
    

    static byte[] readAll(File f, long max) {
        if (f == null || !f.isFile()) return null;
        long len;
        try {
            len = f.length();
        } catch (Throwable t) {
            return null;
        }
        if (len <= 0 || len > max) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] out = new byte[(int) len];
            int off = 0;
            while (off < out.length) {
                int n = in.read(out, off, out.length - off);
                if (n <= 0) break;
                off += n;
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    static String sha256(byte[] data) {
        if (data == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    static String sha256Of(File f) {
        return sha256(readAll(f, MAX_READ));
    }

    static boolean isGuarded(File f) {
        byte[] head = ScriptSniffer.readHead(f, 512);
        if (head == null) return false;
        return new String(head, StandardCharsets.UTF_8).contains(MARK);
    }

    private static boolean writeAtomic(File f, byte[] data) {
        long mtime = 0;
        try {
            mtime = f.lastModified();
        } catch (Throwable ignored) {
        }
        File tmp = new File(f.getParentFile(), "." + f.getName() + ".ylhtmp");
        
        tmp.delete();
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.flush();
            try {
                out.getFD().sync();
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            
            tmp.delete();
            return false;
        }
        
        tmp.setExecutable(true, false);
        boolean ok = false;
        try {
            if (!tmp.renameTo(f)) {
                
                f.delete();
                ok = tmp.renameTo(f);
            } else {
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        if (!ok) {
            
            tmp.delete();
            return false;
        }
        try {
            if (mtime > 0) f.setLastModified(mtime);
        } catch (Throwable ignored) {
        }
        return true;
    }

    
    
    

    static boolean apply(Context c, File f, byte[] raw, String shaBefore, String rule) {
        if (raw == null || raw.length == 0) return false;
        if (raw.length > MAX_APPLY) return false;

        boolean hasShebang = raw.length >= 2 && raw[0] == '#' && raw[1] == '!';
        int insPos = 0;
        if (hasShebang) {
            int nl = -1;
            int limit = Math.min(raw.length, 512);
            for (int i = 0; i < limit; i++) {
                if (raw[i] == '\n') {
                    nl = i;
                    break;
                }
            }
            insPos = nl >= 0 ? nl + 1 : raw.length;
        }

        StringBuilder sb = new StringBuilder();
        if (!hasShebang) sb.append("#!/system/bin/sh\n");
        sb.append(MARK)
                .append(" sha=").append(shortSha(shaBefore))
                .append(" add_shebang=").append(hasShebang ? 0 : 1)
                .append('\n');
        sb.append("# 游龙安全护盾：该脚本命中危险规则，已阻止执行；以下原文完整保留，未做任何修改\n");
        sb.append("exit 126\n");
        sb.append(END_MARK).append('\n');

        byte[] header = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[raw.length + header.length];
        System.arraycopy(raw, 0, out, 0, insPos);
        System.arraycopy(header, 0, out, insPos, header.length);
        System.arraycopy(raw, insPos, out, insPos + header.length, raw.length - insPos);

        if (sha256(out).isEmpty()) return false;
        if (!writeAtomic(f, out)) return false;

        JSONObject e = new JSONObject();
        try {
            e.put("path", f.getAbsolutePath());
            e.put("ins_pos", insPos);
            e.put("ins_len", header.length);
            e.put("sha_before", shaBefore);
            e.put("size_before", raw.length);
            e.put("sha_after", sha256(out));
            e.put("add_shebang", hasShebang ? 0 : 1);
            e.put("rule", rule == null ? "" : rule);
            e.put("ts", System.currentTimeMillis() / 1000L);
            e.put("reverted", false);
        } catch (Throwable ignored) {
        }
        append(c, e);
        return true;
    }

    private static String shortSha(String sha) {
        if (sha == null) return "";
        return sha.length() > 16 ? sha.substring(0, 16) : sha;
    }

    
    
    

    static boolean revert(Context c, File f) {
        if (f == null || !f.isFile() || !isGuarded(f)) return false;
        String path = f.getAbsolutePath();
        String cur = sha256Of(f);
        JSONObject e = lookup(c, path);

        byte[] raw = readAll(f, MAX_READ);
        if (raw == null) return false;

        
        if (e != null && !cur.isEmpty() && cur.equals(e.optString("sha_after"))) {
            int pos = e.optInt("ins_pos", 0);
            int len = e.optInt("ins_len", 0);
            if (pos >= 0 && len > 0 && pos + len <= raw.length) {
                byte[] out = new byte[raw.length - len];
                System.arraycopy(raw, 0, out, 0, pos);
                System.arraycopy(raw, pos + len, out, pos, raw.length - pos - len);
                String want = e.optString("sha_before");
                if (want.isEmpty() || want.equals(sha256(out))) {
                    if (!writeAtomic(f, out)) return false;
                    markReverted(c, path);
                    return true;
                }
            }
        }

        
        byte[] out = stripByMarkers(raw);
        if (out == null) return false;
        if (!writeAtomic(f, out)) return false;
        markReverted(c, path);
        return true;
    }

    private static byte[] stripByMarkers(byte[] raw) {
        String text = new String(raw, StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        int start = -1;
        int end = -1;
        for (int i = 0; i < lines.length; i++) {
            if (start < 0 && lines[i].contains(MARK)) {
                start = i;
                continue;
            }
            if (start >= 0 && lines[i].contains(END_MARK)) {
                end = i;
                break;
            }
        }
        if (start < 0 || end < start) return null;
        boolean addedShebang = lines[start].contains("add_shebang=1");
        int from = start;
        if (addedShebang && start > 0 && lines[start - 1].startsWith("#!")) {
            from = start - 1;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i >= from && i <= end) continue;
            sb.append(lines[i]);
            if (i != lines.length - 1) sb.append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    
    
    

    private static File indexFile(Context c) {
        File dir = new File(c.getFilesDir(), "noroot");
        
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "guarded.jsonl");
    }

    private static synchronized void append(Context c, JSONObject e) {
        if (c == null || e == null) return;
        try {
            File f = indexFile(c);
            if (f.length() > 512 * 1024) {
                
                List<String> keep = new ArrayList<>();
                for (String line : readLines(f)) {
                    keep.add(line);
                    if (keep.size() > 2000) keep.remove(0);
                }
                StringBuilder sb = new StringBuilder();
                for (String s : keep) sb.append(s).append('\n');
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(e.toString().getBytes(StandardCharsets.UTF_8));
                out.write('\n');
            }
        } catch (Throwable ignored) {
        }
    }

    private static List<String> readLines(File f) {
        List<String> out = new ArrayList<>();
        try {
            if (!f.isFile() || f.length() <= 0) return out;
            byte[] raw = readAll(f, MAX_READ);
            if (raw == null) return out;
            for (String line : new String(raw, StandardCharsets.UTF_8).split("\n")) {
                if (!line.trim().isEmpty()) out.add(line);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static JSONObject lookup(Context c, String path) {
        if (c == null || path == null) return null;
        JSONObject last = null;
        for (String line : readLines(indexFile(c))) {
            try {
                JSONObject o = new JSONObject(line);
                if (path.equals(o.optString("path"))) last = o;
            } catch (Throwable ignored) {
            }
        }
        return last;
    }

    
    static List<JSONObject> list(Context c) {
        Map<String, JSONObject> map = new LinkedHashMap<>();
        if (c == null) return new ArrayList<>();
        for (String line : readLines(indexFile(c))) {
            try {
                JSONObject o = new JSONObject(line);
                String p = o.optString("path");
                if (p == null || p.isEmpty()) continue;
                map.put(p, o);
            } catch (Throwable ignored) {
            }
        }
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject o : map.values()) {
            if (!o.optBoolean("reverted", false)) out.add(o);
        }
        return out;
    }

    private static void markReverted(Context c, String path) {
        try {
            JSONObject e = new JSONObject();
            e.put("path", path);
            e.put("reverted", true);
            e.put("ts", System.currentTimeMillis() / 1000L);
            append(c, e);
        } catch (Throwable ignored) {
        }
    }

    static int revertAll(Context c) {
        int n = 0;
        for (JSONObject o : list(c)) {
            String p = o.optString("path");
            if (p == null || p.isEmpty()) continue;
            try {
                if (revert(c, new File(p))) n++;
            } catch (Throwable ignored) {
            }
        }
        return n;
    }
}
