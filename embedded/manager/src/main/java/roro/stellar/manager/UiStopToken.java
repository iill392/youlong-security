package roro.stellar.manager;

/** 进程内一次性 UI 停止令牌：只在内存中生成，ADB shell/其他应用读不到。 */
public final class UiStopToken {
    private static final String TOKEN = java.util.UUID.randomUUID().toString();

    private UiStopToken() {
    }

    public static String get() {
        return TOKEN;
    }
}
