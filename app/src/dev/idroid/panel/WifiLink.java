// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.TransportInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The client end of ikernel's Wi-Fi link (kernel/hostlink.h): mirrors Android's live
 * Wi-Fi state, nearby scan tables, link properties, security type, and signal metrics
 * into iOS's en0 bridge (kernel/wifi.h), and triggers fresh scans on guest scan
 * requests using public Android SDK APIs. Without location permission Android redacts
 * SSID, BSSID, and scan results, in which case the guest receives the synthetic
 * "Android Wi-Fi" identity.
 */
final class WifiLink {
    private static final int MAGIC = 0x46574449;       // 'IDWF'
    private static final int SCAN_MAGIC = 0x53574449;  // 'IDWS'
    private static final int CMD_MAGIC = 0x43574449;   // 'IDWC'

    private static final int CMD_SCAN = 1;

    private static final int MAX_SCAN_RESULTS = 64;
    private static final int MAX_SCAN_IE_BYTES = 512;
    private static final int SCAN_ENTRY_BYTES = 564;
    private static final int COMMAND_BYTES = 16;
    private static final String SCAN_LOG_TAG = "WifiLinkScan";
    private static final long SCAN_TIMEOUT_MS = 15_000L;

    private static final byte[] FALLBACK_SSID = "Android Wi-Fi".getBytes(StandardCharsets.UTF_8);
    private static final byte[] FALLBACK_BSSID = {0x02, (byte) 0xd2, 0x7a, 0x00, 0x00, 0x02};

    private static final byte SEC_UNKNOWN = 0;
    private static final byte SEC_OPEN = 1;
    private static final byte SEC_WEP = 2;
    private static final byte SEC_WPA2_PSK = 3;
    private static final byte SEC_WPA3_SAE = 4;
    private static final byte SEC_EAP = 5;

    private static final class NetEntry {
        NetworkCapabilities caps;
        LinkProperties props;
    }

    private static volatile WifiLink instance;

    private final Context app;
    private final Object lock = new Object();
    private final LinkedHashMap<Network, NetEntry> wifiNetworks = new LinkedHashMap<>();
    // Callbacks can arrive before the initial active-network query returns.
    // Only a committed update or a loss supersedes the seed. A callback
    // still waiting for Android has no replacement snapshot to publish.
    private HashSet<Network> observedDuringSeed = new HashSet<>();
    private byte[] last;
    private byte[] lastScans;
    private boolean fresh;
    private boolean freshScans;
    private int reportSeq, scanSeq;
    private LocalSocket socket;
    private boolean started = true;
    private int pokeGen;
    private Thread worker;
    private ConnectivityManager.NetworkCallback networkCallback;
    private BroadcastReceiver receiver;
    private final WifiScanResultGate scanGate = new WifiScanResultGate();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable scanTimeout;
    private List<String> lastScanLines = Collections.emptyList();
    private volatile String lastScanStatus = "idle";
    private volatile String lastScanFailureReason = "none";
    private volatile long lastScanUpdatedAtWallMs = -1L;

    private WifiLink(Context c) {
        app = c;
        scanTimeout = new Runnable() {
            @Override public void run() {
                int outcome = scanGate.timeout(SystemClock.elapsedRealtime());
                if (outcome == WifiScanResultGate.RESULT_TIMEOUT) {
                    synchronized (lock) {
                        lastScanStatus = "timeout";
                        lastScanFailureReason = "scan_timeout";
                    }
                    Log.i(SCAN_LOG_TAG, "SCAN_RESULT_TIMEOUT scan timeout; no retry loop");
                }
            }
        };
    }

    static File socketPath(Context c) {
        return new File(Kernel.home(c), "wifi.sock");
    }

    static void start(Context c) {
        // R117.1: standard Android SDK Wi-Fi backend only. The optional privileged
        // backend (root/Shizuku) was not ported; see R117.1-PERMISSIONS.md.
        Context app = c.getApplicationContext();
        WifiLink link;
        synchronized (WifiLink.class) {
            if (instance != null) return;
            instance = link = new WifiLink(app);
        }
        link.begin();
    }

    /** Wakes any reconnect backoff immediately when a new ikernel process starts. */
    static void poke() {
        WifiLink cur = instance;
        if (cur == null) return;
        synchronized (cur.lock) {
            cur.pokeGen++;
            cur.lock.notifyAll();
        }
    }

    static void stop() {
        WifiLink link;
        synchronized (WifiLink.class) {
            // Unregistering cannot recall callbacks already in flight. Their
            // receiver, cached packets and socket belong to this session only.
            link = instance;
            instance = null;
            if (link != null) {
                synchronized (link.lock) {
                    link.started = false;
                    link.lock.notifyAll();
                }
            }
        }
        if (link != null) link.shutdown();
    }

    static final String SCAN_PERMISSION = WifiScanPolicy.ACCESS_FINE_LOCATION;
    static final int SCAN_STARTED = 0;
    static final int SCAN_NEED_PERMISSION = 1;
    static final int SCAN_UNSUPPORTED = 2;
    static final int SCAN_UNAVAILABLE = 3;
    static final int SCAN_LOCATION_OFF = 4;
    static final int SCAN_THROTTLED = 5;
    static final int SCAN_COALESCED = 6;
    static final int SCAN_REUSED_CACHE = 7;
    static final int SCAN_SYSTEM_THROTTLED = 8;
    static final int SCAN_CONFIG_ERROR = 9;
    static final int SCAN_LOCAL_BUDGET_DEFERRED = 10;
    static final int SCAN_RETRY_EXHAUSTED = 11;

    /** True once a scan was READY in this process, to distinguish revocation from first denial. */
    private static volatile boolean hadScanPermission;

