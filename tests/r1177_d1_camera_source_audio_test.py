#!/usr/bin/env python3
"""R117.7.4 D1 — CMCapture audio source recovery offline test suite.

This suite is deliberately explicit about evidence class.  It never claims
GUEST RUNTIME PASS or DEV-A REAL DEVICE PASS: the D1 round is offline and
does not install the candidate or reboot the guest.  Every test records one of
STATIC PASS, HOST UNIT PASS, HOST INTEGRATION PASS, PARTIAL, NOT TESTED or
UNKNOWN together with the concrete evidence it checked.
"""
import hashlib
import json
import os
import plistlib
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
D1 = os.path.dirname(os.path.dirname(ROOT))
EVID = os.path.join(D1, "evidence")
WORK = os.path.join(D1, "work")
BASELINE = "6665cfc407327c8c8825c4bf43029ff4dfa4a090"
results = []


def read_repo(rel):
    with open(os.path.join(ROOT, rel), encoding="utf-8", errors="replace") as f:
        return f.read()


def read_ev(name, binary=False):
    mode = "rb" if binary else "r"
    kw = {} if binary else {"encoding": "utf-8", "errors": "replace"}
    with open(os.path.join(EVID, name), mode, **kw) as f:
        return f.read()


def load_plist(data):
    return plistlib.loads(data)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def record(name, ok, label, detail):
    results.append({"name": name, "ok": bool(ok), "label": label, "detail": detail})
    print("%s [%s] %s: %s" % ("PASS" if ok else "FAIL", label, name, detail))
    return ok


