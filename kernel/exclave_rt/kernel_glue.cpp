// SPDX-License-Identifier: GPL-3.0-or-later
#include "kernel_glue.h"

#include "log.h"
#include "trap.h"
#include "trap88.h"

#include <ctime>
#include <cstdio>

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
  // t= is this kernel process's CLOCK_MONOTONIC, the same clock the guest
  // stdio lines print as t=..., so trap 88 calls and guest messages can be put
  // on one timeline (FIX-08.18 P1-B). detail is the guest's own lookup name.
  struct timespec ts {};
  clock_gettime(CLOCK_MONOTONIC, &ts);
  char name[104];
  size_t n = out.detail.size() < 96 ? out.detail.size() : 96;
  size_t j = 0;
  for (size_t i = 0; i < n; i++) {
    const unsigned char c = static_cast<unsigned char>(out.detail[i]);
    name[j++] = (c >= 0x20 && c < 0x7f) ? static_cast<char>(c) : '?';
  }
  name[j] = 0;
  logf("exclave: trap88 t=%lld.%03lld pid=%d selector=%#llx kr=%llu (%s)%s%s%s", static_cast<long long>(ts.tv_sec),
       static_cast<long long>(ts.tv_nsec / 1000000), pid, static_cast<unsigned long long>(a[1]),
       static_cast<unsigned long long>(out.kr), out.note, j ? " name=\"" : "", j ? name : "", j ? "\"" : "");
  return out.kr;
}

void exclave_pid_exit(int32_t pid) {
  dispatcher().pid_exit(static_cast<uint32_t>(pid));
}

void exclave_note_spawn_conclave(int32_t pid, const char* conclave_id) {
  const char* id = conclave_id ? conclave_id : "";
  dispatcher().note_spawn_conclave(static_cast<uint32_t>(pid), id);
  logf("exclave: posix_spawn pid=%d requested conclave_id=\"%s\" (no xnuproxy CONCLAVEMANAGER table: task not bound)",
       pid, id);
}

}  // namespace idroid
