// 界面逻辑
package com.youlong.hd;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
















public final class DeleteApprovalOverlay {

    
    public static final String ALLOW_ONCE = "ALLOW";
    
    public static final String ALLOW_SESSION = "ALWAYS_ALLOW";
    public static final String DENY_USER = "DENY_USER";
    public static final String DENY_TIMEOUT = "DENY_TIMEOUT";
    public static final String DENY_ORPHANED = "DENY_ORPHANED";
    public static final String NO_UI = "NO_UI";

    
    public static final long TIMEOUT_MS = 20_000L;

    private static final Map<String, Live> ACTIVE = new ConcurrentHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final class Live {
        final String id;
        final View root;
        final WindowManager wm;
        final CountDownLatch latch;
        final AtomicReference<String> decided;
        final AtomicBoolean done;
        TextView countdown;
        Runnable ticker;

        Live(String id, View root, WindowManager wm, CountDownLatch latch,
             AtomicReference<String> decided, AtomicBoolean done) {
            this.id = id;
            this.root = root;
            this.wm = wm;
            this.latch = latch;
            this.decided = decided;
            this.done = done;
        }
    }

    private DeleteApprovalOverlay() {
    }

    










    public static String ask(Context context, String id, String op, String path,
                             String src, String pkg) {
        if (context == null || id == null || id.isEmpty()) return NO_UI;
        boolean noWindow = !Settings.canDrawOverlays(context)
                && AdSkipService.accessibilityOverlayType() == -1;
        
        
        if (noWindow) {
            String adb = ApprovalActivity.askByAdb(context, id, "删除操作确认",
                    "操作：" + op + "\n目标：" + path + "\n来源：" + (pkg == null ? "未知" : pkg));
            if ("allow".equals(adb)) return ALLOW_ONCE;
            if ("deny".equals(adb)) return DENY_USER;
            return NO_UI;
        }
        
        if (!Settings.canDrawOverlays(context) && AdSkipService.accessibilityOverlayType() == -1) return NO_UI;
        final Context app = context.getApplicationContext() == null
                ? context : context.getApplicationContext();
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> decided = new AtomicReference<>(null);
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                show(app, id, op, path, src, pkg, decided, latch);
            }
        });
        try {
            latch.await(TIMEOUT_MS + 1500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String v = decided.get();
        if (v == null) {
            
            closeById(id, DENY_TIMEOUT);
            return DENY_TIMEOUT;
        }
        return v;
    }

    


    public static void closeById(String id, String reason) {
        if (id == null || id.isEmpty()) return;
        final Live live = ACTIVE.get(id);
        if (live == null) return;
        final String r = reason == null ? DENY_ORPHANED : reason;
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                finish(live, r);
            }
        });
    }

    private static void show(Context app, String id, String op, String path,
                             String src, String pkg,
                             AtomicReference<String> decided, CountDownLatch latch) {
        
        
        final boolean canOverlay = Settings.canDrawOverlays(app);
        WindowManager wm = (canOverlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? (WindowManager) app.getSystemService(Context.WINDOW_SERVICE)
                : AdSkipService.getOverlayWindowManager(app);
        if (wm == null) {
            decided.compareAndSet(null, NO_UI);
            latch.countDown();
            return;
        }
        try {
            final FrameLayout outer = new FrameLayout(app);
            outer.setBackgroundColor(0x66000000);

            final ScrollView scroll = new ScrollView(app);
            scroll.setFillViewport(true);

            final LinearLayout card = new LinearLayout(app);
            card.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(app, 22);
            card.setPadding(pad, pad, pad, pad);
            GradientDrawable bg = new GradientDrawable();
            
            
            bg.setColor(0xFF1E1E1E);
            bg.setCornerRadius(dp(app, 16));
            card.setBackground(bg);

            TextView title = new TextView(app);
            final boolean isWrite = "write".equalsIgnoreCase(op);
            title.setText(isWrite ? "修改系统文件" : "删除关键数据");
            title.setTextSize(20);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(0xFFFF6B6B);
            title.setGravity(Gravity.CENTER);
            title.setPadding(0, 0, 0, dp(app, 6));
            card.addView(title);

            TextView sub = new TextView(app);
            sub.setText(isWrite
                    ? "游龙安全护盾拦截到一次系统文件修改，是否允许？"
                    : "游龙安全护盾拦截到一次关键数据删除，是否允许？");
            sub.setTextSize(13);
            sub.setTextColor(0xFFDDDDDD);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, 0, 0, dp(app, 12));
            card.addView(sub);

            
            
            TextView detail = new TextView(app);
            StringBuilder sb = new StringBuilder();
            sb.append("操作：").append(safe(op, "unlink")).append('\n');
            sb.append("路径：").append(safe(path, "(未知)")).append('\n');
            sb.append("来源应用：").append(safe(pkg, "未知来源")).append('\n');
            sb.append("来源命令：").append(safe(src, "(未提供)"));
            detail.setText(sb.toString());
            detail.setTextSize(12);
            detail.setTextColor(0xFFFFE08A);
            detail.setTypeface(Typeface.MONOSPACE);
            detail.setTextIsSelectable(true);
            detail.setPadding(dp(app, 10), dp(app, 10), dp(app, 10), dp(app, 10));
            GradientDrawable detailBg = new GradientDrawable();
            detailBg.setColor(0xFF2A2A2A);
            detailBg.setCornerRadius(dp(app, 10));
            detail.setBackground(detailBg);
            card.addView(detail, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView warn = new TextView(app);
            warn.setText(isWrite
                    ? "允许后会立即写入系统文件，可能影响系统稳定性。"
                    : "允许后该删除会立即执行，且无法自动恢复。");
            warn.setTextSize(12);
            warn.setTextColor(0xFFFF9F9F);
            warn.setGravity(Gravity.CENTER);
            warn.setPadding(0, dp(app, 10), 0, dp(app, 4));
            card.addView(warn);

            final TextView countdown = new TextView(app);
            countdown.setText("剩余 " + (TIMEOUT_MS / 1000L) + " 秒，超时自动拒绝");
            countdown.setTextSize(12);
            countdown.setTextColor(0xFFBBBBBB);
            countdown.setGravity(Gravity.CENTER);
            countdown.setPadding(0, 0, 0, dp(app, 12));
            card.addView(countdown);

            Button allowOnce = buildButton(app, "允许", 0xFF2E7D32, 0xFFFFFFFF);
            Button deny = buildButton(app, "拒绝", 0xFF8E2A2A, 0xFFFFFFFF);
            card.addView(allowOnce);
            card.addView(deny);

            scroll.addView(card);
            outer.addView(scroll, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= 26
                            ? (canOverlay
                                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                                : (AdSkipService.accessibilityOverlayType() != -1
                                    ? AdSkipService.accessibilityOverlayType()
                                    : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY))
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }

            wm.addView(outer, lp);

            final Live live = new Live(id, outer, wm, latch, decided, new AtomicBoolean(false));
            live.countdown = countdown;
            if (id != null && !id.isEmpty()) {
                ACTIVE.put(id, live);
                
                writeUi(app, id);
            }
            allowOnce.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish(live, ALLOW_ONCE);
                }
            });
            deny.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish(live, DENY_USER);
                }
            });
            
            live.ticker = new Runnable() {
                int left = (int) (TIMEOUT_MS / 1000L);

                @Override
                public void run() {
                    if (live.done.get()) return;
                    left--;
                    if (left <= 0) {
                        finish(live, DENY_TIMEOUT);
                        return;
                    }
                    TextView tv = live.countdown;
                    if (tv != null) {
                        tv.setText("剩余 " + left + " 秒，超时自动拒绝");
                    }
                    MAIN.postDelayed(this, 1000L);
                }
            };
            MAIN.postDelayed(live.ticker, 1000L);
        } catch (Throwable t) {
            
            decided.compareAndSet(null, NO_UI);
            latch.countDown();
            try {
                RuntimeEventLog.log(app, "ROOT", "删除审批卡创建失败: " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    
    private static void finish(Live live, String reason) {
        if (live == null || !live.done.compareAndSet(false, true)) return;
        live.decided.compareAndSet(null, reason);
        try {
            if (live.ticker != null) MAIN.removeCallbacks(live.ticker);
        } catch (Throwable ignored) {
        }
        try {
            live.wm.removeViewImmediate(live.root);
        } catch (Throwable ignored) {
        }
        if (live.id != null && !live.id.isEmpty()) ACTIVE.remove(live.id, live);
        live.latch.countDown();
    }

    
    private static void writeUi(Context app, String id) {
        try {
            java.io.File d = RootBrokerNotice.dir(app);
            java.io.File f = new java.io.File(d, "ui_" + id);
            java.io.File tmp = new java.io.File(d, "ui_" + id + "." + System.nanoTime() + ".tmp");
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("id", id);
            o.put("createdAt", System.currentTimeMillis());
            o.put("pid", android.os.Process.myPid());
            o.put("kind", "delete");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp);
            try {
                fo.write(o.toString().getBytes("UTF-8"));
                fo.flush();
            } finally {
                try {
                    fo.close();
                } catch (Throwable ignored) {
                }
            }
            if (!tmp.renameTo(f)) tmp.delete();
            f.setReadable(true, false);
        } catch (Throwable ignored) {
        }
    }

    private static Button buildButton(Context app, String text, int bgColor, int fgColor) {
        Button b = new Button(app);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setTextColor(fgColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(app, 10));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(app, 8);
        b.setLayoutParams(lp);
        return b;
    }

    





    public static void showBlocked(Context context, String op, String path) {
        if (context == null) return;
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        try {
            if (!Settings.canDrawOverlays(app)) {
                android.widget.Toast.makeText(app, ApprovalPolicy.MSG_TERMINAL,
                        android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            final WindowManager wm = AdSkipService.getOverlayWindowManager(app);
            if (wm == null) return;
            LinearLayout card = new LinearLayout(app);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(app, 18), dp(app, 16), dp(app, 18), dp(app, 16));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.WHITE);
            bg.setCornerRadius(dp(app, 16));
            card.setBackground(bg);

            TextView title = new TextView(app);
            title.setText(ApprovalPolicy.MSG_BLOCKED_TITLE);
            title.setTextSize(17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(Color.parseColor("#FF3B30"));
            card.addView(title);

            TextView body = new TextView(app);
            body.setText("已拦截" + safe(op, "删除") + "：\n" + (path == null ? "" : path)
                    + "\n\n" + ApprovalPolicy.MSG_TERMINAL);
            body.setTextSize(13);
            body.setTextColor(Color.parseColor("#3C3C43"));
            body.setPadding(0, dp(app, 8), 0, 0);
            card.addView(body);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26
                            ? (AdSkipService.accessibilityOverlayType() != -1
                                ? AdSkipService.accessibilityOverlayType()
                                : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            wm.addView(card, lp);
            MAIN.postDelayed(() -> {
                try {
                    wm.removeView(card);
                } catch (Throwable ignored) {
                }
            }, 4000L);
        } catch (Throwable t) {
            try {
                android.widget.Toast.makeText(app, ApprovalPolicy.MSG_TERMINAL,
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    private static String safe(String s, String def) {
        return s == null || s.trim().isEmpty() ? def : s.trim();
    }
}
