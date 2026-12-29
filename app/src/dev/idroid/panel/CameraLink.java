// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.params.MeteringRectangle;
import android.util.Range;
import android.util.Rational;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.display.DisplayManager;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.view.Display;
import android.util.DisplayMetrics;
import android.util.Size;
import android.util.SizeF;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.view.Surface;
import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.json.JSONException;
import dev.idroid.panel.CameraSelection.Request;

/** Foreground Android endpoint for the guest capture service's camera streams. */
final class CameraLink implements Closeable {
    private static final String TAG = "iDroidCamera";
    private static void diag(String message) {
        Log.w(TAG, "camera-diag: " + message);
    }

    static final String ENABLED = "iphone_camera_enabled";
    static final String HAS_WIDE = "camera_has_ultra_wide";
    static final String PREFER_WIDE = "iphone_prefer_ultra_wide";
    static final String GALLERY_SYNC = CameraGallery.SYNC_KEY;
    private static final String GUEST_LIVE_PREF = "guest_live_photo_on";
    static final int REQUEST = 71;
    private final Activity activity;
    private final HandlerThread thread = new HandlerThread("camera-frames");
    private final Handler handler;
    private final HandlerThread socketThread = new HandlerThread("camera-socket");
    private final Handler sender;
    private final HandlerThread jpegThread = new HandlerThread("camera-jpeg");
    private final Handler jpegDecoder;
    private final HandlerThread galleryThread = new HandlerThread("camera-gallery");
    private final Handler galleryWriter;
    private static final class Client {
        final LocalSocket socket;
        final boolean front;
        /** The back camera at its widest zoom ratio, the guest's "Back Ultra Wide Camera". */
        final boolean wide;
        // Camera handler only. Each shutter byte needs its own frame on a preview-only stream.
        int pendingPreviewShots;
        final CameraMetering.Point meteringPoint = new CameraMetering.Point();
        int exposureBias;
        boolean focusScanning;
        int sensorToGuestRotation;
        // Camera handler only. Shutters deferred during an AF scan survive pause/resume.
        // Each entry is the Guest flash command (CameraFlash.CMD_STILL_FLASH_*).
        final ArrayDeque<Integer> pendingStillShots = new ArrayDeque<>();
        // Camera handler only. Acquired JPEG stills still decoding or awaiting socket delivery.
        int inFlightJpegStills;
        boolean asked; // UI thread only, once per guest connection
        // The guest reads the frame sizes once, at the start of its connection: what it was
        // told, as the streams deliver them (before rotation), for every camera opened after.
        volatile String sentCameraId;
        Size sentPreview, sentStill;
        Boolean sentStillJpeg;
        volatile CameraSelection.ZoomRequest userGuestZoom;
        volatile Source zoomSource;
        // Host side Guest StillImage ACK state for this Peer only (R117-CAMERA-10.11).
        final StillAck.Tracker stillAcks = new StillAck.Tracker();
        volatile boolean sceneMetaEnabled;
        Client(LocalSocket socket, boolean front, boolean wide) {
            this.socket = socket;
            this.front = front;
            this.wide = wide;
        }
    }

    private final SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener =
            (sharedPreferences, key) -> {
                if (CameraLink.ENABLED.equals(key))
                    applyEnabled(sharedPreferences.getBoolean(CameraLink.ENABLED, true));
            };
    /** R117.8: runtime camera kill switch; false means capture requests are refused. */
    private volatile boolean disabled;
    private LocalSocket bound;
    private volatile Client current;
    private final List<LocalSocket> encoders = new ArrayList<>();
    private final List<LocalSocket> zoomPeers = new ArrayList<>();
    private long zoomEpoch;
    private volatile long currentZoomEpoch;
    private volatile boolean closed;
    private volatile boolean paused;
    private boolean requestingPermission; // UI thread only
    /** Android's camera went from under an open stream: open it again on the next resume. */
    private volatile boolean lost;
    private volatile Client activeClient;
    /** Camera handler only. Counts the opens and releases: a callback of an earlier one is stale. */
    private int generation;
    /** Timed retries, and hardware errors, since the last frame or resume. */
    private volatile int retries, errors;
    private static final int LIMIT = 5;
    private final Runnable retry = this::recover;
    private final TorchLink.CameraTorch torch = this::setTorch;
    private boolean torchOn; // Camera handler only
    private final CameraManager.AvailabilityCallback availability = new CameraManager.AvailabilityCallback() {
        // Any camera: with no concurrent cameras, letting another one go frees ours too.
        @Override public void onCameraAvailable(String id) { recover(); }
        @Override public void onCameraAccessPrioritiesChanged() { recover(); }
    };
    private CameraDevice camera;
    private CameraCharacteristics cameraInfo;
    private Source activeSource;
    private boolean cameraHasAutoFocus;
    private boolean cameraHasFlash;
    private float cameraAperture = 1.8f;
    private boolean stillReaderIsJpeg;
    private boolean previewDowngraded;
    private boolean stillDowngradedToYuv;
    private ImageReader reader;
    private ImageReader stillReader;
    private CameraCaptureSession session;
    private Integer cameraRotation;
    /** Baseline CONTROL_ZOOM_RATIO of the selected source (e.g., 0.6x for ultra-wide), or null for 1x. */
    private Float baseZoomRatio;
    /** CONTROL_ZOOM_RATIO for every request of the open camera, or null for none. */
    private Float zoomRatio;
    private int lastAfState = CaptureResult.CONTROL_AF_STATE_INACTIVE;
    private int lastAeState = CaptureResult.CONTROL_AE_STATE_INACTIVE;
    private CameraFlash.SceneMeta lastSceneMeta;
    private CameraFlash.SceneMeta lastSentSceneMeta;
    private int framesSinceSceneMeta;
    private boolean lastKnownDarkScene;
    private int unstableAeFrames;
    private int activeFlashCaptureMode;
    private boolean waitingForAePrecapture;
    private long precaptureTriggerFrame = -1;
    private static final long AE_PRECAPTURE_TIMEOUT_MS = 1200L;
    private final Runnable aePrecaptureTimeout = this::finishAePrecapture;
    private boolean afTimeoutScheduled;
    private final Runnable afCaptureTimeout = this::firePendingAfCaptures;
    private volatile CameraSelection.ZoomRequest pendingGuestZoom;
    private final Runnable applyZoomTask = this::applyPendingZoom;
    private String lastPhysicalId;
    /** The name the guest's ultrawide lens has in the capabilities and the D27 profile. */
    static final String ULTRA_WIDE = "Back Ultra Wide Camera";
    private int copyRotation;
    private int stillSensorOrientation;
    private int stillLensFacing = -1;
    private int jpegScalerRotationDegrees;
    private final LivePhotoCompat livePhotos;
    private final PanelView panel;
    private volatile boolean guestLivePhotoOn;
    /** Camera handler only. Sequence for shutter requests, logged through the still lifecycle. */
    private long stillRequestSequence;
    /** Camera handler only. Last CONTROL_ZOOM_RATIO reported by Camera2 capture results. */
    private Float lastObservedZoomRatio;

