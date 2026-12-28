// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Size;
import android.util.SizeF;
import android.view.Surface;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Temporary Host-only Camera2 probe: real CONTROL_ZOOM_RATIO + physical camera evidence. */
public final class CameraProbeActivity extends Activity {
    private static final String TAG = "CAMERA_PROBE";
    private static final long STEP_MS = 2200L;
    private static final long STILL_SETTLE_MS = 900L;

    private HandlerThread thread;
    private Handler handler;
    private CameraManager manager;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader previewReader;
    private ImageReader stillReader;
    private int previewFrames;
    private volatile float requestedZoom = 1.0f;
    private int lastLoggedPhysical = Integer.MIN_VALUE;
    private long lastLoggedFrame = -1;
    private String pendingStillLabel;
    private final List<String> steps = Arrays.asList("0.6", "1.0", "2.0", "1.0");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        thread = new HandlerThread("camera-probe");
        thread.start();
        handler = new Handler(thread.getLooper());
        manager = getSystemService(CameraManager.class);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 9);
        } else {
            handler.post(this::enumerateAndOpen);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 9 && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            handler.post(this::enumerateAndOpen);
        } else {
            log("ERROR permission camera denied");
        }
    }

    private static void log(String message) {
        Log.i(TAG, message);
    }

    private String rect(Rect r) {
        return r == null ? "null" : (r.left + "," + r.top + "," + r.right + "," + r.bottom);
    }

    private void enumerateAndOpen() {
        try {
            if (manager == null) {
                log("ERROR CameraManager null");
                return;
            }
            log("BEGIN package=" + getPackageName() + " sdk=" + android.os.Build.VERSION.SDK_INT
                    + " files=" + getFilesDir());
            for (String id : manager.getCameraIdList()) {
                try {
                    CameraCharacteristics c = manager.getCameraCharacteristics(id);
                    Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                    android.util.Range<Float> zr = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                    float[] focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                    SizeF physical = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                    Rect active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                    String[] phys = c.getPhysicalCameraIds().toArray(new String[0]);
                    log("CAMERA id=" + id + " facing=" + facing
                            + " zoom=" + (zr == null ? "null" : zr.getLower() + ".." + zr.getUpper())
                            + " focal=" + (focal == null ? "null" : Arrays.toString(focal))
                            + " physicalSize=" + (physical == null ? "null"
                                    : physical.getWidth() + "x" + physical.getHeight())
                            + " active=" + rect(active)
                            + " timestampSource=" + c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
                            + " physicalIds=" + Arrays.toString(phys));
                    for (String pid : phys) {
                        try {
                            CameraCharacteristics pc = manager.getCameraCharacteristics(pid);
                            float[] pf = pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                            SizeF ps = pc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                            Rect pa = pc.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                            android.util.Range<Float> pz = pc.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                            log("PHYSICAL logical=" + id + " id=" + pid
                                    + " facing=" + pc.get(CameraCharacteristics.LENS_FACING)
                                    + " focal=" + (pf == null ? "null" : Arrays.toString(pf))
                                    + " sensor=" + (ps == null ? "null"
                                            : ps.getWidth() + "x" + ps.getHeight())
                                    + " active=" + rect(pa)
                                    + " zoom=" + (pz == null ? "null" : pz.getLower() + ".." + pz.getUpper()));
                        } catch (Exception e) {
                            log("PHYSICAL logical=" + id + " id=" + pid + " ERROR " + e);
                        }
                    }
                } catch (Exception e) {
                    log("CAMERA id=" + id + " ERROR " + e);
                }
            }
            manager.openCamera("0", stateCallback, handler);
        } catch (Exception e) {
            log("ERROR enumerate/open " + e);
        }
    }

    private final CameraDevice.StateCallback stateCallback = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice c) {
            camera = c;
            log("OPENED cameraId=0");
            try {
                CameraCharacteristics info = manager.getCameraCharacteristics("0");
                StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map == null) {
                    log("ERROR no stream configuration map");
                    return;
                }
                Size preview = choose(map.getOutputSizes(ImageFormat.YUV_420_888), 1920, 1440);
                Size still = choose(map.getOutputSizes(ImageFormat.JPEG), 4096, 3072);
                log("SIZES preview=" + preview + " still=" + still
                        + " yuv=" + Arrays.toString(map.getOutputSizes(ImageFormat.YUV_420_888))
                        + " jpeg=" + Arrays.toString(map.getOutputSizes(ImageFormat.JPEG)));
                previewReader = ImageReader.newInstance(preview.getWidth(), preview.getHeight(),
                        ImageFormat.YUV_420_888, 3);
                previewReader.setOnImageAvailableListener(reader -> {
                    Image image = null;
                    try {
                        image = reader.acquireLatestImage();
                        if (image != null) {
                            previewFrames++;
                            if (previewFrames <= 3 || previewFrames % 30 == 0)
                                log("PREVIEW frame=" + previewFrames + " size="
                                        + image.getWidth() + "x" + image.getHeight()
                                        + " ts=" + image.getTimestamp());
                        }
                    } catch (Exception e) {
                        if (image != null) image.close();
                        image = null;
                        log("ERROR preview image " + e);
                    } finally {
                        if (image != null) image.close();
                    }
                }, handler);
                stillReader = ImageReader.newInstance(still.getWidth(), still.getHeight(),
                        ImageFormat.JPEG, 3);
                stillReader.setOnImageAvailableListener(reader -> {
                    Image image = null;
                    try {
                        image = reader.acquireNextImage();
                        if (image != null) {
                            ByteBuffer buf = image.getPlanes()[0].getBuffer();
                            byte[] data = new byte[buf.remaining()];
                            buf.get(data);
                            String label = pendingStillLabel == null ? "unknown" : pendingStillLabel;
                            File out = new File(getFilesDir(), "probe_" + label + ".jpg");
                            try (FileOutputStream fos = new FileOutputStream(out)) {
                                fos.write(data);
                            }
                            log("STILL label=" + label + " bytes=" + data.length
                                    + " size=" + image.getWidth() + "x" + image.getHeight()
                                    + " ts=" + image.getTimestamp() + " file=" + out);
                            pendingStillLabel = null;
                        }
                    } catch (Exception e) {
                        if (image != null) image.close();
                        image = null;
                        log("ERROR still image " + e);
                    } finally {
                        if (image != null) image.close();
                    }
                }, handler);
                List<Surface> outputs = new ArrayList<>();
                outputs.add(previewReader.getSurface());
                outputs.add(stillReader.getSurface());
                camera.createCaptureSession(outputs, sessionCallback, handler);
            } catch (Exception e) {
                log("ERROR onOpened " + e);
            }
        }

        @Override public void onDisconnected(CameraDevice c) {
            log("DISCONNECTED");
            if (c != null) c.close();
        }

        @Override public void onError(CameraDevice c, int error) {
            log("ERROR camera device=" + error);
            if (c != null) c.close();
        }
    };

    private Size choose(Size[] sizes, int maxW, int maxH) {
        Size best = null;
        if (sizes == null) return null;
        for (Size s : sizes) {
            if (s.getWidth() > maxW || s.getHeight() > maxH) continue;
            if (best == null || (long) s.getWidth() * s.getHeight()
                    > (long) best.getWidth() * best.getHeight()) best = s;
        }
        if (best != null) return best;
        for (Size s : sizes) {
            if (best == null || (long) s.getWidth() * s.getHeight()
                    > (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best;
    }

    private final CameraCaptureSession.StateCallback sessionCallback = new CameraCaptureSession.StateCallback() {
        @Override public void onConfigured(CameraCaptureSession s) {
            session = s;
            log("SESSION configured previewSurface=" + previewReader.getSurface());
            try {
                applyZoom(1.0f);
                handler.postDelayed(() -> nextStep(0), STEP_MS);
            } catch (Exception e) {
                log("ERROR start sequence " + e);
            }
        }

        @Override public void onConfigureFailed(CameraCaptureSession s) {
            log("ERROR session configure failed");
        }
    };

    private CaptureRequest.Builder previewBuilder(float zoom) throws CameraAccessException {
        CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
        b.addTarget(previewReader.getSurface());
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
        return b;
    }

    private void applyZoom(float zoom) throws CameraAccessException {
        requestedZoom = zoom;
        lastLoggedPhysical = Integer.MIN_VALUE;
        lastLoggedFrame = -1;
        session.setRepeatingRequest(previewBuilder(zoom).build(), previewCallback, handler);
        log("STEP requested=" + zoom);
    }

    private final CameraCaptureSession.CaptureCallback previewCallback = new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest req,
                TotalCaptureResult result) {
            Float resultZoom = result.get(CaptureResult.CONTROL_ZOOM_RATIO);
            String phys = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
            Float focal = result.get(CaptureResult.LENS_FOCAL_LENGTH);
            Rect crop = result.get(CaptureResult.SCALER_CROP_REGION);
            Integer aeState = result.get(CaptureResult.CONTROL_AE_STATE);
            Integer afState = result.get(CaptureResult.CONTROL_AF_STATE);
            long frame = result.getFrameNumber();
            int physKey = phys == null ? -1 : phys.hashCode();
            if (physKey != lastLoggedPhysical || lastLoggedFrame < 0 || frame - lastLoggedFrame >= 30
                    || previewFrames <= 3) {
                lastLoggedPhysical = physKey;
                lastLoggedFrame = frame;
                log("RESULT requested=" + requestedZoom
                        + " resultZoom=" + resultZoom + " physical=" + phys
                        + " focal=" + focal + " crop=[" + rect(crop) + "]"
                        + " frame=" + frame + " ts=" + result.get(CaptureResult.SENSOR_TIMESTAMP)
                        + " ae=" + aeState + " af=" + afState + " previewFrames=" + previewFrames);
            }
        }
    };

    private void nextStep(int index) {
        if (index >= steps.size()) {
            log("DONE");
            return;
        }
        final float zoom = Float.parseFloat(steps.get(index));
        final String label = steps.get(index).replace('.', 'p');
        try {
            applyZoom(zoom);
            handler.postDelayed(() -> {
                try {
                    pendingStillLabel = label;
                    CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                    b.addTarget(stillReader.getSurface());
                    b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                    b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                    b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
                    b.set(CaptureRequest.JPEG_ORIENTATION, 0);
                    session.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r,
                                TotalCaptureResult result) {
                            log("STILL_RESULT label=" + label
                                    + " requested=" + r.get(CaptureRequest.CONTROL_ZOOM_RATIO)
                                    + " resultZoom=" + result.get(CaptureResult.CONTROL_ZOOM_RATIO)
                                    + " physical=" + result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                                    + " focal=" + result.get(CaptureResult.LENS_FOCAL_LENGTH));
                        }
                    }, handler);
                } catch (Exception e) {
                    log("ERROR still " + label + " " + e);
                }
                handler.postDelayed(() -> nextStep(index + 1), STILL_SETTLE_MS);
            }, STEP_MS - STILL_SETTLE_MS);
        } catch (Exception e) {
            log("ERROR step " + zoom + " " + e);
            nextStep(index + 1);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { if (session != null) session.close(); } catch (Exception ignored) { }
        try { if (camera != null) camera.close(); } catch (Exception ignored) { }
        try { if (previewReader != null) previewReader.close(); } catch (Exception ignored) { }
        try { if (stillReader != null) stillReader.close(); } catch (Exception ignored) { }
        if (thread != null) thread.quitSafely();
    }
}