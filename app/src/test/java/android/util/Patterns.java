package android.util;

import java.util.regex.Pattern;

/** Simplified, but strict enough for the addresses in the tests. */
@SuppressWarnings("unused")
public class Patterns {
    private static final String NAME = "([a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,}";
    public static final Pattern DOMAIN_NAME = Pattern.compile(NAME);
    public static final Pattern WEB_URL = Pattern.compile("(https?://)?(" + NAME + "|\\d+(\\.\\d+){3})(:\\d{1,5})?(/\\S*)?");
}
