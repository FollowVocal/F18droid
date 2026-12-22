// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * R117.1 host-side cellular status provider. Reads TelephonyManager callbacks (API 31+)
 * only when READ_PHONE_STATE is already granted; otherwise publishes an explicit
 * unavailable snapshot. It never requests permissions, scans SIMs or changes radio state.
 *
 * The snapshot is written to home/cellular-state. Transport (internet sharing) remains
 * NetworkLink's default-network path; this class only publishes metadata for a future
 * Guest status consumer.
 */
final class CellularLink {
    private static final String TAG = "iDroid";
    private static CellularLink current;
    private final Context app;
    private final TelephonyManager tm;
    private final ConnectivityManager cm;
    private final File file;
    private final Object lock = new Object();
    private TelephonyCallback callback;
    private ServiceState serviceState;
    private SignalStrength signalStrength;
    private TelephonyDisplayInfo displayInfo;
    private String simOperator = "";
    private String networkOperator = "";
    private boolean permissionGranted;

    private CellularLink(Context app, File home) {
        this.app = app;
        this.tm = app.getSystemService(TelephonyManager.class);
        this.cm = app.getSystemService(ConnectivityManager.class);
        this.file = new File(home, "cellular-state");
    }

    static synchronized void start(Context context, File home) {
        Context app = context.getApplicationContext();
        if (current != null && current.file.getParentFile().equals(home)) return;
        if (current != null) current.stop();
        current = new CellularLink(app, home);
        current.startInternal();
    }

    /** Called by NetworkLink after publishing a default-network change (no second callback). */
    static void refresh() {
        CellularLink link = current;
        if (link != null) link.publish();
    }

    synchronized void stop() {
        TelephonyCallback cb = callback;
        callback = null;
        if (cb != null && tm != null) {
            try { tm.unregisterTelephonyCallback(cb); } catch (RuntimeException ignored) { }
        }
    }

    private void startInternal() {
        permissionGranted = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
        if (!permissionGranted) {
            write(CellularStatus.unavailable("denied"));
            return;
        }
        if (Build.VERSION.SDK_INT < 31 || tm == null) {
            write(CellularStatus.unavailable("unsupported_api"));
            return;
        }
        try {
            serviceState = tm.getServiceState();
        } catch (RuntimeException e) {
            serviceState = null;
        }
        try { simOperator = tm.getSimOperatorName(); } catch (RuntimeException ignored) { }
        try { networkOperator = tm.getNetworkOperatorName(); } catch (RuntimeException ignored) { }
        callback = new Callback();
        try {
            tm.registerTelephonyCallback(app.getMainExecutor(), callback);
        } catch (RuntimeException e) {
            callback = null;
            Log.w(TAG, "Telephony callback unavailable", e);
        }
        publish();
    }

    private final class Callback extends TelephonyCallback implements
            TelephonyCallback.ServiceStateListener,
            TelephonyCallback.SignalStrengthsListener,
            TelephonyCallback.DisplayInfoListener {
        @Override public void onServiceStateChanged(ServiceState state) {
            synchronized (lock) { serviceState = state; }
            publish();
        }

        @Override public void onSignalStrengthsChanged(SignalStrength strength) {
            synchronized (lock) { signalStrength = strength; }
            publish();
        }

        @Override public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            synchronized (lock) { displayInfo = info; }
            publish();
        }
    }

    private void publish() {
        if (!permissionGranted) {
            write(CellularStatus.unavailable("denied"));
            return;
        }
        ServiceState service;
        SignalStrength strength;
        TelephonyDisplayInfo display;
        synchronized (lock) {
            service = serviceState;
            strength = signalStrength;
            display = displayInfo;
        }
        int simState = TelephonyManager.SIM_STATE_UNKNOWN;
        try { if (tm != null) simState = tm.getSimState(); } catch (RuntimeException ignored) { }
        int dataType = TelephonyManager.NETWORK_TYPE_UNKNOWN;
        try { if (tm != null) dataType = tm.getDataNetworkType(); } catch (RuntimeException ignored) { }
        int serviceStateValue = service != null ? service.getState() : -1;
        boolean roaming = service != null && service.getRoaming();
        int signalLevel = -1;
        try { if (strength != null) signalLevel = strength.getLevel(); } catch (RuntimeException ignored) { }
        int overrideType = display != null ? display.getOverrideNetworkType() : 0;
        String operator = "";
        if (service != null) {
            operator = service.getOperatorAlphaLong();
            if (operator == null || operator.trim().isEmpty()) operator = service.getOperatorAlphaShort();
        }
        if (operator == null || operator.trim().isEmpty()) operator = networkOperator;
        if ((operator == null || operator.trim().isEmpty()) && simState != TelephonyManager.SIM_STATE_ABSENT)
            operator = simOperator;

        boolean internetUp = false;
        String transport = "none";
        if (cm != null) {
            Network active = cm.getActiveNetwork();
            NetworkCapabilities caps = active != null ? cm.getNetworkCapabilities(active) : null;
            if (caps != null) {
                internetUp = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transport = "cellular";
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transport = "wifi";
                else transport = "other";
            }
        }
        write(CellularStatus.snapshot(simState, serviceStateValue, dataType, overrideType,
                signalLevel, roaming, operator, transport, internetUp));
    }

    private void write(String text) {
        File tmp = new File(file.getParentFile(), "cellular-state.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Exception e) {
            tmp.delete();
            Log.w(TAG, "Cannot write cellular-state", e);
            return;
        }
        if (!tmp.renameTo(file)) {
            tmp.delete();
            Log.w(TAG, "Cannot publish cellular-state");
        }
    }
}
