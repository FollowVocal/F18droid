// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.display.DisplayManager;
import android.content.Context;
import android.view.Display;
import android.util.DisplayMetrics;
import android.util.Size;
import android.util.SizeF;
import android.media.Image;
import android.media.ImageReader;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.json.JSONException;
import dev.idroid.panel.CameraSelection.Request;

/** Foreground Android endpoint for the guest capture service's camera streams. */
final class CameraLink implements Closeable {
    static final String ENABLED = "iphone_camera_enabled";
    static final int REQUEST = 71;

    /** R117-CAMERA-10.1 read-only diagnostics: log only, never changes protocol or control flow. */
    private static void diag(String message) {
        Log.i("iDroidCamera", "camera-diag: " + message);
    }
    private final Activity activity;
    private final HandlerThread thread = new HandlerThread("camera-frames");
    private final Handler handler;
    private final HandlerThread socketThread = new HandlerThread("camera-socket");
    private final Handler sender;
    private final TorchLink.CameraTorch torch = this::setTorch;
    private boolean torchOn; // Camera handler only
    private static final class Client {
        final LocalSocket socket;
        final boolean front;
        /** The back camera at its widest zoom ratio, the guest's "Back Ultra Wide Camera". */
        final boolean wide;
        // Camera handler only. Each shutter byte needs its own frame on a preview-only stream.
        int pendingPreviewShots;
        Client(LocalSocket socket, boolean front, boolean wide) {
            this.socket = socket;
            this.front = front;
            this.wide = wide;
        }
    }

    private final File path;
    private final List<LocalSocket> encoders = new ArrayList<>();
    private LocalSocket bound;
    private LocalServerSocket listener;
    private volatile Client current;
    private volatile boolean closed;
    private Client activeClient;
    private CameraDevice camera;
    private ImageReader reader;
    private ImageReader stillReader;
    private CameraCaptureSession session;
    private Integer cameraRotation;
    /** CONTROL_ZOOM_RATIO for every request of the open camera, or null for none. */
    private Float zoomRatio;
    /** The name the guest's ultrawide lens has in the capabilities and the D27 profile. */
    static final String ULTRA_WIDE = "Back Ultra Wide Camera";
    private int copyRotation;

    CameraLink(Activity activity) throws IOException {
        this.activity = activity;
        path = new File(Kernel.home(activity), "camera.sock");
        path.delete();
        bound = new LocalSocket(LocalSocket.SOCKET_STREAM);
        bound.bind(new LocalSocketAddress(path.toString(), LocalSocketAddress.Namespace.FILESYSTEM));
        listener = new LocalServerSocket(bound.getFileDescriptor());
        thread.start();
        handler = new Handler(thread.getLooper());
        socketThread.start();
        sender = new Handler(socketThread.getLooper());
        new Thread(this::serve, "camera-link").start();
        diag("listen path=" + path + " state=started");
    }

    private void serve() {
        while (!closed) {
            try {
                LocalSocket peer = listener.accept();
                diag("accept ok");
                if (closed) {
                    try { peer.close(); } catch (IOException ignored) {}
                    break;
                }
                new Thread(() -> handleClient(peer), "camera-peer").start();
            } catch (IOException e) {
                if (!closed) Log.w("iDroidCamera", "Capture listener closed", e);
            }
        }
    }

