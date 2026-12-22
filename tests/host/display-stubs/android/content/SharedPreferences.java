// SPDX-License-Identifier: GPL-3.0-or-later
package android.content;

/** Host-test stub for the string, int and boolean SharedPreferences calls the display tests use. */
public interface SharedPreferences {
    String getString(String key, String defValue);
    int getInt(String key, int defValue);
    boolean getBoolean(String key, boolean defValue);
    Editor edit();

    interface Editor {
        Editor putString(String key, String value);
        Editor putInt(String key, int value);
        Editor putBoolean(String key, boolean value);
        void apply();
        boolean commit();
    }
}