// SPDX-License-Identifier: GPL-3.0-or-later
// Offline return-value check of the guest ISP provider factory. With no prepared D27 profile
// on the host, ISPCaptureDeviceCreate must report the missing-devices error and leave the out
// pointer untouched, not return success with a nil device.
#include <CoreFoundation/CoreFoundation.h>
#include <assert.h>
#include <stdio.h>

extern int ISPCaptureDeviceCreate(CFAllocatorRef alloc, CFTypeRef deviceID, CFTypeRef *out);

int main(void) {
  CFTypeRef device = (CFTypeRef)0x1;
  int err = ISPCaptureDeviceCreate(kCFAllocatorDefault, NULL, &device);
  printf("CameraProviderReturnTest: ISPCaptureDeviceCreate(missing profile) = %d\n", err);
  assert(err == -12780);
  assert(device == (CFTypeRef)0x1);
  return 0;
}
