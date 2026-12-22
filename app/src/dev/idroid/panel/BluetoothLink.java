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
import java.util.Arrays;

/** Foreground discovery, Classic pairing and a single LE client. No HCI passthrough. */
final class BluetoothLink {
    private static final String TAG = "iDroidBluetooth";
    // The rate limit survives a temporary loss of focus.
    private static final BluetoothDiscovery discovery = new BluetoothDiscovery();
    // Settings asks for both transports on one tap. Limit them independently.
    private static final BluetoothDiscovery inquiry = new BluetoothDiscovery();
    private final BluetoothDiscovery offers = new BluetoothDiscovery();

    static File path(Context c) {
        return new File(Device.IOS18.home(c), "discovery.sock");
    }

    static boolean supported(Context c) {
        // Require a separate Nearby devices grant, even with Location permission.
        return Build.VERSION.SDK_INT >= 31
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
        return BluetoothLeHost.scanner(c) != null;
    }

    static BluetoothLink open(Activity c, Runnable powerOn, Runnable reconcile,
                              BluetoothPanelPairing pairing) {
        if (!supported(c) || !BluetoothBuildProfile.hostAllowed(c)) return null;
        try {
            return new BluetoothLink(c, powerOn, reconcile, pairing);
        } catch (ErrnoException | IOException | RuntimeException e) {
            Log.w(TAG, "Bluetooth link unavailable");
            return null;
        }
    }

    private final Activity activity;
    private final Runnable powerOn, reconcile;
    private final BluetoothPanelPairing pairing;
    private final LocalSocket bound = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
    private final LocalServerSocket listener;
    private final BluetoothLinkProtocol.Lifecycle lifecycle = new BluetoothLinkProtocol.Lifecycle();
    private volatile boolean closed;
    private LocalSocket current, le, classic, visibility, gatt;
    private final BluetoothDiscovery.Peers<BluetoothPanelPeripheral> peers = new BluetoothDiscovery.Peers<>();
    private boolean awaitingAccess;

