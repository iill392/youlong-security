// 业务逻辑
package com.youlong.hd.noroot;

import android.content.Context;
import android.content.SharedPreferences;







public final class LegacyCleanupBridge {

    private static final String PREFS = "no_root_guard";
    private static final String KEY_DONE = "legacy_migrated_v3";

    private LegacyCleanupBridge() {
    }

    public static void migrateOnce(final Context c) {
        if (c == null) return;
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp.getBoolean(KEY_DONE, false)) return;
            sp.edit().putBoolean(KEY_DONE, true).apply();
            final Context app = c.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        int n = LegacyCleanup.migrate(app);
                        if (n > 0) {
                            com.youlong.hd.RuntimeEventLog.log(app, "NOROOT",
                                    "LEGACY_RESTORE 已还原旧版包装 " + n + " 个脚本");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "yl-noroot-legacy").start();
        } catch (Throwable ignored) {
        }
    }
}
