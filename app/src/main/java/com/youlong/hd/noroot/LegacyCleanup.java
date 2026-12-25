// 业务逻辑
package com.youlong.hd.noroot;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;











final class LegacyCleanup {

    private static final String BASE = "/sdcard/Download/.ylguard";
    private static final String[] MARKS = {"YLGUARD1", "YLGUARD4"};
    private static final Pattern ORIG = Pattern.compile("ORIG=(?:'|\")([^'\"]+)(?:'|\")");
    private static final long MAX = 16L * 1024L * 1024L;

    private LegacyCleanup() {
    }

    static int migrate(Context c) {
        File base = new File(BASE);
        int n = 0;

        File map = new File(base, "maps.txt");
        if (map.isFile()) {
            for (String line : readLines(map)) {
                int t = line.indexOf('\t');
                if (t <= 0) continue;
                String wrapper = line.substring(0, t).trim();
                String orig = line.substring(t + 1).trim();
                if (restoreOne(new File(wrapper), new File(orig))) n++;
            }
        }

        
        for (String dir : new String[]{"/sdcard", "/sdcard/Download"}) {
            File[] fs = new File(dir).listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                if (!f.isFile()) continue;
                if (f.getAbsolutePath().startsWith(BASE)) continue;
                if (restoreOne(f, null)) n++;
            }
        }

        deleteDir(base);
        return n;
    }

    private static boolean restoreOne(File wrapper, File orig) {
        if (wrapper == null || !wrapper.isFile()) return false;
        byte[] head = readPrefix(wrapper, 8192);
        if (head == null) return false;
        String text = new String(head, StandardCharsets.UTF_8);
        boolean ours = false;
        for (String m : MARKS) {
            if (text.contains(m)) {
                ours = true;
                break;
            }
        }
        if (!ours) return false;

        File source = orig;
        if (source == null || !source.isFile()) {
            source = null;
            byte[] more = readPrefix(wrapper, 64 * 1024);
            if (more != null) {
                Matcher mt = ORIG.matcher(new String(more, StandardCharsets.UTF_8));
                if (mt.find()) {
                    File cand = new File(mt.group(1));
                    if (cand.isFile()) source = cand;
                }
            }
        }
        if (source == null || !source.isFile()) return false;

        int cap = (int) Math.min(MAX, Math.max(1L, source.length()));
        byte[] raw = readPrefix(source, cap);
        if (raw == null || raw.length == 0) return false;
        
        String sh = new String(raw, StandardCharsets.UTF_8);
        for (String m : MARKS) {
            if (sh.contains(m)) return false;
        }
        return writeAtomic(wrapper, raw);
    }

    private static byte[] readPrefix(File f, int max) {
        if (f == null || !f.isFile()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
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
        }
    }

    private static boolean writeAtomic(File f, byte[] data) {
        File tmp = new File(f.getParentFile(), "." + f.getName() + ".ylmtmp");
        
        tmp.delete();
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.flush();
        } catch (Throwable t) {
            
            tmp.delete();
            return false;
        }
        
        tmp.setExecutable(true, false);
        try {
            if (!tmp.renameTo(f)) {
                
                f.delete();
                
                return tmp.renameTo(f);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static List<String> readLines(File f) {
        List<String> out = new ArrayList<>();
        byte[] raw = readAll(f, 1024 * 1024);
        if (raw == null) return out;
        for (String line : new String(raw, StandardCharsets.UTF_8).split("\n")) {
            if (!line.trim().isEmpty()) out.add(line);
        }
        return out;
    }

    private static byte[] readAll(File f, long max) {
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

    private static void deleteDir(File d) {
        try {
            if (d == null || !d.isDirectory()) return;
            File[] fs = d.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (f.isDirectory()) deleteDir(f);
                    else 
                        f.delete();
                }
            }
            
            d.delete();
        } catch (Throwable ignored) {
        }
    }
}
