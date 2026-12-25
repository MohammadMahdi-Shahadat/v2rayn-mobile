package android.util;

/** Same results as on a phone for the flags that the app uses. */
@SuppressWarnings("unused")
public class Base64 {
    public static final int DEFAULT = 0;
    public static final int NO_PADDING = 1;
    public static final int NO_WRAP = 2;
    public static final int CRLF = 4;
    public static final int URL_SAFE = 8;

    public static byte[] decode(String text, int flags) {
        return decode(text.getBytes(java.nio.charset.StandardCharsets.UTF_8), flags);
    }

    public static byte[] decode(byte[] input, int flags) {
        String text = new String(input, java.nio.charset.StandardCharsets.UTF_8).replaceAll("\\s", "");
        boolean urlSafe = (flags & URL_SAFE) != 0;
        // Android refuses the characters of the other alphabet.
        if (text.matches(urlSafe ? ".*[+/].*" : ".*[-_].*")) throw new IllegalArgumentException("bad base-64");
        try {
            return (urlSafe ? java.util.Base64.getUrlDecoder() : java.util.Base64.getDecoder()).decode(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("bad base-64", e);
        }
    }

    public static String encodeToString(byte[] input, int flags) {
        java.util.Base64.Encoder encoder = (flags & URL_SAFE) != 0 ? java.util.Base64.getUrlEncoder() : java.util.Base64.getEncoder();
        if ((flags & NO_PADDING) != 0) encoder = encoder.withoutPadding();
        String text = encoder.encodeToString(input);
        return (flags & NO_WRAP) != 0 ? text : text.replaceAll("(.{76})", "$1\n") + "\n";
    }

    public static byte[] encode(byte[] input, int flags) {
        return encodeToString(input, flags).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }
}
