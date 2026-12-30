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
 * Compatibility recorder for the Guest Camera, whose provider exposes StillImage +
 * PrimaryScaler only (no native Movie Output). Keeps a bounded 1.5 s preview ring and a
 * continuous 1.5 s audio ring while the Camera session is active, then snapshots exactly
 * real preview and microphone samples from the same window around the
 * shutter. idroid-photoimportd encodes the clip and creates one Live Photo asset.
 */
final class LivePhotoCompat {
  private static final String TAG = "iDroidCamera";
  static final int OUT_W = 480, OUT_H = 360;
  private static final int MAX_HISTORY_FRAMES = 96;
  private static final int MIN_PRE = 10;
  static final int WINDOW_MS = 1500;
  private static final int FRAME_BYTES = OUT_W * OUT_H * 3 / 2;
  private static final int MAGIC = 0x4556494c; // 'LIVE'
  private static final int AUDIO_RATE = 48000;
  private static final int AUDIO_CHUNK = 3840;     // 40 ms mono PCM16
  private static final int AUDIO_RING_MAX = 120;   // 4.8 s

  private final Context context;
  private final File inbox;
  private final Device guest;
  private final boolean enabled;
  private final ArrayDeque<PreviewFrame> ring = new ArrayDeque<>();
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

  private static final class PreviewFrame {
    final long elapsedMs;
    final byte[] data;
    PreviewFrame(long elapsedMs, byte[] data) {
      this.elapsedMs = elapsedMs;
      this.data = data;
    }
  }

  private static final class Burst {
    final int generation;
    volatile long shutterElapsedMs;
    volatile boolean audioStarted;
    final CountDownLatch audioDone = new CountDownLatch(1);
    volatile byte[] pcm;
    Burst(long shutterElapsedMs, int generation) {
      this.shutterElapsedMs = shutterElapsedMs;
      this.generation = generation;
    }
  }

  private static final class Pending {
    final byte[] jpeg;
    final int generation;
    final Burst burst;
    final String suffix;
    final File shot;
    final long captureTimeMillis;
    final List<PreviewFrame> frames;
    final int preCount;
    final long shutterElapsedMs;
    final int exifOrientation;
    final String model;
    final String productType;
    final Handler fallbackHandler;
    final Runnable fallback;
    Pending(byte[] jpeg, String suffix, File shot, long captureTimeMillis, Burst burst,
            List<PreviewFrame> frames, int preCount, int exifOrientation, String model, String productType,
            Handler fallbackHandler, Runnable fallback) {
      this.jpeg = jpeg;
      this.generation = burst.generation;
      this.burst = burst;
      this.suffix = suffix;
      this.shot = shot;
      this.captureTimeMillis = captureTimeMillis;
      this.frames = frames;
      this.preCount = preCount;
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
    guest = Device.current(context);
    inbox = new File(guest.home(context), "root/private/var/mobile/Media/iDroidPhotoInbox");
    enabled = guest == Device.IOS18 || guest == Device.IPHONE16PRO;
  }

  boolean isEnabled() { return enabled; }

  /** The recorder arms only while the Guest requests explicit Live ON. */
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
    long elapsedMs = SystemClock.elapsedRealtime();
    PreviewFrame sample = new PreviewFrame(elapsedMs, downscale(frame, payloadOffset, srcW, srcH));
    Pending write = null;
    synchronized (this) {
      if (!liveEnabled || !cameraActive || generation != cameraGeneration) return;
      ring.addLast(sample);
      while (ring.size() > MAX_HISTORY_FRAMES || ring.peekFirst().elapsedMs < elapsedMs - 2 * WINDOW_MS)
        ring.removeFirst();
      if (pending != null) {
        long endMs = pending.shutterElapsedMs + WINDOW_MS;
        if (elapsedMs <= endMs && pending.frames.size() < MAX_HISTORY_FRAMES) {
          pending.frames.add(sample);
        } else {
          write = pending;
          pending = null;
        }
      }
    }
    if (write != null) writeJob(write);
  }

