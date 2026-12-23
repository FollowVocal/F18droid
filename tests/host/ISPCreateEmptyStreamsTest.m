// SPDX-License-Identifier: GPL-3.0-or-later
// ISPCreateEmptyStreamsTest: a parsed profile whose only device has no valid
// iDroidStream / format still returns -12780 and logs streams count=0.
#define IDROID_CAMERA_PROFILE_PATH "/tmp/r117-camera101-isp-empty.plist"
#include "CameraProviderDiagTestHarness.h"

int main(void) {
  @autoreleasepool {
    const char *log = "/tmp/r117-camera101-isp-empty.log";
    const char *profile = "/tmp/r117-camera101-isp-empty.plist";
    capture_stderr(log);
    write_profile(profile, @[diag_device(@"Unknown Camera", 0, nil)]);
    fake_reset();
    CFTypeRef device = (CFTypeRef)0x1;
    int err = ISPCaptureDeviceCreate(kCFAllocatorDefault, NULL, &device);
    assert(err == -12780);
    assert(device == (CFTypeRef)0x1);
    assert(fakeCreateCalls == 0);
    assert_log_contains(log, "camera-diag: profile parsed=yes devices=1");
    assert_log_contains(log, "camera-diag: device index=0 name=Unknown Camera kind=0 skip=no_node");
    assert_log_contains(log, "camera-diag: streams count=0");
    assert_log_contains(log, "camera-diag: ISPCreate exit status=-12780");
    puts("ISPCreateEmptyStreamsTest: PASS");
  }
  return 0;
}
