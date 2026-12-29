// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Compatibility recorder for D93's Guest Camera, whose provider exposes StillImage +
 * PrimaryScaler only (no native Movie Output). Keeps a bounded 1.5 s preview ring and a
 * continuous 1.5 s audio ring while the Camera session is active, then snapshots exactly
 * PRE + POST real preview frames and a matching real microphone PCM window around the
 * shutter. idroid-photoimportd encodes the clip and creates one Live Photo asset.
 */
final class LivePhotoCompat {
  private static final String TAG = "iDroidCamera";
  static final int OUT_W = 480, OUT_H = 360, FPS = 24;
  static final int PRE = 36, POST = 36;            // 1.5 s before + 1.5 s after shutter @ 24 fps
  static final int MIN_PRE = 12;                   // fall back to a still if preview just started
  static final int WINDOW_MS = 1500;
  private static final int FRAME_BYTES = OUT_W * OUT_H * 3 / 2;
  private static final int MAGIC = 0x4556494c; // 'LIVE'
  private static final int AUDIO_RATE = 48000;
  private static final int AUDIO_CHUNK = 3840;     // 40 ms mono PCM16
  private static final int AUDIO_RING_MAX = 120;   // 4.8 s

  private final Context context;
  private final File inbox;
  private final boolean enabled;
  private final ArrayDeque<byte[]> ring = new ArrayDeque<>();
  private final ArrayDeque<AudioChunk> audioRing = new ArrayDeque<>();
  private Pending pending;
  private final ArrayDeque<Burst> bursts = new ArrayDeque<>();
  private volatile boolean liveEnabled = false;
  private volatile boolean cameraActive = false;
  private volatile boolean audioRunning = false;
  private volatile int audioGeneration = 0;
  private volatile int cameraGeneration = 0;
  private AudioRecord activeRecord;
  private Thread audioThread;

  private static final class AudioChunk {
    final long endMs;
    final byte[] data;
    AudioChunk(long endMs, byte[] data) { this.endMs = endMs; this.data = data; }
  }

  private static final class Burst {
    final List<byte[]> frames;
    final int generation;
    volatile long shutterElapsedMs;
    volatile boolean audioStarted;
    final CountDownLatch audioDone = new CountDownLatch(1);
    volatile byte[] pcm;
    Burst(List<byte[]> frames, long shutterElapsedMs, int generation) {
      this.frames = frames;
      this.shutterElapsedMs = shutterElapsedMs;
      this.generation = generation;
    }
  }