    static boolean hasPermission(Context c, String permission) {
        try {
            return c.checkSelfPermission(permission) == 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Normal install permission check (CHANGE_WIFI_STATE): PackageManager reports it
     * granted only when the APK Manifest declares it. Never triggers a runtime prompt.
     */
    static boolean hasInstallPermission(Context c, String permission) {
        try {
            PackageManager pm = c.getPackageManager();
            if (pm == null) return false;
            return pm.checkPermission(permission, c.getPackageName())
                    == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** System location-services switch; a granted permission alone is not enough for scan results. */
    @SuppressWarnings("deprecation")
    static boolean locationServicesEnabled(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                LocationManager lm = c.getSystemService(LocationManager.class);
                if (lm != null) return lm.isLocationEnabled();
            }
            int mode = Settings.Secure.getInt(c.getContentResolver(),
                    Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF);
            return mode != Settings.Secure.LOCATION_MODE_OFF;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Full scan readiness. R117.1.2.1 separates base Wi-Fi state (no location needed)
     * from scanning: startScan()/getScanResults() require ACCESS_FINE_LOCATION on every
     * supported API, plus NEARBY_WIFI_DEVICES on API 33+ and location services enabled.
     * R117.1.2.3 also checks the Manifest/install permission CHANGE_WIFI_STATE and the
     * presence of WifiManager, so a missing declaration is reported before startScan().
     */
    static int scanState(Context c) {
        int sdk = Build.VERSION.SDK_INT;
        boolean nearby = !WifiScanPolicy.requiresNearbyWifi(sdk)
                || hasPermission(c, WifiScanPolicy.NEARBY_WIFI_DEVICES);
        boolean fine = !WifiScanPolicy.requiresFineLocation(sdk)
                || hasPermission(c, WifiScanPolicy.ACCESS_FINE_LOCATION);
        boolean changeWifi = hasInstallPermission(c, WifiScanPolicy.CHANGE_WIFI_STATE);
        boolean wifiService = c.getSystemService(WifiManager.class) != null;
        int state = WifiScanPolicy.evaluate(sdk, nearby, fine, locationServicesEnabled(c),
                changeWifi, wifiService, hadScanPermission);
        if (state == WifiScanPolicy.READY) hadScanPermission = true;
        return state;
    }

    static boolean canScan(Context c) {
        return scanState(c) == WifiScanPolicy.READY;
    }

    /** Called only from an explicit user action (permission page or Guest CMD_SCAN). */
    static int requestScan(Context c) {
        int state = scanState(c);
        if (state == WifiScanPolicy.UNSUPPORTED) return SCAN_UNSUPPORTED;
        if (state == WifiScanPolicy.CHANGE_WIFI_STATE_MISSING) {
            Log.i(SCAN_LOG_TAG, "SCAN_PERMISSION_MISSING source=user_foreground state="
                    + WifiScanPolicy.stateName(state) + " requestAtMs="
                    + SystemClock.elapsedRealtime() + " resultGeneration=-1");
            return SCAN_CONFIG_ERROR;
        }
        if (state == WifiScanPolicy.WIFI_SERVICE_UNAVAILABLE) return SCAN_UNAVAILABLE;
        if (state == WifiScanPolicy.NEARBY_WIFI_REQUIRED
                || state == WifiScanPolicy.FINE_LOCATION_REQUIRED
                || state == WifiScanPolicy.PERMISSION_REVOKED) {
            Log.i(SCAN_LOG_TAG, "SCAN_PERMISSION_MISSING source=user_foreground state="
                    + WifiScanPolicy.stateName(state) + " requestAtMs="
                    + SystemClock.elapsedRealtime() + " resultGeneration=-1");
            return SCAN_NEED_PERMISSION;
        }
        if (state == WifiScanPolicy.LOCATION_SERVICES_OFF) return SCAN_LOCATION_OFF;
        WifiLink cur = instance;
        if (cur == null) return SCAN_UNAVAILABLE;
        return cur.startScan(WifiScanResultGate.SOURCE_USER_FOREGROUND);
    }

    /** Seconds since the last genuinely fresh scan published, or -1 when none. */
    static int cachedResultAgeSeconds() {
        WifiLink cur = instance;
        if (cur == null) return -1;
        long ageMs = cur.scanGate.freshAgeMs(SystemClock.elapsedRealtime());
        return ageMs < 0L ? -1 : (int) (ageMs / 1000L);
    }

    /** Read-only status used by the permission page; never triggers a scan. */
    static WifiLink currentForStatus() {
        return instance;
    }

    /** In-memory real scan result summary for the Connectivity page only (never persisted/uploaded). */
    static List<String> scanResultLines() {
        WifiLink cur = instance;
        if (cur == null) return Collections.emptyList();
        synchronized (cur.lock) {
            return new ArrayList<>(cur.lastScanLines);
        }
    }

    static String lastScanStatus() {
        WifiLink cur = instance;
        return cur == null ? "unavailable" : cur.lastScanStatus;
    }

    static String lastScanFailureReason() {
        WifiLink cur = instance;
        return cur == null ? "none" : cur.lastScanFailureReason;
    }

    static int scanResultCount() {
        WifiLink cur = instance;
        if (cur == null) return 0;
        synchronized (cur.lock) {
            return cur.lastScanLines.size();
        }
    }

    static long lastScanUpdatedAtWallMs() {
        WifiLink cur = instance;
        return cur == null ? -1L : cur.lastScanUpdatedAtWallMs;
    }

    /** Releases the foreground reservation when Connectivity leaves the foreground. */
    static void setForegroundVisible(boolean visible) {
        WifiLink cur = instance;
        if (cur != null) cur.scanGate.setForegroundVisible(visible);
    }

    String statusSummary() {
        synchronized (lock) {
            if (!started) return "unavailable";
            if (last == null) return "link=starting · scan=unknown";
            int associated = 0;
            if (last.length >= 12)
                associated = ByteBuffer.wrap(last).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
            int scans = 0;
            if (lastScans != null && lastScans.length >= 12)
                scans = ByteBuffer.wrap(lastScans).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
            String base = "associated=" + (associated != 0 ? "true" : "false") + " · scans=" + scans;
            String status = lastScanStatus;
            return status == null || "idle".equals(status) ? base : base + " · scan=" + status;
        }
    }

    /** Nudges the link to re-send when Android's default IPv4 route changes (e.g. VPN or cellular). */
    static void refresh() {
        WifiLink cur = instance;
        if (cur != null) cur.publish();
    }

    private void begin() {
        boolean cancelled;
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        if (cm != null) {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build();
            ConnectivityManager.NetworkCallback cb = createNetworkCallback(cm);
            try {
                cm.registerNetworkCallback(req, cb);
                synchronized (lock) {
                    cancelled = !started;
                    if (!cancelled) networkCallback = cb;
                }
                if (cancelled) {
                    cm.unregisterNetworkCallback(cb);
                    return;
                }
            } catch (SecurityException ignored) {
            }

            // Seed initial snapshot from the current active network if it is non-VPN Wi-Fi.
            try {
                Network cur = cm.getActiveNetwork();
                if (cur != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(cur);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                        LinkProperties props = cm.getLinkProperties(cur);
                        synchronized (lock) {
                            if (started && !observedDuringSeed.contains(cur)) {
                                NetEntry e = new NetEntry();
                                e.caps = caps;
                                e.props = props;
                                wifiNetworks.put(cur, e);
                            }
                        }
                    }
                }
            } catch (SecurityException ignored) {
            }
        }

        synchronized (lock) {
            observedDuringSeed = null;
            if (!started) return;
        }

        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent != null && WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())) {
                    boolean updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false);
                    onScanResultsAvailable(updated);
                } else {
                    publish();
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        filter.addAction(WifiManager.RSSI_CHANGED_ACTION);
        filter.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        filter.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        if (Build.VERSION.SDK_INT >= 33)
            app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED);
        else
            app.registerReceiver(r, filter);

        Thread t = new Thread(this::run, "wifi-link");
        synchronized (lock) {
            cancelled = !started;
            if (!cancelled) {
                receiver = r;
                worker = t;
            }
        }
        if (cancelled) {
            app.unregisterReceiver(r);
            return;
        }

        // Publish the primary Wi-Fi state and start the worker before querying scan results
        // so ikernel's initial wifi::wait_for_report() receives the link state right away.
        publish();
        t.start();
        publishInitialScans();
    }

