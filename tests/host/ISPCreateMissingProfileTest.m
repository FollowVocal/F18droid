// SPDX-License-Identifier: GPL-3.0-or-later
// ISPCreateMissingProfileTest: missing D27 profile logs exists=no, parsed=no and
// preserves the historical -12780 return without touching the out pointer.
#define IDROID_CAMERA_PROFILE_PATH "/tmp/r117-camera101-isp-missing.plist"
#include "CameraProviderDiagTestHarness.h"

int main(void) {
  @autoreleasepool {
    const char *log = "/tmp/r117-camera101-isp-missing.log";
    const char *profile = "/tmp/r117-camera101-isp-missing.plist";
    unlink(profile);
    capture_stderr(log);
    fake_reset();
    CFTypeRef device = (CFTypeRef)0x1;
    int err = ISPCaptureDeviceCreate(kCFAllocatorDefault, NULL, &device);
    assert(err == -12780);
    assert(device == (CFTypeRef)0x1);
    assert(fakeCreateCalls == 0);
    assert_log_contains(log, "camera-diag: profile path=/tmp/r117-camera101-isp-missing.plist exists=no");
    assert_log_contains(log, "camera-diag: profile parsed=no devices=0");
    assert_log_contains(log, "camera-diag: streams count=0");
    assert_log_contains(log, "camera-diag: ISPCreate exit status=-12780");
    puts("ISPCreateMissingProfileTest: PASS");
  }
  return 0;
}
