package com.tencent.mmkv;

import android.content.Context;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory stand-in for unit tests: the real class needs its native library. */
@SuppressWarnings("unused")
public class MMKV {
    public static final int MULTI_PROCESS_MODE = 2;
    private static final Map<String, MMKV> STORES = new ConcurrentHashMap<>();
    private final Map<String, Object> values = new ConcurrentHashMap<>();

    public interface LibLoader {
        void loadLibrary(String name);
    }

    public static String initialize(Context context, String root, LibLoader loader, MMKVLogLevel level, MMKVHandler handler) {
        return root;
    }

    public static MMKV mmkvWithID(String id, int mode) {
        return STORES.computeIfAbsent(id, key -> new MMKV());
    }

    /** Forgets everything, so that tests do not see each other's data. */
    public static void resetForTest() {
        STORES.values().forEach(store -> store.values.clear());
    }

    public static long backupAllToDirectory(String directory) {
        return 0;
    }

    public static long restoreAllFromDirectory(String directory) {
        return 0;
    }

    public String[] allKeys() {
        return values.keySet().toArray(new String[0]);
    }

    public void clearAll() {
        values.clear();
    }

    private boolean put(String key, Object value) {
        if (value == null) values.remove(key);
        else values.put(key, value);
        return true;
    }

    public boolean encode(String key, String value) {
        return put(key, value);
    }

    public boolean encode(String key, int value) {
        return put(key, value);
    }

    public boolean encode(String key, long value) {
        return put(key, value);
    }

    public boolean encode(String key, float value) {
        return put(key, value);
    }

    public boolean encode(String key, double value) {
        return put(key, value);
    }

    public boolean encode(String key, boolean value) {
        return put(key, value);
    }

    public boolean encode(String key, Set<String> value) {
        return put(key, value == null ? null : new HashSet<>(value));
    }

    public String decodeString(String key) {
        return decodeString(key, null);
    }

    public String decodeString(String key, String fallback) {
        return values.get(key) instanceof String value ? value : fallback;
    }

    public boolean decodeBool(String key, boolean fallback) {
        return values.get(key) instanceof Boolean value ? value : fallback;
    }

    public int decodeInt(String key, int fallback) {
        return values.get(key) instanceof Integer value ? value : fallback;
    }

    public long decodeLong(String key, long fallback) {
        return values.get(key) instanceof Long value ? value : fallback;
    }

    public float decodeFloat(String key, float fallback) {
        return values.get(key) instanceof Float value ? value : fallback;
    }

    public Set<String> decodeStringSet(String key) {
        return decodeStringSet(key, null);
    }

    @SuppressWarnings("unchecked")
    public Set<String> decodeStringSet(String key, Set<String> fallback) {
        return values.get(key) instanceof Set<?> value ? new HashSet<>((Set<String>) value) : fallback;
    }

    public MMKV remove(String key) {
        values.remove(key);
        return this;
    }

    public void removeValuesForKeys(String[] keys) {
        for (String key : keys) values.remove(key);
    }

    public void lock() {
    }

    public void unlock() {
    }
}
