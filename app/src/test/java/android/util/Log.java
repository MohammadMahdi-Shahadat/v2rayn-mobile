package android.util;

/** Keeps what the app logs, so that a test can prove that no server settings are in it. */
@SuppressWarnings("unused")
public final class Log {
    public static final int VERBOSE = 2;
    public static final int DEBUG = 3;
    public static final int INFO = 4;
    public static final int WARN = 5;
    public static final int ERROR = 6;
    public static final int ASSERT = 7;
    public static final java.util.List<String> LINES = new java.util.concurrent.CopyOnWriteArrayList<>();

    private Log() {
    }

    public static int println(int priority, String tag, String message) {
        LINES.add(message);
        return 0;
    }

    private static int keep(String message, Throwable error) {
        LINES.add(message + (error == null ? "" : " " + getStackTraceString(error)));
        return 0;
    }

    public static int v(String tag, String message) { return keep(message, null); }
    public static int v(String tag, String message, Throwable error) { return keep(message, error); }
    public static int d(String tag, String message) { return keep(message, null); }
    public static int d(String tag, String message, Throwable error) { return keep(message, error); }
    public static int i(String tag, String message) { return keep(message, null); }
    public static int i(String tag, String message, Throwable error) { return keep(message, error); }
    public static int w(String tag, String message) { return keep(message, null); }
    public static int w(String tag, String message, Throwable error) { return keep(message, error); }
    public static int e(String tag, String message) { return keep(message, null); }
    public static int e(String tag, String message, Throwable error) { return keep(message, error); }

    public static String getStackTraceString(Throwable error) {
        if (error == null) return "";
        java.io.StringWriter text = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(text));
        return text.toString();
    }
}
