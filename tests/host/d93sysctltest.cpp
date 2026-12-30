// SPDX-License-Identifier: GPL-3.0-or-later

// R118-C Host test D93BSDsysctlTest: exercises kernel/bsd_sysctl.cpp through its real
// sysctlbyname() path with the D27/A15 and D93/A18 Pro Device Profiles, plus fail-closed
// handling of UNKNOWN fields and unknown models. Identity is supplied by a temporary root
// and the host supplies path::resolve and the few proc/memobj symbols the sysctl table
// references but this test does not exercise.
//
// Build (Host):
//   c++ -std=gnu++20 -O2 -fno-exceptions -fno-rtti tests/host/d93sysctltest.cpp \
//       kernel/device_profile.cpp kernel/commpage.cpp kernel/counter.cpp \
//       kernel/identity.cpp -o build/host/d93sysctltest
#include <cerrno>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sys/stat.h>
#include <sys/sysinfo.h>
#include <sys/wait.h>
#include <unistd.h>

#include "../../kernel/path.h"
#include "../../kernel/bsd_sysctl.cpp"

static std::string g_root;

namespace idroid::path {
int resolve(const char* guest, bool, char* host_out, char*, const char*, bool) {
  if (strcmp(guest, "/System/Library/Caches/idroid/identity") != 0) return ENOENT;
  int n = snprintf(host_out, kMax, "%s/System/Library/Caches/idroid/identity", g_root.c_str());
  return n > 0 && static_cast<size_t>(n) < kMax ? 0 : ENAMETOOLONG;
}
}  // namespace idroid::path

namespace idroid {
char g_exe_path[1024];
uint32_t g_log_mask = 0;
void logf(const char*, ...) {}
void fatal(const char* fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  vprintf(fmt, ap);
  va_end(ap);
  printf("\n");
  exit(1);
}
bool probes_configured() { return false; }

namespace device_identity {
const char* uuid_str() { return "6F1B2B7C-34A4-4E0C-9B0A-1D4D8E2A9C10"; }
}  // namespace device_identity

namespace vm {
void mark(uint64_t, uint64_t, bool) {}
}  // namespace vm

namespace memobj {
bool prepare_write(uint64_t, uint64_t) { return false; }
}  // namespace memobj

namespace proc {
static Cred g_cred{0, 0, 0, 0, 0, 0};
int32_t self_pid() { return 100; }
int32_t task_of_pid(int32_t pid) { return pid == 100 ? 0 : -1; }
Cred& cred() { return g_cred; }
int32_t memorystatus_level() { return 50; }
int32_t pgid_of(int32_t) { return 100; }
bool info_of_pid(int32_t, Info*) { return false; }
bool path_of(int32_t, char*, size_t) { return false; }
}  // namespace proc

namespace trap {
Sys resolve4(const uint64_t*) { return Sys::fail(darwin::ENOENT_); }
Sys net_mib(const int*, unsigned, uint64_t, uint64_t) { return Sys::fail(darwin::ENOENT_); }
}  // namespace trap
}  // namespace idroid

using namespace idroid;
using trap::Sys;