    private BluetoothLink(Activity activity, Runnable powerOn, Runnable reconcile,
                          BluetoothPanelPairing pairing)
            throws IOException, ErrnoException {
        this.activity = activity;
        this.powerOn = powerOn;
        this.reconcile = reconcile;
        this.pairing = pairing;
        File path = path(activity);
        try {
            StructStat st = Os.lstat(path.getPath());
            if (!OsConstants.S_ISSOCK(st.st_mode) || st.st_uid != android.os.Process.myUid() || !path.delete())
                throw new IOException("Socket in use");
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.ENOENT) throw e;
        }
        try {
            bound.bind(new LocalSocketAddress(path.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            listener = new LocalServerSocket(bound.getFileDescriptor());
        } catch (IOException | RuntimeException e) {
            bound.close();
            throw e;
        }
        new Thread(this::serve, "bluetooth-discovery").start();
    }

    static void shutdown(FileDescriptor fd) {
        if (fd == null) return;
        try { Os.shutdown(fd, OsConstants.SHUT_RDWR); } catch (ErrnoException ignored) { }
    }

    synchronized void close() {
        if (!lifecycle.close()) return;
        closed = true;
        discovery.pause();
        inquiry.pause();
        offers.pause();
        awaitingAccess = false;
        notifyAll();
        shutdown(bound.getFileDescriptor());
        if (current != null) shutdown(current.getFileDescriptor());
        if (le != null) shutdown(le.getFileDescriptor());
        if (classic != null) shutdown(classic.getFileDescriptor());
        if (visibility != null) shutdown(visibility.getFileDescriptor());
        if (gatt != null) shutdown(gatt.getFileDescriptor());
        peers.clear();
    }

    boolean isClosed() {
        return closed || lifecycle.isClosed();
    }

    boolean leOwns(FileDescriptor fd) {
        return le != null && le.getFileDescriptor() == fd;
    }

    void input() {
        long now = SystemClock.elapsedRealtime();
        discovery.input(now);
        inquiry.input(now);
        offers.input(now);
    }

    // Let the controller queue its scan while Android asks for access.
    // The socket worker remains idle until the panel has focus again.
    synchronized void accessResult(boolean allowed) {
        if (!awaitingAccess || isClosed()) return;
        if (allowed) input();
        else {
            peers.clear();
            if (gatt != null) shutdown(gatt.getFileDescriptor());
            discovery.pause();
            inquiry.pause();
            offers.pause();
        }
        awaitingAccess = false;
        notifyAll();
    }

    private void requestAccess() {
        synchronized (this) {
            if (isClosed()) return;
            awaitingAccess = true;
        }
        activity.runOnUiThread(() -> { if (!isClosed()) powerOn.run(); });
        synchronized (this) {
            while (!isClosed() && awaitingAccess) {
                try { wait(); }
                catch (InterruptedException e) { close(); Thread.currentThread().interrupt(); }
            }
        }
    }

    private void serve() {
        try {
            while (!isClosed()) {
                LocalSocket peer = listener.accept();
                boolean transferred = false;
                try {
                    if (isClosed()) break;
                    if (!lifecycle.beginPeer()) continue;
                    synchronized (this) { current = peer; }
                    if (BluetoothLinkProtocol.sameUid(
                            peer.getPeerCredentials().getUid(), android.os.Process.myUid()))
                        transferred = handle(peer);
                } catch (ErrnoException | IOException | RuntimeException e) {
                    if (!isClosed()) Log.w(TAG, "Bluetooth scan unavailable");
                } finally {
                    synchronized (this) { current = null; }
                    lifecycle.endPeer();
                    if (!transferred) try { peer.close(); } catch (IOException ignored) { }
                }
            }
        } catch (IOException e) {
            if (!isClosed()) Log.w(TAG, "Bluetooth link closed");
        } finally {
            try { listener.close(); } catch (IOException ignored) { }
            try { bound.close(); } catch (IOException ignored) { }
        }
    }

    // Return true only if a worker took ownership of the socket. Keep the
    // listener free for power notices and the other transport during a scan.
    private boolean handle(LocalSocket peer) throws ErrnoException, IOException {
        FileDescriptor fd = peer.getFileDescriptor();
        long now = SystemClock.elapsedRealtime();
        BluetoothDiscovery.Request recent = discovery.request(now);
        BluetoothDiscovery.Request search = inquiry.request(now);
        BluetoothDiscovery.Request offer = offers.request(now);
        if (!HomeReady.isSince(activity, 0)) return false;
        StructPollfd p = new StructPollfd();
        p.fd = fd;
        p.events = (short) OsConstants.POLLIN;
        StructPollfd[] fds = {p};
        Os.fcntlInt(fd, OsConstants.F_SETFL, OsConstants.O_NONBLOCK);
        // 'P' for power, 'I' for Inquiry, 'V' for visibility, 'C' for Classic, 'G' for GATT.
        // A silent connection is LE. Ignore transient filter changes.
        boolean explicit = Os.poll(fds, BluetoothLinkProtocol.FIRST_BYTE_POLL_MS) != 0;
        if (explicit) {
            byte[] msg = new byte[9];
            if (isClosed() || (p.revents & OsConstants.POLLIN) == 0) return false;
            int length = Os.read(fd, msg, 0, msg.length);
            // 'C' identifies a selected Classic audio result. Like a
            // visibility offer, this can outlive focus during Android's UI.
            if (length == 7 && msg[0] == 'C') {
                byte[] requestBytes = Arrays.copyOf(msg, length);
                activity.runOnUiThread(() -> {
                    if (!isClosed()) pairing.select(peer, requestBytes, now);
                    else try { peer.close(); } catch (IOException ignored) { }
                });
                return true;
            }
            if (length > 0 && msg[0] == 'G') {
                synchronized (this) {
                    if (isClosed() || gatt != null || Os.poll(fds, 0) != 0) return false;
                    BluetoothPanelPeripheral target = peers.take(msg, length, SystemClock.elapsedRealtime());
                    if (target == null) return false;
                    gatt = peer;
                    new Thread(() -> connect(peer, fds, target), "ble-gatt").start();
                    return true;
                }
            }
            if (length != 1) return false;
            if (msg[0] == 'J') {
                // Only an accepted, foreground Inquiry can start an iAP
                // listener. This second socket survives Inquiry Complete.
                synchronized (this) {
                    if (isClosed() || classic == null || !BluetoothRuntime.iAPBluetooth()
                            || Os.poll(fds, 0) != 0) return false;
                }
                activity.runOnUiThread(() -> {
                    if (!isClosed()) pairing.startCarInquiry(peer);
                    else try { peer.close(); } catch (IOException ignored) { }
                });
                return true;
            }
            if (msg[0] == 'V') {
                synchronized (this) {
                    if (isClosed() || visibility != null || !offer.hasInput()) return false;
                    visibility = peer;
                }
                new Thread(() -> offerVisibility(peer, fds, offer), "bt-visibility").start();
                return true;
            }
            boolean powerNotice = BluetoothLinkProtocol.classify(msg, length)
                    == BluetoothLinkProtocol.POWER_NOTICE;
            if (powerNotice) {
                synchronized (this) { peers.clear(); }
                activity.runOnUiThread(() -> {
                    if (!isClosed()) {
                        pairing.stopCarInquiry();
                        pairing.audio().clear();
                    }
                });
                if (adapterOn(activity)) return false;
                if (recent.hasInput()) {
                    requestAccess();
                } else {
                    // A late controller open cannot prompt. Recheck on the UI
                    // thread so iOS does not stay on without radio access.
                    activity.runOnUiThread(() -> { if (!isClosed()) reconcile.run(); });
                }
            }
            if (msg[0] != 'I' || !search.hasInput() || Os.poll(fds, 350) != 0) return false;
        }
        synchronized (this) {
            if (isClosed()) return false;
            if (explicit) {
                // A skipped inquiry consumes the tap but no radio-start slot.
                if (!inquiry.consume(search) || classic != null) return false;
                classic = peer;
            } else {
                if (le != null || !discovery.reserve(recent)) return false;
                peers.begin(SystemClock.elapsedRealtime());
                le = peer;
            }
        }
        new Thread(() -> scan(peer, fds, explicit, now), explicit ? "bt-inquiry" : "ble-scan").start();
        return true;
    }

    private void offerVisibility(LocalSocket peer, StructPollfd[] fds, BluetoothDiscovery.Request request) {
        boolean posted = false;
        try {
            // Wait for the first Inquiry to finish. Leaving the page or turning
            // Bluetooth off closes the socket instead. Ignore brief restarts.
            byte[] done = new byte[2];
            if (isClosed() || Os.poll(fds, BluetoothDiscovery.SCAN_MS) <= 0
                    || Os.read(fds[0].fd, done, 0, done.length) != 1 || done[0] != 'D'
                    || Os.poll(fds, 350) != 0 || !offers.consume(request)) return;
            BluetoothAdapter adapter = adapter(activity);
            if (adapter == null || !BluetoothPanelInquiry.idle(activity, adapter)
                    || !activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
                    || Os.poll(fds, 0) != 0) return;
            activity.runOnUiThread(() -> finishVisibility(peer, true));
            posted = true;
        } catch (ErrnoException | IOException | RuntimeException ignored) {
            // Losing the offer must not affect either scan or the guest switch.
        } finally {
            if (!posted) finishVisibility(peer, false);
        }
    }

    // Transfer ownership before either system dialog interrupts focus and
    // closes this scan link. A queued callback cannot revive a closed link.
    private void finishVisibility(LocalSocket peer, boolean ready) {
        synchronized (this) {
            if (visibility != peer) return;
            visibility = null;
        }
        if (ready && !isClosed()) pairing.request(peer);
        else try { peer.close(); } catch (IOException ignored) { }
    }

    private void scan(LocalSocket peer, StructPollfd[] fds, boolean classicRequest, long requested) {
        try (LocalSocket owned = peer) {
            if (isClosed() || Os.poll(fds, 0) != 0) return;
            if (classicRequest) BluetoothPanelInquiry.scan(activity.getApplicationContext(), fds, inquiry, pairing, requested);
            else BluetoothLeHost.scan(this, activity.getApplicationContext(), owned.getFileDescriptor(), fds, peers);
        } catch (ErrnoException | IOException | RuntimeException e) {
            if (!isClosed()) Log.w(TAG, "Bluetooth scan unavailable");
        } finally {
            synchronized (this) {
                if (classicRequest) classic = null;
                else le = null;
            }
        }
    }

    private void connect(LocalSocket peer, StructPollfd[] fds, BluetoothPanelPeripheral target) {
        try (LocalSocket owned = peer) {
            if (isClosed()) return;
            BluetoothPanelGatt.run(owned.getFileDescriptor(), target.services,
                    activity.getApplicationContext(), target.device, fds);
        } catch (ErrnoException | IOException | RuntimeException e) {
            // Closing this socket reports failure or disconnection to the guest.
        } finally {
            synchronized (this) { gatt = null; }
        }
    }
}