  private static final class Pending {
    final byte[] jpeg;
    final int generation;
    final Burst burst;
    final long captureTimeMillis;
    final String suffix;
    final List<byte[]> frames;
    final int preCount;
    final long shutterElapsedMs;
    final int exifOrientation;
    final String model;
    final String productType;
    final Handler fallbackHandler;
    final Runnable fallback;
    Pending(byte[] jpeg, long captureTimeMillis, String suffix, Burst burst,
            int exifOrientation, String model, String productType,
            Handler fallbackHandler, Runnable fallback) {
      this.jpeg = jpeg;
      this.generation = burst.generation;
      this.burst = burst;
      this.captureTimeMillis = captureTimeMillis;
      this.suffix = suffix;
      this.frames = new ArrayList<>(burst.frames);
      this.preCount = burst.frames.size();
      this.shutterElapsedMs = burst.shutterElapsedMs;
      this.exifOrientation = exifOrientation;
      this.model = model;
      this.productType = productType;
      this.fallbackHandler = fallbackHandler;
      this.fallback = fallback;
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

  /** True while the Guest Camera UI toggle is ON (default ON when Camera opens). */
  void setLiveEnabled(boolean on) {
    synchronized (this) {
      if (liveEnabled == on) return;
      liveEnabled = on;
      if (!on) resetBuffer("toggle off");
    }
    Log.i(TAG, "camera-live state enabled=" + on + " camera_active=" + cameraActive
        + " supported=" + enabled);
    if (enabled) {
      if (on && cameraActive) startAudio();
      else if (!on) stopAudio();
    }
  }

  /** Camera preview session lifecycle: microphone ring is held only while the camera is open. */
  void setCameraActive(boolean active) {
    synchronized (this) {
      if (cameraActive == active) return;
      cameraActive = active;
      resetBuffer(active ? "camera start" : "camera stop");
    }
    Log.i(TAG, "camera-live session active=" + active + " generation=" + cameraGeneration
        + " live_enabled=" + liveEnabled + " audio_running=" + audioRunning);
    if (!enabled) return;
    if (active && liveEnabled) startAudio();
    else if (!active) stopAudio();
  }

  /** Drop buffered pre-roll frames when the lens/zoom or session changes. */
  synchronized void resetBuffer(String reason) {
    cameraGeneration++;
    ring.clear();
    bursts.clear();
    if (pending != null) {
      fallBack(pending);
      pending = null;
    }
    Log.i(TAG, "camera-live buffer reset reason=" + reason + " pending=" + (pending != null)
        + " generation=" + cameraGeneration);
  }

  private static void fallBack(Pending shot) {
    shot.fallbackHandler.post(shot.fallback);
  }

  int bufferGeneration() { return cameraGeneration; }

  private synchronized void expire(Pending shot) {
    if (pending != shot) return;
    pending = null;
    fallBack(shot);
  }

  /** Called on the Camera handler thread for every preview frame. */
  void offerPreview(byte[] frame, int payloadOffset, int srcW, int srcH) {
    if (!enabled || !liveEnabled || !cameraActive || frame == null || payloadOffset < 0
        || srcW <= 0 || srcH <= 0 || (srcW & 1) != 0 || (srcH & 1) != 0
        || (long) payloadOffset + (long) srcW * srcH * 3 / 2 > frame.length) return;
    int generation = cameraGeneration;
    byte[] small = downscale(frame, payloadOffset, srcW, srcH);
    Pending write = null;
    synchronized (this) {
      if (!liveEnabled || !cameraActive || generation != cameraGeneration) return;
      if (pending != null) {
        if (pending.generation == cameraGeneration) {
          pending.frames.add(small);
          if (pending.frames.size() >= pending.preCount + POST) {
            write = pending;
            pending = null;
            ring.clear();
          }
        } else {
          Log.i(TAG, "camera-live drop stale pending gen=" + pending.generation
              + " now=" + cameraGeneration);
          fallBack(pending);
          pending = null;
        }
      } else {
        ring.addLast(small);
        while (ring.size() > PRE) ring.removeFirst();
      }
    }
    if (write != null) writeJob(write);
  }

  /** Snapshot the pre-roll frame ring at the shutter request, before JPEG encode. */
  synchronized void noteShutter(long requestElapsedMs) {
    if (!enabled || !liveEnabled || !cameraActive) return;
    Burst burst = new Burst(new ArrayList<>(ring), requestElapsedMs, cameraGeneration);
    ring.clear();
    bursts.addLast(burst);
    while (bursts.size() > 4) {
      Burst dropped = bursts.removeFirst();
      dropped.audioDone.countDown();
    }
    Log.i(TAG, "camera-live shutter-request frames=" + burst.frames.size()
        + " audio_ring=" + audioRunning + " generation=" + burst.generation);
  }

  /** Refine the shutter timeline with Camera2 onCaptureStarted / SENSOR_TIMESTAMP. */
  synchronized void markShutterStarted(long shutterElapsedMs) {
    Burst burst = bursts.peekFirst();
    if (burst == null || burst.audioStarted) return;
    burst.shutterElapsedMs = shutterElapsedMs;
    startBurstAudio(burst);
  }

  synchronized void cancelShutter() {
    Burst burst = bursts.pollFirst();
    if (burst != null) {
      burst.audioDone.countDown();
      Log.i(TAG, "camera-live shutter cancelled frames=" + burst.frames.size());
    }
  }

  private void startBurstAudio(final Burst burst) {
    if (burst.audioStarted) return;
    burst.audioStarted = true;
    final boolean audioReady = audioRunning;
    new Thread(() -> {
      try {
        if (!audioReady) return;
        long target = burst.shutterElapsedMs + WINDOW_MS + 120L;
        long wait = target - SystemClock.elapsedRealtime();
        if (wait > 0) {
          try { Thread.sleep(wait); } catch (InterruptedException ignored) {}
        }
        synchronized (LivePhotoCompat.this) {
          if (burst.generation == cameraGeneration)
            burst.pcm = collectAudio(burst.shutterElapsedMs - WINDOW_MS,
                burst.shutterElapsedMs + WINDOW_MS);
        }
      } finally {
        burst.audioDone.countDown();
      }
    }, "live-photo-audio").start();
  }

  /**
   * Called when a Camera2 JPEG still arrives; never blocks the capture path.
   * Returns true only when a Live pair will be produced for this shutter, so the caller
   * can defer the standalone HEIC fallback until it is actually needed.
   */
  boolean captureStill(byte[] jpeg, long captureTimeMillis, String captureId,
                       int exifOrientation, int expectedGeneration,
                       Handler fallbackHandler, Runnable fallback) {
    if (!enabled || jpeg == null || jpeg.length == 0) return false;
    if (!liveEnabled) {
      Log.i(TAG, "camera-live skip guest_toggle=off suffix=" + suffixOf(captureId));
      return false;
    }
    String suffix = suffixOf(captureId);
    Pending next;
    synchronized (this) {
      if (!liveEnabled || !cameraActive || expectedGeneration != cameraGeneration) return false;
      if (pending != null) {
        bursts.pollFirst();
        Log.i(TAG, "camera-live skip pending suffix=" + suffix);
        return false;
      }
      Burst burst = bursts.peekFirst();
      if (burst == null || burst.frames.size() < MIN_PRE) {
        Log.i(TAG, "camera-live skip pre=" + (burst == null ? 0 : burst.frames.size())
            + " suffix=" + suffix);
        if (burst != null) bursts.pollFirst();
        return false;
      }
      bursts.pollFirst();
      if (!burst.audioStarted) startBurstAudio(burst);
      Device guest = Device.current(context);
      next = new Pending(jpeg, captureTimeMillis, suffix, burst,
          exifOrientation, VirtualCameraMetadata.model(guest),
          VirtualCameraMetadata.productType(guest), fallbackHandler, fallback);
      pending = next;
    }
    fallbackHandler.postDelayed(() -> expire(next), 3500L);
    Log.i(TAG, "camera-live trigger suffix=" + suffix + " pre=" + next.preCount
        + " window_ms=" + (2 * WINDOW_MS) + " audio_ring=" + audioRunning
        + " orientation=" + exifOrientation + " shutter_ms=" + next.burst.shutterElapsedMs);
    return true;
  }

  private static String suffixOf(String captureId) {
    return captureId != null && captureId.length() > 8
        ? captureId.substring(captureId.length() - 8) : "still";
  }

  private synchronized void startAudio() {
    if (!enabled || !cameraActive || !liveEnabled || audioRunning) return;
    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "camera-live audio skipped permission=denied");
      return;
    }
    final int gen = ++audioGeneration;
    audioRunning = true;
    Log.i(TAG, "camera-live audio start gen=" + gen);
    audioThread = new Thread(() -> audioLoop(gen), "live-photo-audio-ring");
    audioThread.start();
  }