namespace {

int g_fails;
const char* g_case;

void check(bool ok, const char* what) {
  if (!ok) {
    fprintf(stderr, "FAIL [%s] %s\n", g_case, what);
    ++g_fails;
  }
}

void writeFile(const std::string& path, const std::string& body) {
  size_t slash = path.find_last_of('/');
  if (slash != std::string::npos) {
    std::string dir = path.substr(0, slash), cur;
    for (size_t i = 0; i < dir.size(); ++i) {
      cur.push_back(dir[i]);
      if (dir[i] == '/' && cur.size() > 1) mkdir(cur.c_str(), 0755);
    }
    mkdir(dir.c_str(), 0755);
  }
  FILE* f = fopen(path.c_str(), "w");
  if (!f) {
    perror(path.c_str());
    exit(2);
  }
  fwrite(body.data(), 1, body.size(), f);
  fclose(f);
}

Sys get(const char* name, void* out, size_t* len) {
  uint64_t a[6] = {reinterpret_cast<uint64_t>(name), strlen(name),
                   reinterpret_cast<uint64_t>(out), reinterpret_cast<uint64_t>(len), 0, 0};
  trap::Ctx ctx{};
  return trap::sysctlbyname(ctx, a);
}

bool getI64(const char* name, int64_t* out) {
  int64_t v = 0;
  size_t len = sizeof v;
  Sys s = get(name, &v, &len);
  if (s.err != 0) return false;
  if (len == 4) {
    int32_t i = 0;
    memcpy(&i, &v, sizeof i);
    v = i;
  } else if (len != 8) {
    return false;
  }
  *out = v;
  return true;
}

bool getU32(const char* name, uint32_t* out) {
  int64_t v = 0;
  if (!getI64(name, &v)) return false;
  *out = static_cast<uint32_t>(static_cast<int32_t>(v));
  return true;
}

bool getStr(const char* name, char* out, size_t cap) {
  memset(out, 0, cap);
  size_t len = cap;
  Sys s = get(name, out, &len);
  return s.err == 0;
}

bool missing(const char* name) {
  int64_t v = 0;
  size_t len = sizeof v;
  return get(name, &v, &len).err == darwin::ENOENT_;
}

int hostCpuCount() { return static_cast<int>(sysconf(_SC_NPROCESSORS_CONF)); }

int64_t hostMemSize() {
  struct sysinfo si {};
  sysinfo(&si);
  return static_cast<int64_t>(si.totalram) * si.mem_unit;
}

void checkD93() {
  uint32_t u = 0;
  int64_t i = 0;
  check(getU32("hw.cpufamily", &u) && u == 0x75d4acb9u, "D93 hw.cpufamily = TAHITI 0x75d4acb9");
  check(getU32("hw.cpufamily", &u) && u != 0xda33d83du, "D93 does not inherit A15 family");
  check(getI64("hw.cpusubfamily", &i) && i == 1, "D93 hw.cpusubfamily = 1");
  check(getI64("hw.cpusubfamily", &i) && i != 2, "D93 cpusubfamily differs from D27");
  check(getI64("hw.ncpu", &i) && i == 6, "D93 hw.ncpu = 6");
  check(getI64("hw.physicalcpu", &i) && i == 6, "D93 hw.physicalcpu = 6");
  check(getI64("hw.logicalcpu", &i) && i == 6, "D93 hw.logicalcpu = 6");
  check(getI64("hw.physicalcpu_max", &i) && i == 6, "D93 hw.physicalcpu_max = 6");
  check(getI64("hw.logicalcpu_max", &i) && i == 6, "D93 hw.logicalcpu_max = 6");
  check(getI64("hw.availcpu", &i) && i == 6, "D93 hw.availcpu = 6");
  check(getI64("hw.activecpu", &i) && i == 6, "D93 hw.activecpu = 6");
  check(getI64("hw.nperflevels", &i) && i == 2, "D93 hw.nperflevels = 2");

  char name[32];
  check(getStr("hw.perflevel0.name", name, sizeof name) && !strcmp(name, "Performance"),
        "D93 perflevel0 name = Performance");
  check(getStr("hw.perflevel1.name", name, sizeof name) && !strcmp(name, "Efficiency"),
        "D93 perflevel1 name = Efficiency");
  check(getI64("hw.perflevel0.physicalcpu", &i) && i == 2, "D93 perflevel0 physical = 2 (P)");
  check(getI64("hw.perflevel0.logicalcpu", &i) && i == 2, "D93 perflevel0 logical = 2");
  check(getI64("hw.perflevel0.physicalcpu_max", &i) && i == 2, "D93 perflevel0 physical_max = 2");
  check(getI64("hw.perflevel0.logicalcpu_max", &i) && i == 2, "D93 perflevel0 logical_max = 2");
  check(getI64("hw.perflevel1.physicalcpu", &i) && i == 4, "D93 perflevel1 physical = 4 (E)");
  check(getI64("hw.perflevel1.logicalcpu", &i) && i == 4, "D93 perflevel1 logical = 4");
  check(getI64("hw.perflevel1.physicalcpu_max", &i) && i == 4, "D93 perflevel1 physical_max = 4");
  check(getI64("hw.perflevel1.logicalcpu_max", &i) && i == 4, "D93 perflevel1 logical_max = 4");
  check(getI64("hw.perflevel0.cpusperl2", &i) && i == 2, "D93 perflevel0 cpusperl2 = 2");
  check(getI64("hw.perflevel1.cpusperl2", &i) && i == 4, "D93 perflevel1 cpusperl2 = 4");

  check(getI64("hw.l2cachesize", &i) && i == 0x400000, "D93 hw.l2cachesize = E-core 4 MiB");
  check(getI64("hw.perflevel0.l2cachesize", &i) && i == 0x1000000,
        "D93 perflevel0 (P) L2 = 16 MiB");
  check(getI64("hw.perflevel1.l2cachesize", &i) && i == 0x400000,
        "D93 perflevel1 (E) L2 = 4 MiB");
  check(getI64("hw.l2cachesize", &i) && i != 0x1000000 + 0x400000,
        "D93 global L2 is not the sum of clusters");
  check(missing("hw.l1icachesize"), "D93 unknown global hw.l1icachesize returns ENOENT");
  check(missing("hw.l1dcachesize"), "D93 unknown global hw.l1dcachesize returns ENOENT");
  check(missing("hw.perflevel0.l1icachesize"), "D93 unknown P L1I returns ENOENT");
  check(missing("hw.perflevel0.l1dcachesize"), "D93 unknown P L1D returns ENOENT");
  check(missing("hw.perflevel1.l1icachesize"), "D93 unknown E L1I returns ENOENT");
  check(missing("hw.perflevel1.l1dcachesize"), "D93 unknown E L1D returns ENOENT");
  check(getI64("hw.memsize", &i) && i == hostMemSize(), "D93 hw.memsize follows host memory");
  check(getI64("hw.cputype", &i) && i == 0x0100000C, "D93 hw.cputype unchanged");
  check(getI64("hw.cpusubtype", &i) && i == 2, "D93 hw.cpusubtype unchanged");
  check(getI64("hw.cachelinesize", &i) && i == 128, "D93 hw.cachelinesize unchanged");
  check(getI64("hw.pagesize", &i) && i == 16384, "D93 hw.pagesize unchanged");

  // Direct consistency with commpage: same family and CPU count from the same profile.
  commpage::install_for_model("iPhone17,1");
  uint32_t family = 0;
  uint8_t ncpu = 0;
  memcpy(&family, reinterpret_cast<const void*>(vm::kCommpage + 0x080), 4);
  memcpy(&ncpu, reinterpret_cast<const void*>(vm::kCommpage + 0x022), 1);
  check(family == u || family == 0x75d4acb9u, "D93 commpage family matches sysctl");
  check(ncpu == 6, "D93 commpage ncpu matches sysctl");
}

void checkD27() {
  uint32_t u = 0;
  int64_t i = 0;
  const int host = hostCpuCount();
  check(getU32("hw.cpufamily", &u) && u == 0xda33d83du, "D27 hw.cpufamily stays A15");
  check(getI64("hw.cpusubfamily", &i) && i == 2, "D27 hw.cpusubfamily stays 2");
  check(getI64("hw.ncpu", &i) && i == host, "D27 hw.ncpu stays host count");
  check(getI64("hw.physicalcpu", &i) && i == host, "D27 hw.physicalcpu stays host count");
  check(getI64("hw.logicalcpu", &i) && i == host, "D27 hw.logicalcpu stays host count");
  check(getI64("hw.physicalcpu_max", &i) && i == host, "D27 physicalcpu_max stays host count");
  check(getI64("hw.logicalcpu_max", &i) && i == host, "D27 logicalcpu_max stays host count");
  check(getI64("hw.availcpu", &i) && i == host, "D27 availcpu stays host count");
  check(getI64("hw.activecpu", &i) && i == host, "D27 activecpu stays host count");
  check(getI64("hw.nperflevels", &i) && i == 1, "D27 hw.nperflevels stays 1");
  check(getI64("hw.perflevel0.physicalcpu", &i) && i == host, "D27 perflevel0 physical stays host");
  check(getI64("hw.perflevel0.logicalcpu", &i) && i == host, "D27 perflevel0 logical stays host");
  check(getI64("hw.perflevel0.physicalcpu_max", &i) && i == host, "D27 perflevel0 physical_max stays host");
  check(getI64("hw.perflevel0.logicalcpu_max", &i) && i == host, "D27 perflevel0 logical_max stays host");
  check(getI64("hw.l1icachesize", &i) && i == 131072, "D27 hw.l1icachesize stays 128 KiB");
  check(getI64("hw.l1dcachesize", &i) && i == 65536, "D27 hw.l1dcachesize stays 64 KiB");
  check(getI64("hw.l2cachesize", &i) && i == 4194304, "D27 hw.l2cachesize stays 4 MiB");
  check(missing("hw.perflevel0.name"), "D27 gains no perflevel0.name key");
  check(missing("hw.perflevel0.l1icachesize"), "D27 gains no perflevel0 L1I key");
  check(missing("hw.perflevel0.l2cachesize"), "D27 gains no perflevel0 L2 key");
  check(missing("hw.perflevel0.cpusperl2"), "D27 gains no cpusperl2 key");
  check(missing("hw.perflevel1.physicalcpu"), "D27 has no perflevel1 key");
  check(missing("hw.perflevel1.l2cachesize"), "D27 has no perflevel1 L2 key");
  check(getI64("hw.memsize", &i) && i == hostMemSize(), "D27 hw.memsize follows host memory");

  commpage::install_for_model("iPhone14,7");
  uint32_t family = 0;
  uint8_t ncpu = 0, clusters = 1;
  memcpy(&family, reinterpret_cast<const void*>(vm::kCommpage + 0x080), 4);
  memcpy(&ncpu, reinterpret_cast<const void*>(vm::kCommpage + 0x022), 1);
  memcpy(&clusters, reinterpret_cast<const void*>(vm::kCommpage + 0x02F), 1);
  check(family == 0xda33d83du, "D27 commpage family stays A15");
  check(ncpu == host, "D27 commpage ncpu stays host");
  check(clusters == 1, "D27 commpage clusters stays 1");
}

void checkUnknown() {
  int64_t i = 0;
  check(missing("hw.cpufamily"), "unknown model hw.cpufamily returns ENOENT (no A15 fallback)");
  check(missing("hw.cpusubfamily"), "unknown model hw.cpusubfamily returns ENOENT");
  check(missing("hw.ncpu"), "unknown model hw.ncpu returns ENOENT");
  check(missing("hw.nperflevels"), "unknown model hw.nperflevels returns ENOENT");
  check(missing("hw.l1icachesize"), "unknown model cache returns ENOENT");
  check(getI64("hw.memsize", &i) && i == hostMemSize(), "unknown model hw.memsize still host");
}

template <typename Fn>
bool runCase(const std::string& name, const std::string& identityBody, Fn fn) {
  char tmpl[] = "/tmp/idroid-cpu-sysctl-XXXXXX";
  char* root = mkdtemp(tmpl);
  if (!root) {
    perror("mkdtemp");
    return false;
  }
  if (!identityBody.empty()) writeFile(std::string(root) + "/System/Library/Caches/idroid/identity", identityBody);
  fflush(stdout);
  fflush(stderr);
  pid_t pid = fork();
  if (pid == 0) {
    g_root = root;
    g_case = name.c_str();
    g_fails = 0;
    fn();
    fflush(stdout);
    _exit(g_fails ? 1 : 0);
  }
  int status = 0;
  const bool ok = pid > 0 && waitpid(pid, &status, 0) == pid &&
                  WIFEXITED(status) && WEXITSTATUS(status) == 0;
  printf("%-38s %s\n", name.c_str(), ok ? "PASS" : "FAIL");
  return ok;
}

}  // namespace

int main() {
  int fails = 0;
  if (!runCase("D93BSDsysctlTest", "machine=iPhone17,1\nboard=D93AP\ntarget_type=D93\n", checkD93)) ++fails;
  if (!runCase("D27BSDsysctlRegression", "", checkD27)) ++fails;
  if (!runCase("D93UnknownModelSysctlRejected", "machine=iPhone99,9\nboard=X\n", checkUnknown)) ++fails;
  return fails != 0;
}
