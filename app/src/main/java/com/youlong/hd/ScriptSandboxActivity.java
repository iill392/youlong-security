// 界面逻辑
package com.youlong.hd;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;







public class ScriptSandboxActivity extends Activity {

    public static final String EXTRA_PATH = "script_path";
    public static final String EXTRA_DISPLAY = "display_path";

    private Handler ui;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Handler(Looper.getMainLooper());
        getWindow().setBackgroundDrawable(new ColorDrawable(0xCC000000));
        getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);

        final String path = getIntent() == null ? "" : getIntent().getStringExtra(EXTRA_PATH);
        final String display = getIntent() == null ? path
                : getIntent().getStringExtra(EXTRA_DISPLAY);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(48, 64, 48, 48);
        root.setBackgroundColor(0x22000000);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(56, 44, 56, 44);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(32);
        card.setBackground(bg);

        TextView title = new TextView(this);
        title.setText("金龙引擎Pro正在分析中");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1A1A);
        title.setGravity(Gravity.CENTER);
        card.addView(title);

        TextView sub = new TextView(this);
        sub.setText("正在分析脚本行为");
        sub.setTextSize(14);
        sub.setTextColor(0xFF666666);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, 12, 0, 24);
        card.addView(sub);

        ProgressBar bar = new ProgressBar(this);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(72, 72);
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(bar, bp);

        TextView content = new TextView(this);
        content.setTextSize(15);
        content.setTextColor(0xFF333333);
        content.setPadding(0, 28, 0, 16);
        content.setMovementMethod(new ScrollingMovementMethod());
        card.addView(content);

        final Button close = new Button(this);
        close.setText("关闭");
        close.setTextSize(16);
        close.setVisibility(android.view.View.GONE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = 20;
        card.addView(close, cp);
        close.setOnClickListener(v -> finish());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(card);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);

        final File file = new File(path == null ? "" : path);
        final String shown = display == null ? path : display;
        content.setText("金龙引擎Pro正在分析中…\n\n" + shown);

        new Thread(() -> {
            long start = System.currentTimeMillis();
            ScriptSandbox.Report report = ScriptSandbox.analyze(file, shown);
            long rest = 1200 - (System.currentTimeMillis() - start);
            if (rest > 0) {
                try { Thread.sleep(rest); } catch (InterruptedException ignored) {}
            }
            final ScriptSandbox.Report r = report;
            ui.post(() -> {
                bar.setVisibility(android.view.View.GONE);
                sub.setText("隔离分析完成");
                title.setText(r.dangerous ? "金龙引擎Pro判定：危险" : "金龙引擎Pro分析完成");
                title.setTextColor(r.dangerous ? 0xFFD32F2F : 0xFF1B5E20);
                StringBuilder sb = new StringBuilder();
                sb.append("脚本：").append(r.path).append("\n\n");
                sb.append(r.summary);
                if (r.findings != null && !r.findings.isEmpty()) {
                    sb.append("\n\n检测明细：");
                    for (String f : r.findings) sb.append("\n• ").append(f);
                }
                content.setText(sb.toString());
                close.setVisibility(android.view.View.VISIBLE);
            });
        }, "yl-sandbox").start();
    }
}
