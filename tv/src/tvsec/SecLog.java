package tvsec;

/** 日志出口：Android 上走 logcat，纯 JVM 自测时回退到 stdout。 */
public final class SecLog {
    private SecLog() {}
    private static final String TAG = "SecV2";

    public static void e(String who, String msg) { emit("E", who, msg); }
    public static void w(String who, String msg) { emit("W", who, msg); }
    public static void i(String who, String msg) { emit("I", who, msg); }

    private static void emit(String level, String who, String msg) {
        try {
            Class<?> c = Class.forName("android.util.Log");
            c.getMethod(level.toLowerCase(), String.class, String.class)
                    .invoke(null, TAG, who + ": " + msg);
        } catch (Throwable t) {
            System.out.println("[" + level + "] " + who + ": " + msg);
        }
    }
}
