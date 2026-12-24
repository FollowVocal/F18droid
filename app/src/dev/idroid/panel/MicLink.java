// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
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
 * Android microphone capture bridge for the single iOS 18 target, ported from upstream tiann/iDroid
 * MicLink (upstream/main b0020f9358e0116c90ffadd4305cf24b28d32db3).
 *
 * The guest CoreAudio HAL (guest/audio/idroid_audio.c, DigitalMic) writes one byte to mic-demand.fifo
 * for each input IO cycle and reads stereo PCM16 frames from mic-pcm.fifo. This class owns both FIFOs
 * in the device home directory (files/ios18, beside the guest root) and records only while the guest
 * actually demands input and the panel is focused.
 *
 * AudioRecord: 48 kHz, mono PCM16, VOICE_RECOGNITION; each mono sample is duplicated to stereo L/R
 * (4 bytes/frame) because the guest DigitalMic is a stereo 48 kHz PCM16 device. The upstream 10 ms
 * lead silence and 48-frame fade-in avoid an underrun while the microphone warms up. The capture
 * loop is demand driven: when demand stops for 200 ms AudioRecord is released, so the microphone is
 * not held open while Camera.app is not recording.
 */
final class MicLink {
    private static final String TAG = "MicLink";
    private static final String KEY = "guestMicrophone";
    static final int REQUEST = 396;
    private static final String PCM = "mic-pcm.fifo";
    private static final String DEMAND = "mic-demand.fifo";
    private static final int SAMPLE_RATE = 48000;
    private static final int CHANNEL_MASK = AudioFormat.CHANNEL_IN_MONO;
    private static final int ENCODING = AudioFormat.ENCODING_PCM_16BIT;
    private static final int READ_FRAMES = 480;          // 10 ms at 48 kHz
    private static final int DEMAND_TIMEOUT_MS = 200;
    private static final int BUFFER_BYTES = 7680;       // 40 ms minimum, enough for scheduling jitter

    private final MainActivity panel;
    private volatile Thread worker;
    private final Object gate = new Object();
    private FileDescriptor wakeWriter;  // guarded by gate

    static boolean optedIn(Context c) {
        return c.getSharedPreferences("panel", 0).getBoolean(KEY, false);
    }

    static boolean enabled(Context c) {
        return optedIn(c) &&
                c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    static void toggle(Activity a, boolean on) {
        if (on && a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST);
            return;
        }
        a.getSharedPreferences("panel", 0).edit().putBoolean(KEY, on).apply();
    }

    MicLink(MainActivity panel) { this.panel = panel; }

    /** The host directory beside the guest root that holds the microphone FIFOs. */
    private static File home(Context c) {
        return Device.current(c).home(c);
    }