  private void stopAudio() {
    Thread t;
    AudioRecord rec;
    synchronized (this) {
      if (!audioRunning && activeRecord == null && audioThread == null) return;
      audioGeneration++;
      audioRunning = false;
      t = audioThread;
      rec = activeRecord;
      audioThread = null;
      audioRing.clear();
      Log.i(TAG, "camera-live audio stop gen=" + audioGeneration);
    }
    if (rec != null) {
      try { rec.stop(); } catch (RuntimeException ignored) {}
    }
    if (t != null) t.interrupt();
  }

  private void audioLoop(int gen) {
    int min = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT);
    if (min <= 0) {
      synchronized (this) { if (audioGeneration == gen) audioRunning = false; }
      return;
    }
    AudioRecord rec = null;
    try {
      rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, AUDIO_RATE,
          AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
          Math.max(min * 2, AUDIO_RATE));
      if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
        Log.w(TAG, "camera-live audio init failed");
        return;
      }
      synchronized (this) {
        if (!audioRunning || audioGeneration != gen) return;
        activeRecord = rec;
      }
      rec.startRecording();
      byte[] buf = new byte[AUDIO_CHUNK];
      while (audioRunning && audioGeneration == gen) {
        int n = rec.read(buf, 0, buf.length);
        if (n < 0) break;
        if (n == 0) continue;
        byte[] copy = Arrays.copyOf(buf, n);
        synchronized (this) {
          audioRing.addLast(new AudioChunk(SystemClock.elapsedRealtime(), copy));
          while (audioRing.size() > AUDIO_RING_MAX) audioRing.removeFirst();
        }
      }
    } catch (RuntimeException e) {
      Log.w(TAG, "camera-live audio error=" + e);
    } finally {
      if (rec != null) {
        try { rec.stop(); } catch (RuntimeException ignored) {}
        rec.release();
      }
      synchronized (this) {
        if (activeRecord == rec) activeRecord = null;
        if (audioGeneration == gen) audioRunning = false;
      }
    }
  }

  private synchronized byte[] collectAudio(long startMs, long endMs) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (AudioChunk c : audioRing) {
      if (c.endMs >= startMs && c.endMs <= endMs + AUDIO_CHUNK / 2) out.write(c.data, 0, c.data.length);
    }
    byte[] pcm = out.toByteArray();
    Log.i(TAG, "camera-live audio window_ms=" + (endMs - startMs) + " pcm=" + pcm.length
        + " chunks=" + audioRing.size());
    return pcm.length > 0 ? pcm : null;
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

  private void writeJob(final Pending job) {
    Thread t = new Thread(() -> {
      long start = SystemClock.elapsedRealtime();
      if (!inbox.isDirectory() && !inbox.mkdirs() && !inbox.isDirectory()) {
        Log.w(TAG, "camera-live mkdir failed path=" + inbox);
        fallBack(job);
        return;
      }
      String base = "Live_" + job.captureTimeMillis + "_" + job.suffix;
      File rawTmp = new File(inbox, "." + base + ".raw.tmp");
      File rawDst = new File(inbox, base + ".raw");
      File jpgTmp = new File(inbox, "." + base + ".jpg.tmp");
      File jpgDst = new File(inbox, base + ".jpg");
      File pcmTmp = new File(inbox, "." + base + ".pcm.tmp");
      File pcmDst = new File(inbox, base + ".pcm");
      File metaTmp = new File(inbox, "." + base + ".meta.tmp");
      File metaDst = new File(inbox, base + ".meta");
      try {
        try { job.burst.audioDone.await(2400, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        try (FileOutputStream out = new FileOutputStream(rawTmp)) {
          // Header v2 (28 bytes): legacy 24-byte header + EXIF orientation of the paired JPEG.
          ByteBuffer header = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
          int pre = Math.min(job.preCount, job.frames.size());
          header.putInt(MAGIC).putInt(OUT_W).putInt(OUT_H).putInt(FPS)
              .putInt(job.frames.size()).putInt(pre).putInt(job.exifOrientation);
          out.write(header.array());
          for (byte[] f : job.frames) out.write(f);
        }
        try (FileOutputStream out = new FileOutputStream(jpgTmp)) { out.write(job.jpeg); }
        try (FileOutputStream out = new FileOutputStream(metaTmp)) {
          String meta = "make=Apple\nmodel=" + job.model + "\nproductType=" + job.productType
              + "\nsoftware=" + VirtualCameraMetadata.software(Device.current(context))
              + "\norientation=" + job.exifOrientation + "\n";
          out.write(meta.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] pcm = job.burst.pcm;
        if (pcm != null && pcm.length > 0) {
          try (FileOutputStream out = new FileOutputStream(pcmTmp)) { out.write(pcm); }
        }
        if (!jpgTmp.renameTo(jpgDst)) throw new IOException("rename jpg failed");
        if (!metaTmp.renameTo(metaDst)) throw new IOException("rename meta failed");
        if (pcm != null && pcm.length > 0 && !pcmTmp.renameTo(pcmDst))
          throw new IOException("rename pcm failed");
        // The importer uses the raw clip as the ready marker. Publish it last.
        if (!rawTmp.renameTo(rawDst)) throw new IOException("rename raw failed");
        Log.i(TAG, "camera-live exported suffix=" + job.suffix + " frames=" + job.frames.size()
            + " pre=" + job.preCount + " jpeg=" + job.jpeg.length
            + " raw=" + (28L + job.frames.size() * FRAME_BYTES)
            + " pcm=" + (pcm == null ? 0 : pcm.length)
            + " elapsed_ms=" + (SystemClock.elapsedRealtime() - start));
      } catch (IOException e) {
        rawTmp.delete(); jpgTmp.delete(); rawDst.delete(); jpgDst.delete();
        metaTmp.delete(); metaDst.delete(); pcmTmp.delete(); pcmDst.delete();
        Log.w(TAG, "camera-live export failed suffix=" + job.suffix + " error=" + e);
        fallBack(job);
      }
    }, "live-photo-writer");
    t.start();
  }
}
