// SPDX-License-Identifier: GPL-3.0-or-later
// ISPCreateEnterTest: every ISPCaptureDeviceCreate call logs entry id, null-input
// state, calling thread and wall time, then exactly one exit status.
#define IDROID_CAMERA_PROFILE_PATH "/tmp/r117-camera101-isp-enter.plist"
#include "CameraProviderDiagTestHarness.h"

int main(void) {
  @autoreleasepool {
    const char *log = "/tmp/r117-camera101-isp-enter.log";
    const char *profile = "/tmp/r117-camera101-isp-enter.plist";
    unlink(profile);
    capture_stderr(log);
    CFTypeRef device = (CFTypeRef)0x1;
    int err = ISPCaptureDeviceCreate(kCFAllocatorDefault, NULL, &device);
    assert(err == -12780);
    assert(device == (CFTypeRef)0x1);
    assert_log_contains(log, "camera-diag: ISPCreate enter id=1 out=yes deviceID=no thread=0x");
    assert_log_contains(log, "time_ms=");
    assert_log_contains(log, "camera-diag: profile path=");
    assert_log_contains(log, "exists=no");
    assert_log_contains(log, "camera-diag: profile parsed=no devices=0");
    assert_log_contains(log, "camera-diag: streams count=0");
    assert_log_contains(log, "camera-diag: ISPCreate exit status=-12780");
    puts("ISPCreateEnterTest: PASS");
  }
  return 0;
}