    // Only a cold boot prepares new input endpoints. Reconnecting never creates devices in a
    // running guest; it only checks the existing private FIFOs.
    static void prepare(Context c, File home) {
        if (!enabled(c)) {
            removePipes(home);
            return;
        }
        for (String name : new String[]{PCM, DEMAND}) {
            try {
                Os.mkfifo(new File(home, name).getPath(), 0600);
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.EEXIST) {
                    Log.w(TAG, "FIFO unavailable", e);
                    removePipes(home);
                    return;
                }
            }
        }
        if (!prepared(home)) removePipes(home);
    }

    private static void removePipes(File home) {
        for (String name : new String[]{PCM, DEMAND}) {
            String path = new File(home, name).getPath();
            try {
                StructStat st = Os.lstat(path);
                if (OsConstants.S_ISFIFO(st.st_mode) && st.st_uid == Os.getuid()) Os.remove(path);
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.ENOENT) Log.w(TAG, "Cannot remove microphone FIFO", e);
            }
        }
    }

    private static boolean privatePipe(StructStat st) {
        return OsConstants.S_ISFIFO(st.st_mode) && st.st_uid == Os.getuid() &&
                st.st_nlink == 1 && (st.st_mode & 07777) == 0600;
    }

    private static boolean prepared(File home) {
        try {
            return privatePipe(Os.lstat(new File(home, PCM).getPath())) &&
                    privatePipe(Os.lstat(new File(home, DEMAND).getPath()));
        } catch (ErrnoException e) {
            return false;
        }
    }

    /** Whether this boot has the private FIFOs the guest DigitalMic will open. */
    static boolean available(Context c) {
        if (!Device.current(c).ios()) return false;
        if (!enabled(c)) {
            removePipes(home(c));
            return false;
        }
        return prepared(home(c));
    }

    void focus(boolean focused) {
        synchronized (gate) {
            if (!focused || !enabled(panel) || !Device.current(panel).ios() || !prepared(home(panel))) {
                Thread old = worker;
                worker = null;
                if (old != null) old.interrupt();
                // interrupt cannot wake a native poll; close the write end so the read end sees POLLHUP.
                close(wakeWriter);
                wakeWriter = null;
            } else if (worker == null) {
                worker = new Thread(this::serve, "mic-link");
                worker.start();
                Log.i(TAG, "microphone bridge started (48 kHz mono PCM16 -> stereo FIFO)");
            }
        }
    }

    private static void close(FileDescriptor fd) {
        if (fd != null) try { Os.close(fd); } catch (ErrnoException ignored) {}
    }

    private FileDescriptor pipe(String name) throws Exception {
        File file = new File(home(panel), name);
        FileDescriptor fd = Os.open(file.getPath(), OsConstants.O_RDWR | OsConstants.O_CLOEXEC |
                OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
        try {
            if (!privatePipe(Os.fstat(fd)))
                throw new IOException("Expected private microphone pipe");
            return fd;
        } catch (Exception e) {
            close(fd);
            throw e;
        }
    }

    private static StructPollfd readable(FileDescriptor fd) {
        StructPollfd p = new StructPollfd();
        p.fd = fd;
        p.events = (short) OsConstants.POLLIN;
        return p;
    }

    private static int read(FileDescriptor fd, byte[] demand) throws Exception {
        try { return Os.read(fd, demand, 0, demand.length); }
        catch (ErrnoException e) {
            if (e.errno != OsConstants.EAGAIN) throw e;
            return 0;
        }
    }

    // Only a foreground window's guest read requests start the recorder; AudioRecord is released
    // when the demand stops, the app loses focus or permission is revoked.
    private synchronized void serve() {
        Thread current = Thread.currentThread();
        try {
            while (worker == current) {
                try {
                    serveDemand();
                    return;
                } catch (InterruptedException e) {
                    break;
                } catch (Exception e) {
                    if (worker != current || !available(panel)) break;
                    Log.w(TAG, "Input unavailable, waiting for fresh demand: "
                            + e.getClass().getSimpleName());
                }
                try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
            }
        } finally {
            synchronized (gate) {
                if (worker == current) worker = null;
            }
        }
    }

    // Camera.app echoes its own recording through the speaker; without AEC the microphone would
    // capture that sound too. Fall back to raw capture when the platform has no AEC.
    private static AcousticEchoCanceler echoCanceller(AudioRecord recorder) {
        if (!AcousticEchoCanceler.isAvailable()) return null;
        AcousticEchoCanceler echo = null;
        try {
            echo = AcousticEchoCanceler.create(recorder.getAudioSessionId());
            if (echo != null && echo.setEnabled(true) == AudioEffect.SUCCESS) return echo;
        } catch (RuntimeException e) {
            Log.w(TAG, "Echo canceller unavailable", e);
        }
        if (echo != null) echo.release();
        return null;
    }

    private void serveDemand() throws Exception {
        FileDescriptor demand = null, pcm = null;
        AudioRecord recorder = null;
        AcousticEchoCanceler echo = null;
        FileDescriptor[] wake;
        synchronized (gate) {
            if (worker != Thread.currentThread()) return;
            wake = Os.pipe();
            wakeWriter = wake[1];
        }
        try {
            demand = pipe(DEMAND);
            StructPollfd[] wait = {readable(demand), readable(wake[0])};
            byte[] requests = new byte[65536];
            read(demand, requests); // discard requests accumulated while in the background
            short[] samples = new short[READ_FRAMES];
            int lead = samples.length * 4;  // 10 ms stereo PCM16 lead silence
            byte[] data = new byte[lead * 2];
            int fade = 0;
            long last = 0, nextCheck = 0;
            while (worker == Thread.currentThread()) {
                if (last == 0) {
                    Os.poll(wait, -1);
                    if (worker != Thread.currentThread() || wait[1].revents != 0) return;
                    if ((wait[0].revents & OsConstants.POLLIN) == 0) throw new IOException("Mic poll failed");
                }
                long now = SystemClock.elapsedRealtime();
                if (read(demand, requests) > 0) last = now;
                if (last == 0 || now - last > DEMAND_TIMEOUT_MS) {
                    last = 0;
                    if (recorder != null) {
                        if (echo != null) {
                            echo.release();
                            echo = null;
                        }
                        recorder.release();
                        recorder = null;
                        Os.close(pcm);
                        pcm = null;
                        Log.i(TAG, "microphone idle: AudioRecord released");
                    }
                    continue;
                }
                if (recorder == null) {
                    if (!enabled(panel)) return;
                    pcm = pipe(PCM);
                    // The host may have queued frames between recordings; never carry them over.
                    read(pcm, requests);
                    fade = 0;
                    int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_MASK, ENCODING);
                    recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                            CHANNEL_MASK, ENCODING, Math.max(min, BUFFER_BYTES));
                    if (worker != Thread.currentThread() || !enabled(panel)) return;
                    nextCheck = SystemClock.elapsedRealtime() + 100;
                    recorder.startRecording();
                    if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                        throw new IOException("AudioRecord did not start");
                    echo = echoCanceller(recorder);
                    Log.i(TAG, "AudioRecord started: 48000 Hz mono PCM16 buffer=" + Math.max(min, BUFFER_BYTES));
                }
                // Do not block in read: the panel losing focus or the guest stopping recording must
                // be noticed even when the device temporarily has no samples.
                int n = recorder.read(samples, 0, samples.length, AudioRecord.READ_NON_BLOCKING);
                if (worker != Thread.currentThread()) return;
                now = SystemClock.elapsedRealtime();
                if (now >= nextCheck) {
                    if (!enabled(panel)) return;  // permission revoked while recording
                    nextCheck = now + 100;
                }
                if (n < 0) throw new IOException("AudioRecord read failed: " + n);
                if (n == 0) {
                    Thread.sleep(5);
                    continue;
                }
                // First valid samples are written behind 10 ms of silence so the guest buffer does
                // not drain before the microphone warms up. The first 48 frames fade in.
                for (int i = 0; i < n; i++) {
                    // The digital microphone passes through guest gain; reserve headroom.
                    int v = samples[i] / 8;
                    if (fade + i < 48) v = v * (fade + i) / 48;
                    int offset = lead + 4 * i;
                    data[offset] = data[offset + 2] = (byte)v;
                    data[offset + 1] = data[offset + 3] = (byte)(v >> 8);
                }
                // Serialize only the last non-blocking write with focus loss; recorder start/stop
                // must never block the UI thread.
                synchronized (gate) {
                    if (worker != Thread.currentThread()) return;
                    try {
                        int prefix = fade == 0 ? lead : 0;
                        Os.write(pcm, data, lead - prefix, prefix + n * 4);
                        fade = Math.min(48, fade + n);
                    } catch (ErrnoException e) {
                        if (e.errno != OsConstants.EAGAIN) throw e;  // FIFO full: drop this frame
                    }
                }
            }
        } finally {
            synchronized (gate) {
                close(wakeWriter);
                wakeWriter = null;
            }
            close(wake[0]);
            close(pcm);
            close(demand);
            if (echo != null) echo.release();
            if (recorder != null) recorder.release();
        }
    }
}
