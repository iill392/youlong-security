// 界面逻辑
package com.youlong.hd;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextWatcher;
import android.text.method.ScrollingMovementMethod;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;








public final class SandboxOverlay {

    private static WindowManager wm;
    private static View root;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    
    private static java.util.concurrent.CountDownLatch decisionLatch;
    private static java.util.concurrent.atomic.AtomicReference<String> decisionResult;

    private SandboxOverlay() {}

    



    public static String runAndDecide(Context context, String analyzePath, String displayPath) {
        decisionLatch = new java.util.concurrent.CountDownLatch(1);
        decisionResult = new java.util.concurrent.atomic.AtomicReference<>();
        show(context, analyzePath, displayPath);
        try {
            decisionLatch.await(120, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        String r = decisionResult == null ? null : decisionResult.get();
        decisionLatch = null;
        decisionResult = null;
        return r == null ? "DENY" : r;
    }

    



    public static String runCommandAndDecide(Context context, String command) {
        if (context == null) return "DENY";
        File tmp = new File(context.getCacheDir(), "yl_cmd_sandbox.sh");
        try {
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
                try {
                    out.write(("#!/system/bin/sh\n" + command + "\n")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.flush();
                } finally {
                    try { out.close(); } catch (Throwable ignored) {}
                }
            } catch (Throwable t) {
                return "DENY";
            }
            return runAndDecide(context, tmp.getAbsolutePath(),
                    "命令：" + command);
        } finally {
            
            tmp.delete();
        }
    }

    public static void show(Context context, String analyzePath, String displayPath) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        if (app == null) return;
        MAIN.post(() -> {
            try {
                dismissNow();
                wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                if (wm == null) return;

                FrameLayout outer = new FrameLayout(app);
                outer.setBackgroundColor(0x66000000);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0);
                lp.gravity = Gravity.CENTER;
                lp.leftMargin = 42;
                lp.rightMargin = 42;
                int screenH = app.getResources().getDisplayMetrics().heightPixels;
                lp.height = (int) (screenH * 0.68f);

                LinearLayout card = new LinearLayout(app);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(52, 40, 52, 40);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.WHITE);
                bg.setCornerRadius(30);
                card.setBackground(bg);

                int iconSize = (int) (54 * app.getResources().getDisplayMetrics().density);
                ImageView appIcon = new ImageView(app);
                try {
                    appIcon.setImageDrawable(app.getApplicationInfo()
                            .loadIcon(app.getPackageManager()));
                } catch (Throwable ignored) {
                }
                LinearLayout.LayoutParams iconLp =
                        new LinearLayout.LayoutParams(iconSize, iconSize);
                iconLp.gravity = Gravity.CENTER_HORIZONTAL;
                iconLp.bottomMargin = (int) (8 * app.getResources().getDisplayMetrics().density);
                card.addView(appIcon, iconLp);

                TextView brand = new TextView(app);
                brand.setText("游龙安全护盾 防格机模式");
                brand.setTextSize(13);
                brand.setTypeface(Typeface.DEFAULT_BOLD);
                brand.setTextColor(0xFF666666);
                brand.setGravity(Gravity.CENTER);
                brand.setPadding(0, 0, 0, 10);
                card.addView(brand);

                TextView verdictBig = new TextView(app);
                verdictBig.setVisibility(View.GONE);
                verdictBig.setTextSize(25);
                verdictBig.setTypeface(Typeface.DEFAULT_BOLD);
                verdictBig.setTextColor(0xFFFFFFFF);
                verdictBig.setGravity(Gravity.CENTER);
                verdictBig.setPadding(0, 4, 0, 8);
                card.addView(verdictBig);

                TextView title = new TextView(app);
                title.setText("金龙引擎Pro正在分析中");
                title.setTextSize(24);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setTextColor(0xFF1A1A1A);
                title.setGravity(Gravity.CENTER);
                card.addView(title);

                TextView sub = new TextView(app);
                sub.setText("正在分析脚本行为");
                sub.setTextSize(14);
                sub.setTextColor(0xFF666666);
                sub.setGravity(Gravity.CENTER);
                sub.setPadding(0, 10, 0, 18);
                card.addView(sub);

                TextView riskLine = new TextView(app);
                riskLine.setTextSize(13);
                riskLine.setTypeface(Typeface.DEFAULT_BOLD);
                riskLine.setGravity(Gravity.CENTER);
                riskLine.setPadding(0, 0, 0, 10);
                riskLine.setVisibility(View.GONE);
                card.addView(riskLine);

                ProgressBar bar = new ProgressBar(app);
                bar.setIndeterminate(true);
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(68, 68);
                bp.gravity = Gravity.CENTER_HORIZONTAL;
                card.addView(bar, bp);

                TextView content = new TextView(app);
                content.setTextSize(14);
                content.setTextColor(0xFF333333);
                content.setPadding(0, 20, 0, 10);
                content.setMovementMethod(new ScrollingMovementMethod());
                content.setText("金龙引擎Pro正在分析中…\n\n" + (displayPath == null ? "" : displayPath));

                ScrollView contentScroll = new ScrollView(app);
                contentScroll.setFillViewport(true);
                contentScroll.addView(content);
                LinearLayout.LayoutParams csp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                csp.topMargin = 4;
                card.addView(contentScroll, csp);

                Button close = new Button(app);
                close.setText("关闭");
                close.setTextSize(15);
                close.setVisibility(View.GONE);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cp.topMargin = 14;
                card.addView(close, cp);
                close.setOnClickListener(v -> {
                    if (decisionLatch != null) {
                        if (decisionResult != null) decisionResult.set("DENY");
                        if (decisionLatch != null) decisionLatch.countDown();
                    }
                    dismiss();
                });

                LinearLayout actions = new LinearLayout(app);
                
                actions.setOrientation(LinearLayout.VERTICAL);
                actions.setVisibility(View.GONE);
                LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ap.topMargin = 14;
                card.addView(actions, ap);

                Button allow = new Button(app);
                
                styleButton(allow, 0xFF1565C0, 0xFFFFFFFF);
                SpannableStringBuilder allowText = new SpannableStringBuilder("允许执行\n");
                int tailStart = allowText.length();
                allowText.append("（执行后我们还会拦截危险行为）");
                allowText.setSpan(new ForegroundColorSpan(0xFFFFE082),
                        tailStart, allowText.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                allowText.setSpan(new AbsoluteSizeSpan(12, true),
                        tailStart, allowText.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                allow.setText(allowText);
                allow.setTextSize(15);
                allow.setTextColor(0xFFFFFFFF);
                LinearLayout.LayoutParams allowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                allowLp.topMargin = 4;
                actions.addView(allow, allowLp);

                Button deny = new Button(app);
                
                styleButton(deny, 0xFFD32F2F, 0xFFFFFFFF);
                deny.setText("拒绝执行");
                deny.setTextColor(0xFFFFFFFF);
                LinearLayout.LayoutParams denyLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                denyLp.topMargin = 8;
                actions.addView(deny, denyLp);

                
                final LinearLayout consentBox = new LinearLayout(app);
                consentBox.setOrientation(LinearLayout.VERTICAL);
                consentBox.setVisibility(View.GONE);
                consentBox.setPadding(0, 8, 0, 0);
                card.addView(consentBox, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

                final TextView consentText = new TextView(app);
                consentText.setTextSize(13);
                consentText.setTextColor(0xFF555555);
                consentText.setMovementMethod(new ScrollingMovementMethod());
                consentBox.addView(consentText, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

                final EditText consentInput = new EditText(app);
                consentInput.setHint("请输入：我已阅读并同意执行");
                consentInput.setTextSize(14);
                consentInput.setSingleLine(true);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ip.topMargin = 10;
                consentBox.addView(consentInput, ip);

                final LinearLayout consentActions = new LinearLayout(app);
                consentActions.setOrientation(LinearLayout.HORIZONTAL);
                consentActions.setPadding(0, 8, 0, 0);
                consentBox.addView(consentActions);

                final Button consentCancel = new Button(app);
                consentCancel.setText("取消");
                consentCancel.setTextSize(14);
                consentActions.addView(consentCancel, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                final Button consentOk = new Button(app);
                consentOk.setText("确定执行");
                consentOk.setTextSize(14);
                consentOk.setEnabled(false);
                consentActions.addView(consentOk, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                consentInput.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void afterTextChanged(Editable s) {
                        consentOk.setEnabled("我已阅读并同意执行".contentEquals(s));
                    }
                });
                consentCancel.setOnClickListener(v -> {
                    consentBox.setVisibility(View.GONE);
                    contentScroll.setVisibility(View.VISIBLE);
                    actions.setVisibility(View.VISIBLE);
                });
                consentOk.setOnClickListener(v -> {
                    if (!"我已阅读并同意执行".contentEquals(consentInput.getText())) return;
                    if (decisionResult != null) decisionResult.set("ALLOW");
                    dismiss();
                    if (decisionLatch != null) decisionLatch.countDown();
                });

                final ScriptSandbox.Report[] reportRef = new ScriptSandbox.Report[1];

                deny.setOnClickListener(v -> {
                    if (decisionResult != null) decisionResult.set("DENY");
                    dismiss();
                    if (decisionLatch != null) decisionLatch.countDown();
                });
                allow.setOnClickListener(v -> {
                    ScriptSandbox.Report r = reportRef[0];
                    if (r != null && r.risk >= 3 && !r.lethal) {
                        StringBuilder sb = new StringBuilder();
                        sb.append("金龙引擎Pro 已判定：危险\n\n").append(r.summary);
                        if (r.findings != null && !r.findings.isEmpty()) {
                            sb.append("\n\n检测明细：");
                            for (String f : r.findings) sb.append("\n• ").append(f);
                        }
                        sb.append("\n\n如仍要执行，请输入下方文字以确认：\n我已阅读并同意执行");
                        consentText.setText(sb.toString());
                        contentScroll.setVisibility(View.GONE);
                        actions.setVisibility(View.GONE);
                        close.setVisibility(View.GONE);
                        consentBox.setVisibility(View.VISIBLE);
                        consentInput.setText("");
                        consentInput.requestFocus();
                        return;
                    }
                    if (decisionResult != null) decisionResult.set("ALLOW");
                    dismiss();
                    if (decisionLatch != null) decisionLatch.countDown();
                });

                outer.addView(card, lp);

                WindowManager.LayoutParams wp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_DIM_BEHIND,
                        PixelFormat.TRANSLUCENT);
                wp.gravity = Gravity.CENTER;
                wp.dimAmount = 0.55f;
                root = outer;
                wm.addView(root, wp);

                final File file = new File(analyzePath == null ? "" : analyzePath);
                final String shown = displayPath == null ? analyzePath : displayPath;
                new Thread(() -> {
                    long start = System.currentTimeMillis();
                    
                    ScriptSandbox.Report report = ScriptSandbox.runAndEvaluate(app, file, shown);
                    long rest = 1200 - (System.currentTimeMillis() - start);
                    if (rest > 0) {
                        try { Thread.sleep(rest); } catch (InterruptedException ignored) {}
                    }
                    final ScriptSandbox.Report r = report;
                    
                    
                    
                    final boolean hardBlock = r.lethal || hasLethalFinding(r);
                    MAIN.post(() -> {
                        if (root == null) return;
                        reportRef[0] = r;
                        bar.setVisibility(View.GONE);
                        if (hardBlock) {
                            
                            GradientDrawable red = new GradientDrawable();
                            red.setColor(0xFFD32F2F);
                            red.setCornerRadius(30);
                            card.setBackground(red);
                            brand.setTextColor(0xFFFFFFFF);
                            verdictBig.setVisibility(View.VISIBLE);
                            verdictBig.setText("游龙安全护盾已阻止此威胁");
                            title.setText("金龙引擎Pro判定：危险");
                            title.setTextSize(17);
                            title.setTextColor(0xFFFFFFFF);
                            sub.setText("最高级危险 · 已自动阻止");
                            sub.setTextColor(0xFFFFEBEE);
                            riskLine.setVisibility(View.GONE);
                            content.setTextColor(0xFFFFFFFF);
                            content.setText(r.summary == null || r.summary.isEmpty()
                                    ? "运行期拦截记录\n\n该文件已被直接拦截"
                                    : r.summary);
                            contentScroll.setVisibility(View.VISIBLE);
                            actions.setVisibility(View.GONE);
                            consentBox.setVisibility(View.GONE);
                            close.setText("好的");
                            close.setVisibility(View.VISIBLE);
                            close.setTextColor(0xFFFFFFFF);
                            close.setTextSize(15);
                            GradientDrawable closeBg = new GradientDrawable();
                            closeBg.setColor(0xFF1565C0);
                            closeBg.setCornerRadius(22);
                            close.setBackground(closeBg);
                        } else {
                            verdictBig.setVisibility(View.GONE);
                            title.setTextSize(24);
                            StringBuilder sb = new StringBuilder();
                            sb.append("脚本：").append(r.path).append("\n\n");
                            sb.append(r.summary);
                            if (r.findings != null && !r.findings.isEmpty()) {
                                sb.append("\n\n检测明细：");
                                for (String f : r.findings) sb.append("\n• ").append(f);
                            }
                            content.setText(sb.toString());
                            contentScroll.setVisibility(View.VISIBLE);
                            if (r.risk >= 3) {
                                GradientDrawable red = new GradientDrawable();
                                red.setColor(0xFFD32F2F);
                                red.setCornerRadius(30);
                                card.setBackground(red);
                                brand.setTextColor(0xFFFFFFFF);
                                title.setText("金龙引擎Pro判定：危险");
                                title.setTextColor(0xFFFFFFFF);
                                sub.setTextColor(0xFFFFEBEE);
                                content.setTextColor(0xFFFFFFFF);
                                riskLine.setVisibility(View.VISIBLE);
                                riskLine.setText("风险等级：高");
                                riskLine.setTextColor(0xFFFFFFFF);
                                styleButton(deny, 0xFFD32F2F, 0xFFFFFFFF);
                                styleButton(allow, 0xFF1565C0, 0xFFFFFFFF);
                                consentText.setTextColor(0xFFFFFFFF);
                                consentInput.setTextColor(0xFF1A1A1A);
                                consentInput.setHintTextColor(0x99000000);
                                consentInput.setBackgroundColor(0xFFFFFFFF);
                                styleButton(consentCancel, 0xFF1565C0, 0xFFFFFFFF);
                                styleButton(consentOk, 0xFFFFFFFF, 0xFFD32F2F);
                            } else if (r.risk == 2) {
                                card.setBackground(bg);
                                brand.setTextColor(0xFF666666);
                                title.setText("金龙引擎Pro判定：中风险");
                                title.setTextColor(0xFFF57C00);
                                sub.setTextColor(0xFF666666);
                                content.setTextColor(0xFF333333);
                                riskLine.setVisibility(View.VISIBLE);
                                riskLine.setText("风险等级：中");
                                riskLine.setTextColor(0xFFF57C00);
                                styleButton(deny, 0xFFD32F2F, 0xFFFFFFFF);
                                styleButton(allow, 0xFF1565C0, 0xFFFFFFFF);
                            } else {
                                card.setBackground(bg);
                                brand.setTextColor(0xFF666666);
                                title.setText("金龙引擎Pro分析完成");
                                title.setTextColor(0xFF1B5E20);
                                sub.setTextColor(0xFF666666);
                                content.setTextColor(0xFF333333);
                                riskLine.setVisibility(View.GONE);
                                styleButton(deny, 0xFFD32F2F, 0xFFFFFFFF);
                                styleButton(allow, 0xFF1565C0, 0xFFFFFFFF);
                            }
                            sub.setText("分析完成");
                            if (decisionLatch != null) {
                                actions.setVisibility(View.VISIBLE);
                                close.setVisibility(View.GONE);
                            } else {
                                close.setText("关闭");
                                close.setVisibility(View.VISIBLE);
                                close.setTextColor(0xFF333333);
                                close.setBackgroundColor(Color.TRANSPARENT);
                            }
                        }
                    });
                }, "yl-sandbox").start();
            } catch (Throwable t) {
                try {
                    android.widget.Toast.makeText(app, "无法打开沙箱：" + t,
                            android.widget.Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public static void dismiss() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissNow();
        } else {
            MAIN.post(SandboxOverlay::dismissNow);
        }
    }

    private static void styleButton(Button b, int bgColor, int textColor) {
        if (b == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(22 * b.getResources().getDisplayMetrics().density);
        
        
        try {
            b.setBackgroundTintList(null);
        } catch (Throwable ignored) {
        }
        b.setBackground(bg);
        b.setTextColor(textColor);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);
        b.setMinHeight((int) (46 * b.getResources().getDisplayMetrics().density));
    }

    private static void dismissNow() {
        if (root != null && wm != null) {
            try { wm.removeViewImmediate(root); } catch (Throwable ignored) {}
        }
        root = null;
    }

    





    private static boolean hasLethalFinding(ScriptSandbox.Report r) {
        if (r == null || r.findings == null) return false;
        for (String f : r.findings) {
            if (f == null) continue;
            if (f.contains("格机") || f.contains("格式化") || f.contains("批量删除")
                    || f.contains("卸载/冻结/停用游龙")) return true;
        }
        return false;
    }
}
