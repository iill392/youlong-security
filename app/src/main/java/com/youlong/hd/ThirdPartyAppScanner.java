// 业务逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;









public final class ThirdPartyAppScanner {

    private static final String TAG = "ThirdPartyAppScanner";
    private static final Pattern PACKAGE_LINE = Pattern.compile("^package:([A-Za-z0-9_.]+)$");
    private static final Pattern DUMPSYS_PKG = Pattern.compile("^\\s*Package \\[([A-Za-z0-9_.]+)\\]");

    public static final class Result {
        public final List<String> packages;
        public final String source;
        public final int pmCount;
        public final int cmdCount;
        public final int dumpsysCount;
        public final int packagesListCount;
        public final int pmApiCount;
        public final int shellCount;
        Result(List<String> packages, String source, int pmCount, int cmdCount,
               int dumpsysCount, int packagesListCount, int pmApiCount, int shellCount) {
            this.packages = packages;
            this.source = source;
            this.pmCount = pmCount;
            this.cmdCount = cmdCount;
            this.dumpsysCount = dumpsysCount;
            this.packagesListCount = packagesListCount;
            this.pmApiCount = pmApiCount;
            this.shellCount = shellCount;
        }
        public String summary() {
            return "source=" + source + " pm=" + pmCount + " cmd=" + cmdCount
                    + " dumpsys=" + dumpsysCount + " packages.list=" + packagesListCount
                    + " pmApi=" + pmApiCount + " shell=" + shellCount
                    + " final=" + packages.size();
        }
    }

    private ThirdPartyAppScanner() {}

    public static Result scan(Context context) {
        LinkedHashSet<String> all = new LinkedHashSet<>();
        Set<String> knownSystem = new LinkedHashSet<>();
        int pmCount = 0, cmdCount = 0, dumpsysCount = 0, listCount = 0, apiCount = 0;
        String source = "none";

        
        String pmOut = privileged("pm list packages -3", 30000L);
        List<String> pm = parsePackageLines(pmOut);
        pmCount = pm.size();
        if (!pm.isEmpty()) {
            all.addAll(pm);
            source = "pm";
        }

        
        String cmdOut = privileged("cmd package list packages -3", 30000L);
        List<String> cmd = parsePackageLines(cmdOut);
        cmdCount = cmd.size();
        if (!cmd.isEmpty()) {
            all.addAll(cmd);
            if ("none".equals(source)) source = "cmd";
        }

        
        if (all.size() < 5) {
            String dump = privileged("dumpsys package packages", 30000L);
            List<String> dumpPkgs = new ArrayList<>();
            if (dump != null) {
                for (String line : dump.split("\\n")) {
                    Matcher m = DUMPSYS_PKG.matcher(line);
                    if (m.find()) dumpPkgs.add(m.group(1));
                }
            }
            dumpsysCount = dumpPkgs.size();
            if (!dumpPkgs.isEmpty()) {
                all.addAll(dumpPkgs);
                source += "+dumpsys";
            }
        }

        
        if (all.size() < 5) {
            String pl = privileged("cat /data/system/packages.list 2>/dev/null", 15000L);
            List<String> names = new ArrayList<>();
            if (pl != null) {
                for (String line : pl.split("\\n")) {
                    String[] f = line.trim().split("\\s+");
                    if (f.length >= 2 && f[0].matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) {
                        names.add(f[0]);
                    }
                }
            }
            listCount = names.size();
            if (!names.isEmpty()) {
                all.addAll(names);
                source += "+packages.list";
            }
        }

        PackageManager pmgr = context == null ? null : context.getPackageManager();
        
        
        if (pmgr != null && all.size() < 5) {
            
            try {
                for (ApplicationInfo ai : pmgr.getInstalledApplications(
                        PackageManager.MATCH_DISABLED_COMPONENTS
                                | PackageManager.MATCH_UNINSTALLED_PACKAGES)) {
                    if (ai == null || ai.packageName == null) continue;
                    if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                            && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) {
                        knownSystem.add(ai.packageName);
                    }
                }
            } catch (Throwable ignored) {}

            
            try {
                List<String> api = new ArrayList<>();
                for (ApplicationInfo ai : pmgr.getInstalledApplications(
                        PackageManager.MATCH_DISABLED_COMPONENTS
                                | PackageManager.MATCH_UNINSTALLED_PACKAGES)) {
                    if (ai == null || ai.packageName == null) continue;
                    if ((ai.flags & (ApplicationInfo.FLAG_SYSTEM
                            | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) continue;
                    api.add(ai.packageName);
                }
                apiCount = api.size();
                if (!api.isEmpty()) {
                    all.addAll(api);
                    if ("none".equals(source)) source = "pmApi";
                }
            } catch (Throwable ignored) {}
        }

        
        Set<String> self = new LinkedHashSet<>();
        self.add(context == null ? "com.youlong.hd" : context.getPackageName());
        self.add("com.youlong.hd");
        self.add("com.youlong.zoo");
        self.add("com.youlong.tool");
        List<String> finalPkgs = new ArrayList<>();
        for (String p : all) {
            if (p == null || p.isEmpty()) continue;
            if (!p.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) continue;
            if (self.contains(p)) continue;
            if (knownSystem.contains(p)) continue;
            if (p.startsWith("com.android.") || p.startsWith("com.google.")) continue;
            finalPkgs.add(p);
        }
        int shellCount = Math.max(pmCount, Math.max(cmdCount, Math.max(dumpsysCount, listCount)));
        Result r = new Result(finalPkgs, source, pmCount, cmdCount, dumpsysCount,
                listCount, apiCount, shellCount);
        Log.i(TAG, r.summary());
        try {
            RuntimeEventLog.log(context, "APPSCAN", r.summary());
        } catch (Throwable ignored) {}
        return r;
    }

    private static List<String> parsePackageLines(String out) {
        List<String> list = new ArrayList<>();
        if (out == null || out.startsWith("ERROR:")) return list;
        for (String line : out.split("\\n")) {
            Matcher m = PACKAGE_LINE.matcher(line.trim());
            if (m.find()) list.add(m.group(1));
        }
        return list;
    }

    
    private static String privileged(String command, long timeoutMs) {
        try {
            if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                String o = StellarUtils.runCommand(command, timeoutMs);
                if (o != null && !o.startsWith("ERROR")) return o;
            }
        } catch (Throwable ignored) {}
        try {
            String o = RootProxy.runAsRoot(command, timeoutMs);
            if (o != null && !o.startsWith("ERROR")) return o;
        } catch (Throwable ignored) {}
        return execShell(command, timeoutMs);
    }

    private static String execShell(String command, long timeoutMs) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"sh", "-c", command});
            StringBuilder sb = new StringBuilder();
            final Process fp = p;
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(fp.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line).append('\n');
                } catch (Throwable ignored) {}
            });
            reader.start();
            boolean done = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                try { reader.join(500); } catch (Throwable ignored) {}
                return sb.toString(); 
            }
            try { reader.join(1500); } catch (Throwable ignored) {}
            return sb.toString();
        } catch (Throwable t) {
            return "";
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }
}
