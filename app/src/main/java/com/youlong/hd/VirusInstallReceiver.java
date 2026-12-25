// 病毒检测
package com.youlong.hd;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;















public class VirusInstallReceiver extends BroadcastReceiver {

    private static final String TAG = "VirusInstallReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (context == null || intent == null) return;
            String action = intent.getAction();
            if (!Intent.ACTION_PACKAGE_ADDED.equals(action)
                    && !Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
                return;
            }
            if (Intent.ACTION_PACKAGE_ADDED.equals(action)
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                return;
            }
            Uri data = intent.getData();
            if (data == null) return;
            String pkg = data.getSchemeSpecificPart();
            if (pkg == null || pkg.isEmpty()) return;

            Context app = context.getApplicationContext();
            if (app == null) app = context;
            final Context scanCtx = app;
            final String scanPkg = pkg;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    VirusAutoScanner.scanPackage(scanCtx, scanPkg);
                }
            }, "VirusInstallScan").start();
        } catch (Throwable tr) {
            Log.w(TAG, "安装广播处理失败", tr);
        }
    }
}
