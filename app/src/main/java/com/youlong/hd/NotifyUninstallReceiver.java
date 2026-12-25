// 业务逻辑
package com.youlong.hd;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;





public class NotifyUninstallReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        final String pkg = intent.getStringExtra("target_pkg");
        if (pkg == null || pkg.isEmpty()) return;

        
        try {
            Intent u = new Intent(Intent.ACTION_UNINSTALL_PACKAGE);
            u.setData(Uri.parse("package:" + pkg));
            u.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            u.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(u);
        } catch (Exception ignored) {}

        
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Intent s = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                    s.setData(Uri.parse("package:" + pkg));
                    s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(s);
                } catch (Exception ignored) {}
            }
        }, 5000);
    }
}