    private void handleClient(LocalSocket peer) {
        Client client = null;
        try (LocalSocket socket = peer) {
            int peerUid = socket.getPeerCredentials().getUid();
            int selfUid = android.os.Process.myUid();
            diag("client uid peer=" + peerUid + " self=" + selfUid
                    + " result=" + (peerUid == selfUid ? "pass" : "reject"));
            if (peerUid != selfUid) return;
            socket.setSoTimeout(5000);
            InputStream in = new LocalSocketInput(socket.getInputStream());
            int mode = in.read();
            String modeName = mode == 5 ? "back" : mode == 6 ? "ultrawide"
                    : mode == 7 ? "front" : mode == 8 ? "video-encoder" : "invalid";
            diag("client mode=" + mode + " kind=" + modeName);
            if (mode == 8) {
                diag("client route=video-encoder");
                synchronized (this) {
                    if (closed) return;
                    encoders.add(socket);
                }
                try { VideoEncoderLink.serve(socket); }
                finally { synchronized (this) { encoders.remove(socket); } }
                return;
            }
            if (mode != 5 && mode != 6 && mode != 7) {
                diag("client reject mode=" + mode + " kind=" + modeName);
                return;
            }
            socket.setSoTimeout(0);
            client = new Client(socket, mode == 7, mode == 6);
            Client previous;
            synchronized (this) {
                if (closed) return;
                previous = current;
                current = client;
            }
            if (previous != null) disconnect(previous.socket);
            diag("client accepted mode=" + mode + " front=" + (mode == 7) + " wide=" + (mode == 6));
            Client active = client;
            activity.runOnUiThread(() -> {
                if (closed || current != active) {
                    diag("open schedule skip reason=stale_or_closed");
                    return;
                }
                if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    diag("permission result=granted mode=" + mode);
                    handler.post(() -> open(active));
                } else {
                    diag("permission result=denied mode=" + mode);
                    activity.requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST);
                }
            });
            while (in.read() == 1)
                handler.post(() -> captureStill(active));
        } catch (IOException e) {
            if (!closed) Log.w("iDroidCamera", "Capture connection closed", e);
        } finally {
            if (client != null) {
                Client finishing = client;
                boolean wasCurrent;
                synchronized (this) {
                    wasCurrent = (current == finishing);
                    if (wasCurrent) current = null;
                }
                if (wasCurrent) handler.post(() -> releaseCameraIf(finishing));
            }
        }
    }

    void permissionResult(boolean allowed) {
        Client client = current;
        if (client == null) {
            diag("permission result no_client");
            return;
        }
        diag("permission result=" + (allowed ? "granted" : "denied") + " resume=open");
        if (allowed) handler.post(() -> open(client));
        else disconnect(client.socket);
    }

    private void open(Client client) {
        diag("open enter front=" + client.front + " wide=" + client.wide
                + " time_ms=" + System.currentTimeMillis());
        if (closed || current != client) {
            diag("open skip reason=stale_or_closed");
            return;
        }
        releaseCamera();
        activeClient = client;
        CameraManager manager = activity.getSystemService(CameraManager.class);
        if (manager == null) {
            diag("open manager=null");
            disconnect(client.socket);
            return;
        }
        try {
            Request request = client.front ? Request.FRONT : client.wide ? Request.WIDE : Request.BACK;
            Source source = sources(activity, manager, request, null).selected();
            if (source != null) {
                CameraCharacteristics info = source.info;
                Integer mount = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                diag("open selected request=" + request + " camera_id=" + source.id
                        + " lens_facing=" + facing + " sensor_orientation=" + mount
                        + " yuv_sizes=" + (source.sizes == null ? 0 : source.sizes.length)
                        + " still=" + source.still.getWidth() + "x" + source.still.getHeight()
                        + " zoom=" + source.zoom);
                int degrees = mount == null ? 0 : (mount + 270) % 360;
                Integer rotation = scalerRotation(info, degrees);
                int softwareRotation = rotation != null && rotation != CaptureRequest.SCALER_ROTATE_AND_CROP_NONE
                        ? 0 : degrees;
                diag("CameraManager.openCamera camera_id=" + source.id
                        + " time_ms=" + System.currentTimeMillis());
                manager.openCamera(source.id, new CameraDevice.StateCallback() {
                    @Override public void onOpened(CameraDevice device) {
                        diag("CameraDevice.onOpened id=" + device.getId());
                        if (current != client || closed) { device.close(); return; }
                        camera = device;
                        cameraRotation = rotation;
                        zoomRatio = source.zoom;
                        copyRotation = softwareRotation;
                        startPreview(client, source.sizes, info);
                    }
                    @Override public void onDisconnected(CameraDevice device) {
                        diag("CameraDevice.onDisconnected id=" + device.getId());
                        if (camera == device) releaseCamera();
                        else device.close();
                        disconnect(client.socket);
                    }
                    @Override public void onError(CameraDevice device, int error) {
                        diag("CameraDevice.onError id=" + device.getId() + " error=" + error);
                        if (camera == device) releaseCamera();
                        else device.close();
                        disconnect(client.socket);
                    }
                }, handler);
                diag("CameraManager.openCamera returned camera_id=" + source.id);
                return;
            }
            diag("open selected=none request=" + request);
        } catch (CameraAccessException e) {
            diag("open CameraAccessException code=" + e.getReason() + " message=" + e.getMessage());
            Log.w("iDroidCamera", "Cannot open requested camera", e);
        } catch (SecurityException e) {
            diag("open SecurityException message=" + e.getMessage());
            Log.w("iDroidCamera", "Cannot open requested camera", e);
        }
        disconnect(client.socket);
    }

    private static Size[] yuvSizes(CameraCharacteristics info) {
        StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        return map == null ? null : map.getOutputSizes(ImageFormat.YUV_420_888);
    }

    private static Size previewSize(Context context, Size[] sizes) {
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
        return capabilities(context, false);
    }

    /**
     * The lenses the guest's D27 profile is prepared for: the first front and back cameras, and,
     * unless {@code noUltraWide}, the back camera again at its widest zoom ratio as "Back Ultra
     * Wide Camera" where that ratio is below 1x ({@link #widestZoom}).
     */
    static JSONObject capabilities(Context context, boolean noUltraWide) throws CameraAccessException, JSONException {
        CameraManager manager = context.getSystemService(CameraManager.class);
        JSONObject lenses = new JSONObject();
        if (manager == null) return lenses;
        CameraSelection<Source> cameras = sources(context, manager, Request.INVENTORY, null);
        if (cameras.front != null) lenses.put("Front Camera", lens(cameras.front));
        if (cameras.back != null) lenses.put("Back Camera", lens(cameras.back));
        if (!noUltraWide && cameras.wide != null) {
            CameraCharacteristics info = cameras.wide.info;
            Size still = cameras.wide.still;
            Float zoom = cameras.wide.zoom;
            // The logical camera's stream at its widest zoom: its size, and a focal length
            // scaled by the ratio. Aperture, pixel size and focus are the ultra wide sensor's
            // own where Camera2 names it (the widest of the physical cameras), else left out
            // rather than taken from the wide lens.
            JSONObject wide = new JSONObject();
            wide.put("width", still.getWidth()).put("height", still.getHeight());
            float[] focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            if (focal != null && focal.length > 0) wide.put("FocalLength", focal[0] * zoom);
            CameraCharacteristics ultra = widestPhysical(manager, info);
            if (ultra != null) {
                float[] uApertures = ultra.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
                SizeF uPhysical = ultra.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                Size uPixels = ultra.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
                Float uFocus = ultra.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
                if (uPhysical != null && uPixels != null && uPixels.getWidth() > 0)
                    wide.put("PixelSize", 1000.0 * uPhysical.getWidth() / uPixels.getWidth());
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
        Size pixels = info.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        if (physical != null && pixels != null && pixels.getWidth() > 0)
            lens.put("PixelSize", 1000.0 * physical.getWidth() / pixels.getWidth());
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

    private CaptureRequest request(int template, Surface target) throws CameraAccessException {
        CaptureRequest.Builder builder = camera.createCaptureRequest(template);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cameraRotation != null)
            builder.set(CaptureRequest.SCALER_ROTATE_AND_CROP, cameraRotation);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && zoomRatio != null)
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio);
        if (torchOn) builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);
        builder.addTarget(target);
        return builder.build();
    }

    private void startPreview(Client client, Size[] sizes, CameraCharacteristics info) {
        try {
            OutputStream out = client.socket.getOutputStream();
            Size still = stillSize(activity, info, sizes);
            Size preview = previewSize(activity, sizes);
            if (preview == null) preview = still;
            diag("preview enter preview=" + preview.getWidth() + "x" + preview.getHeight()
                    + " still=" + still.getWidth() + "x" + still.getHeight()
                    + " same_reader=" + still.equals(preview));
            reader = makeReader(client, out, preview, 0);
            if (!still.equals(preview))
                stillReader = makeReader(client, out, still, 1);
            try { configureSession(client); }
            catch (IllegalArgumentException e) {
                diag("preview configure IllegalArgumentException message=" + e.getMessage());
                retryPreviewOnly(client);
            }
        } catch (IOException | CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            diag("preview failed error=" + e.getClass().getSimpleName()
                    + (e instanceof CameraAccessException
                       ? " code=" + ((CameraAccessException)e).getReason() : ""));
            Log.w("iDroidCamera", "Preview configuration failed", e);
            disconnect(client.socket);
        }
    }

    private void configureSession(Client client) throws CameraAccessException {
        List<Surface> targets = new ArrayList<>();
        targets.add(reader.getSurface());
        if (stillReader != null) targets.add(stillReader.getSurface());
        CaptureRequest preview = request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface());
        diag("session create camera_id=" + (camera == null ? "null" : camera.getId())
                + " targets=" + targets.size()
                + " preview=" + reader.getWidth() + "x" + reader.getHeight()
                + " still=" + (stillReader == null ? "none"
                    : stillReader.getWidth() + "x" + stillReader.getHeight()));
        camera.createCaptureSession(targets, new CameraCaptureSession.StateCallback() {
            @Override public void onConfigured(CameraCaptureSession configured) {
                diag("session onConfigured camera_id=" + camera.getId());
                if (current != client || closed) { configured.close(); return; }
                session = configured;
                try {
                    ImageReader still = stillReader != null ? stillReader : reader;
                    boolean swap = copyRotation == 90 || copyRotation == 270;
                    ByteBuffer dimensions = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
                    for (ImageReader src : new ImageReader[]{reader, still})
                        dimensions.putInt(swap ? src.getHeight() : src.getWidth()).putInt(swap ? src.getWidth() : src.getHeight());
                    client.socket.getOutputStream().write(dimensions.array());
                    Log.i("iDroidCamera", "Camera2 " + camera.getId() + " preview " + reader.getWidth() + "x" +
                          reader.getHeight() + " still " + still.getWidth() + "x" + still.getHeight() + " copy rotation " + copyRotation);
                    diag("setRepeatingRequest start camera_id=" + camera.getId());
                    configured.setRepeatingRequest(preview, null, handler);
                    diag("setRepeatingRequest result=ok camera_id=" + camera.getId());
                    TorchLink.cameraStreaming(camera.getId(), torch);
                } catch (IOException | CameraAccessException | IllegalStateException e) {
                    diag("session onConfigured failure=" + e.getClass().getSimpleName()
                            + (e instanceof CameraAccessException
                               ? " code=" + ((CameraAccessException)e).getReason() : ""));
                    disconnect(client.socket);
                }
            }
            @Override public void onConfigureFailed(CameraCaptureSession failed) {
                diag("session onConfigureFailed camera_id=" + (camera == null ? "null" : camera.getId()));
                if (current != client || closed) return;
                try { retryPreviewOnly(client); }
                catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
                    diag("session onConfigureFailed recovery error=" + e.getClass().getSimpleName()
                            + (e instanceof CameraAccessException
                               ? " code=" + ((CameraAccessException)e).getReason() : ""));
                    disconnect(client.socket);
                }
            }
        }, handler);
    }

    private void retryPreviewOnly(Client client) throws CameraAccessException {
        diag("preview retryPreviewOnly has_still=" + (stillReader != null));
        if (stillReader == null) { disconnect(client.socket); return; }
        stillReader.close();
        stillReader = null;
        configureSession(client);
    }

    private ImageReader makeReader(Client client, OutputStream out, Size size, int tag) {
        int width = size.getWidth(), height = size.getHeight(), rotation = copyRotation;
        int payload = 1 + Long.BYTES;
        byte[] frame = new byte[payload + width * height * 3 / 2];
        CameraYuv yuv = new CameraYuv(width, height, rotation);
        frame[0] = (byte) tag;
        ByteBuffer header = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        // Still capture serializes one frame in flight (sending && tag == 1 returns), so
        // 2 buffers suffice for the still reader while preview keeps 3 for smooth draining.
        int maxImages = tag == 1 ? 2 : 3;
        diag("ImageReader create tag=" + tag + " size=" + width + "x" + height
                + " maxImages=" + maxImages + " rotation=" + rotation);
        ImageReader images = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, maxImages);
        images.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            private boolean sending;
            private boolean firstFrameLogged;

            @Override public void onImageAvailable(ImageReader source) {
                if (current != client || (source != reader && source != stillReader)) return;
                if (sending && tag == 1) return;
                try (Image image = tag == 1 ? source.acquireNextImage() : source.acquireLatestImage()) {
                    // Always drain preview buffers, even while the guest is busy consuming the last frame.
                    if (image == null || sending) return;
                    if (!firstFrameLogged) {
                        firstFrameLogged = true;
                        diag("ImageReader first frame tag=" + tag + " timestamp=" + image.getTimestamp()
                                + " size=" + image.getWidth() + "x" + image.getHeight());
                    }
                    header.putLong(1, image.getTimestamp());
                    Image.Plane[] planes = image.getPlanes();
                    Image.Plane y = planes[0], u = planes[1], v = planes[2];
                    yuv.copy(frame, payload,
                            y.getBuffer(), y.getRowStride(), y.getPixelStride(),
                            u.getBuffer(), u.getRowStride(), u.getPixelStride(),
                            v.getBuffer(), v.getRowStride(), v.getPixelStride());
                    if (tag == 0) {
                        frame[0] = 0;
                        if (client.pendingPreviewShots > 0) {
                            frame[0] = 1;
                            client.pendingPreviewShots--;
                        }
                    }
                }
                sending = true;
                sender.post(() -> {
                    try { out.write(frame); }
                    catch (IOException e) { disconnect(client.socket); }
                    handler.post(() -> {
                        sending = false;
                        if (tag == 1) onImageAvailable(source);
                    });
                });
            }
        }, handler);
        return images;
    }

    private void captureStill(Client client) {
        if (current != client || activeClient != client || session == null) return;
        if (stillReader == null) { client.pendingPreviewShots++; return; }
        try {
            CaptureRequest shot = request(CameraDevice.TEMPLATE_STILL_CAPTURE, stillReader.getSurface());
            session.capture(shot, new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest req,
                                                      CaptureFailure failure) {
                    disconnect(client.socket);
                }
            }, handler);
        } catch (CameraAccessException | IllegalStateException e) { disconnect(client.socket); }
    }

    private void setTorch(boolean on) {
        handler.post(() -> {
            if (session == null) return;
            if (torchOn != on) {
                torchOn = on;
                try {
                    session.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface()), null, handler);
                } catch (CameraAccessException | IllegalStateException e) {
                    releaseCamera();
                    return;
                }
            }
            TorchLink.cameraTorchSet(torch, torchOn);
        });
    }

    private void releaseCameraIf(Client owner) {
        if (activeClient == owner) releaseCamera();
    }

    private void releaseCamera() {
        diag("release camera session=" + (session != null) + " camera=" + (camera != null)
                + " reader=" + (reader != null) + " still_reader=" + (stillReader != null));
        activeClient = null;
        torchOn = false;
        TorchLink.cameraClosed(torch);
        if (session != null) { session.close(); session = null; }
        if (camera != null) { camera.close(); camera = null; }
        if (reader != null) { reader.close(); reader = null; }
        if (stillReader != null) { stillReader.close(); stillReader = null; }
    }

    private static void disconnect(LocalSocket peer) {
        Log.i("iDroidCamera", "camera-diag: disconnect");
        try { peer.shutdownInput(); } catch (IOException ignored) {}
        try { peer.shutdownOutput(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        Client peer;
        List<LocalSocket> enc;
        synchronized (this) {
            closed = true;
            peer = current;
            current = null;
            enc = new ArrayList<>(encoders);
            encoders.clear();
        }
        if (peer != null) disconnect(peer.socket);
        for (LocalSocket s : enc) { try { s.close(); } catch (IOException ignored) {} }
        try { listener.close(); } catch (IOException ignored) {}
        try { bound.close(); } catch (IOException ignored) {}
        path.delete();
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
        thread.quitSafely();
        socketThread.quitSafely();
    }
}
