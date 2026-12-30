# Camera and Imaging

F18droid connects the Android Camera2 pipeline to the iOS Guest camera provider and media library. Camera support is still experimental and varies by Guest profile and host device.

## Implemented paths

| Capability | Implementation summary |
| --- | --- |
| Camera capture | `CameraLink` / `CameraEncoder` bridge the Android camera to the Guest provider (`guest/camera/`) |
| Video recording | Camera recording path with Guest-side video and audio integration |
| Camera enable/disable | Runtime camera control releases the Android camera when disabled and reopens preview when enabled |
| 0.5× ultra-wide | Zoom control for the D93 camera profile backed by the ultra-wide lens capability |
| 5× telephoto control | D93 compatibility shortcut in `CameraZoomBar` alongside 1×/2× controls |
| Live Photo | Capture and metering integration for Live Photo requests |
| HEIF/HEIC | Host HEIF backend and Guest importer enabled for D93; `HeifExifInjector` handles EXIF injection |
| Photo metadata sync | Media-store synchronization and per-install device identity for captured photos |

## Verification boundary in 0.4.0

- The 0.4.0 public release smoke test verified **camera launch** and the **top flash control** only.
- It does **not** claim a full regression of photo capture, video recording, 0.5×/5× controls, Live Photo, HEIF/HEIC export, or metadata synchronization.
- Camera features were developed and partially validated on D93 between 0.3.0 and 0.4.0. D27 camera behavior is not independently accepted for 0.4.0.
- Host devices, lens hardware, codecs, and Android camera HALs differ. A working D93 test does not establish support on other devices.

## Known limitations

- Camera and imaging behavior is not part of the confirmed-bug list unless a specific failure is reproduced and recorded in [KNOWN-ISSUES.md](../KNOWN-ISSUES.md).
- Unverified camera scenarios belong in Verification Coverage, not in the confirmed-bug list.
- Do not upload personal photos, private videos, account data, device serial numbers, or raw debug logs. Redact evidence before attaching it to an issue.

## Reporting a camera issue

Use the Bug Report template and include:

- F18droid version/versionCode.
- Android host model, Android version, and camera HAL details if known.
- Guest profile (D27 or D93).
- The exact camera mode and controls used.
- Reproduction steps, expected behavior, and actual behavior.
- Redacted screenshots or logs only.
