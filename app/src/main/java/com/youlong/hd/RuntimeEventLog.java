// 业务逻辑
package com.youlong.hd;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;







public final class RuntimeEventLog {

    private static final String TAG = "RuntimeEventLog";
    private static final String FILE_NAME = "runtime_events.log";
    private static final long MAX_BYTES = 512 * 1024L;
    private static final Object LOCK = new Object();

    private RuntimeEventLog() {
    }

    public static File file(Context context) {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) return new File(context.getFilesDir(), FILE_NAME);
        return new File(dir, FILE_NAME);
    }

    public static void log(Context context, String source, String message) {
        if (context == null) return;
        try {
            String line = "[" + new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA)
                    .format(new Date()) + "] [" + source + "] " + message;
            append(context.getApplicationContext(), line);
            
            FullActionLog.log(context, "RT-" + source, message);
        } catch (Throwable tr) {
            Log.w(TAG, "写运行日志失败", tr);
        }
    }

    
    public static void append(Context context, String line) {
        synchronized (LOCK) {
            try {
                File f = file(context);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                if (f.isFile() && f.length() > MAX_BYTES) {
                    File old = new File(f.getParentFile(), FILE_NAME + ".1");
                    if (old.exists()) old.delete();
                    f.renameTo(old);
                }
                try (FileOutputStream out = new FileOutputStream(f, true)) {
                    out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable tr) {
                Log.w(TAG, "追加运行日志失败", tr);
            }
        }
    }
}
