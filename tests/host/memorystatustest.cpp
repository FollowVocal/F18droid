// SPDX-License-Identifier: GPL-3.0-or-later

// Host test of kernel/memorystatus_compat.h and kernel/device_tree_value.h: Darwin 24
// (xnu-11417.140.69) MEMORYSTATUS_CMD_CONVERT_MEMLIMIT_MB (memorystatus_control command 28)
// ABI and error precedence, full-width buffersize, strict DeviceTree u32 decoding, the
// firmware baseline default (/defaults/kern.max_task_pmem = 3072 MB on iOS 18.6.2/22G100,
// the non-entitled baseline max_task_footprint_mb, not a full per-task actual limit), and
// the no-default ENOTSUP gap. The helper is the production decision table;
// kernel/bsd_misc.cpp supplies the kernel lookups.
//   c++ -std=gnu++20 -O2 -fno-exceptions -fno-rtti tests/host/memorystatustest.cpp \
//       -o build/host/memorystatustest
#include <climits>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <initializer_list>

#include "../../kernel/darwin.h"
#include "../../kernel/device_tree_value.h"
#include "../../kernel/memorystatus_compat.h"

using namespace idroid;

static int failures;
static int checks;

static void check(bool ok, const char* what) {
  ++checks;
  if (ok) return;
  fprintf(stderr, "FAIL %s\n", what);
  ++failures;
}

static void expect(int error, int32_t mb, memorystatus::ConvertResult got, const char* what) {
  ++checks;
  if (got.error == error && (error != 0 || got.mb == mb)) return;
  fprintf(stderr, "FAIL %s: got {error=%d, mb=%d}, want {error=%d, mb=%d}\n", what, got.error, got.mb, error, mb);
  ++failures;
}

