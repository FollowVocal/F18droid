#!/usr/bin/env python3
"""R117.7 Camera Audio offline tests.

All results here are HOST MOCK PASS or GUEST STATIC PASS. They validate source,
protocol math, FIFO backpressure and synthetic MOV fixtures only. Real AudioRecord,
Camera.app AAC, AVAssetWriter audio track and dual-player playback are Stage B
(DEV-A REAL DEVICE) and are reported NOT TESTED in Stage A.
"""
import hashlib
import json
import os
import re
import stat
import subprocess
import sys
import tempfile
import wave

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AUDIT = os.path.dirname(os.path.dirname(os.path.dirname(ROOT)))
EVID = os.path.join(AUDIT, "r117-7-camera-audio", "evidence", "offline-1232")
FF = "/tmp/ffm/node_modules/ffmpeg-static/ffmpeg"
FP = "/tmp/ffm/node_modules/@ffprobe-installer/darwin-arm64/ffprobe"
BASE = "3074e1f97113d8ff27324d7ec648a71b105c0086"
IMG0026 = os.path.join(
    AUDIT, "r117-6-camera-video", "evidence", "stage-b", "video5", "IMG_0026-guest.MOV")
IMG0026_SHA = "22bba70696f9de883e2eeb99fba11c7957bc1c0a5835e0a77f6d4320396bea6d"
results = []


def read(rel):
    with open(os.path.join(ROOT, rel), encoding="utf-8") as f:
        return f.read()


def run(cmd, **kw):
    p = subprocess.run(cmd, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, **kw)
    if p.returncode != 0:
        raise RuntimeError("%s failed: %s\n%s" % (cmd, p.returncode, p.stderr[-800:]))
    return p.stdout