  /** Start tracking a shutter, then align it to the actual Camera2 exposure. */
  synchronized void noteShutter(long requestElapsedMs) {
    if (!enabled || !liveEnabled || !cameraActive) return;
    Burst burst = new Burst(requestElapsedMs, cameraGeneration);
    bursts.addLast(burst);
    while (bursts.size() > 4) bursts.removeFirst().audioDone.countDown();
    Log.i(TAG, "camera-live shutter-request frames=" + ring.size()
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
      Log.i(TAG, "camera-live shutter cancelled");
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

  boolean usesOwnedSave() { return guest == Device.IOS18; }

  // Publish the recovery JPEG before handing this frame to Guest. A missing
  // file leaves ownership with the native Camera save path.
  File stageStill(String captureId, byte[] jpeg, long captureTimeMillis,
                  int originalOrientation, int orientation) {
    if (!usesOwnedSave() || !liveEnabled || !cameraActive) return null;
    File shot = new File(new File(inbox, ".shots"), captureId);
    if (!shot.mkdirs()) return null;
    File temporary = new File(shot, ".still.tmp");
    try {
      try (FileOutputStream out = new FileOutputStream(new File(shot, "date"))) {
        out.write(Long.toString(captureTimeMillis).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
      }
      byte[] backup = originalOrientation == orientation ? jpeg
          : CameraGallery.withExifOrientation(context, jpeg, orientation);
      try (FileOutputStream out = new FileOutputStream(temporary)) {
        out.write(backup);
        out.getFD().sync();
      }
      if (!temporary.renameTo(new File(shot, "still.jpg"))) throw new IOException("stage rename failed");
      return shot;
    } catch (IOException e) {
      temporary.delete();
      Log.w(TAG, "camera-live could not stage recovery JPEG", e);
      return null;
    }
  }

  static void finishAsStill(File shot) {
    try {
      if (shot != null) new File(shot, "static").createNewFile();
    } catch (IOException e) {
      Log.w(TAG, "camera-live static signal failed; daemon will use the recovery JPEG after timeout", e);
    }
  }

  /**
   * Called when a Camera2 JPEG still arrives; never blocks the capture path.
   * Returns true only when a Live pair will be produced for this shutter, so the caller
   * can defer the standalone HEIC fallback until it is actually needed.
   */
  boolean captureStill(byte[] jpeg, long captureTimeMillis, String captureId, File shot,
                       int exifOrientation, int expectedGeneration,
                       Handler fallbackHandler, Runnable fallback) {
    if (!enabled || (usesOwnedSave() && shot == null) || jpeg == null || jpeg.length == 0) return false;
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
      Burst burst = bursts.pollFirst();
      if (burst == null || burst.generation != cameraGeneration) return false;
      long start = burst.shutterElapsedMs - WINDOW_MS;
      long end = burst.shutterElapsedMs + WINDOW_MS;
      List<PreviewFrame> frames = new ArrayList<>();
      int preCount = 0;
      for (PreviewFrame frame : ring) {
        if (frame.elapsedMs < start || frame.elapsedMs > end) continue;
        frames.add(frame);
        if (frame.elapsedMs < burst.shutterElapsedMs) ++preCount;
      }
      if (preCount < MIN_PRE || frames.get(0).elapsedMs > start + 250) {
        Log.i(TAG, "camera-live insufficient pre-roll frames=" + preCount + " suffix=" + suffix);
        return false;
      }
      if (!burst.audioStarted) startBurstAudio(burst);
      next = new Pending(jpeg, suffix, shot, captureTimeMillis, burst, frames, preCount,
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

  // Select equally timed, distinct input frames on each side of the shutter.
  // Exposure can slow the preview after the shutter, so an overall mean FPS
  // would otherwise place the key photo late relative to the recorded audio.
  private static void selectHalf(List<PreviewFrame> input, int begin, int end,
                                 int count, long start, List<PreviewFrame> output) {
    int index = begin;
    for (int i = 0; i < count; ++i) {
      long wanted = start + (long) i * WINDOW_MS / count;
      int limit = end - (count - i);
      while (index < limit &&
          Math.abs(input.get(index + 1).elapsedMs - wanted) <=
          Math.abs(input.get(index).elapsedMs - wanted)) ++index;
      output.add(input.get(index++));
    }
  }

  private void writeJob(final Pending job) {
    long first = job.frames.get(0).elapsedMs;
    long last = job.frames.get(job.frames.size() - 1).elapsedMs;
    int perSide = Math.min(45, Math.min(job.preCount, job.frames.size() - job.preCount));
    perSide -= perSide % 3; // an integral FPS represents exactly 1.5 seconds
    if (last < job.shutterElapsedMs + WINDOW_MS - 250 || perSide < 12) {
      fallBack(job);
      return;
    }
    int fps = perSide * 2 / 3;
    final int pre = perSide;
    List<PreviewFrame> frames = new ArrayList<>(2 * pre);
    selectHalf(job.frames, 0, job.preCount, pre, job.shutterElapsedMs - WINDOW_MS, frames);
    selectHalf(job.frames, job.preCount, job.frames.size(), pre, job.shutterElapsedMs, frames);
    Thread t = new Thread(() -> {
      long start = SystemClock.elapsedRealtime();
      File directory = job.shot != null ? job.shot : inbox;
      if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
        Log.w(TAG, "camera-live could not open inbox");
        fallBack(job);
        return;
      }
      String base = job.shot != null ? "clip" : "Live_" + job.captureTimeMillis + "_" + job.suffix;
      File rawTmp = new File(directory, "." + base + ".raw.tmp");
      File rawDst = new File(directory, base + ".raw");
      File pcmTmp = new File(directory, "." + base + ".pcm.tmp");
      File pcmDst = new File(directory, base + ".pcm");
      File metaTmp = new File(directory, "." + base + ".meta.tmp");
      File metaDst = new File(directory, base + ".meta");
      File jpgTmp = new File(directory, "." + base + ".jpg.tmp");
      File jpgDst = new File(directory, base + ".jpg");
      try {
        try { job.burst.audioDone.await(2400, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        try (FileOutputStream out = new FileOutputStream(rawTmp)) {
          // Header v2 (28 bytes): legacy 24-byte header + EXIF orientation of the paired JPEG.
          ByteBuffer header = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
          header.putInt(MAGIC).putInt(OUT_W).putInt(OUT_H).putInt(fps)
              .putInt(frames.size()).putInt(pre).putInt(job.exifOrientation);
          out.write(header.array());
          for (PreviewFrame f : frames) out.write(f.data);
        }
        try (FileOutputStream out = new FileOutputStream(metaTmp)) {
          String meta = "make=Apple\nmodel=" + job.model + "\nproductType=" + job.productType
              + "\nsoftware=" + VirtualCameraMetadata.software(guest)
              + "\norientation=" + job.exifOrientation + "\n";
          out.write(meta.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] pcm = job.burst.pcm;
        if (pcm != null && pcm.length > 0) {
          try (FileOutputStream out = new FileOutputStream(pcmTmp)) { out.write(pcm); }
        }
        if (job.shot == null) {
          try (FileOutputStream out = new FileOutputStream(jpgTmp)) { out.write(job.jpeg); }
          if (!jpgTmp.renameTo(jpgDst)) throw new IOException("rename jpg failed");
        }
        if (!metaTmp.renameTo(metaDst)) throw new IOException("rename meta failed");
        if (pcm != null && pcm.length > 0 && !pcmTmp.renameTo(pcmDst))
          throw new IOException("rename pcm failed");
        // The importer uses the raw clip as the ready marker. Publish it last.
        if (!rawTmp.renameTo(rawDst)) throw new IOException("rename raw failed");
        Log.i(TAG, "camera-live exported suffix=" + job.suffix + " frames=" + frames.size()
            + " pre=" + pre + " fps=" + fps + " span_ms=" + (last - first)
            + " jpeg=" + job.jpeg.length
            + " raw=" + (28L + frames.size() * FRAME_BYTES)
            + " pcm=" + (pcm == null ? 0 : pcm.length)
            + " elapsed_ms=" + (SystemClock.elapsedRealtime() - start));
      } catch (IOException e) {
        rawTmp.delete();
        jpgTmp.delete();
        jpgDst.delete();
        metaTmp.delete(); metaDst.delete(); pcmTmp.delete(); pcmDst.delete();
        Log.w(TAG, "camera-live export failed suffix=" + job.suffix + " error=" + e);
        fallBack(job);
      }
    }, "live-photo-writer");
    t.start();
  }
}
