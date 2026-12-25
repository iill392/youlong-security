// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;








public final class ShieldCore {

    private static final String PREFS = "shield_core_prefs";
    private static final String KEY_ADAPTER = "adapter";
    private static final String KEY_TIER = "tier";
    private static final String KEY_NOTES = "notes";
    private static final String KEY_ENABLED = "enabled";
    
    private static final String KEY_MANUAL_DISABLE = "manual_disable";
    private static final Object LOCK = new Object();
    private static long lastReinforceAt = 0L;

    




    public static void reinforce(Context context) {
        if (context == null) return;
        try {
            long now = System.currentTimeMillis();
            if (now - lastReinforceAt < 60_000L) return;
            Status st = status(context);
            if (!st.enabled) return;
            if (!"magisk".equals(st.adapter) && !"kernelsu".equals(st.adapter)) return;
            if (!ShieldShell.isRoot()) return;
            lastReinforceAt = now;
            enableInternal(context, false);
        } catch (Throwable ignored) {
        }
    }

    




    public static void whitelistChanged(Context context) {
        if (context == null) return;
        try {
            Status st = status(context);
            if (!st.enabled) return;
            if (!"magisk".equals(st.adapter) && !"kernelsu".equals(st.adapter)) return;
            if (!ShieldShell.isRoot()) return;
            enableInternal(context, false);
        } catch (Throwable ignored) {
        }
    }

    



    public static void reinforceNow(Context context) {
        if (context == null) return;
        try {
            Status st = status(context);
            if (!st.enabled || !"magisk".equals(st.adapter)) return;
            if (!ShieldShell.isRoot()) return;
            if (MagiskShieldAdapter.unauthorizedAllowCount(context) <= 0) return;
            synchronized (LOCK) {
                lastReinforceAt = 0L;
            }
            enableInternal(context, false);
        } catch (Throwable ignored) {
        }
    }

    public static final class Status {
        public final boolean enabled;
        public final String adapter;
        public final ShieldTier tier;
        public final String notes;

        Status(boolean enabled, String adapter, ShieldTier tier, String notes) {
            this.enabled = enabled;
            this.adapter = adapter == null ? "" : adapter;
            this.tier = tier == null ? ShieldTier.L0 : tier;
            this.notes = notes == null ? "" : notes;
        }

        public String text() {
            return "Shield " + tier.desc() + " · " + (adapter.isEmpty() ? "未选择适配器" : adapter)
                    + (notes.isEmpty() ? "" : " · " + notes);
        }
    }

    private ShieldCore() {}

