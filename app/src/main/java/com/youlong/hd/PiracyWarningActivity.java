// 界面逻辑
package com.youlong.hd;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.security.MessageDigest;












public class PiracyWarningActivity extends Activity {

    private static final long RECHECK_INTERVAL = 2000; 
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mIsFinishing = false;

    private final Runnable mRecheckRunnable = new Runnable() {
        @Override
        public void run() {
            if (mIsFinishing) return;
            
            if (checkSignatureIndependently()) {
                
                forceExit();
                return;
            }
            mHandler.postDelayed(this, RECHECK_INTERVAL);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        

        
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window win = getWindow();
        win.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        win.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        win.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        win.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        win.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);

        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            win.setType(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY);
        }

        
        int uiFlags = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        win.getDecorView().setSystemUiVisibility(uiFlags);

        
        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xFF1A237E);
        root.setPadding(40, 60, 40, 40);

        
        TextView iconView = new TextView(this);
        iconView.setText("\u26A0\uFE0F");
        iconView.setTextSize(68);
        iconView.setGravity(Gravity.CENTER);
        iconView.setTextColor(0xFFFFF176);

        
        TextView titleView = new TextView(this);
        titleView.setText("\u8B66\u544A\uFF1A\u76D7\u7248\u8F6F\u4EF6");
        titleView.setTextSize(24);
        titleView.setTextColor(0xFFFFF176);
        titleView.setGravity(Gravity.CENTER);
        titleView.setPadding(0, 20, 0, 10);

        
        View divider = new View(this);
        divider.setBackgroundColor(0x44FFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        divLp.setMargins(20, 10, 20, 10);
        divider.setLayoutParams(divLp);

        
        TextView msgView = new TextView(this);
        msgView.setText("\u4F60\u4F7F\u7528\u7684\u8F6F\u4EF6\u4E3A\u76D7\u7248\uFF0C\u8BF7\u901A\u8FC7\u5B98\u65B9\u6E20\u9053\u4E0B\u8F7D\uFF1A\n\n\u5B98\u7F511\uFF1Ayoulong.pages.dev\n\u5B98\u7F512\uFF1Ahttps://iill392.github.io/download-youlong");
        msgView.setTextSize(17);
        msgView.setTextColor(0xFFFFFFFF);
        msgView.setGravity(Gravity.CENTER);
        msgView.setPadding(10, 16, 10, 30);
        msgView.setLineSpacing(8, 1);

        
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        btnRow.setLayoutParams(btnRowLp);

        
        Button exitBtn = new Button(this);
        exitBtn.setText("\u786E\u8BA4\u9000\u51FA");
        exitBtn.setTextSize(16);
        exitBtn.setTextColor(0xFFFFFFFF);
        exitBtn.setBackgroundColor(0xFFD32F2F);
        exitBtn.setPadding(36, 14, 36, 14);
        exitBtn.setGravity(Gravity.CENTER);
        exitBtn.setOnClickListener(v -> forceExit());
        btnRow.addView(exitBtn);

        root.addView(iconView);
        root.addView(titleView);
        root.addView(divider);
        root.addView(msgView);
        root.addView(btnRow);
        scrollView.addView(root);
        setContentView(scrollView);

        
        mHandler.postDelayed(mRecheckRunnable, RECHECK_INTERVAL);
    }

    



    private boolean checkSignatureIndependently() {
        try {
            byte[] certBytes = getCertBytes();
            if (certBytes == null) return false;

            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(certBytes);
            String hex = bytesToHex(digest);

            
            String expected = rebuildHashInline();
            return expected.equals(hex);
        } catch (Exception e) {
            return false;
        }
    }

    private byte[] getCertBytes() throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageInfo info = getPackageManager().getPackageInfo(
                    getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (info.signingInfo == null) return null;
            Signature[] sigs = info.signingInfo.getSigningCertificateHistory();
            if (sigs == null || sigs.length == 0) return null;
            return sigs[0].toByteArray();
        } else {
            @SuppressWarnings("deprecation")
            PackageInfo info = getPackageManager().getPackageInfo(
                    getPackageName(), PackageManager.GET_SIGNATURES);
            if (info.signatures == null || info.signatures.length == 0) return null;
            return info.signatures[0].toByteArray();
        }
    }

    
    private static String rebuildHashInline() {
        String[] p = new String[8];
        p[0] = xorStr("\u0006q\u0006ztz\u0001{", 0x42);
        p[1] = xorStr("\u0011egbegd\u0015", 0x21);
        p[2] = xorStr("&UUR%+*\"", 0x13);
        p[3] = xorStr("\u0010\u0014m\u0013g\u0010g\u0010", 0x55);
        p[4] = xorStr("s\u0007rts\u0005\u0008s", 0x31);
        p[5] = xorStr("4AD226B1", 0x77);
        p[6] = xorStr("N;KKN?>I", 0x0A);
        p[7] = xorStr("5D46AE2C", 0x00);
        StringBuilder sb = new StringBuilder();
        for (String s : p) sb.append(s);
        return sb.toString();
    }

    private static String xorStr(String s, int key) {
        char[] chars = s.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            chars[i] = (char) (chars[i] ^ key);
        }
        return new String(chars);
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }

    
    private void forceExit() {
        if (mIsFinishing) return;
        mIsFinishing = true;
        mHandler.removeCallbacks(mRecheckRunnable);
        finishAffinity();
        Process.killProcess(Process.myPid());
        System.exit(0);
    }

    @Override
    public void onBackPressed() {
        
    }

    @Override
    protected void onPause() {
        super.onPause();
        
        if (!mIsFinishing && !checkSignatureIndependently()) {
            
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mHandler.removeCallbacks(mRecheckRunnable);
    }
}
