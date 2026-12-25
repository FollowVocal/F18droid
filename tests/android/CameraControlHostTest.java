package dev.idroid.panel;

import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

public final class CameraControlHostTest {
    static int pass, fail;
    static void check(String n, boolean ok) {
        if (ok) { pass++; System.out.println("PASS " + n); }
        else { fail++; System.out.println("FAIL " + n); }
    }
    public static void main(String[] args) {
        final Map<String, Boolean> map = new HashMap<String, Boolean>();
        final SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
                CameraControlHostTest.class.getClassLoader(), new Class[]{SharedPreferences.class},
                (proxy, method, a) -> {
                    switch (method.getName()) {
                        case "getBoolean":
                            Boolean v = map.get(a[0]);
                            return v != null ? v : (Boolean) a[1];
                        case "edit": return editor(map);
                        case "getString": return null;
                        case "getInt": return a.length > 1 ? a[1] : 0;
                        case "registerOnSharedPreferenceChangeListener":
                        case "unregisterOnSharedPreferenceChangeListener": return null;
                        default: return null;
                    }
                });
        // CameraControl has SharedPreferences overloads so this host test can run without Android runtime classes.
        check("default enabled", CameraControl.enabled(prefs));
        check("default boot prepared true", CameraControl.bootedWithCamera(prefs));
        check("state on", CameraControl.state(prefs) == R.string.settings_camera_state_on);
        check("set false commit", CameraControl.setEnabled(prefs, false));
        check("disabled persisted", !CameraControl.enabled(prefs));
        check("state off", CameraControl.state(prefs) == R.string.settings_camera_state_off);
        check("no restart needed while off", !CameraControl.restartNeededForEnable(prefs));
        check("set true commit", CameraControl.setEnabled(prefs, true));
        CameraControl.recordBoot(prefs, false);
        check("boot recorded off", !CameraControl.bootedWithCamera(prefs));
        check("restart needed on enable", CameraControl.restartNeededForEnable(prefs));
        check("state restart", CameraControl.state(prefs) == R.string.settings_camera_state_restart);
        CameraControl.recordBoot(prefs, true);
        check("restart cleared", !CameraControl.restartNeededForEnable(prefs));
        check("state on again", CameraControl.state(prefs) == R.string.settings_camera_state_on);
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
    static SharedPreferences.Editor editor(Map<String, Boolean> map) {
        return (SharedPreferences.Editor) Proxy.newProxyInstance(CameraControlHostTest.class.getClassLoader(),
                new Class[]{SharedPreferences.Editor.class}, (p, m, a) -> {
                    if ("putBoolean".equals(m.getName())) { map.put((String) a[0], (Boolean) a[1]); return p; }
                    if ("commit".equals(m.getName())) return true;
                    if ("apply".equals(m.getName())) return null;
                    if ("clear".equals(m.getName())) { map.clear(); return p; }
                    return p;
                });
    }
}
