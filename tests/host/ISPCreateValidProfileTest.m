// SPDX-License-Identifier: GPL-3.0-or-later
// ISPCreateValidProfileTest: one valid D27 device produces one stream, logs the
// port/node mapping and both CMDerivedObjectCreate results, and returns 0.
#define IDROID_CAMERA_PROFILE_PATH "/tmp/r117-camera101-isp-valid.plist"
#include "CameraProviderDiagTestHarness.h"

int main(void) {
  @autoreleasepool {
    const char *log = "/tmp/r117-camera101-isp-valid.log";
    const char *profile = "/tmp/r117-camera101-isp-valid.plist";
    capture_stderr(log);
    write_profile(profile, @[diag_device(@"Front Camera", 7, @"PortTypeFront")]);
    fake_reset();
    CFTypeRef device = NULL;
    int err = ISPCaptureDeviceCreate(kCFAllocatorDefault, NULL, &device);
    assert(err == 0);
    assert(device != NULL);
    assert(fakeCreateCalls == 2);
    assert_log_contains(log, "camera-diag: profile parsed=yes devices=1");
    assert_log_contains(log, "camera-diag: device index=0 name=Front Camera kind=7 port=PortTypeFront node=/dev/idroid-camera-front-stream formats=1");
    assert_log_contains(log, "camera-diag: CMDerivedObjectCreate stream ok index=0 err=0");
    assert_log_contains(log, "camera-diag: stream port=7 node=/dev/idroid-camera-front-stream unique=Front Camera");
    assert_log_contains(log, "camera-diag: streams count=1");
    assert_log_contains(log, "camera-diag: CMDerivedObjectCreate device ok err=0");
    assert_log_contains(log, "camera-provider create 0");
    assert_log_contains(log, "camera-diag: ISPCreate exit status=0");
    puts("ISPCreateValidProfileTest: PASS");
  }
  return 0;
}
