package android.text;

@SuppressWarnings("unused")
public class TextUtils {
    public static boolean isEmpty(CharSequence text) {
        return text == null || text.length() == 0;
    }

    public static boolean equals(CharSequence a, CharSequence b) {
        return a == b || (a != null && b != null && a.toString().contentEquals(b));
    }

    public static boolean isDigitsOnly(CharSequence text) {
        return text.chars().allMatch(Character::isDigit);
    }

    public static String join(CharSequence delimiter, Iterable<?> parts) {
        java.util.StringJoiner joiner = new java.util.StringJoiner(delimiter);
        for (Object part : parts) joiner.add(String.valueOf(part));
        return joiner.toString();
    }
}
