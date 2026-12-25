// 界面逻辑
package com.youlong.hd;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;





public class RuntimeLogActivity extends Activity {

    private TextView logView;
    private ScrollView scrollView;
    private long lastModified = -1L;    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refresh(false);
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.WHITE);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF5F6F8);
        root.setFitsSystemWindows(true);

        root.addView(buildHeader());
        root.addView(buildBody());

        setContentView(root);
        logView = (TextView) root.findViewWithTag("logText");
        scrollView = (ScrollView) root.findViewWithTag("logScroll");
        refresh(true);
        handler.postDelayed(refreshTask, 2000);
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.WHITE);
        header.setPadding(dp(12), dp(10) + statusBarHeight(), dp(14), dp(10));

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextColor(0xFF172033);
        back.setTextSize(22);
        back.setPadding(dp(8), dp(6), dp(14), dp(6));
        back.setOnClickListener(v -> finish());
        header.addView(back);

        TextView title = new TextView(this);
        title.setText("完整日志");
        title.setTextColor(0xFF172033);
        title.setTextSize(19);
        title.setTypeface(null, Typeface.BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(title);

        TextView copy = new TextView(this);
        copy.setText("复制");
        copy.setTextColor(0xFF1565C0);
        copy.setTextSize(14);
        copy.setTypeface(null, Typeface.BOLD);
        copy.setPadding(dp(10), dp(8), dp(10), dp(8));
        copy.setOnClickListener(v -> {
            try {
                
                String text = FullActionLog.buildFullLog(this);
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("游龙完整日志", text));
                }
                FullActionLog.log(this, "SYS", "从完整日志页复制 chars=" + text.length());
                Toast.makeText(this, "完整日志已复制（" + text.length() + " 字符）",
                        Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                Toast.makeText(this, "复制失败: " + t, Toast.LENGTH_SHORT).show();
            }
        });
        header.addView(copy);

        TextView refresh = new TextView(this);
        refresh.setText("刷新");
        refresh.setTextColor(0xFF1565C0);
        refresh.setTextSize(14);
        refresh.setTypeface(null, Typeface.BOLD);
        refresh.setPadding(dp(10), dp(8), dp(10), dp(8));
        refresh.setOnClickListener(v -> refresh(true));
        header.addView(refresh);

        TextView clear = new TextView(this);
        clear.setText("清空");
        clear.setTextColor(0xFFE53935);
        clear.setTextSize(14);
        clear.setPadding(dp(10), dp(8), dp(4), dp(8));
        clear.setOnClickListener(v -> {
            File f = FullActionLog.file(this);
            if (f.exists()) f.delete();
            File old = new File(f.getParentFile(), f.getName() + ".1");
            if (old.exists()) old.delete();
            FullActionLog.log(this, "SYS", "完整日志已清空");
            refresh(true);
            Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show();
        });
        header.addView(clear);
        return header;
    }

    private View buildBody() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(14), dp(12), dp(14), dp(12));
        wrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        TextView hint = new TextView(this);
        hint.setText("记录点击、开关、模式、守护启停、触发、权限、配对与服务端全过程；点「复制」导出完整日志");
        hint.setTextColor(0xFF7B8499);
        hint.setTextSize(11);
        hint.setPadding(dp(4), 0, dp(4), dp(8));
        wrap.addView(hint);

        ScrollView scroll = new ScrollView(this);
        scroll.setTag("logScroll");
        scroll.setFillViewport(true);
        scroll.setBackground(roundRect(Color.WHITE, 12));
        scroll.setPadding(dp(12), dp(12), dp(12), dp(12));

        TextView tv = new TextView(this);
        tv.setTag("logText");
        tv.setTextColor(0xFF172033);
        tv.setTextSize(11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(dp(2), 1f);
        scroll.addView(tv);
        wrap.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return wrap;
    }

    private void refresh(boolean force) {
        try {
            File f = FullActionLog.file(this);
            if (!force && f.lastModified() == lastModified) return;
            lastModified = f.lastModified();
            
            String text = FullActionLog.readFileTail(f, 512 * 1024);
            if (text.isEmpty()) {
                text = "暂无完整日志";
            } else {
                String[] lines = text.split("\n");
                if (lines.length > 1200) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = lines.length - 1200; i < lines.length; i++) {
                        if (lines[i].isEmpty()) continue;
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(lines[i]);
                    }
                    text = sb.toString();
                }
            }
            logView.setText(text);
            if (scrollView != null) {
                scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
            }
        } catch (Throwable tr) {
            logView.setText("读取日志失败: " + tr);
        }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(radius));
        d.setColor(color);
        return d;
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(refreshTask);
        super.onDestroy();
    }
}
