// 界面逻辑
package com.youlong.hd;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;


public class ApprovalActivity extends Activity {
    private static final Map<String, CompletableFuture<String>> WAITERS = new ConcurrentHashMap<>();

    public static String askByAdb(Context ctx, String id, String title, String body) {
        if (ctx == null || id == null) return null;
        CompletableFuture<String> f = new CompletableFuture<>();
        WAITERS.put(id, f);
        try {
            String cmd = "am start -n " + ctx.getPackageName() + "/.ApprovalActivity"
                    + " --es id " + shellQuote(id)
                    + " --es title " + shellQuote(title == null ? "" : title)
                    + " --es body " + shellQuote(body == null ? "" : body);
            String out = null;
            try {
                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    out = StellarUtils.runCommand(cmd, 8000);
                }
            } catch (Throwable ignored) {}
            if (out == null || out.startsWith("ERROR")) {
                try { out = RootProxy.runAsRoot(cmd, 8000); } catch (Throwable ignored) {}
            }
            if (out == null || out.startsWith("ERROR")) return null;
            return f.get(25, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
            return null;
        } finally {
            WAITERS.remove(id);
        }
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String id = getIntent().getStringExtra("id");
        String title = getIntent().getStringExtra("title");
        String body = getIntent().getStringExtra("body");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);
        root.setBackgroundColor(0xFFF7F7FA);
        TextView t = new TextView(this);
        t.setText(title == null ? "命令执行确认" : title);
        t.setTextColor(Color.BLACK); t.setTextSize(22); t.setGravity(Gravity.CENTER);
        root.addView(t);
        TextView c = new TextView(this);
        c.setText(body == null ? "" : body);
        c.setTextColor(Color.DKGRAY); c.setTextSize(15); c.setPadding(0, 20, 0, 24);
        root.addView(c);
        
        TextView wl = new TextView(this);
        wl.setText("若你信任此应用，请加入白名单");
        wl.setTextColor(Color.GRAY); wl.setTextSize(13); wl.setGravity(Gravity.CENTER);
        wl.setPadding(0, 0, 0, 16);
        root.addView(wl);
        Button allow = new Button(this);
        allow.setText("允许"); allow.setTextSize(18);
        allow.setOnClickListener(v -> finishWith(id, "allow"));
        root.addView(allow);
        Button deny = new Button(this);
        deny.setText("拒绝"); deny.setTextSize(18);
        deny.setOnClickListener(v -> finishWith(id, "deny"));
        root.addView(deny);
        setContentView(root);
    }

    private void finishWith(String id, String result) {
        if (id != null) {
            CompletableFuture<String> f = WAITERS.get(id);
            if (f != null) f.complete(result);
        }
        finish();
    }

    @Override public void onBackPressed() { finishWith(getIntent().getStringExtra("id"), "deny"); }
}
