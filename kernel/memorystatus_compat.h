// SPDX-License-Identifier: GPL-3.0-or-later

// MEMORYSTATUS_CMD_CONVERT_MEMLIMIT_MB (memorystatus_control command 28), as Darwin 24
// (xnu-11417.140.69) defines it for iOS 18.6.2:
//   bsd/sys/kern_memorystatus.h:  #define MEMORYSTATUS_CMD_CONVERT_MEMLIMIT_MB 28
//   bsd/kern/kern_memorystatus.c:
//     case MEMORYSTATUS_CMD_CONVERT_MEMLIMIT_MB:
//       error = memorystatus_cmd_convert_memlimit_mb(args->pid, (int32_t)args->flags, ret);
//     - args: (command, pid, flags=limit MB as int32, buffer, buffersize). buffersize is
//       size_t (64-bit on arm64); the check is on that full ABI width, before any narrowing.
//     - pid is proc_find(pid): a missing process is ESRCH.
//     - limit is returned as the syscall return value in MB, not written to the buffer:
//       positive limit is the value itself (a DEVELOPMENT/DEBUG kernel adds
//       p_memlimit_increase; a RELEASE kernel does not); limit <= 0 means the task's default
//       active limit (memorystatus_get_default_task_active_limit). Its baseline is
//       max_task_footprint_mb, read from /defaults/kern.max_task_pmem via
//       TUNABLE_DT_WRITEABLE in osfmk/kern/task.c.
//     - memorystatus_control requires root or com.apple.private.memorystatus (EPERM), and
//       rejects buffersize > MEMORYSTATUS_BUFFERSIZE_MAX (65536) with EINVAL, before the
//       command's proc_find.
//
// iDroid has no per-task memlimit properties, entitlement increases (entitled_max_task_pmem
// / com.apple.developer.memory...), or dyld p_memlimit_increase. The default used here is
// the FIRMWARE BASELINE DEFAULT (/defaults/kern.max_task_pmem, 3072 MB on iOS 18.6.2 /
// 22G100), the non-entitled baseline max_task_footprint_mb; it is NOT a full per-task
// actual memory limit (a real task may have entitlement/per-task increases). When that
// property is absent there is no baseline model and the command reports ENOTSUP instead of
// inventing a limit or a fake success. Positive limits need no default model and are
// returned as the release kernel does.
#pragma once
#include <cstdint>

#include "darwin.h"

namespace idroid::memorystatus {

inline constexpr uint32_t kCmdConvertMemlimitMB = 28; // MEMORYSTATUS_CMD_CONVERT_MEMLIMIT_MB
inline constexpr uint64_t kBuffersizeMax = 65536;     // MEMORYSTATUS_BUFFERSIZE_MAX (size_t ABI)

struct ConvertResult {
  int error;    // 0, or a Darwin errno for Sys::fail
  int32_t mb;   // converted baseline/explicit limit in MB when error == 0
};

// A DeviceTree u32 /defaults/kern.max_task_pmem is MB in the range XNU's int32_t accepts;
// 0 (absent or out of range) means no modelled baseline default.
inline int32_t baseline_default_mb_from_u32(uint32_t mb) {
  return mb > 0 && mb <= 0x7fffffffU ? static_cast<int32_t>(mb) : 0;
}

// The command's ABI and error precedence, independent of kernel lookups:
//   EPERM (not root and no com.apple.private.memorystatus) -> EINVAL (full-width buffersize
//   > 65536) -> ESRCH (no such live PID) -> converted MB.
// `baseline_default_mb` must come from the firmware's /defaults/kern.max_task_pmem; 0 means
// the baseline default model is absent and a limit <= 0 returns ENOTSUP.
inline ConvertResult convert_memlimit_mb(bool permitted, bool process_exists, int32_t limit,
                                         uint64_t buffersize, int32_t baseline_default_mb) {
  if (!permitted) return {darwin::EPERM_, 0};
  if (buffersize > kBuffersizeMax) return {darwin::EINVAL_, 0};
  if (!process_exists) return {darwin::ESRCH_, 0};
  if (limit > 0) return {0, limit};
  if (baseline_default_mb > 0) return {0, baseline_default_mb};
  return {darwin::ENOTSUP_, 0};
}

}  // namespace idroid::memorystatus
