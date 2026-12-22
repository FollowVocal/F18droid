// SPDX-License-Identifier: GPL-3.0-or-later
package android.content;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Host-test stub giving an in-memory preference file shared by Context instances. */
public class Context {
    public static final int MODE_PRIVATE = 0;
    public static final Map<String, Map<String, Object>> FILES = new HashMap<>();

    public static void resetForTest() {
        FILES.clear();
    }

    public SharedPreferences getSharedPreferences(String name, int mode) {
        final Map<String, Object> data = FILES.computeIfAbsent(name, k -> new HashMap<>());
        return new SharedPreferences() {
            @Override public String getString(String key, String defValue) {
                Object value = data.get(key);
                return value instanceof String ? (String) value : defValue;
            }
            @Override public int getInt(String key, int defValue) {
                Object value = data.get(key);
                return value instanceof Number ? ((Number) value).intValue() : defValue;
            }
            @Override public boolean getBoolean(String key, boolean defValue) {
                Object value = data.get(key);
                return value instanceof Boolean ? (Boolean) value : defValue;
            }
            @Override public Editor edit() {
                return new Editor() {
                    private final Map<String, Object> pending = new LinkedHashMap<>();
                    @Override public Editor putString(String key, String value) {
                        pending.put(key, value);
                        return this;
                    }
                    @Override public Editor putInt(String key, int value) {
                        pending.put(key, value);
                        return this;
                    }
                    @Override public Editor putBoolean(String key, boolean value) {
                        pending.put(key, value);
                        return this;
                    }
                    private void flush() {
                        data.putAll(pending);  // one atomic batch, like SharedPreferencesImpl.commitToMemory
                        pending.clear();
                    }
                    @Override public void apply() {
                        flush();
                    }
                    @Override public boolean commit() {
                        flush();
                        return true;
                    }
                };
            }
        };
    }
}