// 特权逻辑
package com.youlong.hd;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import dalvik.system.DexClassLoader;










public final class PhoenixBinderBridge {

    private static final String LOG = "/data/local/tmp/phoenix_binder_bridge.log";
    private static final String PORT_FILE =
            "/sdcard/Android/data/com.youlong.hd/files/youlong_guard.port";
    private static final String TOKEN_FILE = "/data/local/tmp/youlong_guard.token";
    private static final String DESCRIPTOR = "com.phoenix.host.bridge.IPrivileged";

    private static volatile String phoenixApk;

    public static void main(String[] args) {
        try {
            phoenixApk = System.getenv("PHOENIX_APK");
            setProcessName("phoenix_bridge");
            
            
            
            try {
                FileWriter pf = new FileWriter("/data/local/tmp/youlong_fake_bridge.pid");
                pf.write(String.valueOf(Process.myPid()));
                pf.close();
            } catch (Throwable ignored) {}
            log("fake IPrivileged 启动 uid=" + Process.myUid()
                    + " phoenix=" + phoenixApk);
            final IBinder binder = new FakePrivileged();

            if (phoenixApk == null || !new File(phoenixApk).canRead()) {
                log("PHOENIX_APK 不可读");
                return;
            }

            DexClassLoader loader = new DexClassLoader(
                    phoenixApk, "/data/local/tmp", null, null);
            Class<?> clazz = Class.forName(
                    "com.phoenix.host.bridge.PrivilegedBridge", true, loader);
            Object bridge = clazz.getDeclaredConstructor().newInstance();
            Method tryPush = clazz.getDeclaredMethod("tryPush", IBinder.class);
            tryPush.setAccessible(true);
            Method tryPushOne = null;
            try {
                tryPushOne = clazz.getDeclaredMethod(
                        "tryPushOne", IBinder.class, String.class, boolean.class);
                tryPushOne.setAccessible(true);
            } catch (Throwable ignored) {}
            final Method pushOne = tryPushOne;
            final String[] authorities = {
                    "com.phoenix.host.bridge_7x2k9m4q",
                    "com.phoenix.nshell.bridge_7x2k9m4q"
            };

            
            
            
            boolean lastOk = false;
            while (true) {
                try {
                    Object ok = tryPush.invoke(bridge, binder);
                    boolean nowOk = Boolean.TRUE.equals(ok);
                    if (nowOk != lastOk) {
                        log("tryPush=" + ok);
                        lastOk = nowOk;
                    }
                    if (pushOne != null) {
                        for (String authority : authorities) {
                            try {
                                Object r = pushOne.invoke(bridge, binder, authority, true);
                                boolean rok = Boolean.TRUE.equals(r);
                                if (rok != lastOk || !rok) {
                                    log("tryPushOne " + authority + "=" + r);
                                }
                            } catch (Throwable tr) {
                                log("tryPushOne " + authority + " 异常: " + tr);
                            }
                        }
                    }
                } catch (Throwable tr) {
                    log("tryPush 异常: " + tr);
                }
                
                try { Thread.sleep(lastOk ? 10000L : 2000L); } catch (InterruptedException e) { break; }
            }
        } catch (Throwable tr) {
            log("main 异常: " + tr);
        }
    }

    private static void setProcessName(String name) {
        try {
            Method m = Process.class.getDeclaredMethod("setArgV0", String.class);
            m.setAccessible(true);
            m.invoke(null, name);
        } catch (Throwable ignored) {}
    }

    private static int readGuardPort() {
        try (BufferedReader br = new BufferedReader(new FileReader(PORT_FILE))) {
            return Integer.parseInt(br.readLine().trim());
        } catch (Throwable tr) {
            return -1;
        }
    }

    private static String readGuardToken() {
        try (BufferedReader br = new BufferedReader(new FileReader(TOKEN_FILE))) {
            return br.readLine();
        } catch (Throwable tr) {
            return null;
        }
    }

    private static String callGuard(int callerUid, String command) {
        int port = readGuardPort();
        String token = readGuardToken();
        if (port <= 0 || token == null || token.isEmpty()) return "";
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(120000);
            OutputStream os = s.getOutputStream();
            
            
            os.write((token + "\n" + callerUid + "\n" + command + "\n").getBytes("UTF-8"));
            os.flush();
            s.shutdownOutput();
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Throwable tr) {
            return "Operation not permitted by YouLong Shield: " + tr;
        }
    }

    private static final class FakePrivileged extends Binder {
        @Override public String getInterfaceDescriptor() { return DESCRIPTOR; }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            try {
                if (code == INTERFACE_TRANSACTION) {
                    reply.writeString(DESCRIPTOR);
                    return true;
                }
                data.enforceInterface(DESCRIPTOR);
                switch (code) {
                    case 1: { 
                        String cmd = data.readString();
                        int callerUid = -1;
                        try { callerUid = android.os.Binder.getCallingUid(); } catch (Throwable ignored) {}
                        log("exec(uid=" + callerUid + "): " + cmd);
                        String out = callGuard(callerUid, cmd);
                        reply.writeNoException();
                        reply.writeString(out == null ? "" : out);
                        return true;
                    }
                    case 2: { 
                        reply.writeNoException();
                        reply.writeInt(2000);
                        return true;
                    }
                    case 3: { 
                        reply.writeNoException();
                        reply.writeString("1.11.0");
                        return true;
                    }
                    case 4: { 
                        data.readString();
                        data.createByteArray();
                        data.readInt();
                        reply.writeNoException();
                        reply.writeInt(1);
                        return true;
                    }
                    case 5: { 
                        data.readString();
                        reply.writeNoException();
                        reply.writeInt(0);
                        return true;
                    }
                    default:
                        return super.onTransact(code, data, reply, flags);
                }
            } catch (Throwable tr) {
                log("onTransact 异常: " + tr);
                return false;
            }
        }
    }

    private static void log(String msg) {
        try {
            String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
                    .format(new Date()) + " " + msg + "\n";
            FileWriter fw = new FileWriter(LOG, true);
            fw.write(line);
            fw.close();
        } catch (Throwable ignored) {}
    }
}
