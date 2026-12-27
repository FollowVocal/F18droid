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
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * R117.1.1 host-side cellular status provider. Reads TelephonyManager callbacks (API 31+)
 * only when READ_PHONE_STATE is already granted; otherwise publishes an explicit
 * unavailable snapshot. It never requests permissions, scans SIMs or changes radio state.
 *
 * The snapshot is written to home/cellular-state and mirrored into the Guest-visible
 * read-only IPC path root/private/var/idroid/cellular-state. On dual-SIM devices only
 * Android's default data subscription is used; if it cannot be selected, fields stay
 * unavailable instead of picking an arbitrary slot.
 */
final class CellularLink {
    private static final String TAG = "iDroid";
    private static CellularLink current;
    private final Context app;
    private final TelephonyManager baseTm;
    private TelephonyManager tm;
    private TelephonyManager callbackTm;
    private final ConnectivityManager cm;
    private final File file;
    private final File guestFile;
    private final Object lock = new Object();
    private TelephonyCallback callback;
    private SubscriptionManager subscriptionManager;
    private SubscriptionManager.OnSubscriptionsChangedListener subscriptions;
    private long sequence;
    private ServiceState serviceState;
    private SignalStrength signalStrength;
    private TelephonyDisplayInfo displayInfo;
    private String simOperator = "";
    private String networkOperator = "";
    private String selection = "unknown";
    private int simSlots = -1;
    private boolean permissionGranted;

