// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.net.Uri;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

/**
 * The firmware's download (FirmwareDownload) and then its install (FirmwareInstall), in the
 * foreground with a notification, so that they go on while the user is elsewhere and the
 * screen is off: they take a while.
 */
public final class DownloadService extends Service {
    static String startAction(Context c) { return c.getPackageName() + ".download.START"; }
    static String pauseAction(Context c) { return c.getPackageName() + ".download.PAUSE"; }
    private static final String CHANNEL = "download";
    private static final int NOTIFICATION = 1;
    private static final String TICKET = "firmware-ticket";

    private static FirmwareDownload running;  // main thread; also while the install runs
    private static volatile FirmwareInstall installing;
    private static volatile boolean localRun;
    private static volatile boolean cancelled;
    static boolean localRunning() { return localRun; }
    // Started from the guide on screen, so a plain start is allowed; the service then puts itself
    // in the foreground, and a phone that refuses that leaves no foreground owed (see onStartCommand).
    static boolean startLocal(Context c, Uri uri) {
        return startWork(c, new Intent(c, DownloadService.class).setAction(startAction(c))
                .setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    static boolean start(Context c) {
        return startWork(c, new Intent(c, DownloadService.class).setAction(startAction(c)));
    }

    private static boolean startWork(Context c, Intent intent) {
        long ticket = Kernel.firmwareSwitchGate.reserveFirmware();
        if (ticket == 0) {
            android.widget.Toast.makeText(c, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return false;
        }
        try {
            if (c.startService(intent.putExtra(TICKET, ticket)) != null) return true;
        } catch (RuntimeException e) {
            Log.w("iDroid", "cannot start firmware service", e);
        }
        Kernel.firmwareSwitchGate.finishFirmware(ticket);
        return false;
    }

    static void pause(Context c) {
        c.startService(new Intent(c, DownloadService.class).setAction(pauseAction(c)));
    }

    static boolean running() {
        return Kernel.firmwareSwitchGate.firmwareBusy();
    }

    static boolean installing() {
        return installing != null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (pauseAction(this).equals(action)) {
            if (localRun) { cancelled = true; if (installing != null) installing.stop(); return START_NOT_STICKY; }
            if (installing != null) return START_NOT_STICKY;  // it would start over: it goes on
            if (running != null) running.stop();
            else if (!running()) stopSelf();
            return START_NOT_STICKY;
        }
        long ticket = intent == null ? 0 : intent.getLongExtra(TICKET, 0);
        if (!startAction(this).equals(action) || !Kernel.firmwareSwitchGate.beginFirmware(ticket)) {
            if (!running()) stopSelf();
            return START_NOT_STICKY;
        }
        try {
            // Name the manifest's type: some Android 17 phones take a foreground service started
            // without one as of type "none" and refuse it (InvalidForegroundServiceTypeException).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else
                startForeground(NOTIFICATION, notification());
        } catch (RuntimeException e) {
            // Refused all the same: rather than the app ending, the work goes on as a plain
            // service, so best with iDroid open.
            Log.w("iDroid", "firmware download: not let into the foreground", e);
        }
        try {
            final FirmwareDownload d = new FirmwareDownload(this);
            running = d;
            final Uri local = intent.getData();
            localRun = local != null;
            cancelled = false;
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iDroid:download");
            wake.acquire();
            wifi = getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "iDroid:download");
            if (local == null) wifi.acquire();
            new Thread(() -> {
                try {
                    if (local != null) {
                        installing = new FirmwareInstall(this, local);
                        if (!cancelled && !Kernel.hasFirmware(this)) installing.run();
                    } else {
                        if (!FirmwareDownload.downloaded(this)) d.run();
                        else FirmwareDownload.status.phase = FirmwareDownload.Phase.DONE;
                        if (FirmwareDownload.status.phase == FirmwareDownload.Phase.DONE && !Kernel.hasFirmware(this)) {
                            installing = new FirmwareInstall(this);
                            installing.run();
                        }
                    }
                } finally {
                    main.post(() -> finishWork(ticket));
                }
            }, "firmware download").start();
        } catch (RuntimeException e) {
            Log.w("iDroid", "cannot start firmware work", e);
            finishWork(ticket);
            return START_NOT_STICKY;
        }
        main.postDelayed(update, 1000);
        return START_NOT_STICKY;
    }

    private void finishWork(long ticket) {
        running = null;
        installing = null;
        localRun = false;
        main.removeCallbacks(update);
        try {
            if (wake != null && wake.isHeld()) wake.release();
            if (wifi != null && wifi.isHeld()) wifi.release();
            stopForeground(STOP_FOREGROUND_REMOVE);
            getSystemService(NotificationManager.class).cancel(NOTIFICATION);
        } finally {
            stopSelf();
            Kernel.firmwareSwitchGate.finishFirmware(ticket);
        }
    }

    private final Runnable update = new Runnable() {
        @Override
        public void run() {
            if (running == null) return;
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
            main.postDelayed(this, 1000);
        }
    };

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW));
        FirmwareDownload.Status s = FirmwareDownload.status;
        boolean install = installing != null;
        String text;
        int permille;
        if (install) {
            FirmwareInstall.Status i = FirmwareInstall.status;
            permille = (int) (i.done * 1000 / FirmwareInstall.total());
            text = SetupActivity.installStep(this) + " · " + permille / 10 + " % · " + FirmwareInstall.progressDetail(this);
        } else {
            permille = (int) (s.done * 1000 / FirmwareDownload.total(this));
            text = getString(R.string.firmware_progress, Setup.bytes(s.done), Setup.bytes(FirmwareDownload.total(this)));
            if (s.phase == FirmwareDownload.Phase.DOWNLOADING && s.speed > 0)
                text += " · " + getString(R.string.firmware_speed, Setup.bytes((long) s.speed),
                        Setup.duration(this, (long) ((FirmwareDownload.total(this) - s.done) / s.speed)));
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, SetupActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause = PendingIntent.getService(this, 1,
                new Intent(this, DownloadService.class).setAction(pauseAction(this)), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(Device.current(this).words(getString(install ? R.string.notification_title_install : R.string.notification_title)))
                .setContentText(text)
                .setProgress(1000, permille, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open);
        if (!install || localRun)
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_launcher_monochrome),
                    getString(R.string.firmware_pause), pause).build());
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