int main() {
  // ABI values from Darwin 24 xnu-11417.140.69: bsd/sys/kern_memorystatus.h.
  check(memorystatus::kCmdConvertMemlimitMB == 28, "cmd 28 is MEMORYSTATUS_CMD_CONVERT_MEMLIMIT_MB");
  check(memorystatus::kBuffersizeMax == 65536, "MEMORYSTATUS_BUFFERSIZE_MAX is 65536");
  check(darwin::EPERM_ == 1 && darwin::ESRCH_ == 3 && darwin::EINVAL_ == 22 && darwin::ENOTSUP_ == 45,
        "Darwin errno values");

  // The firmware baseline default source: /defaults/kern.max_task_pmem in the iOS 18.6.2
  // DeviceTree is 3072 MB (0x00000c00, little endian). This is the baseline
  // max_task_footprint_mb, not a full per-task actual limit; a value outside int32 is not
  // a usable baseline.
  check(memorystatus::baseline_default_mb_from_u32(3072) == 3072, "3072 MB firmware baseline default");
  check(memorystatus::baseline_default_mb_from_u32(4096) == 4096, "4096 MB is representable");
  check(memorystatus::baseline_default_mb_from_u32(1) == 1, "1 MB is representable");
  check(memorystatus::baseline_default_mb_from_u32(0) == 0, "0 means no baseline default");
  check(memorystatus::baseline_default_mb_from_u32(0x80000000u) == 0, "out-of-range baseline rejected");
  check(memorystatus::baseline_default_mb_from_u32(0xffffffffu) == 0, "all-ones baseline rejected");

  // Strict DeviceTree u32 decoding: data must be exactly four bytes, little endian.
  {
    uint32_t v = 0;
    const uint8_t dtle[4] = {0x00, 0x0c, 0x00, 0x00}; // 3072 LE
    check(device_tree::u32_from_data(dtle, 4, &v) && v == 3072, "4-byte LE data decodes to 3072");
    const uint8_t one[4] = {0x01, 0x00, 0x00, 0x00};
    check(device_tree::u32_from_data(one, 4, &v) && v == 1, "4-byte LE data decodes to 1");
    const uint8_t longer[8] = {0x00, 0x0c, 0x00, 0x00, 0, 0, 0, 0};
    const uint8_t shorter[3] = {0x00, 0x0c, 0x00};
    v = 0xdeadbeef;
    check(!device_tree::u32_from_data(longer, 8, &v) && v == 0xdeadbeef, "8-byte data is not a u32");
    check(!device_tree::u32_from_data(shorter, 3, &v) && v == 0xdeadbeef, "3-byte data is not a u32");
    check(!device_tree::u32_from_data(nullptr, 4, &v), "null data rejected");
    check(!device_tree::u32_from_data(dtle, 4, nullptr), "null output rejected");
    check(device_tree::u32_from_data(shorter, 0, &v) == false, "empty data rejected");
  }
  // Numeric narrowing: reject float and anything wider than uint32_t.
  {
    uint32_t v = 0;
    check(device_tree::u32_from_number(3072, false, &v) && v == 3072, "numeric 3072");
    check(device_tree::u32_from_number(0xffffffffULL, false, &v) && v == 0xffffffffU, "numeric UINT32_MAX");
    v = 0xdeadbeef;
    check(!device_tree::u32_from_number(0x100000000ULL, false, &v) && v == 0xdeadbeef, "numeric > UINT32_MAX rejected");
    check(!device_tree::u32_from_number(UINT64_MAX, false, &v) && v == 0xdeadbeef, "numeric UINT64_MAX rejected");
    check(!device_tree::u32_from_number(3072, true, &v) && v == 0xdeadbeef, "float rejected");
    check(!device_tree::u32_from_number(3072, false, nullptr), "null numeric output rejected");
  }

  constexpr int32_t kBaseline = 3072; // iOS 18.6.2 DeviceTree baseline default (MB)
  constexpr int32_t kMax = 0x7fffffff;
  constexpr uint64_t kMaxU32 = 0xffffffffULL;

  // Positive limits are returned as-is (release kernel: no p_memlimit_increase).
  for (int32_t limit : {int32_t{1}, int32_t{512}, kBaseline, kMax}) {
    char what[96];
    snprintf(what, sizeof what, "positive limit %d", limit);
    expect(0, limit, memorystatus::convert_memlimit_mb(true, true, limit, 0, kBaseline), what);
  }
  // Positive limits do not depend on the baseline default being present.
  expect(0, 1024, memorystatus::convert_memlimit_mb(true, true, 1024, 0, 0), "positive limit without baseline");
  // Positive inputs are not silently clamped/truncated at the medium widths.
  expect(0, kBaseline, memorystatus::convert_memlimit_mb(true, true, kBaseline, 0, 0), "explicit 3072 unaffected by baseline");

  // 0, -1 and any other non-positive limit mean "task default active limit" in XNU; the
  // available model is the firmware baseline default (not a per-task actual limit).
  for (int32_t limit : {int32_t{0}, int32_t{-1}, int32_t{-2}, INT32_MIN}) {
    char what[96];
    snprintf(what, sizeof what, "baseline default for limit %d", limit);
    expect(0, kBaseline, memorystatus::convert_memlimit_mb(true, true, limit, 0, kBaseline), what);
  }
  // The baseline comes from the supplied firmware value, not a hardcoded number.
  expect(0, 4096, memorystatus::convert_memlimit_mb(true, true, -1, 0, 4096), "baseline uses supplied firmware value");
  expect(0, 2048, memorystatus::convert_memlimit_mb(true, true, 0, 0, 2048), "baseline uses supplied 2048");

  // No baseline model: report ENOTSUP instead of faking a success (0) or a limit.
  for (int32_t limit : {int32_t{0}, int32_t{-1}, int32_t{-2}, INT32_MIN}) {
    char what[96];
    snprintf(what, sizeof what, "no baseline model for %d -> ENOTSUP", limit);
    expect(darwin::ENOTSUP_, 0, memorystatus::convert_memlimit_mb(true, true, limit, 0, 0), what);
  }

  // Error precedence matches XNU: EPERM (auth) -> EINVAL (buffersize) -> ESRCH (proc_find).
  expect(darwin::EPERM_, 0, memorystatus::convert_memlimit_mb(false, true, 1024, 0, kBaseline), "not permitted: EPERM");
  expect(darwin::EPERM_, 0, memorystatus::convert_memlimit_mb(false, false, 0, 0, kBaseline), "not permitted beats ESRCH");
  expect(darwin::EPERM_, 0, memorystatus::convert_memlimit_mb(false, true, -1, 65537, kBaseline), "not permitted beats EINVAL");
  expect(darwin::EINVAL_, 0, memorystatus::convert_memlimit_mb(true, true, 1024, 65537, kBaseline), "buffersize 65537: EINVAL");
  expect(darwin::EINVAL_, 0, memorystatus::convert_memlimit_mb(true, false, 0, 65537, kBaseline), "EINVAL beats ESRCH");
  expect(darwin::ESRCH_, 0, memorystatus::convert_memlimit_mb(true, false, 1024, 0, kBaseline), "invalid PID: ESRCH");
  expect(darwin::ESRCH_, 0, memorystatus::convert_memlimit_mb(true, false, 0, 0, kBaseline), "ESRCH beats default");
  expect(darwin::ESRCH_, 0, memorystatus::convert_memlimit_mb(true, false, -1, 0, 0), "ESRCH beats ENOTSUP");

  // buffersize is checked at its full 64-bit ABI width: values above UINT32_MAX must not be
  // truncated to 0/65536 and accepted.
  expect(darwin::EINVAL_, 0, memorystatus::convert_memlimit_mb(true, true, 1024, 0x100000000ULL, kBaseline),
         "buffersize 2^32 rejected (no uint32 truncation)");
  expect(darwin::EINVAL_, 0, memorystatus::convert_memlimit_mb(true, true, 1024, kMaxU32 + 1, kBaseline),
         "buffersize UINT32_MAX+1 rejected");
  expect(darwin::EINVAL_, 0, memorystatus::convert_memlimit_mb(true, true, 1024, UINT64_MAX, kBaseline),
         "buffersize UINT64_MAX rejected");
  expect(darwin::EINVAL_, 0, memorystatus::convert_memlimit_mb(true, true, -1, 0x100000000ULL, kBaseline),
         "oversized buffersize rejected before default lookup");
  expect(0, 1024, memorystatus::convert_memlimit_mb(true, true, 1024, 65536, kBaseline), "buffersize exactly max accepted");
  expect(0, 1024, memorystatus::convert_memlimit_mb(true, true, 1024, 16, kBaseline), "small buffersize accepted");
  expect(0, kBaseline, memorystatus::convert_memlimit_mb(true, true, 0, 0, kBaseline), "buffersize 0 accepted for baseline");

  // PID validity is decided by the kernel before the helper; process_exists false covers
  // pid <= 0 and any PID proc_find cannot find, and those are ESRCH.
  expect(darwin::ESRCH_, 0, memorystatus::convert_memlimit_mb(true, false, 1, 0, kBaseline), "pid 0/negative/invalid -> ESRCH");

  if (failures) {
    fprintf(stderr, "memorystatustest: %d/%d failures\n", failures, checks);
    return 1;
  }
  printf("memorystatustest: %d/%d PASS\n", checks, checks);
  return 0;
}
