// 守护逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;







public final class A11yKeepAlive {

    private static final String PREFS = "shield_prefs";
    private static final String KEY = "a11y_keep_alive";
    private static final String COMPONENT =
            "com.youlong.hd/com.youlong.hd.AdSkipService";

    private A11yKeepAlive() {
    }

    public static boolean enabled(Context c) {
        if (c == null) return false;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setEnabled(Context c, boolean on) {
        if (c == null) return;
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY, on).commit();
        } catch (Throwable ignored) {
        }
    }

    

    public static void ensure(Context c) {
        if (c == null || !enabled(c)) return;
        try {
            android.content.ContentResolver cr = c.getContentResolver();
            String cur;
            boolean hasComponent;
            boolean serviceAlive;
            try {
                cur = Settings.Secure.getString(cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                hasComponent = cur != null && cur.contains(COMPONENT);
            } catch (Throwable t) {
                hasComponent = false;
                cur = null;
            }
            serviceAlive = AdSkipService.getInstance() != null;
            if (hasComponent && serviceAlive) return;

            if (hasComponent && !serviceAlive) {
                
                Log.w(TAG, "无障碍服务未运行，先关闭再重新打开");
                Settings.Secure.putString(cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "");
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            }

            String next = (cur == null || cur.trim().isEmpty())
                    ? COMPONENT : cur + ":" + COMPONENT;
            if (!next.contains(COMPONENT)) next = COMPONENT;
            Settings.Secure.putString(cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            Log.i(TAG, "已通过系统设置权限重新开启无障碍服务");
        } catch (SecurityException se) {
            Log.w(TAG, "没有修改系统设置的权限，无法恢复无障碍", se);
        } catch (Throwable t) {
            Log.w(TAG, "无障碍保活失败", t);
        }
    }

    static {
        
    }

    private static final String TAG = "A11yKeepAlive";
}
