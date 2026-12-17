// SPDX-License-Identifier: GPL-3.0-or-later
// Guest IOKit ordinary property enumeration probe: verifies the R63 virtual
// IORegistryEntryPropertyKeys answer through IOKit.framework in the real guest.
#include <CoreFoundation/CoreFoundation.h>
#include <IOKit/IOKitLib.h>
#include <stdio.h>

int main(void) {
  io_registry_entry_t root = IORegistryGetRootEntry(kIOMainPortDefault);
  if (!root) { puts("FAIL root entry NULL"); return 1; }
  CFTypeRef v = IORegistryEntryCreateCFProperty(root, CFSTR("IORegistryEntryPropertyKeys"),
                                                kCFAllocatorDefault, 0);
  if (!v) { puts("FAIL IORegistryEntryPropertyKeys NULL"); return 2; }
  if (CFGetTypeID(v) != CFArrayGetTypeID()) { puts("FAIL not CFArray"); CFRelease(v); return 3; }
  CFIndex n = CFArrayGetCount(v);
  printf("PROPERTYKEYS: array count=%ld\n", (long)n);
  CFIndex show = n < 8 ? n : 8;
  for (CFIndex i = 0; i < show; ++i) {
    CFStringRef s = CFArrayGetValueAtIndex(v, i);
    if (s && CFGetTypeID(s) == CFStringGetTypeID()) {
      char b[128]; if (CFStringGetCString(s, b, sizeof b, kCFStringEncodingUTF8))
        printf("  key[%ld]=%s\n", (long)i, b);
    }
  }
  CFRelease(v); IOObjectRelease(root);
  puts(n > 0 ? "PASS" : "FAIL empty array");
  return n > 0 ? 0 : 4;
}
