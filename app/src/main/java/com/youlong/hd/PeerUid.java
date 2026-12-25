// 业务逻辑
package com.youlong.hd;

import java.util.HashMap;
import java.util.Map;










final class PeerUid {

    







    static final class Attr {
        static final String UNIQUE = "unique";
        static final String SHARED = "shared";
        static final String UNKNOWN = "unknown";

        final String state;
        final String pkg;
        final int count;

        Attr(String state, String pkg, int count) {
            this.state = state;
            this.pkg = pkg == null ? "" : pkg;
            this.count = count;
        }

        static final Attr UNKNOWN_ATTR = new Attr(UNKNOWN, "", 0);
    }

    private static volatile Map<Integer, Attr> uidAttrCache;
    private static volatile long uidAttrCacheAt;

    private PeerUid() {
    }

    
    static int lookup(int peerPort) {
        if (peerPort <= 0) return -1;
        try {
            String tcp = StellarUtils.runCommand(
                    "cat /proc/net/tcp /proc/net/tcp6 2>/dev/null", 2000);
            if (tcp == null || tcp.isEmpty()) return -1;
            for (String line : tcp.split("\n")) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 8) continue;
                int colon = f[1].indexOf(':');
                if (colon < 0) continue;
                int port;
                try {
                    port = Integer.parseInt(f[1].substring(colon + 1), 16);
                } catch (Throwable ignored) {
                    continue;
                }
                if (port != peerPort) continue;
                try {
                    return Integer.parseInt(f[7]);
                } catch (Throwable ignored) {
                    return -1;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    



    static Attr attribute(int uid) {
        if (uid < 0) return Attr.UNKNOWN_ATTR;
        try {
            Map<Integer, Attr> map = uidAttrCache;
            if (map == null || System.currentTimeMillis() - uidAttrCacheAt > 60_000L) {
                map = load();
                uidAttrCache = map;
                uidAttrCacheAt = System.currentTimeMillis();
            }
            Attr a = map.get(uid);
            return a == null ? Attr.UNKNOWN_ATTR : a;
        } catch (Throwable t) {
            return Attr.UNKNOWN_ATTR;
        }
    }

    
    static String packageOf(int uid) {
        Attr a = attribute(uid);
        return Attr.UNIQUE.equals(a.state) && !a.pkg.isEmpty() ? a.pkg : null;
    }

    private static Map<Integer, Attr> load() {
        Map<Integer, Attr> map = new HashMap<>();
        Map<Integer, java.util.Set<String>> pkgs = new HashMap<>();
        try {
            String out = StellarUtils.runCommand("pm list packages -U 2>/dev/null", 4000);
            if (out == null) out = "";
            for (String line : out.split("\n")) {
                String pkg = null;
                String uid = null;
                for (String part : line.trim().split("\\s+")) {
                    if (part.startsWith("package:")) pkg = part.substring("package:".length());
                    else if (part.startsWith("uid:")) uid = part.substring("uid:".length());
                }
                addPkg(pkgs, pkg, uid);
            }
            
            
            
            String pl = StellarUtils.runCommand(
                    "cat /data/system/packages.list 2>/dev/null", 5000);
            if (pl != null) {
                for (String line : pl.split("\n")) {
                    String[] f = line.trim().split("\\s+");
                    if (f.length >= 2) addPkg(pkgs, f[0], f[1]);
                }
            }
            for (Map.Entry<Integer, java.util.Set<String>> e : pkgs.entrySet()) {
                java.util.Set<String> set = e.getValue();
                if (set.size() == 1) {
                    map.put(e.getKey(), new Attr(Attr.UNIQUE, set.iterator().next(), 1));
                } else {
                    map.put(e.getKey(), new Attr(Attr.SHARED, "", set.size()));
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static void addPkg(Map<Integer, java.util.Set<String>> pkgs,
                               String pkg, String uid) {
        if (pkg == null || uid == null || pkg.isEmpty()) return;
        try {
            int u = Integer.parseInt(uid.trim());
            java.util.Set<String> set = pkgs.get(u);
            if (set == null) {
                set = new java.util.HashSet<>();
                pkgs.put(u, set);
            }
            set.add(pkg);
        } catch (Throwable ignored) {
        }
    }
}
