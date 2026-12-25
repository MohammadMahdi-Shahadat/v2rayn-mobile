package android.webkit;

@SuppressWarnings("unused")
public final class URLUtil {
    private URLUtil() {
    }

    public static boolean isValidUrl(String url) {
        return url != null && url.matches("(?i)(https?|file|content|about|javascript|data):.+");
    }

    public static boolean isHttpUrl(String url) {
        return url != null && url.length() > 6 && url.substring(0, 7).equalsIgnoreCase("http://");
    }

    public static boolean isHttpsUrl(String url) {
        return url != null && url.length() > 7 && url.substring(0, 8).equalsIgnoreCase("https://");
    }
}
