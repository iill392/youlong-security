// 守护逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import com.youlong.hd.noroot.LegacyCleanupBridge;
import com.youlong.hd.noroot.NoRootGuard;


















final class ScriptGuard {

    private ScriptGuard() {
    }

    static boolean hasAllFiles() {
        return NoRootGuard.hasAllFiles(MainActivity.getAppContext());
    }

    
    static void requestAllFiles(Context c) {
        if (c == null || Build.VERSION.SDK_INT < 30 || NoRootGuard.hasAllFiles(c)) return;
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            } catch (Throwable ignored) {
            }
        }
    }

    





    static void ensureRunning(Context c) {
        if (c == null) return;
        LegacyCleanupBridge.migrateOnce(c);
        NoRootGuard.ensureRunning(c);
    }

    static void stop() {
        NoRootGuard.stop();
    }

    
    static void stopAndRestore(Context c) {
        NoRootGuard.stopAndRestore(c);
    }

    





    public static void approveRootExecution(String wrapperPath) {
        
    }
}