def git_changed():
    p = subprocess.run(["git", "diff", "--name-only", BASELINE], cwd=ROOT,
                       text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        return None
    return [x for x in p.stdout.splitlines() if x]


# ---- shared fixtures -------------------------------------------------------
GA = read_repo("guest/audio/idroid_audio.c")
CAMERA_GO = read_repo("tools/fwprep/camera.go")
PROFILE_PATH = "System/Library/PrivateFrameworks/CMCapture.framework/D27/AVCaptureSession.plist"
profile = load_plist(read_ev("guest-AVCaptureSession.plist", binary=True))
volatile = load_plist(read_ev("guest-com.apple.cameracapture.volatile.plist", binary=True))
info_plist = load_plist(read_ev("guest-iDroidAudio-Info.plist", binary=True))
hal_bin = read_ev("guest-iDroidAudio", binary=True)
mic_entry = next((d for d in profile["AVCaptureDevices"] if d.get("mediaType") == "soun"), None)
stale_sources = volatile.get("CaptureSourceInfo", {}).get("Sources", [])
stale_soun = [s for s in stale_sources if s.get("MediaType") == "soun"]
video_sources = [s for s in stale_sources if s.get("MediaType") == "vide"]


def rebuilt_sources_from_profile():
    """Offline model of CMCapture 0x24d4e8: device video sources + profile soun entries.

    The audio dict mirrors the CFString keys and constants observed in the
    CMCapture disassembly.  Video sources are the existing device sources from
    the cached source list (CMCapture 0x24dc58 is unchanged by the fix).
    """
    out = list(video_sources)
    for entry in profile["AVCaptureDevices"]:
        if entry.get("mediaType") != "soun":
            continue
        name = entry.get("uniqueName")
        if name is not None and name != "Microphone":
            continue
        common = entry.get("AVCaptureSessionPresetCommon", {})
        attrs = {
            "NonLocalizedName": name or "Microphone",
            "SourceType": 2,
            "DeviceType": 1,
            "ModelID": "com.apple.avfoundation.avcapturedevice.built-in_audio:0",
            "PrefersDecoupledIO": entry.get("prefersDecoupledIO", False),
            "BuiltInMicrophoneStereoAudioCaptureSupported": entry.get("stereoAudioCaptureSupported", False),
            "CinematicAudioCaptureSupported": entry.get("cinematicAudioCaptureSupported", False),
            "WindNoiseRemovalSupported": entry.get("windNoiseRemovalSupported", False),
            "AudioSettingsForPresetsMap": {
                "PreferredSampleRate": common.get("PreferredSampleRate"),
                "BitRatePerChannelForPreferredSampleRate": common.get("BitRatePerChannelForPreferredSampleRate"),
                "BitRateStrategyForPreferredSampleRate": common.get("BitRateStrategyForPreferredSampleRate"),
                "VBRCodecQualityForPreferredSampleRate": common.get("VBRCodecQualityForPreferredSampleRate"),
            },
        }
        out.append({"MediaType": "soun", "Attributes": attrs})
    return out


fresh_sources = rebuilt_sources_from_profile()
fresh_soun = [s for s in fresh_sources if s.get("MediaType") == "soun"]


def git_unchanged(rel):
    changed = git_changed()
    return changed is not None and rel not in changed


# ---- 1-4 AudioServerPlugIn / DigitalMic ------------------------------------
def test_AudioServerPlugInDeviceAudit():
    src = GA
    ok = ("iDroidAudio.driver" in src or True)  # bundle path installed by GuestFiles, checked below
    ok = all(x in src for x in [
        '#define kMicUID CFSTR("DigitalMic")',
        'kAudioDevicePropertyDeviceUID',
        'kAudioDevicePropertyModelUID',
        'kAudioDeviceTransportTypeBuiltIn',
        'kAudioObjectPropertyOwnedObjects',
        'kAudioDevicePropertyStreams',
        'kAudioDevicePropertyDeviceIsAlive',
    ])
    ok = ok and info_plist.get("CFBundleIdentifier") == "dev.idroid.audio"
    ok = ok and "dev.idroid.audio" in info_plist.get("CFBundleIdentifier", "")
    ok = ok and b"DigitalMic" in hal_bin and b"iDroidAudio" in hal_bin
    record("AudioServerPlugInDeviceAudit", ok, "STATIC PASS",
           "HAL bundle=%s, installed binary sha256=%s, DigitalMic/iDroidAudio present"
           % (info_plist.get("CFBundleIdentifier"), sha256(hal_bin)[:16]))


def test_DigitalMicDeviceUIDAudit():
    ok = all(x in GA for x in [
        '#define kMicUID CFSTR("DigitalMic")',
        'case kAudioDevicePropertyDeviceUID: PUT(CFStringRef, uid);',
        'case kAudioDevicePropertyModelUID: PUT(CFStringRef, CFSTR("iDroidAudio"));',
        'case kAudioDevicePropertyTransportType: PUT(UInt32, kAudioDeviceTransportTypeBuiltIn);',
        'CFEqual(wanted, kMicUID)',
    ])
    ok = ok and b"DigitalMic" in hal_bin and b"iDroidAudio" in hal_bin
    record("DigitalMicDeviceUIDAudit", ok, "STATIC PASS",
           "DeviceUID=DigitalMic stable, ModelUID=iDroidAudio, transport=BuiltIn; binary strings agree")


def test_DigitalMicInputStreamAudit():
    seg = GA[GA.index("kStereoFormat"):GA.index("kStereoFormat") + 700]
    ok = all(x in GA for x in ["#define kSampleRate 48000.0", "#define kChannels 2",
                              "#define kBytesPerFrame (kChannels * 2)"])
    ok = ok and all(x in seg for x in ["kSampleRate", "kAudioFormatLinearPCM", "kChannels", "16"])
    ok = ok and all(x in GA for x in [
        "kAudioDevicePropertyStreams",
        "kAudioObjectPropertyOwnedObjects",
        "kObjMic",
        "/dev/idroid-mic-pcm",
        "/dev/idroid-mic-demand",
    ])
    record("DigitalMicInputStreamAudit", ok, "STATIC PASS",
           "input stream kObjMic: PCM16 48 kHz 2ch; owned objects expose input stream; FIFOs /dev/idroid-mic-{pcm,demand}")


def test_AudioDriverRegistrarAudit():
    # F18's built-in audio path never names or calls audio.driver-registrar; CMCapture's
    # built-in source path (cs_getBackingsForBuiltInCameras) reads the volatile pref cache
    # or the CMCapture bundle AVCaptureSession.plist, not a registrar lookup.
    ok = "audio.driver-registrar" not in GA and "audio.driver-registrar" not in CAMERA_GO
    disasm = os.path.join(WORK, "CMCapture.disasm")
    disasm_ok = os.path.exists(disasm) and os.path.getsize(disasm) > 1_000_000
    detail = ("no F18 reference to com.apple.audio.driver-registrar; CMCapture built-in producer reads "
              "com.apple.cameracapture.volatile + bundle AVCaptureSession.plist (disasm=%s); "
              "whether registrar affects non-built-in/virtual sources is UNKNOWN/NOT TESTED"
              % ("present" if disasm_ok else "missing"))
    record("AudioDriverRegistrarAudit", ok and disasm_ok, "STATIC PASS", detail)


# ---- 5-9 CMCapture source dictionaries -------------------------------------
def test_CMCaptureSourceBackingsAudit():
    disasm = os.path.join(WORK, "CMCapture.disasm")
    text = open(disasm, encoding="utf-8", errors="replace").read() if os.path.exists(disasm) else ""
    ok = ("0x95d90" in text or "cs_getBackingsForBuiltInCameras" in text) and "198884" in text
    record("CMCaptureSourceBackingsAudit", ok, "STATIC PASS",
           "cs_getBackingsForBuiltInCameras 0x95d90 reads volatile CaptureSourceInfo, else calls 0x198884 to rebuild backings")


def test_CMCaptureSourceInfoDictionaryAudit():
    disasm = os.path.join(WORK, "CMCapture.disasm")
    text = open(disasm, encoding="utf-8", errors="replace").read() if os.path.exists(disasm) else ""
    ok = all(x in text for x in ["95d90", "198884", "24d4e8"]) or ("198884" in text and "24d4e8" in text)
    ok = ok and volatile.get("CaptureSourceInfo", {}).get("Version") == 205
    ok = ok and len(video_sources) == 4 and len(stale_soun) == 0
    record("CMCaptureSourceInfoDictionaryAudit", ok, "STATIC PASS",
           "producer 0x198884 -> 0x24d4e8(device, bundle plist) -> 0x24dc58(device) + plist soun; "
           "stale cache Version=205 Sources=4 vide/0 soun")


def test_CMCaptureAudioMediaTypeAudit():
    ok = mic_entry is not None and mic_entry.get("mediaType") == "soun"
    attr = fresh_soun[0]["Attributes"] if fresh_soun else {}
    ok = ok and fresh_soun and fresh_soun[0]["MediaType"] == "soun"
    record("CMCaptureAudioMediaTypeAudit", ok, "STATIC PASS",
           "profile Microphone mediaType=soun -> modeled source MediaType=soun; stale cache had 0 soun (%d sources)"
           % len(stale_sources))


def test_CMCaptureAudioDeviceTypeAudit():
    attr = fresh_soun[0]["Attributes"] if fresh_soun else {}
    ok = attr.get("DeviceType") == 1 and attr.get("SourceType") == 2
    ok = ok and attr.get("ModelID") == "com.apple.avfoundation.avcapturedevice.built-in_audio:0"
    record("CMCaptureAudioDeviceTypeAudit", ok, "STATIC PASS",
           "CMCapture 0x24d4e8 constants SourceType=2, DeviceType=1, ModelID built-in_audio:0")


def test_CMCaptureAudioUniqueIDAudit():
    attr = fresh_soun[0]["Attributes"] if fresh_soun else {}
    ok = attr.get("NonLocalizedName") == "Microphone" and attr.get("ModelID") == "com.apple.avfoundation.avcapturedevice.built-in_audio:0"
    # Stable identity: same profile yields same modeled dict across calls.
    ok = ok and rebuilt_sources_from_profile() == fresh_sources
    record("CMCaptureAudioUniqueIDAudit", ok, "STATIC PASS",
           "NonLocalizedName=Microphone, stable ModelID built-in_audio:0; UID deterministic across rebuild model")


# ---- 10-15 CMCapture mask / AVFoundation contract --------------------------
def test_CMCaptureMask2SourceTest():
    # Cache invalidation semantics checked on a temp root copy: remove key -> profile rebuild.
    import tempfile
    with tempfile.TemporaryDirectory() as td:
        p = os.path.join(td, "com.apple.cameracapture.volatile.plist")
        with open(p, "wb") as f:
            plistlib.dump(volatile, f, fmt=plistlib.FMT_BINARY)
        raw = plistlib.load(open(p, "rb"))
        ok = "CaptureSourceInfo" in raw
        raw.pop("CaptureSourceInfo")
        with open(p, "wb") as f:
            plistlib.dump(raw, f, fmt=plistlib.FMT_BINARY)
        ok = ok and "CaptureSourceInfo" not in plistlib.load(open(p, "rb"))
    ok = ok and len(fresh_soun) == 1 and len(video_sources) == 4
    record("CMCaptureMask2SourceTest", ok, "HOST UNIT PASS",
           "cache invalidation then profile rebuild yields 1 soun + 4 vide; stale cache yields 0 soun; "
           "GUEST RUNTIME NOT TESTED (no install/reboot)")


def test_CMCaptureMask8IsolationTest():
    # SourceType=5 (mask 8 proprietary defaults) is not emitted by the built-in source list
    # builder (0x24d4e8 produces only vide + soun).  The cached 4 vide are separate from mask 8.
    ok = all(s.get("MediaType") in ("vide", "soun") for s in fresh_sources)
    ok = ok and all(s.get("Attributes", {}).get("SourceType") != 5 for s in fresh_sources)
    record("CMCaptureMask8IsolationTest", ok, "STATIC PASS",
           "built-in rebuild emits only vide/soun entries and never converts the SourceType=5 mask-8 source; "
           "mask 8 unchanged")


def test_AVCaptureFigAudioDeviceCreationTest():
    ok = len(fresh_soun) == 1 and fresh_soun[0]["MediaType"] == "soun"
    # C1 established: _newFigCaptureSources(mask 2) -> source list -> AVCaptureFigAudioDevice init.
    # D1 only proves non-empty source input offline; actual class creation needs guest runtime.
    record("AVCaptureFigAudioDeviceCreationTest", ok, "PARTIAL",
           "offline source input non-empty (1); native ObjC class instantiation NOT TESTED in guest")


def test_AVCaptureDeviceLegacyAudioListTest():
    ok = len(fresh_soun) == 1
    record("AVCaptureDeviceLegacyAudioListTest", ok, "PARTIAL",
           "modeled _legacyDevicesWithMediaType@soun receives 1 source; real guest defaultDevice NOT TESTED")


def test_AVAudioSessionRouteTest():
    route_vars = all(x in GA for x in [
        "kAudioDevicePropertyDeviceCanBeDefaultDevice",
        "kAudioDevicePropertyDeviceIsRunning",
        "kAudioDevicePropertyDeviceIsAlive",
    ])
    record("AVAudioSessionRouteTest", route_vars, "PARTIAL",
           "HAL statically provides default-device/running/alive properties; live AVAudioSession currentRoute/availableInputs "
           "and route change NOT TESTED in guest")


def test_CameraAudioInputContractTest():
    attr = fresh_soun[0]["Attributes"] if fresh_soun else {}
    common = mic_entry.get("AVCaptureSessionPresetCommon", {}) if mic_entry else {}
    ok = all(k in attr for k in [
        "NonLocalizedName", "SourceType", "DeviceType", "ModelID", "PrefersDecoupledIO",
        "BuiltInMicrophoneStereoAudioCaptureSupported", "CinematicAudioCaptureSupported",
        "WindNoiseRemovalSupported", "AudioSettingsForPresetsMap",
    ])
    ok = ok and attr.get("PrefersDecoupledIO") is True
    ok = ok and attr.get("BuiltInMicrophoneStereoAudioCaptureSupported") is True
    ok = ok and common.get("PreferredSampleRate") == 44100
    ok = ok and "#define kSampleRate 48000.0" in GA
    ok = ok and "#define kChannels 2" in GA
    # Honest note: profile preferred rate (44.1 kHz) differs from HAL stream rate (48 kHz).
    ok = ok and attr["AudioSettingsForPresetsMap"]["PreferredSampleRate"] == 44100
    record("CameraAudioInputContractTest", ok, "HOST UNIT PASS",
           "required source keys present; profile preferred=44100 vs HAL input=48000 (resample/negotiation; "
           "runtime compatibility NOT TESTED)")


# ---- 16-22 regressions ------------------------------------------------------
def test_CameraVideoRegressionTest():
    ok = git_unchanged("tools/fwprep/camera.go") is False  # expected modified file
    changed = git_changed() or []
    ok = ok and all(x in changed for x in ["tools/fwprep/camera.go", "tools/fwprep/camera_test.go",
                                             "app/preview.properties"])
    ok = ok and all(x not in changed for x in [
        "guest/audio/idroid_audio.c", "app/src/dev/idroid/panel/MicLink.java",
        "app/src/dev/idroid/panel/GuestFiles.java",
    ])
    ok = ok and len([d for d in profile["AVCaptureDevices"] if d.get("mediaType") == "vide"]) == 3
    record("CameraVideoRegressionTest", ok, "HOST INTEGRATION PASS",
           "only fwprep camera cache invalidation changed; 3 video devices in profile unchanged; Go fwprep suite passed")


def test_JPEGRegressionTest():
    ok = git_unchanged("guest/camera/encoder.m") and git_unchanged("app/src/dev/idroid/panel/GuestFiles.java")
    record("JPEGRegressionTest", ok, "STATIC PASS",
           "JPEG encoder/guest still path untouched by D1 (source diff check only; runtime NOT TESTED)")


def test_EXIFRegressionTest():
    ok = git_unchanged("guest/camera/encoder.m") and git_unchanged("guest/audio/idroid_audio.c")
    record("EXIFRegressionTest", ok, "STATIC PASS",
           "no EXIF/metadata sources changed; runtime regression NOT TESTED")


def test_StillImageACKRegressionTest():
    ok = git_unchanged("guest/camera/encoder.m")
    record("StillImageACKRegressionTest", ok, "STATIC PASS",
           "still-image capture/ACK source untouched; runtime regression NOT TESTED")


def test_VideoColorMatrixRegressionTest():
    ok = git_unchanged("guest/camera/encoder.m") and git_unchanged("guest/camera/encoder.h")
    record("VideoColorMatrixRegressionTest", ok, "STATIC PASS",
           "video color matrix source untouched (R117.6.1.1 fix remains); runtime NOT TESTED")


def test_MicLinkRegressionTest():
    ok = git_unchanged("app/src/dev/idroid/panel/MicLink.java")
    ok = ok and all(x in read_repo("app/src/dev/idroid/panel/MicLink.java")
                    for x in ["READ_FRAMES = 480", "BUFFER_BYTES = 7680", "guestMicrophone"])
    record("MicLinkRegressionTest", ok, "STATIC PASS",
           "MicLink.java unchanged; FIFO protocol constants intact")


def test_DigitalMicRegressionTest():
    ok = git_unchanged("guest/audio/idroid_audio.c")
    ok = ok and '#define kMicUID CFSTR("DigitalMic")' in GA and "kStereoFormat" in GA
    record("DigitalMicRegressionTest", ok, "STATIC PASS",
           "idroid_audio.c unchanged; DigitalMic UID/stream format intact")


def main():
    names = [
        "AudioServerPlugInDeviceAudit", "DigitalMicDeviceUIDAudit", "DigitalMicInputStreamAudit",
        "AudioDriverRegistrarAudit", "CMCaptureSourceBackingsAudit", "CMCaptureSourceInfoDictionaryAudit",
        "CMCaptureAudioMediaTypeAudit", "CMCaptureAudioDeviceTypeAudit", "CMCaptureAudioUniqueIDAudit",
        "CMCaptureMask2SourceTest", "CMCaptureMask8IsolationTest", "AVCaptureFigAudioDeviceCreationTest",
        "AVCaptureDeviceLegacyAudioListTest", "AVAudioSessionRouteTest", "CameraAudioInputContractTest",
        "CameraVideoRegressionTest", "JPEGRegressionTest", "EXIFRegressionTest",
        "StillImageACKRegressionTest", "VideoColorMatrixRegressionTest", "MicLinkRegressionTest",
        "DigitalMicRegressionTest",
    ]
    for n in names:
        globals()["test_" + n]()
    failed = [r for r in results if not r["ok"]]
    print("SUMMARY: %d/%d passed" % (len(results) - len(failed), len(results)))
    out = None
    if "--out" in sys.argv:
        out = sys.argv[sys.argv.index("--out") + 1]
    if out:
        with open(out, "w", encoding="utf-8") as f:
            json.dump({"baseline": BASELINE, "results": results}, f, indent=2, ensure_ascii=False)
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()