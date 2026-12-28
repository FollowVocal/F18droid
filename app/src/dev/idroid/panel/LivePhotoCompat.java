// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.Manifest;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Guest Camera's provider exposes StillImage + PrimaryScaler only, so CMCapture never starts a
 * native Live Photo movie output. This compatibility recorder keeps a short ring of real
 * Camera2 preview frames, snapshots it around a shutter, and writes a raw NV12 clip + the
 * Camera2 JPEG to the guest inbox. idroid-photoimportd encodes the clip to a QuickTime MOV and
 * creates a paired PHAssetCreationRequest (still + paired video) with a shared content id.
 */
final class LivePhotoCompat {
  private static final String TAG = "iDroidCamera";
  static final int OUT_W = 640, OUT_H = 480, PRE = 24, POST = 12, FPS = 30;
  private static final int FRAME_BYTES = OUT_W * OUT_H * 3 / 2;
  private static final int MAGIC = 0x4556494c; // 'LIVE'

  private final Context context;
  private final File inbox;
  private final boolean enabled;
  private final ArrayDeque<byte[]> ring = new ArrayDeque<>();
  private Pending pending;
  private volatile boolean liveEnabled = true;


  private static final class Pending {
    final byte[] jpeg;
    final long captureTimeMillis;
    final String suffix;
    final List<byte[]> frames;
    final CountDownLatch audioDone = new CountDownLatch(1);
    volatile byte[] pcm;
    Pending(byte[] jpeg, long captureTimeMillis, String suffix, List<byte[]> pre) {
      this.jpeg = jpeg;
      this.captureTimeMillis = captureTimeMillis;
      this.suffix = suffix;
      this.frames = pre;
    }
  }

  LivePhotoCompat(Context context) {
    this.context = context;
    File home = new File(Device.current(context).home(context),
        "root/private/var/mobile/Media/iDroidPhotoInbox");
    inbox = home;
    String name = Device.current(context).name;
    enabled = name != null && name.contains("iPhone 16");
  }

  boolean isEnabled() { return enabled; }

  /** Updated from the Guest Camera UI glyph sampled when the shutter byte arrives. */
  void setLiveEnabled(boolean on) { liveEnabled = on; }

  /** Called on the Camera handler thread for every preview frame. */
  void offerPreview(byte[] frame, int payloadOffset, int srcW, int srcH) {
    if (!enabled || frame == null || srcW <= 0 || srcH <= 0) return;
    if (payloadOffset + srcW * srcH * 3 / 2 > frame.length) return;
    byte[] small = downscale(frame, payloadOffset, srcW, srcH);
    Pending write = null;
    synchronized (this) {
      if (pending != null) {
        pending.frames.add(small);
        if (pending.frames.size() >= PRE + POST) {
          write = liveEnabled ? pending : null;
          if (!liveEnabled) Log.i(TAG, "camera-live skip guest_toggle=off");
          pending = null;
        }
      } else {
        ring.addLast(small);
        if (ring.size() > PRE) ring.removeFirst();
      }
    }
    if (write != null) writeJob(write);
  }

  /** Called when a Camera2 JPEG still arrives; never blocks the capture path. */
  void captureStill(byte[] jpeg, long captureTimeMillis, String captureId) {
    if (!enabled || jpeg == null || jpeg.length == 0) return;
    String suffix = captureId != null && captureId.length() > 8
        ? captureId.substring(captureId.length() - 8) : "still";
    synchronized (this) {
      if (pending != null) return; // previous clip still gathering post-roll frames
      if (ring.size() < 6) return;
      final Pending next = new Pending(jpeg, captureTimeMillis, suffix, new ArrayList<>(ring));
      pending = next;
      final boolean recordAudio = liveEnabled;
      new Thread(() -> {
        try {
          next.pcm = recordAudio ? recordPcm(1200) : null;
        } finally {
          next.audioDone.countDown();
        }
      }, "live-photo-audio").start();
    }
    Log.i(TAG, "camera-live trigger suffix=" + suffix + " pre=" + ring.size());
  }