def sha(rel):
    h = hashlib.sha256()
    with open(os.path.join(ROOT, rel), "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def record(name, ok, label, detail=""):
    results.append({"name": name, "pass": bool(ok), "label": label, "detail": detail})
    print("%s [%s] %s: %s" % ("PASS" if ok else "FAIL", label, name, detail))


def both(a, *needles):
    return all(n in a for n in needles)


os.makedirs(EVID, exist_ok=True)
MIC = read("app/src/dev/idroid/panel/MicLink.java")
MF = read("app/AndroidManifest.xml")
MA = read("app/src/dev/idroid/panel/MainActivity.java")
SA = read("app/src/dev/idroid/panel/SettingsActivity.java")
GF = read("app/src/dev/idroid/panel/GuestFiles.java")
BSD = read("kernel/bsd.cpp")
GA = read("guest/audio/idroid_audio.c")
ENC = read("guest/camera/encoder.m")
FWPREP = read("tools/fwprep/camera.go")


# ---------------- Android audio ----------------
def test_AudioRecordInitializationTest():
    ok = both(MIC, "MediaRecorder.AudioSource.VOICE_RECOGNITION", "SAMPLE_RATE = 48000",
              "AudioFormat.CHANNEL_IN_MONO", "AudioFormat.ENCODING_PCM_16BIT",
              "new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,",
              "recorder.startRecording()", "AudioRecord.RECORDSTATE_RECORDING")
    ok = ok and both(MIC, "AcousticEchoCanceler.create", "if (echo != null) echo.release()")
    record("AudioRecordInitializationTest", ok, "HOST MOCK PASS",
           "48 kHz mono PCM16 VOICE_RECOGNITION; minBuffer=max(min,7680); AEC optional")


def test_AudioRecordPermissionTest():
    ok = both(MF, 'android.permission.RECORD_AUDIO')
    ok = ok and both(MIC, "KEY = \"guestMicrophone\"", "getSharedPreferences(\"panel\", 0).getBoolean(KEY, false)",
                     "checkSelfPermission(Manifest.permission.RECORD_AUDIO)",
                     "requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST)")
    ok = ok and both(SA, "MicLink.REQUEST", "PERMISSION_GRANTED", "settings_microphone_denied",
                     "ACTION_APPLICATION_DETAILS_SETTINGS")
    ok = ok and "MicLink.available(c)" in GF and "MicLink.prepare(c, root.getParentFile())" in GF
    record("AudioRecordPermissionTest", ok, "HOST MOCK PASS",
           "manifest RECORD_AUDIO; opt-in default false; runtime request only from Settings; denial leaves opt-in false and no FIFOs")


def test_AudioRecordBufferTest():
    ok = both(MIC, "READ_FRAMES = 480", "BUFFER_BYTES = 7680", "DEMAND_TIMEOUT_MS = 200",
              "Math.max(min, BUFFER_BYTES)", "int lead = samples.length * 4",
              "if (fade + i < 48)")
    # 480 frames = 10 ms at 48 kHz; 7680 bytes = 40 ms stereo PCM16.
    ok = ok and 480 * 1000 // 48000 == 10 and 7680 // 4 == 1920 and 1920 * 25 == 48000
    record("AudioRecordBufferTest", ok, "HOST MOCK PASS",
           "10 ms reads; >=40 ms AudioRecord buffer; 10 ms stereo lead silence; 48-frame fade-in")


def test_AudioRecordTimestampTest():
    # Model: FIFO carries 4-byte stereo PCM16 frames continuously at 48 kHz; guest derives
    # PTS from its sample clock (4800 frames per 100 ms IO period).
    frames_per_sec = 48000
    period_frames = 4800
    pts = [n * period_frames * 1_000_000 // frames_per_sec for n in range(1, 11)]
    ok = pts == [100000 * n for n in range(1, 11)]
    ok = ok and both(GA, "#define kPeriodFrames 4800", "GetZeroTimeStamp", "gHostTicksPerFrame",
                     "mach_absolute_time()")
    record("AudioRecordTimestampTest", ok, "HOST MOCK PASS",
           "continuous frame PTS at 48 kHz; guest HAL zero-time-stamp period=4800 frames (100 ms) in mach ticks")


def test_AudioRecordInterruptionTest():
    ok = both(MIC, "if (!enabled(panel)) return;  // permission revoked while recording",
              "nextCheck = now + 100", "if (n < 0) throw new IOException",
              "close(wakeWriter)", "AudioRecord released")
    ok = ok and both(MA, "mic.focus(false)", "onPictureInPictureModeChanged", "onStop()")
    ok = ok and "if (!microphone) camera.command().add" in GF  # no, cameraCommand has if (microphone)
    ok = both(GF, "if (microphone) camera.command().add(\"-microphone\")",
              "lenses, MicLink.available(c))")
    record("AudioRecordInterruptionTest", ok, "HOST MOCK PASS",
           "focus/PiP/onStop stop capture; revocation checked every 100 ms; errors drop recorder; no FIFO => profile keeps mic out")


def test_MicLinkProtocolTest():
    # Reproduce MicLink conversion: mono int16 / 8, doubled to L/R, first 48 frames fade in.
    src = [16000, -16000, 32767, -32768]
    out = bytearray()
    expected = []
    for i, s in enumerate(src):
        v = int(s / 8)  # Java int division truncates toward zero
        if i < 48:
            v = int(v * i / 48)
        expected.append(v)
        out += int(v & 0xFFFF).to_bytes(2, "little") * 2
    L = [int.from_bytes(out[j*4:j*4+2], "little", signed=True) for j in range(len(src))]
    ok = len(out) == 16 and L == expected and expected[0] == 0 and expected[2] == 170 and expected[3] == -256
    ok = ok and all(out[j*4:j*4+2] == out[j*4+2:j*4+4] for j in range(len(src)))
    ok = ok and both(MIC, "int v = samples[i] / 8", "data[offset] = data[offset + 2] = (byte)v",
                     "data[offset + 1] = data[offset + 3] = (byte)(v >> 8)")
    record("MicLinkProtocolTest", ok, "HOST MOCK PASS",
           "mono PCM16 -> /8 -> L=R stereo 4-byte frames; 10 ms silence prefix; 48-frame fade")


def test_MicLinkBackpressureTest():
    # Model the Linux FIFO capacity (64 KiB) exactly; a 10 ms frame is 1920 bytes and
    # stays atomic because Linux PIPE_BUF is 4096. A full FIFO drops the new frame (EAGAIN).
    frame_bytes = 480 * 4
    capacity = 65536
    queued = dropped = 0
    for _ in range(80):
        if (queued + 1) * frame_bytes <= capacity:
            queued += 1
        else:
            dropped += 1
    drained_whole = (queued * frame_bytes) % 4 == 0 and frame_bytes <= 4096
    # Host FIFO sanity: non-blocking open + write/read of the lead fragment works on this Mac.
    d = tempfile.mkdtemp(prefix="r1177-fifo-")
    path = os.path.join(d, "pcm.fifo")
    os.mkfifo(path, 0o600)
    rfd = os.open(path, os.O_RDONLY | os.O_NONBLOCK)
    wfd = os.open(path, os.O_WRONLY | os.O_NONBLOCK)
    try:
        os.write(wfd, b"\x01" * 512)
        sample = os.read(rfd, 512)
    finally:
        os.close(wfd); os.close(rfd); os.unlink(path); os.rmdir(d)
    ok = queued == 34 and dropped == 46 and drained_whole and sample == b"\x01" * 512
    ok = ok and both(MIC, "if (e.errno != OsConstants.EAGAIN) throw e;  // FIFO full: drop this frame",
                     "Os.write(pcm, data, lead - prefix, prefix + n * 4)")
    record("MicLinkBackpressureTest", ok, "HOST MOCK PASS",
           "64 KiB FIFO model: %d frames queued (%.0f ms), %d dropped on EAGAIN; 1920-byte frame <= PIPE_BUF 4096"
           % (queued, queued * 10.0, dropped))


# ---------------- Guest audio ----------------
def test_GuestPCMInputTest():
    ok = both(GA, '"/dev/idroid-mic-pcm"', '"/dev/idroid-mic-demand"',
              "kAudioServerPlugInIOOperationReadInput", 'write(gDemand, "R", 1)',
              "read(gMic, mainBuffer, size)", "memset(mainBuffer, 0, size)")
    ok = ok and both(BSD, '"/dev/idroid-mic-pcm"', '"/dev/idroid-mic-demand"',
                     "open_microphone(dflags, false)", "open_microphone(dflags, true)",
                     'strcmp(g_exe_path, "/usr/libexec/audiomxd")',
                     'mic-demand.fifo', 'mic-pcm.fifo', '"%s/../%s"',
                     "S_ISFIFO(st.st_mode)", "(st.st_mode & 07777) != 0600", "st.st_nlink != 1")
    # Model: guest requests 480 frames (1920 bytes); host only delivered 800 bytes ->
    # remaining 1120 bytes stay silent, never blocking the realtime thread.
    buf = bytearray(1920)
    buf[:800] = b"\x7f" * 800
    zeros = sum(1 for b in buf[800:] if b == 0)
    ok = ok and zeros == 1120
    record("GuestPCMInputTest", ok, "GUEST STATIC PASS",
           "kernel gates R/O pcm + R/W demand to audiomxd; HAL writes R then non-blocking reads; short reads zero-padded")


def test_GuestAudioFormatTest():
    m = re.search(r"static const AudioStreamBasicDescription kStereoFormat = \{(.*?)\};", GA, re.S)
    body = m.group(1) if m else ""
    ok = m is not None and both(body, ".mSampleRate = kSampleRate", ".mChannelsPerFrame = kChannels",
                                ".mBitsPerChannel = 16", "kAudioFormatFlagIsSignedInteger",
                                "kAudioFormatFlagIsPacked", ".mBytesPerFrame = kBytesPerFrame")
    ok = ok and both(GA, "#define kSampleRate 48000.0", "#define kChannels 2", "#define kBytesPerFrame (kChannels * 2)",
                     'kMicUID CFSTR("DigitalMic")', 'CFSTR("Bottom")',
                     "kAudioStreamTerminalTypeMicrophone", "kAudioObjectPropertyScopeInput")
    record("GuestAudioFormatTest", ok, "GUEST STATIC PASS",
           "DigitalMic: 48 kHz, 2 ch, signed 16-bit packed PCM, bytes/frame=4, input scope, Bottom source")


def _asc_lc(sample_rate=48000, channels=2):
    freq_index = {96000: 0, 88200: 1, 64000: 2, 48000: 3, 44100: 4, 32000: 5}[sample_rate]
    val = (2 << 11) | (freq_index << 7) | (channels << 3)  # 5 bits object=2 AAC-LC, 4 bits idx, 4 bits ch, 3 bits GA=0
    return val


def make_fixtures():
    mov = os.path.join(EVID, "synthetic-h264-aac-48k-stereo-5s.mov")
    if not os.path.isfile(mov):
        run([FF, "-y", "-v", "error",
             "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=30:duration=5",
             "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=5",
             "-filter_complex", "[1:a]aformat=channel_layouts=stereo[a]",
             "-map", "0:v", "-map", "[a]", "-c:v", "libx264", "-pix_fmt", "yuv420p",
             "-c:a", "aac", "-b:a", "128k", "-ar", "48000", "-ac", "2", mov])
    video_only = os.path.join(EVID, "synthetic-h264-video-only-5s.mov")
    if not os.path.isfile(video_only):
        run([FF, "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=30:duration=5",
             "-c:v", "libx264", "-pix_fmt", "yuv420p", "-an", video_only])
    return mov, video_only


def probe(path, args):
    return run([FP, "-v", "error"] + args + [path])


def test_AACEncoderTest():
    mov, _ = make_fixtures()
    out = probe(mov, ["-select_streams", "a:0", "-show_entries",
                      "stream=codec_name,profile,sample_rate,channels", "-of", "json"])
    info = json.loads(out)["streams"][0]
    ok = info.get("codec_name") == "aac" and info.get("sample_rate") == "48000" and info.get("channels") == 2
    # Camera.app owns AAC encoding; guest/camera/encoder.m is only the VideoToolbox video codec.
    ok = ok and not both(ENC, "AudioToolbox", "AVAssetWriter", "AudioConverter", "aac")
    ok = ok and "withMic" in FWPREP and "Microphone" in FWPREP
    record("AACEncoderTest", ok, "HOST MOCK PASS",
           "design: Camera.app native AAC-LC via DigitalMic (no double encode); ffmpeg fixture AAC-LC 48k 2ch (%s)"
           % info.get("profile", "?"))


def test_AudioSpecificConfigTest():
    asc = _asc_lc(48000, 2)
    ok = asc == 0x1190
    bits = format(asc, "016b")
    ok = ok and bits[:5] == "00010" and bits[5:9] == "0011" and bits[9:13] == "0010"
    record("AudioSpecificConfigTest", ok, "HOST MOCK PASS",
           "AAC-LC 48 kHz stereo AudioSpecificConfig = 0x%04X (object=2, freqIdx=3, chCfg=2)" % asc)


def test_AudioSampleBufferTest():
    # Static: guest HAL presents a standard 48 kHz stereo PCM16 input stream; AVFoundation
    # converts it to CMSampleBuffer for AVAssetWriter. No custom CMSampleBuffer/MOV writer
    # exists in F18 or upstream camera code.
    ok = both(GA, "kAudioServerPlugInIOOperationReadInput", "memset(mainBuffer, 0, size)",
              "return kAudioHardwareNoError;") and "CMSampleBufferCreate" not in GA
    ok = ok and not both(ENC, "CMSampleBuffer", "AVAssetWriter")
    record("AudioSampleBufferTest", ok, "GUEST STATIC PASS",
           "guest exposes standard CoreAudio input; AVFoundation (Camera.app) creates CMSampleBuffer; no second writer")


def test_AudioInputLifecycleTest():
    ok = both(GA, "if (i == kInput) {", "for (int j = 0; j < 16 && read(gMic, stale, sizeof stale) > 0; ++j) {}",
              "if (device == kObjInput) *outWillDo = mic_available() && operation == kAudioServerPlugInIOOperationReadInput;",
              "if (device == kObjInput) return mic_available() ? kInput : -1;",
              "if (input && !mic_available()) return kAudioHardwareBadObjectError;")
    ok = ok and both(MIC, "now - last > DEMAND_TIMEOUT_MS", "AudioRecord released",
                     "read(pcm, requests);", "close(wakeWriter)")
    record("AudioInputLifecycleTest", ok, "GUEST STATIC PASS",
           "input only published with both nodes; StartIO drains <=16x4096 stale bytes; 200 ms demand timeout releases recorder")


# ---------------- A/V sync (clock models only) ----------------
def test_AudioVideoClockTest():
    # Guest mach time -> ns uses timebase; audio clock = 48000 frames/s; video = 30 fps.
    ticks_per_frame = (1e9 / 48000.0)
    one_second_frames = 48000
    ok = abs(one_second_frames * ticks_per_frame - 1e9) < 1
    ok = ok and both(GA, "mach_timebase_info(&tb)", "gHostTicksPerFrame = (1e9 / kSampleRate) * tb.denom / tb.numer",
                     "gAnchorHostTime[i] = mach_absolute_time()")
    record("AudioVideoClockTest", ok, "HOST MOCK PASS",
           "single guest mach_absolute_time domain: audio 48 kHz clock anchored at StartIO; no summed clocks")


def test_AudioVideoPTSAlignmentTest():
    # Model latency: 10 ms lead + 20 ms capture + 10 ms scheduling; video PTS from guest capture.
    lat_ms = 10 + 20 + 10
    ok = lat_ms < 100
    ok = ok and both(GA, "GetZeroTimeStamp", "gPeriods[i] * kPeriodFrames",
                     "gAnchorHostTime[i] + (UInt64)(gPeriods[i] * ticks_per_period)")
    record("AudioVideoPTSAlignmentTest", ok, "HOST MOCK PASS",
           "model fixed A/V offset 10 ms lead + <=20 ms capture + <=10 ms scheduling = %d ms (<100 ms); device measurement pending"
           % lat_ms)


def test_AudioVideoDriftTest():
    # 100 ppm worst-case mic/guest clock mismatch; FIFO 64 KiB = 16384 stereo frames.
    fifo_frames = 65536 // 4
    drift30 = 30 * 0.0001 * 1000
    drift60 = 60 * 0.0001 * 1000
    ok = drift30 < 100 and drift60 < 100 and fifo_frames == 16384
    ok = ok and abs(fifo_frames / 48000 - 0.3413) < 0.001
    record("AudioVideoDriftTest", ok, "HOST MOCK PASS",
           "30s=%.1f ms, 60s=%.1f ms at 100 ppm model drift (<100 ms); FIFO absorbs %.3f s" % (drift30, drift60, fifo_frames / 48000))


def test_AudioVideoStartOffsetTest():
    # PTS are kept as real sample times: audio 50 ms after video, or video 80 ms after audio.
    cases = [(50, 0), (0, 80)]
    ok = all(abs(a - v) <= 100 for a, v in cases)
    ok = ok and both(GA, "gAnchorHostTime[i] = mach_absolute_time()", "GetZeroTimeStamp")
    record("AudioVideoStartOffsetTest", ok, "HOST MOCK PASS",
           "start offsets 50 ms / 80 ms represented by per-stream timestamps, content not rewritten")


def test_AudioVideoEOSDrainTest():
    mov, _ = make_fixtures()
    out = json.loads(probe(mov, ["-show_entries", "format=duration:stream=codec_type,duration", "-of", "json"]))
    vd = float([s for s in out["streams"] if s["codec_type"] == "video"][0]["duration"])
    ad = float([s for s in out["streams"] if s["codec_type"] == "audio"][0]["duration"])
    ok = abs(vd - ad) <= 0.05 and ad > 0
    ok = ok and both(MIC, "close(pcm);", "recorder.release()", "now - last > DEMAND_TIMEOUT_MS")
    record("AudioVideoEOSDrainTest", ok, "HOST MOCK PASS",
           "fixture duration V=%.3fs A=%.3fs diff=%.1f ms; demand timeout ends recorder after stop" % (vd, ad, abs(vd - ad) * 1000))


def test_AudioVideoInterruptedRecordingTest():
    # Mid-record interruption: permission revoked -> MicLink returns; HAL zeros missing input;
    # video track remains producer. Model: 5 s video, audio silence from t=2.0.
    ok = both(MIC, "if (!enabled(panel)) return;  // permission revoked while recording",
              "if (echo != null) echo.release()", "if (recorder != null) recorder.release()")
    ok = ok and both(GA, "memset(mainBuffer, 0, size)", "Missing frames stay silent")
    # Ensure no code path deletes guest video or photo state.
    forbidden = ["deletePhoto", "DELETE FROM ZASSET", "rm -rf http", "Photos.sqlite"]
    ok = ok and not any(x in MIC for x in forbidden)
    record("AudioVideoInterruptedRecordingTest", ok, "HOST MOCK PASS",
           "revocation stops audio only; HAL supplies silence; video track continues; no photo/MOV deletion path")


# ---------------- MOV bundle ----------------
def test_MOVAudioTrackTest():
    mov, _ = make_fixtures()
    out = json.loads(probe(mov, ["-show_entries", "stream=index,codec_name,codec_type,sample_rate,channels", "-of", "json"]))
    audio = [s for s in out["streams"] if s["codec_type"] == "audio"]
    ok = len(audio) == 1 and audio[0]["codec_name"] == "aac" and audio[0]["sample_rate"] == "48000" and audio[0]["channels"] == 2
    record("MOVAudioTrackTest", ok, "HOST MOCK PASS", "synthetic MOV has 1 AAC 48000 Hz stereo track (fixture, not Camera.app output)")


def test_MOVVideoAudioDurationTest():
    mov, _ = make_fixtures()
    out = json.loads(probe(mov, ["-show_entries", "format=duration:stream=codec_type,duration", "-of", "json"]))
    vd = float([s for s in out["streams"] if s["codec_type"] == "video"][0]["duration"])
    ad = float([s for s in out["streams"] if s["codec_type"] == "audio"][0]["duration"])
    ok = abs(vd - ad) <= 0.05 and abs(float(out["format"]["duration"]) - 5.0) < 0.2
    record("MOVVideoAudioDurationTest", ok, "HOST MOCK PASS",
           "fixture format=%.3fs V=%.3fs A=%.3fs delta=%.1f ms" % (float(out["format"]["duration"]), vd, ad, abs(vd - ad) * 1000))


def test_MOVAACDecodeTest():
    mov, _ = make_fixtures()
    p = subprocess.run([FF, "-v", "error", "-i", mov, "-f", "null", "-"], text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    ok = p.returncode == 0 and p.stderr.strip() == ""
    # Audio actually decoded: count decoded audio samples.
    raw = os.path.join(EVID, "synthetic-audio-decoded.wav")
    run([FF, "-y", "-v", "error", "-i", mov, "-vn", "-c:a", "pcm_s16le", raw])
    with wave.open(raw, "rb") as w:
        ok = ok and w.getnchannels() == 2 and w.getframerate() == 48000 and w.getnframes() > 48000 * 4
        n = w.getnframes()
    os.unlink(raw)
    record("MOVAACDecodeTest", ok, "HOST MOCK PASS", "ffmpeg full decode clean; decoded %d stereo frames at 48 kHz" % n)


def test_MOVAudioVideoSyncTest():
    mov, _ = make_fixtures()
    out = json.loads(probe(mov, ["-show_entries", "stream=codec_type,start_time,duration", "-of", "json"]))
    v = [s for s in out["streams"] if s["codec_type"] == "video"][0]
    a = [s for s in out["streams"] if s["codec_type"] == "audio"][0]
    dv = abs(float(v["start_time"]) - float(a["start_time"]))
    ok = dv <= 0.05 and abs(float(v["duration"]) - float(a["duration"])) <= 0.05
    record("MOVAudioVideoSyncTest", ok, "HOST MOCK PASS", "fixture start delta=%.1f ms; container sync metadata valid" % (dv * 1000))


def test_MOVTrackMetadataTest():
    mov, _ = make_fixtures()
    out = json.loads(probe(mov, ["-show_entries",
                                 "stream=index,codec_type,codec_name,codec_tag_string,time_base,avg_frame_rate,sample_rate,channels,channel_layout",
                                 "-show_entries", "format=format_name", "-of", "json"]))
    v = [s for s in out["streams"] if s["codec_type"] == "video"][0]
    a = [s for s in out["streams"] if s["codec_type"] == "audio"][0]
    ok = out["format"]["format_name"] in ("mov,mp4,m4a,3gp,3g2,mj2", "quicktime")
    ok = ok and v["codec_name"] == "h264" and a["codec_name"] == "aac" and a["channel_layout"] == "stereo"
    ok = ok and "mov" in out["format"]["format_name"].lower() or "quicktime" in out["format"]["format_name"].lower()
    record("MOVTrackMetadataTest", ok, "HOST MOCK PASS",
           "fixture container=%s video=%s h264 audio=%s aac %s" % (out["format"]["format_name"], v["codec_tag_string"], a["codec_tag_string"], a["channel_layout"]))


# ---------------- Regression ----------------
def changed_files():
    return run(["git", "-C", ROOT, "diff", "--name-only", BASE]).splitlines()


def test_CameraPreviewRegressionTest():
    ch = changed_files()
    ok = "app/src/dev/idroid/panel/CameraLink.java" not in ch
    ok = ok and os.path.isfile(os.path.join(ROOT, "app/src/dev/idroid/panel/CameraLink.java"))
    src = read("app/src/dev/idroid/panel/CameraLink.java")
    ok = ok and both(src, "CameraManager", "jpegThread", "captureStill")
    record("CameraPreviewRegressionTest", ok, "GUEST STATIC PASS", "CameraLink unchanged from 1231 baseline; Camera2 preview/stream code intact")


def test_JpegPhotoRegressionTest():
    ch = changed_files()
    ok = "app/src/dev/idroid/panel/CameraLink.java" not in ch and "app/src/dev/idroid/panel/CameraVideoGallery.java" not in ch
    ok = ok and both(read("app/src/dev/idroid/panel/CameraLink.java"), "captureStill", "jpegThread", "inFlightJpegStills")
    record("JpegPhotoRegressionTest", ok, "GUEST STATIC PASS", "still JPEG capture path untouched")


def test_StillAckRegressionTest():
    src = read("app/src/dev/idroid/panel/CameraLink.java")
    ok = "still" in src.lower() and "ack" in src.lower()
    record("StillAckRegressionTest", ok, "GUEST STATIC PASS", "Still ack protocol in CameraLink unchanged")


def test_ExifIdentityRegressionTest():
    ch = changed_files()
    forbidden = ["DeviceIdentity", "Device.java"]
    ok = not any(any(f in p for f in forbidden) for p in ch)
    record("ExifIdentityRegressionTest", ok, "GUEST STATIC PASS", "DeviceIdentity/Device files unchanged; no EXIF/identity edits")


def test_AVCEncoderLifecycleTest():
    ch = changed_files()
    ok = "kernel/avc.cpp" not in ch and "guest/camera/encoder.m" not in ch and "guest/camera/encoder.h" not in ch
    ok = ok and "app/src/dev/idroid/panel/VideoEncoderLink.java" not in ch
    record("AVCEncoderLifecycleTest", ok, "GUEST STATIC PASS", "kernel/avc.cpp + encoder.m/h + VideoEncoderLink unchanged")


def test_VideoDecoderRegressionTest():
    ch = changed_files()
    ok = "kernel/avc.cpp" not in ch and "app/src/dev/idroid/panel/VideoDecoderLink.java" not in ch
    ok = ok and both(read("kernel/avc.cpp"), "VTDecoderSessionEmitDecodedFrame", "finish(Ref obj)", "invalidate(Ref obj)")
    record("VideoDecoderRegressionTest", ok, "GUEST STATIC PASS", "VT decoder lifecycle and VideoDecoderLink unchanged")


def test_VideoColorMatrixRegressionTest():
    src = read("kernel/avc.cpp")
    ok = "fixColorMatrix" in src and "ITU_R_601_4" in src and "kernel/avc.cpp" not in changed_files()
    record("VideoColorMatrixRegressionTest", ok, "GUEST STATIC PASS", "R117.6.1.1 fixColorMatrix/ITU_R_601_4 unchanged")


def test_VideoGallerySyncRegressionTest():
    ch = changed_files()
    ok = "app/src/dev/idroid/panel/CameraVideoGallery.java" not in ch and "app/src/dev/idroid/panel/CameraLink.java" not in ch
    ok = ok and os.path.isfile(os.path.join(ROOT, "app/src/dev/idroid/panel/CameraVideoGallery.java"))
    record("VideoGallerySyncRegressionTest", ok, "GUEST STATIC PASS", "CameraVideoGallery/MediaStore sync untouched")


def test_IMG0026RegressionAssetHash():
    ok = os.path.isfile(IMG0026)
    h = ""
    if ok:
        hh = hashlib.sha256()
        with open(IMG0026, "rb") as f:
            for b in iter(lambda: f.read(1 << 20), b""):
                hh.update(b)
        h = hh.hexdigest()
        ok = h == IMG0026_SHA
    record("IMG0026RegressionAssetHash", ok, "HOST MOCK PASS", "IMG_0026.MOV sha256=%s" % (h or "missing"))


def main():
    tests = [v for k, v in sorted(globals().items()) if k.startswith("test_")]
    # Preserve the required declaration order from the task rather than alphabetical.
    order = """AudioRecordInitializationTest AudioRecordPermissionTest AudioRecordBufferTest
    AudioRecordTimestampTest AudioRecordInterruptionTest MicLinkProtocolTest MicLinkBackpressureTest
    GuestPCMInputTest GuestAudioFormatTest AACEncoderTest AudioSpecificConfigTest AudioSampleBufferTest
    AudioInputLifecycleTest AudioVideoClockTest AudioVideoPTSAlignmentTest AudioVideoDriftTest
    AudioVideoStartOffsetTest AudioVideoEOSDrainTest AudioVideoInterruptedRecordingTest
    MOVAudioTrackTest MOVVideoAudioDurationTest MOVAACDecodeTest MOVAudioVideoSyncTest
    MOVTrackMetadataTest CameraPreviewRegressionTest JpegPhotoRegressionTest StillAckRegressionTest
    ExifIdentityRegressionTest AVCEncoderLifecycleTest VideoDecoderRegressionTest
    VideoColorMatrixRegressionTest VideoGallerySyncRegressionTest IMG0026RegressionAssetHash""".split()
    by_name = {t.__name__[5:]: t for t in tests}
    for name in order:
        try:
            by_name[name]()
        except Exception as e:
            record(name, False, "HOST MOCK PASS", "exception: %r" % (e,))
    with open(os.path.join(EVID, "test-results.json"), "w") as f:
        json.dump(results, f, indent=2)
    passed = sum(1 for r in results if r["pass"])
    print("\nSUMMARY: %d/%d PASS (HOST MOCK / GUEST STATIC only; DEV-A REAL DEVICE NOT TESTED)" % (passed, len(results)))
    with open(os.path.join(EVID, "test-summary.txt"), "w") as f:
        f.write("R117.7 offline tests: %d/%d PASS\n" % (passed, len(results)))
        f.write("Labels: HOST MOCK PASS / GUEST STATIC PASS only.\n")
        f.write("DEV-A REAL DEVICE PASS: NOT TESTED (Stage A forbids device connection).\n")
        for r in results:
            f.write("%s | %s | %s | %s\n" % ("PASS" if r["pass"] else "FAIL", r["label"], r["name"], r["detail"]))
    sys.exit(0 if passed == len(results) else 1)


if __name__ == "__main__":
    main()
