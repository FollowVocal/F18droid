// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.system.StructStat;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;

/**
 * R117.1.3.1 minimal Host Virtual H4 service (UPSTREAM-FIRST port of BluetoothLink.java).
 *
 * Only the private {@code discovery.sock} listener and the upstream 'P' power notice are
 * enabled in this round. Discovery, pairing, GATT, Audio and CarPlay are intentionally NOT
 * implemented here and every other message is rejected. The Guest kernel continues to gate
 * H4 to iPhone14,7 / 24B156; on F18droid's 22G100 Guest socket_path stays nullptr.
 */
final class BluetoothLink {
    private static final String TAG = "iDroidBluetooth";

    // Same upstream rate window for the P notice's recent-user-input check.
    private static final BluetoothDiscovery discovery = new BluetoothDiscovery();

    private final Activity activity;
    private final Runnable powerOn, reconcile;
    private final LocalSocket bound = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
    private final LocalServerSocket listener;
    private final BluetoothLinkProtocol.Lifecycle lifecycle = new BluetoothLinkProtocol.Lifecycle();
    private volatile LocalSocket current;
    private boolean awaitingAccess;

    /// Upstream BluetoothLink.path(): the private endpoint beside the Guest root.
    static File path(Context c) {
        return new File(Device.IOS18.home(c), "discovery.sock");
    }

    static boolean supported(Context c) {
        // Require a separate Nearby devices grant, even with Location permission.
        return Device.current(c) == Device.IOS18
                && Build.VERSION.SDK_INT >= 31
                && c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE);
    }

    static boolean permitted(Context c) {
        return supported(c)
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    static BluetoothAdapter adapter(Context c) {
        if (!permitted(c)) return null;
        try {
            BluetoothManager manager = c.getSystemService(BluetoothManager.class);
            return manager == null ? null : manager.getAdapter();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean adapterOn(Context c) {
        try {
            BluetoothAdapter adapter = adapter(c);
            return adapter != null && adapter.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    static BluetoothLink open(Activity c, Runnable powerOn, Runnable reconcile) {
        if (!supported(c) || Device.current(c) != Device.IOS18) return null;
        try {
            return new BluetoothLink(c, powerOn, reconcile);
        } catch (ErrnoException | IOException | RuntimeException e) {
            Log.w(TAG, "Bluetooth link unavailable");
            return null;
        }
    }

    private BluetoothLink(Activity activity, Runnable powerOn, Runnable reconcile)
            throws IOException, ErrnoException {
        this.activity = activity;
        this.powerOn = powerOn;
        this.reconcile = reconcile;
        File path = path(activity);
        if (!BluetoothLinkProtocol.validSocketPath(path, Device.IOS18.home(activity)))
            throw new IOException("Invalid Bluetooth socket path");
        LocalServerSocket server;
        try {
            try {
                StructStat st = Os.lstat(path.getPath());
                if (!OsConstants.S_ISSOCK(st.st_mode) || st.st_uid != android.os.Process.myUid()
                        || !path.delete())
                    throw new IOException("Socket in use");
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.ENOENT) throw e;
            }
            bound.bind(new LocalSocketAddress(path.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            server = new LocalServerSocket(bound.getFileDescriptor());
        } catch (ErrnoException | IOException | RuntimeException e) {
            try { bound.close(); } catch (IOException ignored) { }
            throw e;
        }
        listener = server;
        Thread worker = new Thread(this::serve, "bluetooth-discovery");
        worker.start();
    }

    static void shutdown(FileDescriptor fd) {
        if (fd == null) return;
        try { Os.shutdown(fd, OsConstants.SHUT_RDWR); } catch (ErrnoException ignored) { }
    }

    void close() {
        synchronized (this) {
            if (!lifecycle.close()) return;
            discovery.pause();
            awaitingAccess = false;
            notifyAll();
            shutdown(bound.getFileDescriptor());
            LocalSocket peer = current;
            if (peer != null) shutdown(peer.getFileDescriptor());
        }
    }

    boolean isClosed() {
        return lifecycle.isClosed();
    }

    void input() {
        discovery.input(SystemClock.elapsedRealtime());
    }

    // Let the controller queue its power request while Android asks for access. The socket
    // worker stays idle until the UI returns an answer or the link is closed.
    synchronized void accessResult(boolean allowed) {
        if (!awaitingAccess || lifecycle.isClosed()) return;
        if (allowed) input();
        awaitingAccess = false;
        notifyAll();
    }

    private void requestAccess() {
        synchronized (this) {
            if (lifecycle.isClosed()) return;
            awaitingAccess = true;
        }
        activity.runOnUiThread(() -> { if (!lifecycle.isClosed()) powerOn.run(); });
        synchronized (this) {
            while (!lifecycle.isClosed() && awaitingAccess) {
                try { wait(); }
                catch (InterruptedException e) {
                    close();
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void serve() {
        try {
            while (!lifecycle.isClosed()) {
                LocalSocket peer = listener.accept();
                boolean owned = false;
                try {
                    if (lifecycle.isClosed()) break;
                    if (!lifecycle.beginPeer()) continue;  // one effective Guest peer only
                    owned = true;
                    current = peer;
                    if (BluetoothLinkProtocol.sameUid(
                            peer.getPeerCredentials().getUid(), android.os.Process.myUid()))
                        handle(peer);
                    // No message type transfers socket ownership in R117.1.3.1.
                } catch (ErrnoException | IOException | RuntimeException e) {
                    if (!lifecycle.isClosed()) Log.w(TAG, "Bluetooth link connection closed");
                } finally {
                    if (owned) {
                        synchronized (this) { current = null; }
                        lifecycle.endPeer();
                    }
                    try { peer.close(); } catch (IOException ignored) { }
                }
            }
        } catch (IOException e) {
            if (!lifecycle.isClosed()) Log.w(TAG, "Bluetooth link closed");
        } finally {
            try { listener.close(); } catch (IOException ignored) { }
            try { bound.close(); } catch (IOException ignored) { }
        }
    }

    /** Returns true only if this connection was the minimal 'P' power notice. */
    private boolean handle(LocalSocket peer) throws ErrnoException, IOException {
        if (!HomeReady.isSince(activity, 0)) return false;
        FileDescriptor fd = peer.getFileDescriptor();
        StructPollfd p = new StructPollfd();
        p.fd = fd;
        p.events = (short) OsConstants.POLLIN;
        StructPollfd[] fds = {p};
        Os.fcntlInt(fd, OsConstants.F_SETFL, OsConstants.O_NONBLOCK);

        // Upstream distinguishes an explicit single-byte notice from a silent LE scan
        // connection with a 350 ms first-byte poll. Silent/unknown connections are closed.
        if (Os.poll(fds, BluetoothLinkProtocol.FIRST_BYTE_POLL_MS) <= 0) return false;
        if (lifecycle.isClosed() || (p.revents & OsConstants.POLLIN) == 0) return false;
        byte[] request = new byte[BluetoothLinkProtocol.MAX_REQUEST];
        int length = Os.read(fd, request, 0, request.length);
        if (BluetoothLinkProtocol.classify(request, length) != BluetoothLinkProtocol.POWER_NOTICE)
            return false;

        // A controller that already has radio access needs no UI action; closing the
        // private notice connection is the upstream behaviour (P has no response bytes).
        if (adapterOn(activity)) return false;
        BluetoothDiscovery.Request recent = discovery.request(SystemClock.elapsedRealtime());
        if (recent.hasInput()) {
            requestAccess();
        } else {
            activity.runOnUiThread(() -> { if (!lifecycle.isClosed()) reconcile.run(); });
        }
        return true;
    }
}