    private void shutdown() {
        ConnectivityManager.NetworkCallback cb;
        BroadcastReceiver r;
        LocalSocket s;
        Thread t;
        mainHandler.removeCallbacks(scanTimeout);
        scanGate.shutdown(SystemClock.elapsedRealtime());
        synchronized (lock) {
            fresh = false;
            freshScans = false;
            lastScans = null;
            lastScanLines = Collections.emptyList();
            lastScanStatus = "idle";
            lastScanFailureReason = "none";
            lastScanUpdatedAtWallMs = -1L;
            wifiNetworks.clear();
            cb = networkCallback;
            networkCallback = null;
            r = receiver;
            receiver = null;
            s = socket;
            socket = null;
            t = worker;
            worker = null;
            lock.notifyAll();
        }
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        if (cm != null && cb != null) {
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (r != null) {
            try {
                app.unregisterReceiver(r);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        if (t != null) t.interrupt();
    }

    private ConnectivityManager.NetworkCallback createNetworkCallback(ConnectivityManager cm) {
        if (Build.VERSION.SDK_INT >= 31) {
            return new ConnectivityManager.NetworkCallback(
                    ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                @Override
                public void onAvailable(Network network) {
                    onWifiAvailable(cm, network);
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    onWifiCapabilitiesChanged(cm, network, caps);
                }

                @Override
                public void onLinkPropertiesChanged(Network network, LinkProperties props) {
                    onWifiLinkPropertiesChanged(cm, network, props);
                }

                @Override
                public void onLost(Network network) {
                    onWifiLost(network);
                }
            };
        }
        return new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                onWifiAvailable(cm, network);
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                onWifiCapabilitiesChanged(cm, network, caps);
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties props) {
                onWifiLinkPropertiesChanged(cm, network, props);
            }

            @Override
            public void onLost(Network network) {
                onWifiLost(network);
            }
        };
    }

    private void onWifiAvailable(ConnectivityManager cm, Network network) {
        synchronized (lock) {
            if (!started) return;
        }
        NetworkCapabilities caps = null;
        LinkProperties props = null;
        try {
            caps = cm.getNetworkCapabilities(network);
            props = cm.getLinkProperties(network);
        } catch (SecurityException ignored) {
        }
        synchronized (lock) {
            if (!started) return;
            if (observedDuringSeed != null) observedDuringSeed.add(network);
            NetEntry e = wifiNetworks.remove(network);
            if (e == null) e = new NetEntry();
            if (caps != null) e.caps = caps;
            if (props != null) e.props = props;
            wifiNetworks.put(network, e);
        }
        publish();
    }

    private void onWifiCapabilitiesChanged(ConnectivityManager cm, Network network, NetworkCapabilities caps) {
        boolean needProps;
        synchronized (lock) {
            if (!started) return;
            NetEntry cur = wifiNetworks.get(network);
            needProps = cur == null || cur.props == null;
        }
        LinkProperties fetchedProps = null;
        if (needProps) {
            try {
                fetchedProps = cm.getLinkProperties(network);
            } catch (SecurityException ignored) {
            }
        }
        synchronized (lock) {
            if (!started) return;
            if (observedDuringSeed != null) observedDuringSeed.add(network);
            NetEntry e = wifiNetworks.remove(network);
            if (e == null) e = new NetEntry();
            e.caps = caps;
            if (e.props == null && fetchedProps != null) e.props = fetchedProps;
            wifiNetworks.put(network, e);
        }
        publish();
    }

    private void onWifiLinkPropertiesChanged(ConnectivityManager cm, Network network, LinkProperties props) {
        boolean needCaps;
        synchronized (lock) {
            if (!started) return;
            NetEntry cur = wifiNetworks.get(network);
            needCaps = cur == null || cur.caps == null;
        }
        NetworkCapabilities fetchedCaps = null;
        if (needCaps) {
            try {
                fetchedCaps = cm.getNetworkCapabilities(network);
            } catch (SecurityException ignored) {
            }
        }
        synchronized (lock) {
            if (!started) return;
            if (observedDuringSeed != null) observedDuringSeed.add(network);
            NetEntry e = wifiNetworks.remove(network);
            if (e == null) e = new NetEntry();
            e.props = props;
            if (e.caps == null && fetchedCaps != null) e.caps = fetchedCaps;
            wifiNetworks.put(network, e);
        }
        publish();
    }

    private void onWifiLost(Network network) {
        synchronized (lock) {
            if (!started) return;
            if (observedDuringSeed != null) observedDuringSeed.add(network);
            if (wifiNetworks.remove(network) == null) return;
        }
        publish();
    }

    private NetEntry selectActiveWifiLocked(Network active) {
        if (wifiNetworks.isEmpty()) return null;
        if (active != null) {
            NetEntry e = wifiNetworks.get(active);
            if (e != null && e.caps != null && e.caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                return e;
        }
        List<Map.Entry<Network, NetEntry>> entries = new ArrayList<>(wifiNetworks.entrySet());
        NetEntry fallback = null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            NetEntry e = entries.get(i).getValue();
            if (e == null || e.caps == null || !e.caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                continue;
            if (e.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                return e;
            if (fallback == null) fallback = e;
        }
        return fallback;
    }

    @SuppressWarnings("deprecation")
    private WifiInfo currentWifiInfo(NetworkCapabilities caps) {
        WifiInfo fromCaps = null;
        if (Build.VERSION.SDK_INT >= 29 && caps != null) {
            TransportInfo ti = caps.getTransportInfo();
            if (ti instanceof WifiInfo) fromCaps = (WifiInfo) ti;
        }
        // A callback registered before location permission was granted keeps a redacted
        // WifiInfo in its capabilities. Query WifiManager live so a later grant plus
        // WifiLink.refresh() can still report the real SSID.
        if (fromCaps != null) {
            String ssid = fromCaps.getSSID();
            if (ssid != null && !ssid.isEmpty() && !"<unknown ssid>".equals(ssid))
                return fromCaps;
        }
        WifiManager wm = app.getSystemService(WifiManager.class);
        if (wm != null) {
            try {
                WifiInfo fresh = wm.getConnectionInfo();
                if (fresh != null) return fresh;
            } catch (SecurityException ignored) {
            }
        }
        return fromCaps;
    }

    private static byte mapSecurityType(WifiInfo info) {
        if (info == null || Build.VERSION.SDK_INT < 31) return SEC_UNKNOWN;
        switch (info.getCurrentSecurityType()) {
            case WifiInfo.SECURITY_TYPE_OPEN:
            case WifiInfo.SECURITY_TYPE_OWE:
                return SEC_OPEN;
            case WifiInfo.SECURITY_TYPE_WEP:
                return SEC_WEP;
            case WifiInfo.SECURITY_TYPE_PSK:
                return SEC_WPA2_PSK;
            case WifiInfo.SECURITY_TYPE_SAE:
                return SEC_WPA3_SAE;
            case WifiInfo.SECURITY_TYPE_EAP:
            case WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE:
            case WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT:
            case WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2:
            case WifiInfo.SECURITY_TYPE_PASSPOINT_R3:
                return SEC_EAP;
            default:
                return SEC_UNKNOWN;
        }
    }

    private void publish() {
        // A refresh and a network callback can finish in reverse order.
        // Never hold the state lock while querying the Android services.
        final int seq;
        synchronized (lock) {
            if (!started) return;
            seq = ++reportSeq;
        }
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        WifiManager wm = app.getSystemService(WifiManager.class);
        boolean powered = false;
        if (wm != null) {
            try {
                powered = wm.isWifiEnabled();
            } catch (SecurityException ignored) {
            }
        }
        Network active = null;
        if (cm != null) {
            try {
                active = cm.getActiveNetwork();
            } catch (SecurityException ignored) {
            }
        }
        NetworkCapabilities caps = null;
        LinkProperties props = null;
        synchronized (lock) {
            if (!started) return;
            NetEntry chosen = selectActiveWifiLocked(active);
            if (chosen != null) {
                caps = chosen.caps;
                props = chosen.props;
            }
        }
        boolean associated = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        if (associated) powered = true;

        int rssi = -52;
        int freq = 5180;
        int speed = 866;
        byte security = SEC_UNKNOWN;
        byte[] ssidBytes = FALLBACK_SSID;
        byte[] bssidBytes = FALLBACK_BSSID;

        WifiInfo info = currentWifiInfo(caps);
        if (info != null) {
            int r = info.getRssi();
            if (r > -120 && r < 0) rssi = r;
            int f = info.getFrequency();
            if (f >= 2400 && f <= 7200) freq = f;
            int s = Build.VERSION.SDK_INT >= 29 ? info.getTxLinkSpeedMbps() : info.getLinkSpeed();
            if (s <= 0) s = info.getLinkSpeed();
            if (s > 0) speed = s;
            security = mapSecurityType(info);
            String rawSsid = info.getSSID();
            if (rawSsid != null && !rawSsid.isEmpty() && !"<unknown ssid>".equals(rawSsid)) {
                if (rawSsid.length() >= 2 && rawSsid.startsWith("\"") && rawSsid.endsWith("\"")) {
                    rawSsid = rawSsid.substring(1, rawSsid.length() - 1);
                }
                if (!rawSsid.isEmpty()) {
                    byte[] utf8 = rawSsid.getBytes(StandardCharsets.UTF_8);
                    if (utf8.length <= 32) ssidBytes = utf8;
                }
            }
            byte[] parsedBssid = parseMac(info.getBSSID());
            if (parsedBssid != null) bssidBytes = parsedBssid;
        }

        byte[] ip4 = new byte[4];
        byte[] mask4 = new byte[4];
        byte[] gw4 = new byte[4];
        if (associated && props != null) {
            for (LinkAddress la : props.getLinkAddresses()) {
                InetAddress addr = la.getAddress();
                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                    ip4 = addr.getAddress();
                    int prefix = Math.max(0, Math.min(32, la.getPrefixLength()));
                    int m = prefix == 0 ? 0 : (int) (0xffffffffL << (32 - prefix));
                    mask4[0] = (byte) ((m >>> 24) & 0xff);
                    mask4[1] = (byte) ((m >>> 16) & 0xff);
                    mask4[2] = (byte) ((m >>> 8) & 0xff);
                    mask4[3] = (byte) (m & 0xff);
                    break;
                }
            }
            for (RouteInfo ri : props.getRoutes()) {
                InetAddress gw = ri.getGateway();
                if (ri.isDefaultRoute() && gw instanceof Inet4Address) {
                    gw4 = gw.getAddress();
                    break;
                }
            }
        }

        // 88-byte little-endian record: u32 'IDWF' + wifi::Report (84 bytes).
        ByteBuffer b = ByteBuffer.allocate(88).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(MAGIC);
        b.putInt(powered ? 1 : 0);
        b.putInt(associated ? 1 : 0);
        b.putInt(rssi);
        b.putInt(freq);
        b.putInt(speed);
        b.put(ip4);    // network byte order
        b.put(mask4);  // network byte order
        b.put(gw4);    // network byte order
        int slen = associated ? Math.min(ssidBytes.length, 32) : 0;
        b.putInt(slen);
        byte[] ssidField = new byte[32];
        if (slen > 0) System.arraycopy(ssidBytes, 0, ssidField, 0, slen);
        b.put(ssidField);
        b.put(bssidBytes, 0, 6);
        b.put(associated ? security : SEC_UNKNOWN);
        b.put((byte) 0);  // reserved0
        b.putInt(0);      // reserved[0]
        b.putInt(0);      // reserved[1]

        synchronized (lock) {
            if (!started || reportSeq != seq) return;
            last = b.array();
            fresh = true;
            lock.notifyAll();
        }
    }

    private static byte mapScanCapabilities(String caps) {
        if (caps == null || caps.isEmpty()) return SEC_OPEN;
        String u = caps.toUpperCase(java.util.Locale.ROOT);
        if (u.contains("SAE")) return SEC_WPA3_SAE;
        if (u.contains("EAP")) return SEC_EAP;
        if (u.contains("OWE")) return SEC_OPEN;
        if (u.contains("PSK") || u.contains("WPA2") || u.contains("WPA"))
            return SEC_WPA2_PSK;
        if (u.contains("WEP")) return SEC_WEP;
        return SEC_OPEN;
    }

    private static int packScanIes(ScanResult sr, byte[] dst) {
        if (Build.VERSION.SDK_INT < 30 || sr == null) return 0;
        List<ScanResult.InformationElement> elems;
        try {
            elems = sr.getInformationElements();
        } catch (RuntimeException e) {
            return 0;
        }
        if (elems == null || elems.isEmpty()) return 0;
        int pos = 0;
        for (ScanResult.InformationElement ie : elems) {
            if (ie == null) continue;
            int id = ie.getId();
            if (id < 0 || id > 255) continue;
            ByteBuffer bb = ie.getBytes();
            if (bb == null) continue;
            int payloadLen = bb.remaining();
            if (payloadLen < 0) continue;
            boolean hasExt = (id == 255);
            int totalLen = payloadLen + (hasExt ? 1 : 0);
            if (totalLen > 255) continue;
            if (pos + 2 + totalLen > dst.length) break;
            dst[pos++] = (byte) id;
            dst[pos++] = (byte) totalLen;
            if (hasExt) {
                dst[pos++] = (byte) ie.getIdExt();
            }
            bb.get(dst, pos, payloadLen);
            pos += payloadLen;
        }
        return pos;
    }

    private static String safeExceptionMessage(Throwable t) {
        if (t == null) return "none";
        String msg = t.getMessage();
        if (msg == null) return "null";
        msg = msg.replace('\n', ' ').replace('\r', ' ');
        return msg.length() > 160 ? msg.substring(0, 160) : msg;
    }

    private static String completionStatusName(int status) {
        switch (status) {
            case WifiScanResultGate.RESULT_FRESH: return "RESULT_FRESH";
            case WifiScanResultGate.RESULT_EMPTY_FRESH: return "RESULT_EMPTY_FRESH";
            case WifiScanResultGate.RESULT_CACHE: return "RESULT_CACHE";
            case WifiScanResultGate.RESULT_SYSTEM_THROTTLED: return "RESULT_SYSTEM_THROTTLED";
            case WifiScanResultGate.RESULT_STALE_IGNORED: return "RESULT_STALE_IGNORED";
            case WifiScanResultGate.RESULT_CACHE_REUSED: return "RESULT_CACHE_REUSED";
            case WifiScanResultGate.RESULT_TIMEOUT: return "RESULT_TIMEOUT";
            case WifiScanResultGate.RESULT_CANCELLED: return "RESULT_CANCELLED";
            case WifiScanResultGate.RESULT_START_FAILED: return "RESULT_START_FAILED";
            case WifiScanResultGate.RESULT_LOCAL_THROTTLED: return "RESULT_LOCAL_THROTTLED";
            case WifiScanResultGate.RESULT_DEFERRED: return "RESULT_DEFERRED";
            case WifiScanResultGate.RESULT_LOCAL_BUDGET_DEFERRED: return "RESULT_LOCAL_BUDGET_DEFERRED";
            case WifiScanResultGate.RESULT_RETRY_EXHAUSTED: return "RESULT_RETRY_EXHAUSTED";
            case WifiScanResultGate.RESULT_NONE: return "RESULT_NONE";
            default: return "UNKNOWN_" + status;
        }
    }

    private void logScanStartResult(String category, long requestId, int source,
                                    long requestAtMs, long dispatchAtMs,
                                    long baselineTimestampMs, int resultGeneration,
                                    String startScanReturn, Throwable error,
                                    int completionStatus) {
        String exceptionType = error == null ? "none" : error.getClass().getName();
        String exceptionMessage = error == null ? "none" : safeExceptionMessage(error);
        Log.i(SCAN_LOG_TAG, category
                + " requestId=" + requestId
                + " source=" + WifiScanResultGate.sourceName(source)
                + " requestAtMs=" + requestAtMs
                + " dispatchAtMs=" + dispatchAtMs
                + " baselineTimestampMs=" + baselineTimestampMs
                + " resultGeneration=" + resultGeneration
                + " startScanReturn=" + startScanReturn
                + " exceptionType=" + exceptionType
                + " exceptionMessage=" + exceptionMessage
                + " completionStatus=" + completionStatusName(completionStatus));
    }

    private int startScan(int source) {
        long now = SystemClock.elapsedRealtime();
        WifiScanResultGate.RequestDecision d = scanGate.request(source, now);
        long requestId = d.request == null ? -1L : d.request.id;
        long requestAtMs = d.request == null ? now : d.request.requestAtMs;
        long baselineTimestampMs = d.request == null ? -1L : d.request.baselineTimestampMs;
        int resultGeneration = d.generation;
        Log.i(SCAN_LOG_TAG, "req src=" + WifiScanResultGate.sourceName(source)
                + " id=" + requestId + " decision=" + WifiScanResultGate.decisionName(d.decision)
                + " requestAtMs=" + requestAtMs + " baselineTimestampMs=" + baselineTimestampMs
                + " gen=" + resultGeneration
                + " retryAttempt=" + (d.request == null ? 0 : d.request.retryAttempt)
                + (d.request != null && d.request.retryOfId >= 0L
                        ? " retryOfId=" + d.request.retryOfId : "")
                + (d.reason == null ? "" : " reason=" + d.reason)
                + (d.cachedAtMs >= 0L
                        ? " cachedAtMs=" + d.cachedAtMs
                          + " cacheAgeMs=" + Math.max(0L, now - d.cachedAtMs) : ""));
        if (d.decision == WifiScanResultGate.DECISION_USER_THROTTLED) {
            synchronized (lock) {
                lastScanStatus = "throttled";
                lastScanFailureReason = "user_cooldown";
            }
            return SCAN_THROTTLED;
        }
        if (d.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND) {
            // Guest background scan paused by the foreground-first scheduler. It never
            // touches the user cooldown and never consumes a foreground reserved slot.
            Log.i(SCAN_LOG_TAG, "SCAN_LOCAL_BUDGET_DEFERRED requestId=" + requestId
                    + " source=" + WifiScanResultGate.sourceName(source)
                    + " requestAtMs=" + requestAtMs
                    + " resultGeneration=" + resultGeneration
                    + " reason=" + (d.reason == null ? "background_deferred" : d.reason)
                    + " completionStatus="
                    + completionStatusName(d.request == null
                            ? WifiScanResultGate.RESULT_DEFERRED
                            : d.request.completionStatus));
            return SCAN_THROTTLED;
        }
        if (d.decision == WifiScanResultGate.DECISION_LOCAL_BUDGET_DEFERRED) {
            Log.i(SCAN_LOG_TAG, "SCAN_LOCAL_BUDGET_DEFERRED requestId=" + requestId
                    + " source=" + WifiScanResultGate.sourceName(source)
                    + " requestAtMs=" + requestAtMs
                    + " resultGeneration=" + resultGeneration
                    + " reason=" + (d.reason == null ? "local_budget" : d.reason)
                    + " completionStatus="
                    + completionStatusName(d.request == null
                            ? WifiScanResultGate.RESULT_LOCAL_BUDGET_DEFERRED
                            : d.request.completionStatus));
            if (source == WifiScanResultGate.SOURCE_USER_FOREGROUND) {
                synchronized (lock) {
                    lastScanStatus = "waiting_quota";
                    lastScanFailureReason = "local_budget_deferred";
                }
                return SCAN_LOCAL_BUDGET_DEFERRED;
            }
            return SCAN_THROTTLED;
        }
        if (d.decision == WifiScanResultGate.DECISION_RETRY_EXHAUSTED) {
            Log.i(SCAN_LOG_TAG, "SCAN_START_REJECTED requestId=" + requestId
                    + " source=" + WifiScanResultGate.sourceName(source)
                    + " requestAtMs=" + requestAtMs
                    + " baselineTimestampMs=" + baselineTimestampMs
                    + " resultGeneration=" + resultGeneration
                    + " startScanReturn=not_attempted reason=retry_exhausted"
                    + " completionStatus="
                    + completionStatusName(WifiScanResultGate.RESULT_RETRY_EXHAUSTED));
            synchronized (lock) {
                lastScanStatus = "retry_exhausted";
                lastScanFailureReason = "retry_exhausted";
            }
            return SCAN_RETRY_EXHAUSTED;
        }
        if (d.decision == WifiScanResultGate.DECISION_REUSE_CACHE) {
            if (source == WifiScanResultGate.SOURCE_USER_FOREGROUND) {
                synchronized (lock) {
                    lastScanStatus = "reused_cache";
                    lastScanFailureReason = "none";
                }
            }
            return SCAN_REUSED_CACHE;
        }
        if (d.decision == WifiScanResultGate.DECISION_COALESCE) {
            if (source == WifiScanResultGate.SOURCE_USER_FOREGROUND) {
                synchronized (lock) {
                    lastScanStatus = "awaiting";
                    lastScanFailureReason = "none";
                }
            }
            return SCAN_COALESCED;
        }
        if (d.decision != WifiScanResultGate.DECISION_START) {
            synchronized (lock) {
                lastScanStatus = "unavailable";
                lastScanFailureReason = "scheduler_rejected";
            }
            return SCAN_UNAVAILABLE;
        }

        WifiManager wm = app.getSystemService(WifiManager.class);
        long dispatchAtMs = SystemClock.elapsedRealtime();
        if (wm == null) {
            scanGate.onPlatformStartResult(requestId, false, dispatchAtMs);
            logScanStartResult("SCAN_START_REJECTED", requestId, source, requestAtMs,
                    dispatchAtMs, baselineTimestampMs, resultGeneration,
                    "wifi_service_unavailable", null, d.request.completionStatus);
            synchronized (lock) {
                lastScanStatus = "unavailable";
                lastScanFailureReason = "wifi_service_unavailable";
            }
            return SCAN_UNAVAILABLE;
        }
        try {
            // startScan() returning true only accepts the request; the receiver plus
            // ScanResult.timestamp proves whether fresh results actually arrived.
            boolean accepted = wm.startScan();
            dispatchAtMs = SystemClock.elapsedRealtime();
            scanGate.onPlatformStartResult(requestId, accepted, dispatchAtMs);
            if (!accepted) {
                logScanStartResult("SCAN_START_REJECTED", requestId, source, requestAtMs,
                        dispatchAtMs, baselineTimestampMs, resultGeneration,
                        "false", null, d.request.completionStatus);
                synchronized (lock) {
                    lastScanStatus = "unavailable";
                    lastScanFailureReason = "start_rejected";
                }
                return SCAN_UNAVAILABLE;
            }
            logScanStartResult("SCAN_START_ACCEPTED", requestId, source, requestAtMs,
                    dispatchAtMs, baselineTimestampMs, resultGeneration,
                    "true", null, d.request.completionStatus);
            synchronized (lock) {
                lastScanStatus = "awaiting";
                lastScanFailureReason = "none";
            }
            mainHandler.removeCallbacks(scanTimeout);
            mainHandler.postDelayed(scanTimeout, SCAN_TIMEOUT_MS);
            return SCAN_STARTED;
        } catch (SecurityException e) {
            dispatchAtMs = SystemClock.elapsedRealtime();
            scanGate.onPlatformStartResult(requestId, false, dispatchAtMs);
            logScanStartResult("SCAN_START_SECURITY_EXCEPTION", requestId, source,
                    requestAtMs, dispatchAtMs, baselineTimestampMs, resultGeneration,
                    "exception", e, d.request.completionStatus);
            Log.w(SCAN_LOG_TAG, "SCAN_PERMISSION_MISSING requestId=" + requestId
                    + " source=" + WifiScanResultGate.sourceName(source)
                    + " state=" + WifiScanPolicy.stateName(scanState(app))
                    + " exceptionType=" + e.getClass().getName());
            synchronized (lock) {
                lastScanStatus = "permission";
                lastScanFailureReason = "security_exception";
            }
            return SCAN_NEED_PERMISSION;
        }
    }

    private List<ScanResult> readCurrentScanResults(boolean[] permissionDenied) {
        WifiManager wm = app.getSystemService(WifiManager.class);
        if (wm == null) return Collections.emptyList();
        try {
            List<ScanResult> raw = wm.getScanResults();
            return raw == null ? Collections.emptyList() : raw;
        } catch (SecurityException e) {
            permissionDenied[0] = true;
            return Collections.emptyList();
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
    }

    private static boolean isUsableScanResult(ScanResult sr) {
        if (sr == null || sr.frequency < 2400 || sr.frequency > 7200) return false;
        String ssid = sr.SSID;
        if (ssid == null || ssid.isEmpty() || "<unknown ssid>".equals(ssid)) return false;
        if (ssid.getBytes(StandardCharsets.UTF_8).length > 32) return false;
        // Without real location access Android redacts BSSID; never synthesize one.
        if (parseMac(sr.BSSID) == null) return false;
        return true;
    }

    private static List<ScanResult> filterScanResults(List<ScanResult> raw) {
        List<ScanResult> filtered = new ArrayList<>();
        if (raw != null) {
            for (ScanResult sr : raw) {
                if (isUsableScanResult(sr)) filtered.add(sr);
            }
        }
        Collections.sort(filtered, new Comparator<ScanResult>() {
            @Override
            public int compare(ScanResult a, ScanResult b) {
                return Integer.compare(b.level, a.level);
            }
        });
        return filtered;
    }

    private static long newestTimestamp(List<ScanResult> results) {
        long newest = -1L;
        for (ScanResult sr : results) {
            if (sr.timestamp > newest) newest = sr.timestamp;
        }
        return newest;
    }

    private void publishInitialScans() {
        boolean[] denied = new boolean[1];
        List<ScanResult> raw = readCurrentScanResults(denied);
        if (denied[0]) {
            int generation = scanGate.invalidateForPermission(SystemClock.elapsedRealtime());
            publishScanTable(Collections.emptyList(), "permission", generation);
            return;
        }
        List<ScanResult> filtered = filterScanResults(raw);
        long newest = newestTimestamp(filtered);
        if (newest >= 0) scanGate.noteBaseline(newest);
        publishScanTable(filtered, filtered.isEmpty() ? "empty" : "cached",
                scanGate.currentGeneration());
    }

    @SuppressWarnings("deprecation")
    private void onScanResultsAvailable(boolean resultsUpdated) {
        mainHandler.removeCallbacks(scanTimeout);
        long now = SystemClock.elapsedRealtime();
        int readGeneration = scanGate.beginRead();
        WifiScanResultGate.RequestRecord awaiting = scanGate.activeRequest();
        boolean[] denied = new boolean[1];
        List<ScanResult> raw = readCurrentScanResults(denied);
        if (denied[0]) {
            int generation = scanGate.invalidateForPermission(now);
            // Permission revoked: withdraw stale entries instead of leaving them as current.
            publishScanTable(Collections.emptyList(), "permission", generation);
            Log.i(SCAN_LOG_TAG, "SCAN_PERMISSION_MISSING broadcast=denied; scan table cleared gen="
                    + generation);
            return;
        }
        List<ScanResult> filtered = filterScanResults(raw);
        long newest = newestTimestamp(filtered);
        // Android ScanResult.timestamp is elapsedRealtime microseconds; nowMs only measures
        // cache age and must not be compared with this value.
        int outcome = scanGate.acceptBroadcast(now,
                resultsUpdated, !filtered.isEmpty(), newest, readGeneration);
        int generation = scanGate.currentGeneration();
        long requestId = awaiting == null ? -1L : awaiting.id;
        String requestSource = awaiting == null
                ? "external_broadcast" : WifiScanResultGate.sourceName(awaiting.source);
        String attribution;
        if (outcome == WifiScanResultGate.RESULT_FRESH
                || outcome == WifiScanResultGate.RESULT_EMPTY_FRESH) {
            attribution = WifiScanResultGate.freshAttributionName(
                    scanGate.lastFreshSource(), scanGate.lastFreshRequestId());
            requestId = scanGate.lastFreshRequestId();
            requestSource = WifiScanResultGate.sourceName(scanGate.lastFreshSource());
        } else if (awaiting != null) {
            attribution = "request_" + requestSource;
        } else {
            attribution = "external_broadcast";
        }
        String category;
        if (outcome == WifiScanResultGate.RESULT_FRESH
                || outcome == WifiScanResultGate.RESULT_EMPTY_FRESH) {
            category = "SCAN_RESULT_FRESH";
        } else if (outcome == WifiScanResultGate.RESULT_CACHE) {
            category = "SCAN_RESULT_CACHE";
        } else if (outcome == WifiScanResultGate.RESULT_THROTTLED) {
            category = "SCAN_SYSTEM_THROTTLED";
        } else if (outcome == WifiScanResultGate.RESULT_STALE_IGNORED) {
            category = "SCAN_RESULT_STALE";
        } else {
            category = "SCAN_RESULT_NONE";
        }
        Log.i(SCAN_LOG_TAG, category + " outcome=" + outcome + " updated=" + resultsUpdated
                + " count=" + filtered.size() + " newestTimestampMs=" + newest
                + " newestTimestampUs=" + newest + " unit=elapsedRealtimeUs"
                + " gen=" + generation + " requestId=" + requestId
                + " source=" + requestSource + " attribution=" + attribution
                + " cacheAgeMs=" + scanGate.freshAgeMs(now));
        if (outcome == WifiScanResultGate.RESULT_FRESH) {
            synchronized (lock) {
                lastScanUpdatedAtWallMs = System.currentTimeMillis();
                lastScanFailureReason = "none";
            }
            publishScanTable(filtered, "updated", generation);
        } else if (outcome == WifiScanResultGate.RESULT_EMPTY_FRESH) {
            synchronized (lock) {
                lastScanUpdatedAtWallMs = System.currentTimeMillis();
                lastScanFailureReason = "none";
            }
            publishScanTable(Collections.emptyList(), "empty", generation);
        } else if (outcome == WifiScanResultGate.RESULT_CACHE) {
            synchronized (lock) {
                lastScanStatus = "stale";
                lastScanFailureReason = "cached_result";
            }
        } else if (outcome == WifiScanResultGate.RESULT_THROTTLED) {
            synchronized (lock) {
                lastScanStatus = "system_throttled";
                lastScanFailureReason = "system_throttled";
            }
        }
    }

    private void publishScanTable(List<ScanResult> filtered, String status, int generation) {
        int count = Math.min(filtered.size(), MAX_SCAN_RESULTS);
        ByteBuffer b = ByteBuffer.allocate(12 + count * SCAN_ENTRY_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(SCAN_MAGIC);
        b.putInt(0); // scan sequence assigned at the serialized commit below
        b.putInt(count);
        byte[] ieBuf = new byte[MAX_SCAN_IE_BYTES];
        byte[] ssidField = new byte[32];
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ScanResult sr = filtered.get(i);
            b.putInt(sr.level);
            b.putInt(sr.frequency);
            b.putShort((short) 0);  // capability synthesized from security
            b.put(mapScanCapabilities(sr.capabilities));
            byte[] ssidBytes = sr.SSID.getBytes(StandardCharsets.UTF_8);
            int slen = Math.min(ssidBytes.length, 32);
            b.put((byte) slen);
            java.util.Arrays.fill(ssidField, (byte) 0);
            System.arraycopy(ssidBytes, 0, ssidField, 0, slen);
            b.put(ssidField);
            byte[] bssid = parseMac(sr.BSSID);
            // filterScanResults guarantees a real, non-zero BSSID; never synthesize one.
            b.put(bssid, 0, 6);
            int ieLen = packScanIes(sr, ieBuf);
            b.putShort((short) ieLen);
            if (ieLen > 0) b.put(ieBuf, 0, ieLen);
            if (ieLen < MAX_SCAN_IE_BYTES) b.put(new byte[MAX_SCAN_IE_BYTES - ieLen]);
            String safeSsid = sr.SSID.replace('\n', ' ').replace('\r', ' ');
            lines.add(safeSsid + " · " + sr.level + " dBm · " + sr.BSSID);
        }

        int committedSeq = -1;
        synchronized (lock) {
            if (!started) return;
            // Generation check and commit are atomic: an older snapshot finishing late
            // cannot replace a newer scan table or reuse an older IDWS sequence.
            if (!scanGate.acceptPublication(generation)) {
                Log.i(SCAN_LOG_TAG, "SCAN_RESULT_STALE publication rejected gen=" + generation);
                return;
            }
            int seq = ++scanSeq;
            b.putInt(4, seq);
            lastScans = b.array();
            lastScanLines = lines;
            lastScanStatus = status;
            freshScans = true;
            committedSeq = seq;
            lock.notifyAll();
        }
        if (committedSeq > 0) {
            Log.i(SCAN_LOG_TAG, "SCAN_IDWS_PUBLISHED seq=" + committedSeq
                    + " gen=" + generation + " count=" + count
                    + " status=" + status
                    + " attribution=" + WifiScanResultGate.freshAttributionName(
                            scanGate.lastFreshSource(), scanGate.lastFreshRequestId()));
        }
    }

    private void clearScanTableForPermission() {
        mainHandler.removeCallbacks(scanTimeout);
        int generation = scanGate.invalidateForPermission(SystemClock.elapsedRealtime());
        boolean[] denied = new boolean[1];
        readCurrentScanResults(denied);
        synchronized (lock) {
            lastScanFailureReason = "permission_revoked";
            lastScanUpdatedAtWallMs = -1L;
        }
        publishScanTable(Collections.emptyList(), "permission", generation);
        Log.i(SCAN_LOG_TAG, "SCAN_PERMISSION_MISSING permission_revoked=true scan table cleared gen="
                + generation);
    }

    /** Called by ConnectivityActivity.onResume to withdraw stale results after a revocation. */
    static void permissionChanged(Context c) {
        WifiLink cur = instance;
        if (cur != null && !canScan(c)) cur.clearScanTableForPermission();
    }

    @SuppressWarnings("deprecation")
    private void handleCommand(byte[] pkt) {
        ByteBuffer b = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN);
        int magic = b.getInt();
        if (magic != CMD_MAGIC) return;
        b.getInt(); // seq
        int op = b.getInt();
        b.getInt(); // arg

        if (op == CMD_SCAN) {
            if (!canScan(app)) return;  // denied/revoked: never fabricate scan results
            startScan(WifiScanResultGate.SOURCE_GUEST_BACKGROUND);
        }
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
    }

    private static byte[] parseMac(String s) {
        if (s == null || "02:00:00:00:00:00".equals(s)) return null;
        String[] parts = s.split(":");
        if (parts.length != 6) return null;
        byte[] out = new byte[6];
        try {
            for (int i = 0; i < 6; i++) out[i] = (byte) Integer.parseInt(parts[i], 16);
        } catch (NumberFormatException e) {
            return null;
        }
        return out;
    }

    private void run() {
        int attempt = 0;
        while (true) {
            byte[] packet = null;
            LocalSocket s;
            int seenPoke;
            synchronized (lock) {
                while (started && !fresh && !freshScans) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (!started) return;
                seenPoke = pokeGen;
                if (fresh && last != null) {
                    packet = last;
                    fresh = false;
                } else if (freshScans && lastScans != null) {
                    packet = lastScans;
                    freshScans = false;
                }
                s = socket;
            }
            if (packet == null) continue;
            try {
                if (s == null) s = connect();
                if (s == null) return;
                OutputStream out = s.getOutputStream();
                out.write(packet);
                out.flush();
                attempt = 0;
            } catch (IOException e) {
                lost(s);
                long delayMs = BootWait.retryDelayMs(attempt++, 1000);
                long deadline = System.nanoTime() + delayMs * 1_000_000L;
                synchronized (lock) {
                    while (started && pokeGen == seenPoke) {
                        long leftNs = deadline - System.nanoTime();
                        if (leftNs <= 0) break;
                        try {
                            lock.wait(leftNs / 1_000_000L, (int) (leftNs % 1_000_000L));
                        } catch (InterruptedException x) {
                            return;
                        }
                    }
                    if (!started) return;
                    if (pokeGen != seenPoke) attempt = 0;
                }
            }
        }
    }

    private LocalSocket connect() throws IOException {
        LocalSocket s = new LocalSocket();
        try {
            s.connect(new LocalSocketAddress(socketPath(app).getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            if (s.getPeerCredentials().getUid() != android.os.Process.myUid())
                throw new IOException("unexpected wifi socket peer");
        } catch (IOException e) {
            s.close();
            throw e;
        }
        boolean cancelled;
        synchronized (lock) {
            cancelled = !started;
            if (!cancelled) socket = s;
        }
        if (cancelled) {
            s.close();
            return null;
        }
        new Thread(() -> {
            try {
                InputStream in = new LocalSocketInput(s.getInputStream());
                byte[] cmd = new byte[COMMAND_BYTES];
                while (true) {
                    readFully(in, cmd);
                    synchronized (lock) {
                        if (!started || socket != s) return;
                    }
                    handleCommand(cmd);
                }
            } catch (IOException ignored) {
            }
            lost(s);
        }, "wifi-link-watch").start();
        return s;
    }

    private void lost(LocalSocket s) {
        synchronized (lock) {
            if (socket != s) return;
            socket = null;
            if (started) {
                if (last != null) fresh = true;
                if (lastScans != null) freshScans = true;
                lock.notifyAll();
            }
        }
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
