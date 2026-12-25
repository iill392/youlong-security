package com.phoenix.host.bridge;

/**
 * 由 PHOENIX 的 libphoenix.so 启动器加载。
 *
 * libphoenix.so 会执行：
 *   app_process -Djava.class.path=<--apk> ... com.phoenix.host.bridge.PrivilegedBridge
 *
 * 我们把 --apk 指向游龙 APK，启动器就会加载这个同名类。
 * 它的 main 进入我们的 fake IPrivileged Binder。
 */
public final class PrivilegedBridge {
    public static void main(String[] args) {
        com.youlong.hd.PhoenixBinderBridge.main(args);
    }
}