    public static List<ShieldAdapter> adapters() {
        List<ShieldAdapter> list = new ArrayList<>();
        list.add(new MagiskShieldAdapter());
        list.add(new KsuShieldAdapter());
        list.add(new APatchShieldAdapter());
        list.add(new GenericShieldAdapter());
        return list;
    }

    
    public static Status enable(Context context) {
        return enableInternal(context, true);
    }

    
    public static void arm(Context context) {
        if (context == null) return;
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_MANUAL_DISABLE, false).apply();
        } catch (Throwable ignored) {
        }
    }

    private static boolean manualDisabled(Context context) {
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_MANUAL_DISABLE, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Status enableInternal(Context context, boolean clearManual) {
        synchronized (LOCK) {
            if (context == null) return new Status(false, "", ShieldTier.L0, "");
            if (clearManual) {
                try {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putBoolean(KEY_MANUAL_DISABLE, false).apply();
                } catch (Throwable ignored) {
                }
            }
            try {
                ShieldCapability best = null;
                StringBuilder diag = new StringBuilder();
                for (ShieldAdapter a : adapters()) {
                    ShieldCapability cap = null;
                    try {
                        cap = a.probe(context);
                    } catch (Throwable ignored) {
                    }
                    
                    
                    diag.append(a.id()).append(" tier=")
                            .append(cap == null ? "null" : cap.tier.code)
                            .append(" notes=")
                            .append(cap == null ? "-" : cap.notes)
                            .append('\n');
                    if (cap != null && cap.tier.level > 0
                            && (best == null || cap.tier.level > best.tier.level)) {
                        best = cap;
                    }
                }
                try {
                    ShieldShell.writeFile(ShieldShell.CONF + "/probe.txt", diag.toString());
                } catch (Throwable ignored) {
                }
                if (best == null) {
                    save(context, false, "", ShieldTier.L0, "no adapter");
                    ShieldAudit.record(context, "core", -1, "",
                            "probe", "", "DENIED", "no usable root adapter");
                    return status(context);
                }
                ShieldAdapter chosen = null;
                for (ShieldAdapter a : adapters()) {
                    if (a.id().equals(best.adapterId)) {
                        chosen = a;
                        break;
                    }
                }
                boolean ok = false;
                if (chosen != null) {
                    try {
                        ok = chosen.deployCore(context, best) && chosen.apply(context, best);
                    } catch (Throwable ignored) {
                    }
                }
                android.util.Log.d("YLShield", "enable chose=" + best.adapterId
                        + " tier=" + best.tier.code + " ok=" + ok);
                save(context, ok, best.adapterId, best.tier, best.notes);
                ShieldAudit.record(context, "core", -1, "",
                        "enable", "", ok ? "ALLOW" : "DENIED", best.toJson());
                return status(context);
            } catch (Throwable t) {
                save(context, false, "", ShieldTier.L0, "probe exception");
                return status(context);
            }
        }
    }

    
    public static void ensureInitialized(Context context) {
        if (context == null) return;
        try {
            
            
            
            for (int i = 0; i < 6 && !ShieldShell.isRoot(); i++) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
            Status st = status(context);
            if (st.enabled) {
                
                
                String stripped = ShieldShell.run(
                        "cat /data/adb/shield/conf/stripped 2>/dev/null", 3000).trim();
                boolean need = "generic".equals(st.adapter) || !"1".equals(stripped);
                if (need && ShieldShell.isRoot()) {
                    enableInternal(context, false);
                } else if (need) {
                    android.util.Log.d("YLShield", "ensure skip reprobe: root 未就绪 adapter="
                            + st.adapter + " stripped=" + stripped);
                }
                return;
            }
            
            
            if (manualDisabled(context)) {
                android.util.Log.d("YLShield", "manual_disable=1，跳过自动收权");
                return;
            }
            if (!ShieldShell.isRoot()) return;
            enable(context);
        } catch (Throwable ignored) {
        }
    }

    public static Status status(Context context) {
        if (context == null) return new Status(false, "", ShieldTier.L0, "");
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return new Status(sp.getBoolean(KEY_ENABLED, false),
                    sp.getString(KEY_ADAPTER, ""),
                    ShieldTier.fromCode(sp.getString(KEY_TIER, "L0")),
                    sp.getString(KEY_NOTES, ""));
        } catch (Throwable t) {
            return new Status(false, "", ShieldTier.L0, "");
        }
    }

    public static String summary(Context context) {
        try {
            return status(context).text();
        } catch (Throwable t) {
            return "Shield L0";
        }
    }

    public static boolean health(Context context) {
        if (context == null) return false;
        Status st = status(context);
        if (!st.enabled) return false;
        for (ShieldAdapter a : adapters()) {
            if (a.id().equals(st.adapter)) {
                try {
                    return a.health(context);
                } catch (Throwable t) {
                    return false;
                }
            }
        }
        return false;
    }

    public static boolean disable(Context context) {
        synchronized (LOCK) {
            if (context == null) return false;
            Status st = status(context);
            boolean ok = true;
            for (ShieldAdapter a : adapters()) {
                if (a.id().equals(st.adapter)) {
                    try {
                        ok = a.restore(context);
                    } catch (Throwable t) {
                        ok = false;
                    }
                    break;
                }
            }
            
            
            
            if (!"magisk".equals(st.adapter) && !"kernelsu".equals(st.adapter)) {
                try {
                    ok = new MagiskShieldAdapter().restore(context) && ok;
                } catch (Throwable t) {
                    ok = false;
                }
            }
            save(context, false, st.adapter, ShieldTier.L0, "disabled");
            try {
                
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putBoolean(KEY_MANUAL_DISABLE, true).apply();
            } catch (Throwable ignored) {
            }
            ShieldAudit.record(context, "core", -1, "",
                    "disable", "", ok ? "ALLOW" : "DENIED", st.adapter);
            return ok;
        }
    }

    private static void save(Context context, boolean enabled, String adapter,
                             ShieldTier tier, String notes) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_ENABLED, enabled)
                    .putString(KEY_ADAPTER, adapter == null ? "" : adapter)
                    .putString(KEY_TIER, (tier == null ? ShieldTier.L0 : tier).code)
                    .putString(KEY_NOTES, notes == null ? "" : notes)
                    .apply();
        } catch (Throwable ignored) {
        }
    }
}