    private CellularLink(Context app, File home) {
        this.app = app;
        this.baseTm = app.getSystemService(TelephonyManager.class);
        this.tm = baseTm;
        this.cm = app.getSystemService(ConnectivityManager.class);
        this.file = new File(home, "cellular-state");
        this.guestFile = new File(new File(home, "root"),
                "private/var/idroid/cellular-state");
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

    /** Re-evaluates READ_PHONE_STATE after the user returns from Settings/grants it. */
    static synchronized void permissionChanged(Context context) {
        CellularLink link = current;
        if (link == null) return;
        boolean granted = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
        if (granted != link.permissionGranted) {
            link.stop();
            link.startInternal();
        } else if (granted) {
            link.publish();
        }
    }

    synchronized void stop() {
        unregisterCallback();
        if (subscriptions != null && subscriptionManager != null) {
            try { subscriptionManager.removeOnSubscriptionsChangedListener(subscriptions); }
            catch (RuntimeException ignored) { }
        }
        subscriptions = null;
        subscriptionManager = null;
    }

    /** Unregisters the current TelephonyCallback and clears all state owned by that registration. */
    private void unregisterCallback() {
        TelephonyCallback cb = callback;
        callback = null;
        TelephonyManager registered = callbackTm;
        callbackTm = null;
        if (cb != null && registered != null) {
            try { registered.unregisterTelephonyCallback(cb); } catch (RuntimeException ignored) { }
        }
        synchronized (lock) {
            serviceState = null;
            signalStrength = null;
            displayInfo = null;
        }
        simOperator = "";
        networkOperator = "";
    }

    /** R119: subscription add/remove/default-data change re-selects and clears old snapshots. */
    private synchronized void subscriptionsChanged() {
        if (!permissionGranted) {
            write(CellularStatus.stamp(CellularStatus.unavailable("denied"),
                    System.currentTimeMillis(), ++sequence));
            return;
        }
        unregisterCallback();
        selectSubscription();
        registerCallback();
        publish();
    }

    private void selectSubscription() {
        selection = "unknown";
        simSlots = -1;
        tm = baseTm;
        if (baseTm == null) return;
        try {
            SubscriptionManager sm = app.getSystemService(SubscriptionManager.class);
            if (sm == null) return;
            List<SubscriptionInfo> infos = sm.getActiveSubscriptionInfoList();
            if (infos == null) return;
            simSlots = infos.size();
            if (simSlots == 0) {
                selection = "none";
                return;
            }
            if (simSlots == 1) {
                int id = infos.get(0).getSubscriptionId();
                TelephonyManager chosen = baseTm.createForSubscriptionId(id);
                if (chosen != null) { tm = chosen; selection = "single"; }
                return;
            }
            int dataId = SubscriptionManager.getDefaultDataSubscriptionId();
            for (SubscriptionInfo info : infos) {
                if (info != null && info.getSubscriptionId() == dataId) {
                    TelephonyManager chosen = baseTm.createForSubscriptionId(dataId);
                    if (chosen != null) { tm = chosen; selection = "default_data"; }
                    return;
                }
            }
            // Dual/multi-SIM with no unambiguous default data subscription: do not guess.
            tm = null;
            selection = "ambiguous";
        } catch (RuntimeException e) {
            // Permission revoked or OEM restricted subscription metadata: keep baseTm and
            // report selection unknown rather than inventing a SIM slot.
            tm = baseTm;
            selection = "unknown";
            simSlots = -1;
        }
    }

    private void startInternal() {
        permissionGranted = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
        if (!permissionGranted) {
            write(CellularStatus.unavailable("denied"));
            return;
        }
        if (Build.VERSION.SDK_INT < 31 || baseTm == null) {
            write(CellularStatus.unavailable("unsupported_api"));
            return;
        }
        selectSubscription();
        registerCallback();
        try {
            subscriptionManager = app.getSystemService(SubscriptionManager.class);
            if (subscriptionManager != null) {
                subscriptions = new SubscriptionManager.OnSubscriptionsChangedListener() {
                    @Override public void onSubscriptionsChanged() { subscriptionsChanged(); }
                };
                subscriptionManager.addOnSubscriptionsChangedListener(app.getMainExecutor(), subscriptions);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Subscription listener unavailable", e);
            subscriptions = null;
        }
        publish();
    }

    /** Registers callbacks with the currently selected subscription's TelephonyManager. */
    private void registerCallback() {
        TelephonyManager chosen = tm;
        if (chosen == null) return;
        try {
            serviceState = chosen.getServiceState();
        } catch (RuntimeException e) {
            serviceState = null;
        }
        try { simOperator = chosen.getSimOperatorName(); } catch (RuntimeException ignored) { }
        try { networkOperator = chosen.getNetworkOperatorName(); } catch (RuntimeException ignored) { }
        callback = new Callback();
        try {
            chosen.registerTelephonyCallback(app.getMainExecutor(), callback);
            callbackTm = chosen;
        } catch (RuntimeException e) {
            callback = null;
            callbackTm = null;
            Log.w(TAG, "Telephony callback unavailable", e);
        }
    }

    private final class Callback extends TelephonyCallback implements
            TelephonyCallback.ServiceStateListener,
            TelephonyCallback.SignalStrengthsListener,
            TelephonyCallback.DisplayInfoListener {
        @Override public void onServiceStateChanged(ServiceState state) {
            if (callback != this) return;  // stale callback from an older subscription selection
            synchronized (lock) { serviceState = state; }
            publish();
        }

        @Override public void onSignalStrengthsChanged(SignalStrength strength) {
            if (callback != this) return;
            synchronized (lock) { signalStrength = strength; }
            publish();
        }

        @Override public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            if (callback != this) return;
            synchronized (lock) { displayInfo = info; }
            publish();
        }
    }

    private void publish() {
        if (!permissionGranted) {
            write(CellularStatus.unavailable("denied"));
            return;
        }
        TelephonyManager chosen = tm;
        ServiceState service;
        SignalStrength strength;
        TelephonyDisplayInfo display;
        synchronized (lock) {
            service = serviceState;
            strength = signalStrength;
            display = displayInfo;
        }
        if (chosen == null) {
            // Ambiguous multi-SIM selection: SIMs exist, but no slot may be guessed.
            write(CellularStatus.snapshot(TelephonyManager.SIM_STATE_UNKNOWN, -1,
                    TelephonyManager.NETWORK_TYPE_UNKNOWN, 0, -1, false, "", "unavailable",
                    false, selection, simSlots));
            return;
        }
        int simState = TelephonyManager.SIM_STATE_UNKNOWN;
        try { simState = chosen.getSimState(); } catch (RuntimeException ignored) { }
        int dataType = TelephonyManager.NETWORK_TYPE_UNKNOWN;
        try { dataType = chosen.getDataNetworkType(); } catch (RuntimeException ignored) { }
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
                signalLevel, roaming, operator, transport, internetUp, selection, simSlots));
    }

    private void write(String text) {
        if (!text.contains("updated_ms="))
            text = CellularStatus.stamp(text, System.currentTimeMillis(), ++sequence);
        if (!writeAtomically(file, text)) {
            Log.w(TAG, "Cannot publish cellular-state");
            return;
        }
        // Guest-visible read-only IPC mirror. Before rootfs installation this is best effort.
        if (guestFile.getParentFile().isDirectory()) writeAtomically(guestFile, text);
    }

    private static boolean writeAtomically(File target, String text) {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Exception e) {
            tmp.delete();
            Log.w(TAG, "Cannot write " + target.getName(), e);
            return false;
        }
        if (!tmp.renameTo(target)) {
            tmp.delete();
            return false;
        }
        return true;
    }
}