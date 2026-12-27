// SPDX-License-Identifier: GPL-3.0-or-later
#include "kernel_glue.h"

#include "log.h"
#include "trap.h"
#include "trap88.h"

namespace {
using namespace idroid::exclave_rt;

// Intentionally leaked: the runtime lives for the whole kernel process and
// must not be destroyed by static destructors while guest threads still run.
Runtime& runtime() {
  static Runtime* rt = new Runtime();
  return *rt;
}
Trap88& dispatcher() {
  static Trap88* t = new Trap88(runtime());
  return *t;
}
bool guest_copy_in(void*, void* dst, uint64_t src, size_t n) {
  return idroid::trap::copy_in(dst, src, n);
}
bool guest_copy_out(void*, uint64_t dst, const void* src, size_t n) {
  return idroid::trap::copy_out(dst, src, n);
}
}  // namespace

namespace idroid {

uint64_t exclave_ctl_trap(const uint64_t* a, int32_t pid) {
  GuestMemory mem{nullptr, guest_copy_in, guest_copy_out};
  const TrapOutcome out = dispatcher().ctl(static_cast<uint32_t>(pid), a, mem);
  // Always logged (one line per guest call): trap 88 traffic is rare (one
  // launch attempt per backboardd generation) and is the primary evidence
  // that the dispatcher, not the default KERN_NOT_SUPPORTED path, answered.
  logf("exclave: trap88 pid=%d selector=%#llx kr=%llu (%s)", pid, static_cast<unsigned long long>(a[1]),
       static_cast<unsigned long long>(out.kr), out.note);
  return out.kr;
}

void exclave_pid_exit(int32_t pid) {
  dispatcher().pid_exit(static_cast<uint32_t>(pid));
}

}  // namespace idroid