    private final CameraCaptureSession.CaptureCallback previewCallback = new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest req, TotalCaptureResult result) {
            if (s != session) return;
            Integer af = result.get(CaptureResult.CONTROL_AF_STATE);
            if (af != null) {
                lastAfState = af;
            }
            Integer ae = result.get(CaptureResult.CONTROL_AE_STATE);
            if (ae != null) lastAeState = ae;
            maybeSendSceneMeta(result);
            if (waitingForAePrecapture) {
                if (precaptureTriggerFrame >= 0 && result.getFrameNumber() >= precaptureTriggerFrame
                        && ae != null && CameraFlash.isAePrecaptureDone(ae)) {
                    finishAePrecapture();
                }
                return;
            }
            if (af != null && activeFlashCaptureMode == 0) {
                Client active = activeClient;
                if (active != null && !active.pendingStillShots.isEmpty()
                        && af != CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
                        && af != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN) {
                    firePendingAfCaptures();
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Float observed = result.get(CaptureResult.CONTROL_ZOOM_RATIO);
                if (observed != null && (lastObservedZoomRatio == null
                        || Math.abs(lastObservedZoomRatio - observed) >= 0.005f)) {
                    lastObservedZoomRatio = observed;
                    diag("camera-zoom result ratio=" + observed);
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                String phys = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
                if (phys != null && !phys.equals(lastPhysicalId)) {
                    lastPhysicalId = phys;
                    diag("camera-multilens active physical camera -> " + phys
                            + (zoomRatio == null ? "" : " (zoom " + zoomRatio + ")"));
                }
            }
        }
    };

    CameraLink(Activity activity, PanelView panel) throws IOException {
        this.activity = activity;
        this.panel = panel;
        livePhotos = new LivePhotoCompat(activity);
        instance = this;
        prefs = CameraControl.prefs(activity);
        guestLivePhotoOn = prefs.getBoolean(GUEST_LIVE_PREF, false);
        livePhotos.setLiveEnabled(guestLivePhotoOn);
        diag("camera-live initial enabled=" + guestLivePhotoOn + " (explicit persisted state)");
        disabled = !prefs.getBoolean(ENABLED, true);
        prefs.registerOnSharedPreferenceChangeListener(prefListener);
        File path = new File(Kernel.home(activity), "camera.sock");  // beside the root: where ikernel looks
        path.delete();  // only here: as this link closes, the next one's may be there
        LocalSocket socket = new LocalSocket(LocalSocket.SOCKET_STREAM);
        LocalServerSocket server = null;
        CameraManager manager = null;
        boolean availabilityRegistered = false;
        try {
            socket.bind(new LocalSocketAddress(path.toString(), LocalSocketAddress.Namespace.FILESYSTEM));
            server = new LocalServerSocket(socket.getFileDescriptor());
            bound = socket;
            thread.start();
            handler = new Handler(thread.getLooper());
            manager = activity.getSystemService(CameraManager.class);
            if (manager != null) {
                manager.registerAvailabilityCallback(availability, handler);
                availabilityRegistered = true;
            }
            socketThread.start();
            sender = new Handler(socketThread.getLooper());
            jpegThread.start();
            jpegDecoder = new Handler(jpegThread.getLooper());
            galleryThread.start();
            galleryWriter = new Handler(galleryThread.getLooper());
            diag("camera-preview listen path=" + path + " state=started enabled=" + !disabled);
            final LocalServerSocket listener = server;
            new Thread(() -> serve(socket, listener), "camera-link").start();
        } catch (IOException | RuntimeException e) {
            bound = null;
        try { prefs.unregisterOnSharedPreferenceChangeListener(prefListener); } catch (RuntimeException ignored) {}
            if (availabilityRegistered && manager != null) {
                try { manager.unregisterAvailabilityCallback(availability); } catch (RuntimeException ignored) {}
            }
            if (thread.isAlive()) thread.quitSafely();
            if (socketThread.isAlive()) socketThread.quitSafely();
            if (jpegThread.isAlive()) jpegThread.quitSafely();
            if (galleryThread.isAlive()) galleryThread.quitSafely();
            if (server != null) try { server.close(); } catch (IOException ignored) {}
            try { socket.close(); } catch (IOException ignored) {}
            throw e;
        }
    }

    private static final int ACCEPT_RETRIES = 3;
    private static final long ACCEPT_RETRY_MS = 100;

    private void serve(LocalSocket socket, LocalServerSocket server) {
        int failures = 0;
        try {
            while (!closed) {
                LocalSocket peer;
                try {
                    peer = server.accept();
                    failures = 0;
                    diag("camera-preview accept ok");
                } catch (IOException e) {
                    if (closed) break;
                    if (++failures > ACCEPT_RETRIES) {
                        Log.w(TAG, "Capture listener closed", e);
                        break;
                    }
                    Log.w(TAG, "Capture accept failed, retrying", e);
                    synchronized (this) {
                        if (closed) break;
                        try { wait(ACCEPT_RETRY_MS); }
                        catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    continue;
                }
                if (closed) {
                    try { peer.close(); } catch (IOException ignored) {}
                    break;
                }
                new Thread(() -> {
                    try {
                        handleClient(peer);
                    } catch (RuntimeException e) {
                        // Last-resort Peer isolation: one camera-peer must never terminate Host.
                        Log.e(TAG, "camera-peer uncaught exception isolated", e);
                    }
                }, "camera-peer").start();
            }
        } finally {
            synchronized (this) {
                if (bound == socket) bound = null;
            }
            try { server.close(); } catch (IOException ignored) {}
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private void handleClient(LocalSocket peer) {
        Client client = null;
        int peerMode = -1;
        try (LocalSocket socket = peer) {
            int peerUid = socket.getPeerCredentials().getUid();
            int selfUid = android.os.Process.myUid();
            if (peerUid != selfUid) {
                diag("camera-preview client uid peer=" + peerUid + " self=" + selfUid + " result=reject");
                return;
            }
            socket.setSoTimeout(5000);
            InputStream in = new LocalSocketInput(socket.getInputStream());
            int mode = in.read();
            peerMode = mode;
            final String modeName;
            switch (mode) {
                case 5: modeName = "preview"; break;
                case 6: modeName = "wide"; break;
                case 7: modeName = "front"; break;
                case 8: modeName = "video-encoder"; break;
                case 9: modeName = "video-encoder-hevc"; break;
                case 10: modeName = "camera-zoom"; break;
                case 11: modeName = "still-heif"; break;
                case 12: modeName = "camera-absolute-zoom"; break;
                default: modeName = "invalid"; break;
            }
            // Mode 11 is pure software/host MediaCodec still-image encoding: it never opens CameraDevice,
            // mic, torch or preview hardware, so it stays available when the physical camera is disabled.
            // UID self-check above and StillHeifLink capacity/timeout guards still apply. Mode 11 sockets
            // are intentionally NOT stored in 'encoders' so applyEnabled(false) never disconnects them.
            if (mode == 11) {
                diag("camera-preview client uid peer=" + peerUid + " self=" + selfUid
                        + " result=pass mode=11 kind=still-heif enabled=" + !disabled);
                synchronized (this) { if (closed) return; }
                try {
                    StillHeifLink.serve(socket, activity);
                } catch (RuntimeException e) {
                    Log.e(TAG, "still-heif bridge failed", e);
                }
                return;
            }
            if (disabled) {
                diag("camera-preview client mode=" + mode + " kind=" + modeName
                        + " reject reason=camera-disabled");
                return;
            }
            diag("camera-preview client uid peer=" + peerUid + " self=" + selfUid + " result=pass");
            diag("camera-preview client mode=" + mode + " kind=" + modeName);
            if (mode == 8) {
                synchronized (this) {
                    if (closed) return;
                    encoders.add(socket);
                }
                try {
                    VideoEncoderLink.serve(socket);
                } catch (IOException | RuntimeException e) {
                    // AVC Peer failure is contained here: Preview and JPEG Peers keep running.
                    Log.e(TAG, "camera-avc peer failed; Host stays alive", e);
                } finally {
                    synchronized (this) { encoders.remove(socket); }
                }
                return;
            }
            if (mode == 9) {
                // HEVC mode 9: generic encoder used by H264H7.videoencoder for HEIF/HEVC.
                synchronized (this) {
                    if (closed) return;
                    encoders.add(socket);
                }
                try {
                    VideoEncoderLink.serveHevc(socket);
                } catch (IOException | RuntimeException e) {
                    Log.e(TAG, "camera-hevc peer failed; Host stays alive", e);
                } finally {
                    synchronized (this) { encoders.remove(socket); }
                }
                return;
            }
            if (mode == 10 || mode == 12) {
                // Mode 10 remains source-relative for previously deployed Guest code.
                // Mode 12 carries CameraUI display ratios, with an absolute Camera2 min/max
                // handshake, so a mode-6 stream cannot apply its starting ratio a second time.
                boolean absolute = mode == 12;
                final Client owner;
                final long peerEpoch;
                synchronized (this) {
                    if (closed) return;
                    owner = current;
                    peerEpoch = zoomEpoch;
                    if (owner == null || owner.front) {
                        socket.getOutputStream().write(zoomHandshake(absolute, null));
                        return;
                    }
                    zoomPeers.add(socket);
                }
                try {
                    Source source = rearZoomSource(owner);
                    if (peerEpoch != currentZoomEpoch) return;
                    socket.getOutputStream().write(zoomHandshake(absolute, source));
                    socket.setSoTimeout(0);
                    byte[] raw = new byte[4];
                    while (in.read() == 1 && readFully(in, raw)) {
                        float zoom = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getFloat();
                        if (Float.isFinite(zoom) && zoom > 0f) {
                            diag("camera-zoom command zoom=" + zoom + " absolute=" + absolute);
                            setZoomRatio(new CameraSelection.ZoomRequest(zoom, absolute), peerEpoch);
                        }
                    }
                } finally {
                    synchronized (this) { zoomPeers.remove(socket); }
                }
                return;
            }
            if (mode != 5 && mode != 6 && mode != 7) {
                diag("camera-preview client reject mode=" + mode + " kind=invalid");
                return;
            }
            socket.setSoTimeout(0);
            client = new Client(socket, mode == 7, mode == 6);
            // Never force Live Photo back ON when the Guest reconnects a preview/lens.
            // Keep the tracked Guest toggle (or the initial ON for a fresh Camera open).
            if (Device.current(activity) == Device.IPHONE16PRO) {
                livePhotos.setLiveEnabled(guestLivePhotoOn);
            }
            diag("camera-preview client accepted mode=" + mode + " front=" + (mode == 7) + " wide=" + (mode == 6)
                    + " live=" + guestLivePhotoOn);
            Client previous;
            List<LocalSocket> staleZoomPeers = null;
            synchronized (this) {
                if (closed) return;
                previous = current;
                current = client;
                currentZoomEpoch = ++zoomEpoch;
                pendingGuestZoom = null;
                if (!zoomPeers.isEmpty()) staleZoomPeers = new ArrayList<>(zoomPeers);
            }
            if (staleZoomPeers != null) for (LocalSocket zp : staleZoomPeers) disconnect(zp);
            if (previous != null) {
                // The replacement may leave before open() releases the old camera.
                handler.post(() -> releaseCameraIf(previous));
                disconnect(previous.socket);
            }
            Client active = client;
            activity.runOnUiThread(() -> startWhenAllowed(active));
            while (true) {
                int tag = in.read();
                if (tag < 0) break;
                if (CameraFlash.isStillCommand(tag)) {
                    final int flashMode = tag;
                    if (disabled) diag("camera-still reject reason=camera-disabled");
                    else {
                        sampleGuestLiveState();
                        handler.post(() -> captureStill(active, flashMode));
                    }
                } else if (tag == CameraFlash.CMD_ENABLE_SCENE_META) {
                    active.sceneMetaEnabled = true;
                    handler.post(() -> { if (activeClient == active) lastSentSceneMeta = null; });
                } else if (tag >= 128) {
                    byte[] crop = new byte[4];
                    if (!readFully(in, crop)) break;
                    ByteBuffer bounds = ByteBuffer.wrap(crop).order(ByteOrder.BIG_ENDIAN);
                    int width = Short.toUnsignedInt(bounds.getShort());
                    int height = Short.toUnsignedInt(bounds.getShort());
                    handler.post(() -> meter(active, tag, width, height));
                } else if (tag == CameraMetering.CLEAR_POINT || CameraMetering.isBias(tag)) {
                    handler.post(() -> meter(active, tag, 0, 0));
                } else if (tag == StillAck.TAG) {
                    byte[] lenBytes = new byte[4];
                    if (!readFully(in, lenBytes)) break;
                    int len = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
                    if (len < 0 || len > 256) {
                        diag("camera-still ack invalid_len=" + len);
                        break;
                    }
                    byte[] body = new byte[4 + len + 8 + 4 + 4 + 8 + 4];
                    System.arraycopy(lenBytes, 0, body, 0, 4);
                    if (!readFully(in, body, 4, body.length - 4)) break;
                    StillAck ack = StillAck.parseBody(body);
                    if (ack == null) {
                        diag("camera-still ack parse_failed bytes=" + body.length);
                    } else {
                        handleStillAck(active, ack);
                    }
                } else {
                    diag("camera-preview unknown control byte=" + tag + " result=close");
                    break;
                }
            }
        } catch (IOException e) {
            if (!closed) Log.w(TAG, "Capture connection closed", e);
        } catch (Exception e) {
            // Per-Peer isolation: runtime failures in any camera Peer are logged with stack
            // and stay out of the Host process. Errors (VM fatal) are intentionally not caught.
            if (!closed) Log.e(TAG, "camera-peer mode=" + peerMode + " failed; isolated", e);
        } finally {
            if (client != null) {
                Client finishing = client;
                boolean wasCurrent;
                List<LocalSocket> staleZoomPeers = null;
                synchronized (this) {
                    wasCurrent = (current == finishing);
                    if (wasCurrent) {
                        current = null;
                        currentZoomEpoch = ++zoomEpoch;
                        pendingGuestZoom = null;
                        if (!zoomPeers.isEmpty()) staleZoomPeers = new ArrayList<>(zoomPeers);
                    }
                }
                if (wasCurrent) Log.i(TAG, "stream ended" + (paused ? " while away" : ""));
                if (staleZoomPeers != null) for (LocalSocket zp : staleZoomPeers) disconnect(zp);
                if (wasCurrent) handler.post(() -> releaseCameraIf(finishing));
            }
        }
    }

    private static boolean readFully(InputStream in, byte[] dst) throws IOException {
        return readFully(in, dst, 0, dst.length);
    }

    private static boolean readFully(InputStream in, byte[] dst, int offset, int length) throws IOException {
        int off = offset, end = offset + length;
        while (off < end) {
            int n = in.read(dst, off, end - off);
            if (n < 0) return false;
            off += n;
        }
        return true;
    }

    private void startWhenAllowed(Client client) {
        if (closed || paused || disabled || current != client || requestingPermission) return;
        if (granted()) handler.post(() -> open(client));
        else if (!client.asked) {
            client.asked = requestingPermission = true;
            activity.requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST);
        }
    }

    private boolean granted() {
        return activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    void permissionResult(boolean allowed) {
        requestingPermission = false;
        Client client = current;
        if (closed || client == null) return;
        client.asked = true;
        if (allowed && !disabled) handler.post(() -> open(client));
        // A denial must not cut the guest socket. The user can grant access in Android
        // settings and return to the same preview without relaunching Camera.
        else if (!paused) Log.w(TAG, "camera permission denied; keeping guest socket");
    }

    private void open(Client client) {
        if (closed || paused || disabled || current != client) return;
        if (!granted()) { diag("camera-preview open skip reason=no-permission"); return; }
        diag("camera-preview open enter front=" + client.front + " wide=" + client.wide + " mode=" + (client.front ? 7 : client.wide ? 6 : 5));
        releaseCamera();
        lost = false;
        handler.removeCallbacks(retry);
        final int opened = generation;
        activeClient = client;
        livePhotos.setCameraActive(true);
        CameraManager manager = activity.getSystemService(CameraManager.class);
        if (manager == null) {
            diag("camera-preview open manager=null");
            disconnect(client.socket);
            return;
        }
        try {
            Request request = client.front ? Request.FRONT : client.wide ? Request.WIDE : Request.BACK;
            Source source = sources(activity, manager, request, client.sentCameraId).selected();
            if (source != null) {
                CameraCharacteristics info = source.info;
                Integer mount = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
                int facing = info.get(CameraCharacteristics.LENS_FACING) == null ? -1 : info.get(CameraCharacteristics.LENS_FACING);
                int degrees = mount == null ? 0 : (mount + 270) % 360;
                Integer rotation = scalerRotation(info, degrees);
                int softwareRotation = rotation != null && rotation != CaptureRequest.SCALER_ROTATE_AND_CROP_NONE
                        ? 0 : degrees;
                diag("camera-multilens open selected request=" + request + " camera_id=" + source.id
                        + " lens_facing=" + facing + " sensor_orientation=" + (mount == null ? -1 : mount));
                diag("camera-multilens geometry camera_id=" + source.id
                        + " physical=" + physicalCameraIds(info)
                        + " focal=" + focalLengths(info)
                        + " pixel_um=" + lensPixelSize(info, source.still)
                        + " preview=" + (source.sizes == null ? "none" : "available")
                        + " still=" + source.still.getWidth() + "x" + source.still.getHeight());
                diag("camera-preview CameraManager.openCamera camera_id=" + source.id);
                manager.openCamera(source.id, new CameraDevice.StateCallback() {
                    @Override public void onOpened(CameraDevice device) {
                        if (opened != generation || current != client || closed || paused) {
                            device.close();
                            return;
                        }
                        diag("camera-preview CameraDevice.onOpened id=" + device.getId());
                        camera = device;
                        client.sensorToGuestRotation = degrees;
                        cameraInfo = info;
                        activeSource = source;
                        Float minFocus = info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
                        cameraHasAutoFocus = minFocus != null && minFocus > 0f;
                        Boolean hasFlash = info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                        cameraHasFlash = Boolean.TRUE.equals(hasFlash);
                        float[] apertures = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
                        cameraAperture = apertures != null && apertures.length > 0 ? apertures[0] : 1.8f;
                        cameraRotation = rotation;
                        baseZoomRatio = source.zoom;
                        Source advertised;
                        synchronized (client) {
                            advertised = client.zoomSource;
                            client.zoomSource = source;
                        }
                        if (!client.front && advertised != null && !advertised.id.equals(source.id))
                            resetZoomPeers();
                        CameraSelection.ZoomRequest guestZoom = !client.front ? pendingGuestZoom : null;
                        if (guestZoom == null && !client.front) guestZoom = client.userGuestZoom;
                        zoomRatio = resolveZoom(info, baseZoomRatio, guestZoom);
                        if (guestZoom != null && zoomRatio != null) client.userGuestZoom = guestZoom;
                        copyRotation = softwareRotation;
                        stillSensorOrientation = mount == null ? 0 : mount;
                        stillLensFacing = facing;
                        jpegScalerRotationDegrees = (rotation != null
                                && rotation != CaptureRequest.SCALER_ROTATE_AND_CROP_NONE)
                                ? degrees : 0;
                        startPreview(client, source);
                    }
                    @Override public void onDisconnected(CameraDevice device) {
                        if (opened != generation) { device.close(); return; }
                        diag("camera-preview CameraDevice.onDisconnected id=" + device.getId());
                        if (camera == device) releaseCamera();
                        else device.close();
                        Log.w(TAG, "Android took the camera away");
                        lose();  // the guest stays: iOS does not reconnect a cut stream
                    }
                    @Override public void onError(CameraDevice device, int error) {
                        if (opened != generation) { device.close(); return; }
                        diag("camera-preview CameraDevice.onError id=" + device.getId() + " error=" + error);
                        Log.w(TAG, "Camera error " + error);
                        if (camera == device) releaseCamera();
                        else device.close();
                        if (error == ERROR_CAMERA_DEVICE || error == ERROR_CAMERA_SERVICE) errors++;
                        lose();
                    }
                }, handler);
                diag("camera-preview CameraManager.openCamera returned camera_id=" + source.id);
                return;
            }
            diag("camera-multilens open selected=none request=" + request);
        } catch (CameraAccessException | SecurityException e) {
            diag("camera-preview open " + e.getClass().getSimpleName() + " message=" + e.getMessage());
            Log.w(TAG, "Cannot open requested camera", e);
            if (e instanceof CameraAccessException) {  // in use elsewhere, for now
                lose();
                return;
            }
        }
        disconnect(client.socket);
    }

    private static String physicalCameraIds(CameraCharacteristics info) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "n/a";
        try {
            java.util.Set<String> ids = info.getPhysicalCameraIds();
            return ids == null || ids.isEmpty() ? "none" : new ArrayList<>(ids).toString();
        } catch (RuntimeException e) {
            return "error";
        }
    }

    private static String focalLengths(CameraCharacteristics info) {
        float[] focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        if (focal == null || focal.length == 0) return "none";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < focal.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(focal[i]);
        }
        return sb.append("]").toString();
    }

    private static double lensPixelSize(CameraCharacteristics info, Size still) {
        if (info == null || still == null) return 0.0;
        SizeF physical = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        return physical == null ? 0.0 : CameraLensGeometry.effectivePixelSizeUm(
                physical.getWidth(), physical.getHeight(), still.getWidth(), still.getHeight());
    }

    private static Size[] yuvSizes(CameraCharacteristics info) {
        StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        return map == null ? null : map.getOutputSizes(ImageFormat.YUV_420_888);
    }

    private static Size[] jpegSizes(CameraCharacteristics info) {
        StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        return map == null ? null : map.getOutputSizes(ImageFormat.JPEG);
    }

    private static boolean supportsSize(Size[] sizes, Size wanted) {
        if (sizes == null || wanted == null) return false;
        for (Size s : sizes) if (s.equals(wanted)) return true;
        return false;
    }

    private static Size previewSize(Context context, Size[] sizes) {
        if (!constrainedMemory(context)) {
            // On 12 GB+ phones, prefer 1920x1440 (2K 4:3) for a sharper viewfinder.
            Size hiRes = selectSize(sizes, 1920, 1440);
            if (hiRes != null) return hiRes;
        }
        return displayPreviewSize(context, sizes);
    }

    private static Size displayPreviewSize(Context context, Size[] sizes) {
        int w = 0, h = 0;
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        Display display = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (display != null) {
            Display.Mode mode = display.getMode();
            w = mode.getPhysicalWidth();
            h = mode.getPhysicalHeight();
        }
        if (w <= 0 || h <= 0) {
            DisplayMetrics metrics = context.getResources().getDisplayMetrics();
            w = metrics.widthPixels;
            h = metrics.heightPixels;
        }
        if (w <= 0 || h <= 0) {
            w = 1920;
            h = 1080;
        }
        // Camera2 PREVIEW is bounded by the display and 1080p when paired with maximum YUV.
        return selectSize(sizes, Math.min(1920, Math.max(w, h)),
                          Math.min(1080, Math.min(w, h)));
    }

    private static int displayRotationDegrees(Context context) {
        try {
            DisplayManager dm = context.getSystemService(DisplayManager.class);
            Display display = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null) return 0;
            switch (display.getRotation()) {
                case Surface.ROTATION_90: return 90;
                case Surface.ROTATION_180: return 180;
                case Surface.ROTATION_270: return 270;
                default: return 0;
            }
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static boolean constrainedMemory(Context context) {
        ActivityManager am = context.getSystemService(ActivityManager.class);
        if (am == null) return false;
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        // 8 GB phones expose ~7.3–7.8 GiB totalMem; 12 GB+ phones expose >10.5 GiB.
        return info.totalMem > 0 && info.totalMem <= 9L * 1024 * 1024 * 1024;
    }

    private static Size stillSize(Context context, CameraCharacteristics info, Size[] sizes) {
        // On 8 GB devices, pairing a 12 MP YUV_420_888 burst stream with preview causes
        // Android's camera HAL (DMA-BUF/ISP rings), ImageReader, and guest pixel-buffer
        // pools to spike hundreds of megabytes and trigger Android LMK seconds after
        // opening Camera. Reuse the preview stream for stills on 8 GB phones, falling
        // back to the smallest valid YUV size if no preview size fits the display.
        if (constrainedMemory(context)) {
            Size preview = previewSize(context, sizes);
            if (preview != null) return preview;
            return selectSmallestSize(sizes, 4096, 3072);
        }
        int[] caps = info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps != null) {
            for (int cap : caps)
                if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE)
                    return selectSize(sizes, 4096, 3072);
        }
        return previewSize(context, sizes);
    }

    static Size selectSmallestSize(Size[] sizes, int maxLongSide, int maxShortSide) {
        Size best = null;
        long bestArea = Long.MAX_VALUE;
        for (Size size : sizes) {
            int w = size.getWidth(), h = size.getHeight();
            long longSide = Math.max(w, h), shortSide = Math.min(w, h);
            if (((w | h) & 1) != 0 || longSide > maxLongSide || shortSide > maxShortSide) continue;
            long area = (long) w * h;
            if (area < bestArea) {
                best = size;
                bestArea = area;
            }
        }
        return best;
    }

    // Prefer pixels that survive the guest sensor's 4:3 crop within the stream's budget.
    static Size selectSize(Size[] sizes, int maxLongSide, int maxShortSide) {
        Size best = null;
        long bestUsable = 0, bestArea = Long.MAX_VALUE;
        for (Size size : sizes) {
            int w = size.getWidth(), h = size.getHeight();
            long area = (long) w * h;
            long longSide = Math.max(w, h), shortSide = Math.min(w, h);
            if (((w | h) & 1) != 0 || longSide > maxLongSide || shortSide > maxShortSide) continue;
            long usable = Math.min(longSide, shortSide * 4 / 3) * Math.min(shortSide, longSide * 3 / 4);
            if (usable > bestUsable || (usable == bestUsable && area < bestArea)) {
                best = size;
                bestUsable = usable;
                bestArea = area;
            }
        }
        return best;
    }

    /**
     * The lowest CONTROL_ZOOM_RATIO of a camera whose range goes below 1x (a logical camera that
     * switches to its ultrawide lens there, as the S24 Ultra's back camera does at 0.6x), or null.
     */
    static Float widestZoom(CameraCharacteristics info) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        android.util.Range<Float> range = info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        if (range == null || range.getLower() == null || range.getLower() >= 0.95f) return null;
        return range.getLower();
    }

    private static final class Source {
        final String id;
        final CameraCharacteristics info;
        final Size[] sizes;
        final Size still;
        final Float zoom;

        Source(String id, CameraCharacteristics info, Size[] sizes, Size still, Float zoom) {
            this.id = id;
            this.info = info;
            this.sizes = sizes;
            this.still = still;
            this.zoom = zoom;
        }
    }

    // Use the same selection for fwprep's inventory and the live stream. At open, stop
    // on the requested lens. Keep the first rear source as fallback for a stale preference.
    private static CameraSelection<Source> sources(Context context, CameraManager manager,
            Request request, String fixedId) throws CameraAccessException {
        CameraSelection<Source> cameras = new CameraSelection<>(request);
        for (String id : manager.getCameraIdList()) {
            // A resumed connection cannot renegotiate sizes if a preference changed while away.
            if (fixedId != null && !fixedId.equals(id)) continue;
            CameraCharacteristics info;
            try {
                info = manager.getCameraCharacteristics(id);
            } catch (IllegalArgumentException e) {
                // This ID disappeared after getCameraIdList(). Keep any rear fallback
                // and check the remaining IDs for the requested lens.
                continue;
            }
            Integer facing = info.get(CameraCharacteristics.LENS_FACING);
            if (facing == null || (facing != CameraCharacteristics.LENS_FACING_FRONT &&
                                  facing != CameraCharacteristics.LENS_FACING_BACK)) continue;
            boolean front = facing == CameraCharacteristics.LENS_FACING_FRONT;
            Float zoom = !front && request != Request.BACK && request != Request.FRONT ? widestZoom(info) : null;
            if (!cameras.needs(front, zoom != null)) continue;
            android.util.Range<Float> zr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) : null;
            diag("camera-source id=" + id + " facing=" + (front ? "front" : "back")
                    + " zoomRange=" + (zr == null ? "none" : zr.getLower() + ".." + zr.getUpper())
                    + " physical=" + (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                            ? info.getPhysicalCameraIds().size() : 0)
                    + " request=" + request);
            Size[] sizes = yuvSizes(info);
            if (sizes == null) continue;
            Size still = stillSize(context, info, sizes);
            if (still == null) continue;
            cameras.add(new Source(id, info, sizes, still, zoom), front, zoom != null);
            if (cameras.complete()) break;
        }
        return cameras;
    }

    static JSONObject capabilities(Context context) throws CameraAccessException, JSONException {
        // D93: the Android logical back camera exposes 0.6x CONTROL_ZOOM_RATIO, but the Guest
        // Camera app switches to the separate "Back Ultra Wide Camera" stream (mode 6) and
        // stalls with a frozen preview; the Host never receives the new preview connection.
        // Do not advertise that device in the Guest capture profile until the switch path is
        // fixed. This keeps the 0.5x button from entering a permanently wedged state.
        // D93 uses the logical back camera's sub-1x CONTROL_ZOOM_RATIO (0.6..20.0)
        // instead of a separate Back Ultra Wide Camera stream, which wedges when the
        // Guest closes the old preview and does not open mode 6. Keep the separate
        // ultra-wide device out of the profile so the Guest Camera UI drives 0.5x via
        // videoZoomFactor; CameraZoom forwards <1x to the logical camera below.
        // Keep the .5 entry visible on D93 while the logical zoom path is validated.
        boolean noUltraWide = Device.current(context) == Device.IPHONE16PRO;
        return capabilities(context, noUltraWide);
    }

    static JSONObject capabilities(Context context, boolean noUltraWide) throws CameraAccessException, JSONException {
        CameraManager manager = context.getSystemService(CameraManager.class);
        JSONObject lenses = new JSONObject();
        if (manager == null) return lenses;
        CameraSelection<Source> cameras = sources(context, manager, Request.INVENTORY, null);
        if (cameras.front != null) lenses.put("Front Camera", lens(cameras.front));
        if (cameras.back != null) {
            JSONObject back = lens(cameras.back);
            if (Device.current(context) == Device.IPHONE16PRO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.util.Range<Float> bounds = cameras.back.info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                if (bounds != null && CameraSelection.validZoomRange(bounds.getLower(), bounds.getUpper()))
                    back.put("Camera2ZoomMax", bounds.getUpper());
            }
            lenses.put("Back Camera", back);
        }
        if (!noUltraWide && cameras.wide != null) {
            CameraCharacteristics info = cameras.wide.info;
            Size still = cameras.wide.still;
            float[] focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            Float zoom = cameras.wide.zoom;
            // The logical camera's stream at its widest zoom: its size, and a focal length
            // scaled by the ratio. Aperture, pixel size and focus are the ultra wide sensor's
            // own where Camera2 names it (the widest of the physical cameras), else left out
            // rather than taken from the wide lens.
            JSONObject wide = new JSONObject();
            wide.put("width", still.getWidth()).put("height", still.getHeight());
            if (focal != null && focal.length > 0) wide.put("FocalLength", focal[0] * zoom);
            CameraCharacteristics ultra = widestPhysical(manager, info);
            if (ultra != null) {
                float[] uApertures = ultra.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
                SizeF uPhysical = ultra.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                Float uFocus = ultra.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
                double uPixelSize = uPhysical == null ? 0.0 : CameraLensGeometry.effectivePixelSizeUm(
                        uPhysical.getWidth(), uPhysical.getHeight(), still.getWidth(), still.getHeight());
                if (uPixelSize > 0.0) wide.put("PixelSize", uPixelSize);
                if (uApertures != null && uApertures.length > 0) wide.put("LensFNumber", uApertures[0]);
                if (uFocus != null) wide.put("hasAutoFocus", uFocus > 0);
            }
            lenses.put(ULTRA_WIDE, wide);
        }
        return lenses;
    }

    private static JSONObject lens(Source source) throws JSONException {
        CameraCharacteristics info = source.info;
        Size still = source.still;
        JSONObject lens = new JSONObject();
        lens.put("width", still.getWidth()).put("height", still.getHeight());
        float[] focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        float[] apertures = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
        SizeF physical = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        double pixelSize = physical == null ? 0.0 : CameraLensGeometry.effectivePixelSizeUm(
                physical.getWidth(), physical.getHeight(), still.getWidth(), still.getHeight());
        if (pixelSize > 0.0) lens.put("PixelSize", pixelSize);
        if (focal != null && focal.length > 0) lens.put("FocalLength", focal[0]);
        if (apertures != null && apertures.length > 0) lens.put("LensFNumber", apertures[0]);
        Float focus = info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        if (focus != null) lens.put("hasAutoFocus", focus > 0);
        return lens;
    }

    /**
     * The physical camera behind a logical one with the shortest focal length, shorter than the
     * logical camera's own: its ultra wide sensor. Null where Camera2 names none (API < 28, a
     * camera that is not logical, or no physical camera wider than the logical one).
     */
    private static CameraCharacteristics widestPhysical(CameraManager manager, CameraCharacteristics logical) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null;
        float[] own = logical.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        float best = own != null && own.length > 0 ? own[0] : Float.MAX_VALUE;
        CameraCharacteristics widest = null;
        for (String id : logical.getPhysicalCameraIds()) {
            try {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                float[] f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                if (f != null && f.length > 0 && f[0] < best) {
                    best = f[0];
                    widest = c;
                }
            } catch (CameraAccessException | IllegalArgumentException e) {
                // not readable: not this one
            }
        }
        return widest;
    }

    private static Integer scalerRotation(CameraCharacteristics info, int degrees) {
        if (degrees == 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null;
        int[] modes = info.get(CameraCharacteristics.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES);
        if (modes == null) return null;
        int wanted = degrees == 90 ? CaptureRequest.SCALER_ROTATE_AND_CROP_90
                : degrees == 180 ? CaptureRequest.SCALER_ROTATE_AND_CROP_180 : CaptureRequest.SCALER_ROTATE_AND_CROP_270;
        for (int mode : modes) if (mode == wanted) return mode;
        return CaptureRequest.SCALER_ROTATE_AND_CROP_NONE;
    }

    private static boolean supportsMode(CameraCharacteristics info, CameraCharacteristics.Key<int[]> key, int wanted) {
        if (info == null) return false;
        int[] modes = info.get(key);
        if (modes == null) return false;
        for (int mode : modes) if (mode == wanted) return true;
        return false;
    }

    private static Float resolveZoom(CameraCharacteristics info, Float baseZoom, CameraSelection.ZoomRequest guestZoom) {
        if (guestZoom == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || info == null) return baseZoom;
        android.util.Range<Float> range = info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        if (range == null || !CameraSelection.validZoomRange(range.getLower(), range.getUpper())) return baseZoom;
        return guestZoom.resolve(baseZoom, range.getLower(), range.getUpper());
    }

    private static float sourceMaxGuestZoom(Source source) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || source == null || source.info == null)
            return 1.0f;
        android.util.Range<Float> range = source.info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        if (range == null) return 1.0f;
        return CameraSelection.maxGuestZoom(source.zoom, range.getLower(), range.getUpper());
    }

    private static byte[] zoomHandshake(boolean absolute, Source source) {
        ByteBuffer buffer = ByteBuffer.allocate(absolute ? 8 : 4).order(ByteOrder.LITTLE_ENDIAN);
        if (!absolute) return buffer.putFloat(sourceMaxGuestZoom(source)).array();
        android.util.Range<Float> range = source == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                ? null : source.info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        if (range == null || !CameraSelection.validZoomRange(range.getLower(), range.getUpper()))
            return buffer.putFloat(1.0f).putFloat(1.0f).array();
        return buffer.putFloat(range.getLower()).putFloat(range.getUpper()).array();
    }

    private Source rearZoomSource(Client owner) {
        Source opened = owner.zoomSource;
        if (opened != null) return opened;
        CameraManager manager = activity.getSystemService(CameraManager.class);
        if (manager == null) return null;
        try {
            Source inferred = sources(activity, manager, owner.wide ? Request.WIDE : Request.BACK,
                    owner.sentCameraId).selected();
            synchronized (owner) {
                if (owner.zoomSource == null) owner.zoomSource = inferred;
                return owner.zoomSource;
            }
        } catch (CameraAccessException | SecurityException e) {
            return null;
        }
    }

    private void resetZoomPeers() {
        List<LocalSocket> toClose;
        synchronized (this) {
            if (zoomPeers.isEmpty()) return;
            currentZoomEpoch = ++zoomEpoch;
            toClose = new ArrayList<>(zoomPeers);
        }
        for (LocalSocket zoomPeer : toClose) disconnect(zoomPeer);
    }

    /** Production UI: true while the rear Guest camera preview is live. */
    boolean hasRearPreviewForUi() {
        Client client = current;
        return !closed && !paused && client != null && client == activeClient
                && !client.front && camera != null && session != null && reader != null;
    }

    /** Production UI: last Guest-visible zoom factor for the rear camera, 1x by default. */
    float uiZoom() {
        Client client = current;
        CameraSelection.ZoomRequest zoom = client == null ? null : client.userGuestZoom;
        if (zoom == null) return 1.0f;
        Source source = client.zoomSource;
        return zoom.absolute || source == null || source.zoom == null ? zoom.ratio : zoom.ratio * source.zoom;
    }

    /** Production UI: set the rear zoom through the same path as the Guest zoom socket. */
    void setUiZoom(float guestZoom) {
        if (!Float.isFinite(guestZoom) || guestZoom <= 0f) return;
        diag("camera-zoom ui command zoom=" + guestZoom);
        setZoomRatio(new CameraSelection.ZoomRequest(guestZoom, true), currentZoomEpoch);
    }

    private void setZoomRatio(CameraSelection.ZoomRequest targetZoom, long peerEpoch) {
        CameraSelection.ZoomRequest previousPending;
        synchronized (this) {
            if (closed || peerEpoch != zoomEpoch) return;
            previousPending = pendingGuestZoom;
            pendingGuestZoom = targetZoom;
        }
        if (previousPending != null && Math.abs(previousPending.ratio - targetZoom.ratio) >= 0.005f) {
            diag("camera-zoom ramp replace previous=" + previousPending.ratio + " next=" + targetZoom.ratio);
        }
        handler.removeCallbacks(applyZoomTask);
        diag("camera-zoom ramp pending cancel_previous=true next=" + targetZoom.ratio);
        handler.post(applyZoomTask);
    }

    private void applyPendingZoom() {
        CameraSelection.ZoomRequest requested = pendingGuestZoom;
        Client client = activeClient;
        if (requested == null || closed || paused || session == null || camera == null
                || reader == null || client == null || client != current || client.front
                || activeFlashCaptureMode != 0) return;
        Float target = resolveZoom(cameraInfo, baseZoomRatio, requested);
        if (target == null) {
            diag("camera-zoom apply skipped requested=" + requested.ratio + " reason=no-zoom-range");
            return;
        }
        if (zoomRatio != null && Math.abs(zoomRatio - target) < 0.005f) {
            diag("camera-zoom apply noop requested=" + requested.ratio + " ratio=" + target);
            client.userGuestZoom = requested;
            return;
        }
        Float previous = zoomRatio;
        zoomRatio = target;
        try {
            Float rangeMin = null, rangeMax = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && cameraInfo != null) {
                android.util.Range<Float> range = cameraInfo.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                if (range != null) { rangeMin = range.getLower(); rangeMax = range.getUpper(); }
            }
            diag("camera-zoom apply requested=" + requested.ratio + " ratio=" + target
                    + " previous=" + previous + " base=" + baseZoomRatio
                    + " range=" + rangeMin + ".." + rangeMax
                    + " physical=" + (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            ? lastPhysicalId : "n/a"));
            session.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface()),
                    previewCallback, handler);
            client.userGuestZoom = requested;
            livePhotos.resetBuffer("zoom " + previous + "->" + target);
        } catch (IllegalArgumentException e) {
            // Camera2 rejected this ratio before replacing the repeating request.
            // Keep the running preview and do not replay the rejected ratio on reopen.
            zoomRatio = previous;
            synchronized (this) {
                if (pendingGuestZoom == requested) pendingGuestZoom = client.userGuestZoom;
            }
            Log.w(TAG, "Camera2 rejected zoom " + target, e);
        } catch (CameraAccessException | IllegalStateException e) {
            zoomRatio = previous;
            synchronized (this) {
                if (pendingGuestZoom == requested) pendingGuestZoom = client.userGuestZoom;
            }
            Log.w(TAG, "Failed to apply zoom " + target + ", recovering", e);
            releaseCamera();
            lose();
        }
    }

    private void meter(Client client, int command, int cropWidth, int cropHeight) {
        if (current != client) return;
        boolean clear = command == CameraMetering.CLEAR_POINT;
        if (clear || command >= 128) {
            if (!clear && (cropWidth == 0 || cropHeight == 0)) return;
            client.meteringPoint.update(command, cropWidth, cropHeight);
        } else {
            client.exposureBias = command;
        }
        // Keep the new values for the next preview request, without replacing the flash precapture.
        if (activeClient != client || session == null || reader == null || activeFlashCaptureMode != 0) return;
        try {
            if (clear && client.focusScanning) {
                handler.removeCallbacks(releaseFocus);
                releaseFocus.run();
            } else {
                repeatMeteredPreview(client, command >= 128);
            }
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            Log.w(TAG, "Cannot update camera metering", e);
        }
    }

    private final Runnable releaseFocus = this::finishFocusScan;

    private void finishFocusScan() {
        Client client = activeClient;
        if (client == null || client != current || session == null || reader == null || !client.focusScanning)
            return;
        if (activeFlashCaptureMode != 0) {
            handler.postDelayed(releaseFocus, 250);
            return;
        }
        try {
            try {
                triggerFocus(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
            } finally {
                client.focusScanning = false;
                repeatMeteredPreview(client, false);
            }
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            Log.w(TAG, "Cannot release camera focus", e);
        }
    }

    private void triggerFocus(int trigger) throws CameraAccessException {
        CaptureRequest.Builder builder = requestBuilder(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface(),
                CameraFlash.CMD_STILL_FLASH_OFF, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, trigger);
        session.capture(builder.build(), null, handler);
    }

    private void repeatMeteredPreview(Client client, boolean tap) throws CameraAccessException {
        Integer regions = cameraInfo.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
        boolean scan = tap && regions != null && regions > 0
                && supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES,
                                CaptureRequest.CONTROL_AF_MODE_AUTO);
        if (scan) {
            handler.removeCallbacks(releaseFocus);
            client.focusScanning = true;
            handler.postDelayed(releaseFocus, 3000);
        }
        session.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface()),
                previewCallback, handler);
        if (scan) {
            triggerFocus(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
            triggerFocus(CaptureRequest.CONTROL_AF_TRIGGER_START);
        }
    }

    private void applyMetering(CaptureRequest.Builder builder) {
        Client client = activeClient;
        if (client == null || reader == null) return;
        if (client.exposureBias != 0) {
            Range<Integer> limits = cameraInfo.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            Rational step = cameraInfo.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            if (limits != null && step != null && Float.isFinite(step.floatValue()) && step.floatValue() > 0f)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                        limits.clamp(Math.round((client.exposureBias - 96) / (6 * step.floatValue()))));
        }
        if (client.focusScanning) builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
        CameraMetering.Point point = client.meteringPoint;
        if (!point.hasPoint()) return;
        Rect sensor = cameraInfo.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (sensor == null || sensor.isEmpty()) return;
        boolean swap = copyRotation == 90 || copyRotation == 270;
        CameraMetering box = new CameraMetering(sensor.width(), sensor.height(),
                swap ? reader.getHeight() : reader.getWidth(), swap ? reader.getWidth() : reader.getHeight(),
                point.cropWidth, point.cropHeight, client.sensorToGuestRotation, point.command);
        MeteringRectangle[] areas = {new MeteringRectangle(sensor.left + box.left, sensor.top + box.top,
                box.size, box.size, MeteringRectangle.METERING_WEIGHT_MAX)};
        Integer ae = cameraInfo.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
        Integer af = cameraInfo.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
        if (ae != null && ae > 0) builder.set(CaptureRequest.CONTROL_AE_REGIONS, areas);
        if (af != null && af > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, areas);
    }

    private CaptureRequest request(int template, Surface target) throws CameraAccessException {
        return request(template, target, CameraFlash.CMD_STILL_FLASH_OFF,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
    }

    private CaptureRequest request(int template, Surface target, int flashMode, int aePrecaptureTrigger)
            throws CameraAccessException {
        return requestBuilder(template, target, flashMode, aePrecaptureTrigger).build();
    }

    private CaptureRequest.Builder requestBuilder(int template, Surface target, int flashMode,
                                                   int aePrecaptureTrigger) throws CameraAccessException {
        CaptureRequest.Builder builder = camera.createCaptureRequest(template);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cameraRotation != null)
            builder.set(CaptureRequest.SCALER_ROTATE_AND_CROP, cameraRotation);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && zoomRatio != null)
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio);
        if (supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE))
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        boolean supportsAeOn = supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES,
                CaptureRequest.CONTROL_AE_MODE_ON);
        boolean supportsAeAutoFlash = supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES,
                CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH);
        boolean supportsAeAlwaysFlash = supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES,
                CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
        int aeMode = CameraFlash.resolveAeMode(flashMode, torchOn, cameraHasFlash,
                supportsAeOn, supportsAeAutoFlash, supportsAeAlwaysFlash);
        if (aeMode >= 0) builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode);
        if (supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES,
                CaptureRequest.CONTROL_AWB_MODE_AUTO))
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO);
        if (supportsMode(cameraInfo, CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON))
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
        if (template == CameraDevice.TEMPLATE_STILL_CAPTURE) {
            if (stillReaderIsJpeg) {
                builder.set(CaptureRequest.JPEG_QUALITY, (byte) 97);
                builder.set(CaptureRequest.JPEG_ORIENTATION, 0);
            }
            if (supportsMode(cameraInfo, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CaptureRequest.EDGE_MODE_HIGH_QUALITY))
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY);
            if (supportsMode(cameraInfo, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                    CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY))
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
        }
        int hwFlash = CameraFlash.resolveFlashMode(flashMode,
                template == CameraDevice.TEMPLATE_STILL_CAPTURE, torchOn, cameraHasFlash,
                supportsAeAlwaysFlash);
        builder.set(CaptureRequest.FLASH_MODE, hwFlash);
        if (aePrecaptureTrigger != CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, aePrecaptureTrigger);
        applyMetering(builder);
        builder.addTarget(target);
        return builder;
    }

    private void startPreview(Client client, Source source) {
        try {
            OutputStream out = client.socket.getOutputStream();
            // A display mode that changed meanwhile would choose other sizes than the guest has.
            Size still = client.sentStill != null ? client.sentStill : source.still;
            Size preview = client.sentPreview != null ? client.sentPreview : previewSize(activity, source.sizes);
            if (preview == null) preview = still;
            previewDowngraded = false;
            stillDowngradedToYuv = false;
            diag("camera-preview preview enter preview=" + preview.getWidth() + "x" + preview.getHeight()
                    + " still=" + still.getWidth() + "x" + still.getHeight());
            reader = makeReader(client, out, preview, 0);
            stillReaderIsJpeg = false;
            if (!still.equals(preview)) {
                boolean wantJpeg = client.sentStillJpeg != null
                        ? client.sentStillJpeg
                        : supportsSize(jpegSizes(source.info), still);
                if (wantJpeg) {
                    stillReaderIsJpeg = true;
                    stillReader = makeJpegStillReader(client, out, still);
                    diag("camera-jpeg still reader mode=isp-jpeg size=" + still.getWidth() + "x" + still.getHeight());
                } else {
                    stillReader = makeReader(client, out, still, 1);
                    diag("camera-jpeg still reader mode=yuv-fallback size=" + still.getWidth() + "x" + still.getHeight());
                }
            }
            configureSessionOrRetry(client);
        } catch (IOException | CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            diag("camera-preview preview failed error=" + e.getClass().getSimpleName() + " message=" + e.getMessage());
            Log.w(TAG, "Preview configuration failed", e);
            // The camera went while it was being set up, or the guest's end failed.
            if (e instanceof CameraAccessException || e instanceof IllegalStateException) lose();
            else disconnect(client.socket);
        }
    }

    private void configureSessionOrRetry(Client client) throws CameraAccessException, IOException {
        while (true) {
            try {
                configureSession(client);
                return;
            } catch (IllegalArgumentException e) {
                if (!stepDownConfiguration(client)) {
                    disconnect(client.socket);
                    return;
                }
            }
        }
    }

    private void configureSession(Client client) throws CameraAccessException {
        List<Surface> targets = new ArrayList<>();
        targets.add(reader.getSurface());
        if (stillReader != null) targets.add(stillReader.getSurface());
        final int opened = generation;
        String cameraId = camera == null ? "null" : camera.getId();
        diag("camera-preview session create camera_id=" + cameraId + " still=" + (stillReader != null));
        camera.createCaptureSession(targets, new CameraCaptureSession.StateCallback() {
            @Override public void onConfigured(CameraCaptureSession configured) {
                if (opened != generation || current != client || closed || paused) {
                    configured.close();
                    return;
                }
                session = configured;
                diag("camera-preview session onConfigured camera_id=" + camera.getId());
                try {
                    // Consume any zoom update that arrived while the capture session was configuring.
                    if (!client.front) {
                        CameraSelection.ZoomRequest guestZoom = pendingGuestZoom != null ? pendingGuestZoom : client.userGuestZoom;
                        Float resolved = resolveZoom(cameraInfo, baseZoomRatio, guestZoom);
                        if (resolved != null) {
                            zoomRatio = resolved;
                            if (guestZoom != null) client.userGuestZoom = guestZoom;
                        }
                    }
                    ImageReader still = stillReader != null ? stillReader : reader;
                    boolean swap = copyRotation == 90 || copyRotation == 270;
                    ByteBuffer dimensions = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
                    for (ImageReader src : new ImageReader[]{reader, still})
                        dimensions.putInt(swap ? src.getHeight() : src.getWidth()).putInt(swap ? src.getWidth() : src.getHeight());
                    if (client.sentPreview == null) {
                        client.socket.getOutputStream().write(dimensions.array());
                        client.sentCameraId = camera.getId();
                        client.sentPreview = new Size(reader.getWidth(), reader.getHeight());
                        client.sentStill = new Size(still.getWidth(), still.getHeight());
                        client.sentStillJpeg = stillReader != null && stillReaderIsJpeg;
                    } else if (stillReader != null) {
                        client.sentStillJpeg = stillReaderIsJpeg;
                    }
                    diag("camera-preview Camera2 " + camera.getId() + " preview " + reader.getWidth() + "x" +
                          reader.getHeight() + " still " + still.getWidth() + "x" + still.getHeight()
                          + (stillReaderIsJpeg ? " (JPEG)" : " (YUV)") + " copy rotation " + copyRotation
                          + (zoomRatio == null ? "" : " zoom " + zoomRatio));
                    diag("camera-preview setRepeatingRequest start camera_id=" + camera.getId());
                    repeatMeteredPreview(client, client.meteringPoint.hasPoint());
                    diag("camera-preview setRepeatingRequest result=ok camera_id=" + camera.getId());
                    TorchLink.cameraStreaming(camera.getId(), torch);
                    if (!client.pendingStillShots.isEmpty()) {
                        drainDeferredStillShots(client);
                    }
                } catch (CameraAccessException | IllegalStateException e) {
                    diag("camera-preview session onConfigured failure=" + e.getClass().getSimpleName());
                    lose();
                }
                catch (IOException e) { disconnect(client.socket); }
            }
            @Override public void onConfigureFailed(CameraCaptureSession failed) {
                if (opened != generation || current != client || closed || paused) return;
                diag("camera-preview session onConfigureFailed camera_id=" + (camera == null ? "null" : camera.getId()));
                try {
                    if (!stepDownConfiguration(client)) {
                        disconnect(client.socket);
                        return;
                    }
                    configureSessionOrRetry(client);
                }
                catch (IOException | CameraAccessException | IllegalStateException | IllegalArgumentException e) {
                    diag("camera-preview session onConfigureFailed recovery error=" + e.getClass().getSimpleName());
                    disconnect(client.socket);
                }
            }
        }, handler);
    }

    /**
     * Steps down to the next supported stream configuration before giving up high-resolution stills:
     *   1) display-bounded 1080p preview + high-res JPEG still
     *   2) display-bounded 1080p preview + high-res YUV still (original paired stream)
     *   3) preview-only
     * Step 2 is also permitted after the dimensions handshake because the still dimensions stay fixed.
     */
    private boolean stepDownConfiguration(Client client) throws IOException {
        if (client.sentPreview == null && activeSource != null) {
            OutputStream out = client.socket.getOutputStream();
            if (!previewDowngraded) {
                previewDowngraded = true;
                Size fallbackPreview = displayPreviewSize(activity, activeSource.sizes);
                if (fallbackPreview != null && (fallbackPreview.getWidth() != reader.getWidth()
                        || fallbackPreview.getHeight() != reader.getHeight())) {
                    reader.close();
                    reader = makeReader(client, out, fallbackPreview, 0);
                    return true;
                }
            }
        }
        if (stillReader != null && stillReaderIsJpeg && !stillDowngradedToYuv) {
            stillDowngradedToYuv = true;
            OutputStream out = client.socket.getOutputStream();
            Size stillSize = new Size(stillReader.getWidth(), stillReader.getHeight());
            stillReader.close();
            stillReaderIsJpeg = false;
            stillReader = makeReader(client, out, stillSize, 1);
            return true;
        }
        // A guest told of a larger still stream cannot take stills from the preview's.
        if (stillReader == null) {
            diag("camera-preview retryPreviewOnly has_still=false");
            return false;
        }
        if (client.sentStill != null && !client.sentStill.equals(client.sentPreview)) return false;
        stillReader.close();
        stillReader = null;
        stillReaderIsJpeg = false;
        diag("camera-preview retryPreviewOnly has_still=" + (stillReader != null));
        return true;
    }

    private ImageReader makeJpegStillReader(Client client, OutputStream out, Size size) {
        int width = size.getWidth(), height = size.getHeight(), rotation = copyRotation;
        final int sensorOrientation = stillSensorOrientation;
        final int lensFacing = stillLensFacing;
        final int pixelRotationDegrees = jpegScalerRotationDegrees;
        boolean swap = rotation == 90 || rotation == 270;
        int wireW = swap ? height : width;
        int wireH = swap ? width : height;
        final int readerGeneration = generation;
        ImageReader images = ImageReader.newInstance(width, height, ImageFormat.JPEG, 2);
        images.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            private boolean busy;

            @Override public void onImageAvailable(ImageReader source) {
                if (current != client || source != stillReader || readerGeneration != generation) return;
                if (busy) return;
                Image next = source.acquireNextImage();
                if (next == null) return;
                byte[] jpeg;
                long ts;
                try (Image image = next) {
                    retries = errors = 0;
                    ts = image.getTimestamp();
                    ByteBuffer buf = image.getPlanes()[0].getBuffer();
                    jpeg = new byte[buf.remaining()];
                    buf.get(jpeg);
                }
                busy = true;
                client.inFlightJpegStills++;
                final String captureId = CameraGallery.captureId(jpeg, ts);
                final long captureTimeMillis = CameraGallery.captureTimeMillis(ts,
                        SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis());
                final CameraGallery.CaptureMetadata captureMetadata = new CameraGallery.CaptureMetadata(
                        captureTimeMillis, sensorOrientation, lensFacing,
                        displayRotationDegrees(activity), pixelRotationDegrees);
                final boolean validJpeg = CameraGallery.isValidJpeg(jpeg);
                final int exifOrientation = CameraGallery.exifOrientation(jpeg);
                diag("camera-jpeg lifecycle state=CAMERA2_JPEG_RECEIVED captureId=" + captureId
                        + " bytes=" + jpeg.length + " format=isp-jpeg valid=" + validJpeg
                        + " exif_orientation=" + exifOrientation + " rotation=" + rotation);
                jpegDecoder.post(() -> {
                    // Once JPEG bytes are acquired, finish delivering them across pause/resume as long
                    // as this guest Client stays connected; only drop if the stream was closed or replaced.
                    if (current != client || closed) {
                        diag("camera-jpeg lifecycle state=CAPTURE_FAILED captureId=" + captureId
                                + " reason=client_gone_before_decode");
                        handler.post(() -> {
                            busy = false;
                            finishInFlightJpeg(client);
                        });
                        return;
                    }
                    byte[] frame = validJpeg
                            ? CameraJpeg.decodeToNv12Frame(jpeg, wireW, wireH, rotation, ts)
                            : null;
                    final byte[] stillFrame = frame == null ? null
                            : CameraJpeg.toStillJpegFrame(frame, captureId);
                    if (frame != null && stillFrame == null) {
                        handler.post(() -> {
                            busy = false;
                            finishInFlightJpeg(client);
                        });
                        return;
                    }
                    if (current != client || closed) {
                        diag("camera-jpeg lifecycle state=CAPTURE_FAILED captureId=" + captureId
                                + " reason=client_gone_after_decode");
                        handler.post(() -> {
                            busy = false;
                            finishInFlightJpeg(client);
                        });
                        return;
                    }
                    if (frame == null) {
                        diag("camera-jpeg decode failed bytes=" + jpeg.length);
                        diag("camera-jpeg lifecycle state=CAPTURE_FAILED captureId=" + captureId
                                + " reason=invalid_or_undecodable_jpeg");
                        Log.w(TAG, "Failed to decode Camera2 JPEG still (" + jpeg.length + " B)");
                        // Keep the guest stream and preview alive; the next shutter still works.
                        handler.post(() -> {
                            busy = false;
                            finishInFlightJpeg(client);
                        });
                        return;
                    }
                    sender.post(() -> {
                        boolean delivered = false;
                        if (current == client && !closed) {
                            try {
                                client.stillAcks.expect(captureId, ts, System.currentTimeMillis());
                                out.write(stillFrame);
                                delivered = true;
                                diag("camera-jpeg delivered " + wireW + "x" + wireH + " bytes=" + jpeg.length);
                                diag("camera-jpeg lifecycle state=GUEST_STILL_DELIVERED captureId=" + captureId
                                        + " boundary=socket-write-ok guest_ack=pending tag=3");
                                if (sender != null) sender.postDelayed(
                                        () -> checkStillAckTimeout(client, captureId, ts), 5000L);
                                Log.i(TAG, "delivered Camera2 JPEG still " + wireW + "x" + wireH
                                        + " (" + (jpeg.length / 1024) + " KB)");
                            } catch (IOException e) {
                                diag("camera-jpeg lifecycle state=CAPTURE_FAILED captureId=" + captureId
                                        + " reason=socket_write_failed");
                                disconnect(client.socket);
                            }
                        } else {
                            diag("camera-jpeg lifecycle state=CAPTURE_FAILED captureId=" + captureId
                                    + " reason=client_gone_before_delivery");
                        }
                        if (delivered && galleryWriter != null) {
                            // Mirror the original Camera2 JPEG only after the Guest still frame
                            // was handed to the socket. The writer runs off preview/decoder threads.
                            int liveGeneration = livePhotos.bufferGeneration();
                            galleryWriter.post(() -> {
                                // One shutter = one Guest asset. When the Live recorder accepts
                                // this shutter, defer the standalone HEIC and the Android static
                                // mirror to the paired Live import/Motion Photo sync. Only if
                                // Live cannot start (toggle OFF or preview ring too short) fall
                                // back to exactly one static HEIC/JPEG asset.
                                int liveOrientation = CameraExifMetadata.orientationForCapture(
                                        exifOrientation, captureMetadata.sensorOrientation,
                                        captureMetadata.lensFacing, captureMetadata.deviceRotationDegrees,
                                        captureMetadata.pixelRotationDegrees);
                                Runnable staticFallback = () -> {
                                    mirrorToGallery(jpeg, ts, rotation, captureId,
                                            wireW, wireH, captureMetadata);
                                    // Export only to the Guest that originated this shutter.
                                    if (current == client)
                                        exportHostHeic(frame, wireW, wireH, captureId,
                                                captureMetadata.captureTimeMillis, liveOrientation);
                                };
                                boolean livePair = current == client && livePhotos.captureStill(jpeg,
                                        captureMetadata.captureTimeMillis, captureId, liveOrientation,
                                        liveGeneration, galleryWriter, staticFallback);
                                if (livePair) {
                                    diag("camera-live deferred-static captureId=" + captureId
                                            + " guest_live=1 standalone_heic=deferred android_static=deferred");
                                } else {
                                    staticFallback.run();
                                }
                            });
                        }
                        handler.post(() -> {
                            busy = false;
                            finishInFlightJpeg(client);
                            if (current == client && source == stillReader && readerGeneration == generation)
                                onImageAvailable(source);
                        });
                    });
                });
            }
        }, handler);
        return images;
    }

    private void handleStillAck(Client client, StillAck ack) {
        StillAck.Tracker.AckResult r = client.stillAcks.onAck(ack, System.currentTimeMillis());
        String base = "camera-jpeg lifecycle captureId=" + ack.captureId
                + " guest_status=" + ack.status + " guest_bytes=" + ack.byteCount
                + " guest_ts=" + ack.guestTimestampMs + " guest_error=" + ack.errorCode;
        switch (r.kind) {
            case MATCHED:
                diag("camera-jpeg lifecycle state=GUEST_STILL_ACK " + base
                        + " boundary=guest-ack-ok photos_final_save=NOT_OBSERVABLE");
                Log.i(TAG, "Guest StillImage ACK ok " + ack.captureId);
                break;
            case DUPLICATE:
                // Repeated ACK is diagnostic only: never submit or save the photo twice.
                diag("camera-jpeg lifecycle state=GUEST_STILL_ACK_DUPLICATE " + base
                        + " duplicate=true ignored=true");
                break;
            case GUEST_FAILURE:
                // Guest rejected the still: keep any Gallery mirror already committed intact.
                diag("camera-jpeg lifecycle state=GUEST_STILL_FAILED " + base
                        + " gallery_kept=true");
                Log.w(TAG, "Guest StillImage failure " + ack.captureId + " error=" + ack.errorCode);
                break;
            case CAPTURE_ID_MISMATCH:
                diag("camera-jpeg lifecycle state=GUEST_STILL_ACK_REJECTED reason=capture_id_mismatch "
                        + base + " expected_captureId=" + (r.entry != null ? r.entry.captureId : "?"));
                break;
            case UNKNOWN_CAPTURE:
                diag("camera-jpeg lifecycle state=GUEST_STILL_ACK_UNKNOWN " + base);
                break;
            default:
                diag("camera-jpeg lifecycle state=GUEST_STILL_ACK_INVALID " + base);
                break;
        }
    }

    private void checkStillAckTimeout(Client client, String captureId, long timestampNs) {
        long now = System.currentTimeMillis();
        for (StillAck.Tracker.Entry e : client.stillAcks.expire(now, 5000L)) {
            if (e.timestampNs == timestampNs) {
                // ACK timeout is diagnostic only; an already committed Gallery photo is kept.
                diag("camera-jpeg lifecycle state=GUEST_STILL_ACK_TIMEOUT captureId=" + captureId
                        + " boundary=socket-write-ok guest_ack=timeout gallery_kept=true");
            }
        }
    }

    /**
     * High Efficiency stills: the guest ImageIO/CMPhoto stack cannot encode HEIC, so
     * re-encode the NV12 still with Android's HEIF encoder and hand it to the guest
     * idroid-photoimportd daemon, which imports it through PHPhotoLibrary.
     */
    private void exportHostHeic(byte[] frame, int wireW, int wireH, String captureId,
                                long captureTimeMillis, int exifOrientation) {
        if (frame == null || !CameraEncodingPrefs.isHighEfficiency(activity)) return;
        if (!StillHeifEncoder.isAvailable()) {
            diag("camera-heif skip captureId=" + captureId + " reason=no_android_heif_encoder");
            return;
        }
        File inbox = new File(Device.current(activity).home(activity),
                "root/private/var/mobile/Media/iDroidPhotoInbox");
        if (!inbox.isDirectory() && !inbox.mkdirs()) {
            diag("camera-heif skip captureId=" + captureId + " reason=inbox_mkdir_failed");
            return;
        }
        String suffix = captureId.length() > 8 ? captureId.substring(captureId.length() - 8) : captureId;
        String name = "IMG_" + captureTimeMillis + "_" + suffix + ".heic";
        File tmp = new File(inbox, "." + name + ".tmp");
        File dst = new File(inbox, name);
        long start = SystemClock.elapsedRealtime();
        int degrees = CameraYuv.exifRotationDegrees(exifOrientation);
        byte[] rotated = StillHeifEncoder.rotateNv12(frame, 1 + Long.BYTES, wireW, wireH, degrees);
        int encW = (degrees == 90 || degrees == 270) ? wireH : wireW;
        int encH = (degrees == 90 || degrees == 270) ? wireW : wireH;
        StillHeifEncoder.Result r = rotated != null
                ? StillHeifEncoder.encodeNv12(rotated, 0, encW, encH, 90, tmp)
                : StillHeifEncoder.encodeNv12(frame, 1 + Long.BYTES, wireW, wireH, 90, tmp);
        long elapsed = SystemClock.elapsedRealtime() - start;
        if (!r.ok) {
            tmp.delete();
            diag("camera-heif encode failed captureId=" + captureId + " bytes=" + r.bytes
                    + " error=" + r.error + " elapsed_ms=" + elapsed);
            return;
        }
        boolean tagged = CameraGallery.applyFileDeviceMetadata(tmp, Device.current(activity),
                captureTimeMillis, ExifInterface.ORIENTATION_NORMAL, "heic");
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            diag("camera-heif rename failed captureId=" + captureId + " path=" + dst);
            return;
        }
        diag("camera-heif exported captureId=" + captureId + " path=" + dst
                + " bytes=" + r.bytes + " size=" + encW + "x" + encH + " exif=" + exifOrientation
                + " rotate=" + degrees + " virtual_exif=" + (tagged ? "ok" : "failed")
                + " elapsed_ms=" + elapsed);
    }

    private void mirrorToGallery(byte[] jpeg, long timestampNs, int rotation, String captureId,
                                 int wireW, int wireH, CameraGallery.CaptureMetadata metadata) {
        CameraGallery.Result result = CameraGallery.mirrorJpeg(activity, jpeg, timestampNs, metadata);
        if (result.ok) {
            diag("camera-jpeg lifecycle state=ANDROID_MEDIASTORE_COMMITTED captureId=" + captureId
                    + " uri=" + result.uri + " display_name=" + result.displayName
                    + " bytes=" + result.bytes + " jpeg_sha256=" + result.jpegSha256
                    + " gallery_sha256=" + result.gallerySha256
                    + " orientation=" + result.originalOrientation + "->" + result.galleryOrientation
                    + " guest_pixels=" + wireW + "x" + wireH
                    + " capture_time=" + metadata.captureTimeMillis
                    + " sensor_orientation=" + metadata.sensorOrientation
                    + " lens_facing=" + metadata.lensFacing
                    + " device_rotation=" + metadata.deviceRotationDegrees
                    + " pixel_rotation=" + metadata.pixelRotationDegrees);
            diag("camera-jpeg lifecycle state=CAPTURE_COMPLETED captureId=" + captureId + " result=PASS");
        } else if (result.skipped) {
            diag("camera-jpeg lifecycle state=CAPTURE_COMPLETED captureId=" + captureId
                    + " result=SKIPPED reason=" + result.reason);
        } else {
            diag("camera-jpeg lifecycle state=ANDROID_MEDIASTORE_FAILED captureId=" + captureId
                    + " reason=" + result.reason + " bytes=" + result.bytes);
            diag("camera-jpeg lifecycle state=CAPTURE_COMPLETED captureId=" + captureId + " result=FAIL");
        }
    }

    private void finishInFlightJpeg(Client client) {
        if (client.inFlightJpegStills > 0) client.inFlightJpegStills--;
        if (client.inFlightJpegStills == 0 && client == activeClient && current == client
                && session != null && !stillReaderIsJpeg && !client.pendingStillShots.isEmpty()) {
            drainDeferredStillShots(client);
        }
    }

    private void drainDeferredStillShots(Client client) {
        if (client.pendingStillShots.isEmpty() || current != client || activeClient != client || session == null)
            return;
        if (!stillReaderIsJpeg && client.inFlightJpegStills > 0) return;
        if (stillReader != null) {
            firePendingAfCaptures();
        } else {
            client.pendingPreviewShots += client.pendingStillShots.size();
            client.pendingStillShots.clear();
        }
    }

    private ImageReader makeReader(Client client, OutputStream out, Size size, int tag) {
        int width = size.getWidth(), height = size.getHeight(), rotation = copyRotation;
        int payload = 1 + Long.BYTES;
        byte[] frame = new byte[payload + width * height * 3 / 2];
        CameraYuv yuv = new CameraYuv(width, height, rotation);
        boolean swapDims = rotation == 90 || rotation == 270;
        final int wireW = swapDims ? height : width, wireH = swapDims ? width : height;
        frame[0] = (byte) tag;
        ByteBuffer header = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        // acquireLatestImage needs two free slots in addition to the waiting preview.
        int maxImages = tag == 1 ? 2 : 3;
        diag("camera-preview ImageReader create tag=" + tag + " size=" + width + "x" + height + " max=" + maxImages);
        ImageReader images = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, maxImages);
        images.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            private boolean sending;
            private boolean firstFrameLogged;
            private Image pending;
            private boolean shotAtAcquisition;

            @Override public void onImageAvailable(ImageReader source) {
                if (current != client || (source != reader && source != stillReader)) return;
                if (sending && tag == 1) return;
                Image next = tag == 1 ? source.acquireNextImage() : source.acquireLatestImage();
                if (next == null) return;
                // A preview waiting on the socket cannot satisfy a later shutter request.
                shotAtAcquisition = client.pendingPreviewShots > 0;
                if (sending) {
                    // A short socket stall shouldn't cost the recorder a frame. On
                    // longer stalls keep draining Camera2 and replace stale previews.
                    if (pending != null) pending.close();
                    pending = next;
                    return;
                }
                send(source, next);
            }

            private void send(ImageReader source, Image next) {
                try (Image image = next) {
                    if (tag == 0 && !firstFrameLogged) {
                        firstFrameLogged = true;
                        diag("camera-preview first frame timestamp=" + image.getTimestamp());
                    }
                    retries = errors = 0;
                    header.putLong(1, image.getTimestamp());
                    Image.Plane[] planes = image.getPlanes();
                    Image.Plane y = planes[0], u = planes[1], v = planes[2];
                    yuv.copy(frame, payload,
                            y.getBuffer(), y.getRowStride(), y.getPixelStride(),
                            u.getBuffer(), u.getRowStride(), u.getPixelStride(),
                            v.getBuffer(), v.getRowStride(), v.getPixelStride());
                    if (tag == 0) livePhotos.offerPreview(frame, payload, wireW, wireH);
                    if (tag == 0) {
                        frame[0] = 0;
                        if (shotAtAcquisition) {
                            frame[0] = 1;
                            client.pendingPreviewShots--;
                        }
                    }
                }
                sending = true;
                sender.post(() -> {
                    try {
                        if (tag == 1) {
                            long stillTs = ByteBuffer.wrap(frame, 1, 8)
                                    .order(ByteOrder.LITTLE_ENDIAN).getLong();
                            client.stillAcks.expect("", stillTs, System.currentTimeMillis());
                            sender.postDelayed(() -> checkStillAckTimeout(client, "yuv-" + stillTs, stillTs), 5000L);
                        }
                        out.write(frame);
                    } catch (IOException e) { disconnect(client.socket); }
                    handler.post(() -> {
                        sending = false;
                        if (tag == 1) onImageAvailable(source);
                        else if (pending != null) {
                            Image latest = pending;
                            pending = null;
                            if (current == client && source == reader) send(source, latest);
                            else latest.close();
                        }
                    });
                });
            }
        }, handler);
        return images;
    }

    /**
     * D93's Guest Camera exposes its Live Photo toggle only in its own UI; the capture
     * provider sees identical PrimaryScaler + StillImage outputs either way. Track that
     * toggle from taps on the Host panel (its initial state is ON when Camera opens) so
     * the compatibility recorder exports a paired movie only when Live Photo is ON.
     */
    private static volatile CameraLink instance;

    static void notePanelTap(float x, float y, int w, int h) {
        CameraLink c = instance;
        if (c == null || w <= 0 || h <= 0) return;
        if (Device.current(c.activity) != Device.IPHONE16PRO) return;
        float cx = w * 0.8487f, cy = h * 0.0848f, r = w * 0.055f;
        float dx = x - cx, dy = y - cy;
        if (dx * dx + dy * dy <= r * r) {
            c.guestLivePhotoOn = !c.guestLivePhotoOn;
            c.prefs.edit().putBoolean(GUEST_LIVE_PREF, c.guestLivePhotoOn).apply();
            c.livePhotos.setLiveEnabled(c.guestLivePhotoOn);
            diag("camera-live explicit toggle enabled=" + c.guestLivePhotoOn);
        }
    }

    private void sampleGuestLiveState() {
        if (Device.current(activity) != Device.IPHONE16PRO) {
            livePhotos.setLiveEnabled(false);
            return;
        }
        livePhotos.setLiveEnabled(guestLivePhotoOn);
    }

    private void captureStill(Client client, int flashMode) {
        if (disabled || closed || paused) { diag("camera-still skip reason=" + (disabled ? "camera-disabled" : "inactive")); return; }
        if (current != client || closed) return;
        diag("camera-jpeg shutter request flash=" + flashMode + " pendingPreview=" + client.pendingPreviewShots
                + " pendingStill=" + client.pendingStillShots.size() + " jpeg=" + stillReaderIsJpeg);
        if (activeClient != client || session == null) {
            // If a shutter arrives while paused/reopening, keep it queued on the surviving Client.
            client.pendingStillShots.addLast(flashMode);
            return;
        }
        if (!stillReaderIsJpeg && client.inFlightJpegStills > 0) {
            // Keep non-JPEG stills behind any in-flight JPEG from an earlier session so still
            // delivery remains strictly FIFO across a JPEG-to-YUV/preview fallback on resume.
            client.pendingStillShots.addLast(flashMode);
            return;
        }
        if (activeFlashCaptureMode != 0) {
            client.pendingStillShots.addLast(flashMode);
            return;
        }
        if (stillReader == null) { client.pendingStillShots.addLast(flashMode); return; }
        if (cameraHasAutoFocus && (lastAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
                || lastAfState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN)) {
            client.pendingStillShots.addLast(flashMode);
            if (!afTimeoutScheduled) {
                afTimeoutScheduled = true;
                handler.postDelayed(afCaptureTimeout, 350);
            }
            return;
        }
        if (!client.pendingStillShots.isEmpty()) {
            client.pendingStillShots.addLast(flashMode);
            firePendingAfCaptures();
            return;
        }
        startStillCapture(client, flashMode);
    }

    private void firePendingAfCaptures() {
        handler.removeCallbacks(afCaptureTimeout);
        afTimeoutScheduled = false;
        Client client = activeClient;
        if (client == null || current != client || session == null
                || client.pendingStillShots.isEmpty()) return;
        if (!stillReaderIsJpeg && client.inFlightJpegStills > 0) return;
        while (session != null && activeClient == client && current == client
                && !client.pendingStillShots.isEmpty() && activeFlashCaptureMode == 0) {
            int flashMode = client.pendingStillShots.removeFirst();
            startStillCapture(client, flashMode);
        }
    }

    private void startStillCapture(Client client, int flashMode) {
        if (current != client || activeClient != client || session == null || stillReader == null) return;
        boolean supportsAeAutoFlash = supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES,
                CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH);
        boolean supportsAeAlwaysFlash = supportsMode(cameraInfo, CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES,
                CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
        // Only take the bright-scene Auto shortcut when live exposure metadata confirms bright light.
        boolean isDarkOrUnknown = lastSceneMeta == null || !lastSceneMeta.isConfirmedBright();
        if (CameraFlash.needsAePrecapture(flashMode, torchOn, cameraHasFlash,
                supportsAeAutoFlash, supportsAeAlwaysFlash, lastAeState, isDarkOrUnknown)) {
            beginAePrecapture(client, flashMode);
            return;
        }
        fireStillCapture(client, flashMode);
    }

    private void beginAePrecapture(Client client, int flashMode) {
        if (current != client || activeClient != client || session == null || reader == null) return;
        activeFlashCaptureMode = flashMode;
        waitingForAePrecapture = true;
        precaptureTriggerFrame = -1;
        final CameraCaptureSession activeSession = session;
        try {
            session.setRepeatingRequest(
                    request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface(), flashMode,
                            CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE),
                    previewCallback, handler);
            CaptureRequest precapture = request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface(),
                    flashMode, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
            session.capture(precapture, new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest req,
                                                         TotalCaptureResult result) {
                    if (s != session || s != activeSession || !waitingForAePrecapture) return;
                    precaptureTriggerFrame = result.getFrameNumber();
                    Integer ae = result.get(CaptureResult.CONTROL_AE_STATE);
                    if (ae != null) {
                        lastAeState = ae;
                        if (CameraFlash.isAePrecaptureDone(ae)) finishAePrecapture();
                    }
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest req,
                                                      CaptureFailure failure) {
                    if (s == session && s == activeSession && waitingForAePrecapture)
                        finishAePrecapture();
                }
            }, handler);
            handler.removeCallbacks(aePrecaptureTimeout);
            handler.postDelayed(aePrecaptureTimeout, AE_PRECAPTURE_TIMEOUT_MS);
        } catch (CameraAccessException | IllegalStateException e) {
            activeFlashCaptureMode = 0;
            waitingForAePrecapture = false;
            precaptureTriggerFrame = -1;
            lose();
        }
    }

    private void finishAePrecapture() {
        handler.removeCallbacks(aePrecaptureTimeout);
        if (!waitingForAePrecapture) return;
        waitingForAePrecapture = false;
        precaptureTriggerFrame = -1;
        Client client = activeClient;
        int flashMode = activeFlashCaptureMode;
        if (client == null || current != client || session == null) {
            activeFlashCaptureMode = 0;
            return;
        }
        fireStillCapture(client, flashMode);
    }

    private void fireStillCapture(Client client, int flashMode) {
        if (current != client || activeClient != client || session == null || stillReader == null) return;
        final long requestSeq = ++stillRequestSequence;
        final CameraCaptureSession activeSession = session;
        final boolean finishFlash = activeFlashCaptureMode != 0;
        try {
            CaptureRequest shot = request(CameraDevice.TEMPLATE_STILL_CAPTURE, stillReader.getSurface(),
                    flashMode, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
            diag("camera-jpeg lifecycle state=CAPTURE_REQUESTED request=shot-" + requestSeq
                    + " flash=" + flashMode + " ae=" + lastAeState
                    + " jpeg=" + stillReaderIsJpeg + " pendingStill=" + client.pendingStillShots.size());
            livePhotos.noteShutter(SystemClock.elapsedRealtime());
            session.capture(shot, new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureStarted(CameraCaptureSession s, CaptureRequest req,
                                                       long timestamp, long frameNumber) {
                    Integer source = cameraInfo == null ? null
                            : cameraInfo.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
                    long elapsedMs = (source != null
                            && source == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME)
                            ? timestamp / 1_000_000L : SystemClock.elapsedRealtime();
                    livePhotos.markShutterStarted(elapsedMs);
                    diag("camera-live shutter-start request=shot-" + requestSeq
                            + " sensorTimestamp=" + timestamp + " elapsedMs=" + elapsedMs
                            + " source=" + source);
                }
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest req,
                                                         TotalCaptureResult result) {
                    if (finishFlash && s == session && s == activeSession)
                        finishFlashCapture(client);
                    Object ts = result == null ? null : result.get(CaptureResult.SENSOR_TIMESTAMP);
                    Integer flashState = result == null ? null : result.get(CaptureResult.FLASH_STATE);
                    Integer iso = result == null ? null : result.get(CaptureResult.SENSOR_SENSITIVITY);
                    Long exp = result == null ? null : result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                    diag("camera-jpeg capture completed request=shot-" + requestSeq
                            + " flash=" + flashMode + " flashState=" + flashState
                            + " aeState=" + lastAeState + " iso=" + iso + " exposureNs=" + exp
                            + " timestamp=" + ts);
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest req,
                                                      CaptureFailure failure) {
                    diag("camera-jpeg lifecycle state=CAPTURE_FAILED request=shot-" + requestSeq
                            + " reason=camera2_capture_failed");
                    livePhotos.cancelShutter();
                    if (finishFlash) finishFlashCapture(client);
                    // A single failed still must not cut the stream or the live preview.
                    if (client.inFlightJpegStills == 0 && client == activeClient && current == client
                            && !client.pendingStillShots.isEmpty()) {
                        drainDeferredStillShots(client);
                    }
                }
            }, handler);
        } catch (CameraAccessException | IllegalStateException e) {
            livePhotos.cancelShutter();
            activeFlashCaptureMode = 0;
            waitingForAePrecapture = false;
            lose();
        }
    }

    private void finishFlashCapture(Client client) {
        activeFlashCaptureMode = 0;
        if (session == null || reader == null || current != client || activeClient != client) return;
        try {
            session.setRepeatingRequest(
                    request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface()),
                    previewCallback, handler);
        } catch (CameraAccessException | IllegalStateException e) {
            lose();
            return;
        }
        if (!client.pendingStillShots.isEmpty()) drainDeferredStillShots(client);
        handler.post(applyZoomTask);
    }

    private void maybeSendSceneMeta(TotalCaptureResult result) {
        Client client = activeClient;
        if (client == null || current != client || closed || !client.sceneMetaEnabled
                || activeFlashCaptureMode != 0 || torchOn) return;
        boolean aeSettled = lastAeState == CaptureResult.CONTROL_AE_STATE_CONVERGED
                || lastAeState == CaptureResult.CONTROL_AE_STATE_LOCKED
                || lastAeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED;
        if (!aeSettled) {
            if (++unstableAeFrames < 10) return;
        } else {
            unstableAeFrames = 0;
        }
        Long expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
        Float aperture = result.get(CaptureResult.LENS_APERTURE);
        boolean prevDark = lastSceneMeta != null ? lastSceneMeta.isDark() : lastKnownDarkScene;
        CameraFlash.SceneMeta meta = CameraFlash.computeSceneMeta(
                expNs != null ? expNs : 0L,
                iso != null ? iso : 0,
                aperture != null ? aperture : cameraAperture,
                lastAeState,
                prevDark);
        lastSceneMeta = meta;
        lastKnownDarkScene = meta.isDark();
        framesSinceSceneMeta++;
        if (!CameraFlash.shouldSendSceneMeta(lastSentSceneMeta, meta, framesSinceSceneMeta)) return;
        lastSentSceneMeta = meta;
        framesSinceSceneMeta = 0;
        byte[] packet = CameraFlash.encodeSceneMeta(meta);
        sender.post(() -> {
            if (current != client || closed) return;
            try {
                client.socket.getOutputStream().write(packet);
            } catch (IOException e) {
                disconnect(client.socket);
            }
        });
    }

    private void setTorch(boolean on) {
        handler.post(() -> {
            if (disabled) { TorchLink.cameraTorchSet(torch, false); return; }
            if (session == null) return;
            if (torchOn != on) {
                torchOn = on;
                if (activeFlashCaptureMode != 0) { TorchLink.cameraTorchSet(torch, torchOn); return; }
                try {
                    session.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface()), previewCallback, handler);
                } catch (CameraAccessException | IllegalStateException e) {
                    releaseCamera();  // or the reopening would undo a later request
                    lose();
                    return;
                }
            }
            TorchLink.cameraTorchSet(torch, torchOn);
        });
    }

    /** Camera handler only. The camera is gone or was not to be had: ask again shortly, and
     *  whenever Android says it is free. */
    private void lose() {
        lost = true;
        handler.removeCallbacks(retry);
        if (retries < LIMIT) handler.postDelayed(retry, 500L << retries++);
    }

    private void recover() {
        Client client = current;
        if (lost && !paused && !disabled && !closed && client != null && errors < LIMIT) open(client);
    }

    private void releaseCameraIf(Client owner) {
        if (activeClient == owner) releaseCamera();
    }

    private void releaseCamera() {
        diag("camera-preview release camera=" + (camera != null) + " session=" + (session != null)
                + " reader=" + (reader != null) + " still=" + (stillReader != null));
        generation++;
        handler.removeCallbacks(releaseFocus);
        if (activeClient != null) activeClient.focusScanning = false;
        handler.removeCallbacks(afCaptureTimeout);
        afTimeoutScheduled = false;
        handler.removeCallbacks(aePrecaptureTimeout);
        if (activeFlashCaptureMode != 0 && activeClient != null && activeClient == current && !closed) {
            activeClient.pendingStillShots.addFirst(activeFlashCaptureMode);
        }
        activeFlashCaptureMode = 0;
        waitingForAePrecapture = false;
        precaptureTriggerFrame = -1;
        lastAfState = CaptureResult.CONTROL_AF_STATE_INACTIVE;
        lastAeState = CaptureResult.CONTROL_AE_STATE_INACTIVE;
        lastSceneMeta = null;
        lastSentSceneMeta = null;
        framesSinceSceneMeta = 0;
        unstableAeFrames = 0;
        handler.removeCallbacks(applyZoomTask);
        lastPhysicalId = null;
        lastObservedZoomRatio = null;
        activeClient = null;
        livePhotos.setCameraActive(false);
        activeSource = null;
        baseZoomRatio = null;
        torchOn = false;
        TorchLink.cameraClosed(torch);
        if (session != null) { session.close(); session = null; }
        if (camera != null) { camera.close(); camera = null; }
        cameraInfo = null;
        cameraHasAutoFocus = false;
        cameraHasFlash = false;
        cameraAperture = 1.8f;
        stillReaderIsJpeg = false;
        previewDowngraded = false;
        stillDowngradedToYuv = false;
        if (reader != null) { reader.close(); reader = null; }
        if (stillReader != null) { stillReader.close(); stillReader = null; }
    }

    private static void disconnect(LocalSocket peer) {
        diag("camera-preview disconnect");
        try { peer.shutdownInput(); } catch (IOException ignored) {}
        try { peer.shutdownOutput(); } catch (IOException ignored) {}
    }

    /**
     * Apply a change of the camera switch at runtime. Disabling releases Android's camera and
     * closes active video encoder peers immediately; preview peers stay connected but every new
     * capture/stream request is rejected. Enabling re-opens the current preview peer, if any.
     * If the guest booted without its camera provider, host re-enabling alone cannot restore
     * capture; CameraControl.restartNeededForEnable reports that lifecycle requirement.
     */
    private void applyEnabled(boolean enabled) {
        disabled = !enabled;
        diag("camera-control enabled=" + enabled);
        if (!enabled) {
            handler.removeCallbacks(retry);
            releaseNow();
            List<LocalSocket> staleEncoders;
            synchronized (this) { staleEncoders = new ArrayList<>(encoders); }
            for (LocalSocket s : staleEncoders) disconnect(s);
            return;
        }
        activity.runOnUiThread(() -> {
            Client client = current;
            if (client != null) startWhenAllowed(client);
        });
    }

    boolean isDisabled() { return disabled; }

    private static void shutdown(LocalSocket socket) {
        if (socket == null) return;
        FileDescriptor fd = socket.getFileDescriptor();
        if (fd != null) {
            try { Os.shutdown(fd, OsConstants.SHUT_RDWR); } catch (ErrnoException ignored) {}
        }
    }

    /** The activity is out of sight: let Android's camera go, but keep the guest's connection.
     *  iOS does not reconnect a stream that is cut, and its preview stayed frozen. */
    void pause() {
        paused = true;
        Log.i(TAG, "paused, " + (current != null ? "iOS connected" : "no stream"));
        releaseNow();
    }

    void resume() {
        if (!paused && !lost) return;
        paused = false;
        lost = false;
        retries = errors = 0;
        Client client = current;
        Log.i(TAG, "resumed, " + (client != null ? "iOS connected" : "no stream"));
        if (client != null) startWhenAllowed(client);
    }

    private void releaseNow() {
        if (Thread.currentThread() == thread) {
            releaseCamera();
        } else {
            CountDownLatch released = new CountDownLatch(1);
            if (handler.post(() -> {
                try { releaseCamera(); }
                finally { released.countDown(); }
            })) {
                try { released.await(1, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }
    }

    @Override public void close() {
        Client peer;
        synchronized (this) {
            if (closed) return;
            closed = true;
            peer = current;
            current = null;
            for (LocalSocket encoder : encoders) disconnect(encoder);
            for (LocalSocket zoomPeer : zoomPeers) disconnect(zoomPeer);
            shutdown(bound);  // wake accept(); the listener thread owns the descriptors
            bound = null;
            notifyAll();
        }
        if (peer != null) disconnect(peer.socket);
        StillHeifLink.closeAll();
        try { prefs.unregisterOnSharedPreferenceChangeListener(prefListener); } catch (RuntimeException ignored) {}
        CameraManager manager = activity.getSystemService(CameraManager.class);
        if (manager != null) manager.unregisterAvailabilityCallback(availability);
        releaseNow();
        thread.quitSafely();
        socketThread.quitSafely();
        jpegThread.quitSafely();
        galleryThread.quitSafely();
    }
}
