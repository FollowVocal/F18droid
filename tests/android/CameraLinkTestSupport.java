// SPDX-License-Identifier: GPL-3.0-or-later
// Host-mock support for the R117-CAMERA-10.1 CameraLink diagnostic tests.
// Uses sun.misc.Unsafe to avoid constructing HandlerThread/LocalServerSocket;
// never claims to be a real Guest or Android-runtime test.
package dev.idroid.panel;

import android.app.Activity;
import android.net.LocalSocket;
import android.os.Handler;
import android.util.Log;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import sun.misc.Unsafe;

final class CameraLinkTestSupport {
    static CameraLink newLink(Activity activity) throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Unsafe unsafe = (Unsafe) f.get(null);
        CameraLink link = (CameraLink) unsafe.allocateInstance(CameraLink.class);
        set(link, "activity", activity);
        set(link, "handler", new Handler());
        // Unsafe.allocateInstance skips field initializers, so initialize the Peer list.
        set(link, "encoders", new java.util.ArrayList<LocalSocket>());
        return link;
    }

    static Object newClient(LocalSocket socket, boolean front, boolean wide) throws Exception {
        Class<?> c = Class.forName("dev.idroid.panel.CameraLink$Client");
        Constructor<?> ctor = c.getDeclaredConstructor(LocalSocket.class, boolean.class, boolean.class);
        ctor.setAccessible(true);
        return ctor.newInstance(socket, front, wide);
    }

    static void invokeHandle(CameraLink link, LocalSocket socket) throws Exception {
        Method m = CameraLink.class.getDeclaredMethod("handleClient", LocalSocket.class);
        m.setAccessible(true);
        invoke(m, link, socket);
    }

    static void invokeOpen(CameraLink link, Object client) throws Exception {
        Class<?> c = Class.forName("dev.idroid.panel.CameraLink$Client");
        Method m = CameraLink.class.getDeclaredMethod("open", c);
        m.setAccessible(true);
        invoke(m, link, client);
    }

    static void invokeConfigureSession(CameraLink link, Object client) throws Exception {
        Class<?> c = Class.forName("dev.idroid.panel.CameraLink$Client");
        Method m = CameraLink.class.getDeclaredMethod("configureSession", c);
        m.setAccessible(true);
        invoke(m, link, client);
    }

    private static void invoke(Method m, Object target, Object... args) throws Exception {
        try {
            m.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable t = e.getCause();
            if (t instanceof Exception) throw (Exception) t;
            if (t instanceof Error) throw (Error) t;
            throw new RuntimeException(t);
        }
    }

    static void set(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    static Object get(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    static void clearLog() { Log.MESSAGES.clear(); }

    static String logText() { return String.join("\n", Log.MESSAGES); }

    static void assertLog(String needle) {
        String text = logText();
        if (!text.contains(needle)) {
            System.out.println("missing log: " + needle + "\n--- log ---\n" + text);
            throw new AssertionError("missing log: " + needle);
        }
    }

    static void assertNoLog(String needle) {
        String text = logText();
        if (text.contains(needle)) {
            System.out.println("unexpected log: " + needle + "\n--- log ---\n" + text);
            throw new AssertionError("unexpected log: " + needle);
        }
    }
}
