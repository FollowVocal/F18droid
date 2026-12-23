// SPDX-License-Identifier: GPL-3.0-or-later
// ISPCreateInvalidProfileTest: an existing but malformed profile is distinguishable
// from a missing profile (exists=yes, parsed=no) and still returns -12780.
#define IDROID_CAMERA_PROFILE_PATH "/tmp/r117-camera101-isp-invalid.plist"
#include "CameraProviderDiagTestHarness.h"

int main(void) {
  @autoreleasepool {
    const char *log = "/tmp/r117-camera101-isp-invalid.log";
    const char *profile = "/tmp/r117-camera101-isp-invalid.plist";
    FILE *f = fopen(profile, "w");
    assert(f);
    fputs("this is not a property list", f);
    fclose(f);
    capture_stderr(log);
    fake_reset();
    CFTypeRef device = (CFTypeRef)0x1;
    int err = ISPCaptureDeviceCreate(kCFAllocatorDefault, NULL, &device);
    assert(err == -12780);
    assert(device == (CFTypeRef)0x1);
    assert(fakeCreateCalls == 0);
    assert_log_contains(log, "camera-diag: profile path=/tmp/r117-camera101-isp-invalid.plist exists=yes");
    assert_log_contains(log, "camera-diag: profile parsed=no devices=0");
    assert_log_contains(log, "camera-diag: streams count=0");
    assert_log_contains(log, "camera-diag: ISPCreate exit status=-12780");
    puts("ISPCreateInvalidProfileTest: PASS");
  }
  return 0;
}