  private static byte[] downscale(byte[] src, int yOffset, int srcW, int srcH) {
    byte[] dst = new byte[FRAME_BYTES];
    int dstY = OUT_W * OUT_H;
    int srcUV = yOffset + srcW * srcH;
    for (int dy = 0; dy < OUT_H; dy++) {
      int sy = dy * srcH / OUT_H;
      int row = yOffset + sy * srcW, out = dy * OUT_W;
      for (int dx = 0; dx < OUT_W; dx++)
        dst[out + dx] = src[row + dx * srcW / OUT_W];
    }
    int cw = OUT_W / 2, ch = OUT_H / 2;
    for (int dy = 0; dy < ch; dy++) {
      int sy = dy * (srcH / 2) / ch;
      int row = srcUV + sy * srcW, out = dstY + dy * OUT_W;
      for (int dx = 0; dx < cw; dx++) {
        int sx = dx * (srcW / 2) / cw;
        dst[out + dx * 2] = src[row + sx * 2];
        dst[out + dx * 2 + 1] = src[row + sx * 2 + 1];
      }
    }
    return dst;
  }

  private byte[] recordPcm(int millis) {
    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "camera-live audio skipped permission=denied");
      return null;
    }
    final int rate = 48000;
    int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT);
    if (min <= 0) return null;
    AudioRecord rec = null;
    try {
      rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
          AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
          Math.max(min * 2, 48000));
      if (rec.getState() != AudioRecord.STATE_INITIALIZED) return null;
      rec.startRecording();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[3840];
      long end = android.os.SystemClock.elapsedRealtime() + millis;
      while (android.os.SystemClock.elapsedRealtime() < end) {
        int n = rec.read(buf, 0, buf.length);
        if (n > 0) out.write(buf, 0, n);
        else if (n < 0) break;
      }
      byte[] pcm = out.toByteArray();
      Log.i(TAG, "camera-live audio pcm=" + pcm.length + " ms=" + millis);
      return pcm.length > 0 ? pcm : null;
    } catch (RuntimeException e) {
      Log.w(TAG, "camera-live audio error=" + e);
      return null;
    } finally {
      if (rec != null) {
        try { rec.stop(); } catch (RuntimeException ignored) {}
        rec.release();
      }
    }
  }

  private void writeJob(final Pending job) {
    Thread t = new Thread(() -> {
      long start = android.os.SystemClock.elapsedRealtime();
      if (!inbox.isDirectory() && !inbox.mkdirs()) {
        Log.w(TAG, "camera-live mkdir failed path=" + inbox);
        return;
      }
      String base = "Live_" + job.captureTimeMillis + "_" + job.suffix;
      File rawTmp = new File(inbox, "." + base + ".raw.tmp");
      File rawDst = new File(inbox, base + ".raw");
      File jpgTmp = new File(inbox, "." + base + ".jpg.tmp");
      File jpgDst = new File(inbox, base + ".jpg");
      File pcmTmp = new File(inbox, "." + base + ".pcm.tmp");
      File pcmDst = new File(inbox, base + ".pcm");
      try {
        try { job.audioDone.await(2200, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        try (FileOutputStream out = new FileOutputStream(rawTmp)) {
          ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
          int pre = Math.max(0, job.frames.size() - POST);
          header.putInt(MAGIC).putInt(OUT_W).putInt(OUT_H).putInt(FPS)
              .putInt(job.frames.size()).putInt(pre);
          out.write(header.array());
          for (byte[] f : job.frames) out.write(f);
        }
        try (FileOutputStream out = new FileOutputStream(jpgTmp)) { out.write(job.jpeg); }
        byte[] pcm = job.pcm;
        if (pcm != null && pcm.length > 0) {
          try (FileOutputStream out = new FileOutputStream(pcmTmp)) { out.write(pcm); }
        }
        if (!rawTmp.renameTo(rawDst)) throw new IOException("rename raw failed");
        if (!jpgTmp.renameTo(jpgDst)) { rawDst.delete(); throw new IOException("rename jpg failed"); }
        if (pcm != null && pcm.length > 0 && !pcmTmp.renameTo(pcmDst)) pcmDst.delete();
        Log.i(TAG, "camera-live exported suffix=" + job.suffix + " frames=" + job.frames.size()
            + " jpeg=" + job.jpeg.length + " raw=" + (24L + job.frames.size() * FRAME_BYTES)
            + " pcm=" + (pcm == null ? 0 : pcm.length)
            + " elapsed_ms=" + (android.os.SystemClock.elapsedRealtime() - start));
      } catch (IOException e) {
        rawTmp.delete(); jpgTmp.delete(); rawDst.delete(); jpgDst.delete();
        pcmTmp.delete(); pcmDst.delete();
        Log.w(TAG, "camera-live export failed suffix=" + job.suffix + " error=" + e);
      }
    }, "live-photo-writer");
    t.start();
  }
}
