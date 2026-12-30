// SPDX-License-Identifier: GPL-3.0-or-later

// R118-C Host tests for the A18 Pro (D93) CPU profile and the D27/A15 regression baseline.
// Covers the independently named checks D93CpuProfileTest, D93CpuFamilyTest,
// D93CpuSubfamilyTest, D93CpuTopologyTest, D93PerformanceLevelTest, D93L2CacheTest,
// D93CommpageTest, D93UnknownCpuFieldRejectedTest and D27 regression.
//
// Build (Host):
//   c++ -std=gnu++20 -O2 -fno-exceptions -fno-rtti tests/host/cpuprofiletest.cpp \
//       kernel/device_profile.cpp kernel/commpage.cpp kernel/counter.cpp \
//       kernel/identity.cpp -o build/host/cpuprofiletest
#include <cerrno>
#include <csignal>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <sys/wait.h>
#include <unistd.h>

#include "../../kernel/commpage.h"
#include "../../kernel/device_profile.h"
#include "../../kernel/identity.h"
#include "../../kernel/path.h"
#include "../../kernel/vm.h"

// Host test supplies path::resolve (identity.cpp only); the commpage tests select the
// profile explicitly with install_for_model().
namespace idroid::path {
int resolve(const char*, bool, char*, char*, const char*, bool) { return ENOENT; }
}  // namespace idroid::path

// What commpage.cpp needs of the rest of ikernel.
namespace idroid {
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
namespace vm {
void mark(uint64_t, uint64_t, bool) {}
}  // namespace vm
}  // namespace idroid

using namespace idroid;
using namespace idroid::device_profile;

namespace {

int g_fails;
const char* g_case;

void check(bool ok, const char* what) {
  if (!ok) {
    fprintf(stderr, "FAIL [%s] %s\n", g_case, what);
    ++g_fails;
  }
}

template <typename T>
T read_page(uint64_t page, uint32_t off) {
  T v{};
  memcpy(&v, reinterpret_cast<const void*>(page + off), sizeof v);
  return v;
}

void testD93Profile() {
  const Profile* p = for_model("iPhone17,1");
  check(p != nullptr, "iPhone17,1 selects a profile");
  if (!p) return;
  check(strcmp(p->id, "D93") == 0, "profile id is D93");
  check(strcmp(p->product_type, "iPhone17,1") == 0, "ProductType is iPhone17,1");
  check(strcmp(p->board_config, "D93AP") == 0, "board config is D93AP");
  check(p->chip_id == 0x8140, "ChipID is 0x8140");
  check(p->board_id == 0x0C, "BoardID is 0x0C");
  check(p->enabled, "D93 profile enabled");
  check(p->cpu.present, "D93 CPU profile present");
  char why[160];
  check(cpu_profile_consistent(p->cpu, why, sizeof why), "D93 CPU profile consistent");
  check(p == d93(), "for_model == d93()");
  check(cpu_profile_for_model("iPhone17,1") == &p->cpu, "cpu_profile_for_model returns D93 cpu");
}

void testD93Family() {
  const Profile* p = d93();
  check(p->cpu.family_known, "A18 Pro family known");
  check(p->cpu.family == 0x75d4acb9u, "A18 Pro hw.cpufamily = TAHITI 0x75d4acb9");
  check(p->cpu.family == kCpuFamilyTahiti, "family matches TAHITI constant");
  check(p->cpu.family != kCpuFamilyBlizzardAvalanche, "D93 does not inherit A15 family");
  check(p->cpu.family != 0, "family is not zero");
}

void testD93Subfamily() {
  const Profile* p = d93();
  check(p->cpu.subfamily_known, "A18 Pro subfamily known");
  check(p->cpu.subfamily == 1, "A18 Pro hw.cpusubfamily = CPUSUBFAMILY_ARM_HP 1");
  check(p->cpu.subfamily == kCpuSubfamilyArmHp, "subfamily matches ARM_HP");
  check(p->cpu.subfamily != d27()->cpu.subfamily, "D93 subfamily differs from D27 baseline (2)");
}

void testD93Topology() {
  const auto& c = d93()->cpu;
  check(c.e_cores == 4, "D93 E-core count = 4");
  check(c.p_cores == 2, "D93 P-core count = 2");
  check(c.physical_cores == 6, "D93 physical core count = 6");
  check(c.logical_cores == 6, "D93 logical core count = 6");
  check(c.clusters == 2, "D93 CPU clusters = 2");
  check(c.e_cores + c.p_cores == c.physical_cores, "2P + 4E sums to 6");
  check(c.logical_cores == c.physical_cores, "no SMT: logical == physical");
  check(c.topology_known, "topology marked DeviceTree-confirmed");
  check(!c.legacy_host_counts, "D93 does not use host CPU counts");
}

void testD93PerfLevels() {
  const auto& c = d93()->cpu;
  check(c.nperflevels == 2, "D93 hw.nperflevels = 2");
  check(strcmp(c.perflevels[0].name, "Performance") == 0, "perflevel0 name Performance");
  check(strcmp(c.perflevels[1].name, "Efficiency") == 0, "perflevel1 name Efficiency");
  check(c.perflevels[0].physical_cores == 2 && c.perflevels[0].logical_cores == 2,
        "perflevel0 is the 2 P cores");
  check(c.perflevels[1].physical_cores == 4 && c.perflevels[1].logical_cores == 4,
        "perflevel1 is the 4 E cores");
  check(c.perflevels[0].cpus_per_l2 == 2, "perflevel0 cpusperl2 = 2");
  check(c.perflevels[1].cpus_per_l2 == 4, "perflevel1 cpusperl2 = 4");
  check(c.perflevels[0].physical_cores + c.perflevels[1].physical_cores == c.physical_cores,
        "perflevels partition the 6 cores");
  check(c.extended_perflevel_sysctl, "D93 exposes extended perflevel sysctl surface");
  const auto& legacy = d27()->cpu;
  check(legacy.nperflevels == 1, "D27 nperflevels stays 1");
  check(legacy.legacy_host_counts, "D27 keeps host counts");
  check(!legacy.extended_perflevel_sysctl, "D27 does not gain new perflevel keys");
}

void testD93L2() {
  const auto& c = d93()->cpu;
  check(c.perflevels[0].l2_known && c.perflevels[0].l2_cache == 0x1000000ull,
        "D93 P-core L2 = 16 MiB (l2-cache-size-h17p)");
  check(c.perflevels[1].l2_known && c.perflevels[1].l2_cache == 0x400000ull,
        "D93 E-core L2 = 4 MiB (l2-cache-size)");
  check(c.l2_known && c.l2_cache == 0x400000ull,
        "D93 global hw.l2cachesize = lowest perflevel = 4 MiB");
  check(c.l2_cache != c.perflevels[0].l2_cache + c.perflevels[1].l2_cache,
        "global L2 is not the sum of the two clusters");
  check(!c.l1i_known && !c.l1d_known, "D93 L1 sizes stay UNKNOWN");
  check(c.l1i_cache == 0 && c.l1d_cache == 0, "D93 unknown L1 values are zero, not A15");
  check(!c.perflevels[0].l1i_known && !c.perflevels[0].l1d_known, "P L1 remains UNKNOWN");
  check(!c.perflevels[1].l1i_known && !c.perflevels[1].l1d_known, "E L1 remains UNKNOWN");
  const auto& legacy = d27()->cpu;
  check(legacy.l1i_known && legacy.l1i_cache == 131072, "D27 L1I stays 128 KiB");
  check(legacy.l1d_known && legacy.l1d_cache == 65536, "D27 L1D stays 64 KiB");
  check(legacy.l2_known && legacy.l2_cache == 4194304, "D27 L2 stays 4 MiB");
}

bool run_model_commpage(const char* model, uint32_t family, int expected_ncpu,
                        int expected_clusters, const char* what) {
  g_case = what;
  g_fails = 0;
  fflush(stdout);
  fflush(stderr);
  pid_t pid = fork();
  if (pid == 0) {
    commpage::install_for_model(model);
    const uint64_t rw = vm::kCommpage, ro = vm::kCommpageRo;
    check(read_page<uint32_t>(rw, 0x080) == family, "rw commpage CPUFAMILY");
    check(read_page<uint32_t>(ro, 0x080) == family, "ro commpage CPUFAMILY");
    check(read_page<uint8_t>(rw, 0x022) == expected_ncpu, "rw _COMM_PAGE_NCPUS");
    check(read_page<uint8_t>(ro, 0x022) == expected_ncpu, "ro _COMM_PAGE_NCPUS");
    check(read_page<uint8_t>(rw, 0x02F) == expected_clusters, "rw _COMM_PAGE_CPU_CLUSTERS");
    check(read_page<uint8_t>(rw, 0x034) == expected_ncpu, "rw active CPUs");
    check(read_page<uint8_t>(rw, 0x035) == expected_ncpu, "rw physical CPUs");
    check(read_page<uint8_t>(rw, 0x036) == expected_ncpu, "rw logical CPUs");
    const uint64_t caps = read_page<uint64_t>(rw, 0x010);
    check(((caps >> 16) & 0xFF) == static_cast<uint64_t>(expected_ncpu),
          "cpu_capabilities64 kNumCPUs bits");
    check(!memcmp(reinterpret_cast<const void*>(rw), "commpage 64-bit", 16), "rw signature");
    check(!memcmp(reinterpret_cast<const void*>(ro), "commpage 64-bit", 16), "ro signature");
    fflush(stdout);
    _exit(g_fails ? 1 : 0);
  }
  int status = 0;
  const bool ok = pid > 0 && waitpid(pid, &status, 0) == pid && WIFEXITED(status) && WEXITSTATUS(status) == 0;
  return ok;
}

void testD93Commpage() {
  check(run_model_commpage("iPhone17,1", 0x75d4acb9u, 6, 2, "D93CommpageTest"),
        "D93CommpageTest: A18 family, 6 CPUs, 2 clusters");
  const int host_ncpu = static_cast<int>(sysconf(_SC_NPROCESSORS_CONF));
  check(run_model_commpage("iPhone14,7", 0xda33d83du, host_ncpu, 1, "D27CommpageRegression"),
        "D27CommpageRegression: A15 family, host CPUs, 1 cluster");

  // Unknown models must fail closed in commpage, never fall back to D27/A15.
  int pipefd[2];
  check(pipe(pipefd) == 0, "pipe for fatal capture");
  fflush(stdout);
  fflush(stderr);
  pid_t pid = fork();
  if (pid == 0) {
    dup2(pipefd[1], STDOUT_FILENO);
    close(pipefd[0]);
    close(pipefd[1]);
    commpage::install_for_model("iPhone99,9");
    _exit(0);
  }
  close(pipefd[1]);
  char out[256] = {};
  ssize_t n = read(pipefd[0], out, sizeof out - 1);
  close(pipefd[0]);
  int status = 0;
  waitpid(pid, &status, 0);
  check(n > 0 && strstr(out, "unknown or disabled device profile") != nullptr,
        "D93CommpageTest: unknown model is refused");
  check(WIFEXITED(status) && WEXITSTATUS(status) != 0,
        "D93CommpageTest: unknown model does not install a commpage");
}

void testUnknownFieldsRejected() {
  const CpuProfile base = d93()->cpu;
  char why[160];
  check(cpu_profile_consistent(base, why, sizeof why), "base D93 CPU profile is consistent");

  CpuProfile c = base;
  c.family_known = false;
  check(!cpu_profile_consistent(c, why, sizeof why) && strstr(why, "family is UNKNOWN"),
        "unverified CPU family is rejected");
  c = base; c.family = 0;
  check(!cpu_profile_consistent(c, why, sizeof why), "zero CPU family is rejected");
  c = base; c.subfamily_known = false;
  check(!cpu_profile_consistent(c, why, sizeof why) && strstr(why, "subfamily is UNKNOWN"),
        "unverified CPU subfamily is rejected");
  c = base; c.e_cores = 3;
  check(!cpu_profile_consistent(c, why, sizeof why), "E+P mismatch is rejected");
  c = base; c.logical_cores = 12;
  check(!cpu_profile_consistent(c, why, sizeof why), "SMT-like logical count is rejected");
  c = base; c.nperflevels = 3;
  check(!cpu_profile_consistent(c, why, sizeof why), "nperflevels > 2 is rejected");
  c = base; c.perflevels[1].physical_cores = 3; c.perflevels[1].logical_cores = 3;
  check(!cpu_profile_consistent(c, why, sizeof why), "perflevel sum mismatch is rejected");
  c = base; c.perflevels[0].l2_known = true; c.perflevels[0].l2_cache = 0;
  check(!cpu_profile_consistent(c, why, sizeof why), "known zero L2 is rejected");
  c = base; c.l2_cache = 0x1000000;
  check(!cpu_profile_consistent(c, why, sizeof why), "global L2 not matching lowest perflevel is rejected");
  c = base; c.feature_flags = 0;
  check(!cpu_profile_consistent(c, why, sizeof why), "zero feature flags rejected");
  c = base; c.feature_flags = 0x80000000u;
  check(!cpu_profile_consistent(c, why, sizeof why), "unknown feature flag bits rejected");
  c = base; c.legacy_host_counts = true;
  check(!cpu_profile_consistent(c, why, sizeof why), "legacy host counts with nperflevels=2 rejected");
  c = base; c.present = false;
  check(!cpu_profile_consistent(c, why, sizeof why), "missing CPU profile rejected");

  check(cpu_profile_for_model("iPhone99,9") == nullptr, "unknown model has no CPU profile");
  check(cpu_profile_for_model(nullptr) == nullptr, "null ProductType has no CPU profile");
  check(for_model("iPhone99,9") == nullptr, "unknown model is refused, not D27");
  const Profile* d = for_model("iPhone14,7");
  check(d != nullptr && strcmp(d->id, "D27") == 0, "iPhone14,7 still selects D27");
}

void testD27Regression() {
  const Profile* p = for_model("iPhone14,7");
  check(p != nullptr && p == d27(), "iPhone14,7 selects D27");
  const auto& c = p->cpu;
  check(c.family_known && c.family == 0xda33d83du, "D27 A15 family unchanged");
  check(c.subfamily_known && c.subfamily == 2, "D27 cpusubfamily unchanged (2)");
  check(c.nperflevels == 1, "D27 perflevels unchanged (1)");
  check(c.legacy_host_counts, "D27 keeps host core counts");
  check(!c.extended_perflevel_sysctl, "D27 perflevel sysctl surface unchanged");
  check(c.l1i_known && c.l1i_cache == 131072, "D27 L1I unchanged");
  check(c.l1d_known && c.l1d_cache == 65536, "D27 L1D unchanged");
  check(c.l2_known && c.l2_cache == 4194304, "D27 L2 unchanged");
  char why[160];
  check(cpu_profile_consistent(c, why, sizeof why), "D27 CPU profile consistent");
}

int g_main_fails;

void run(const char* name, void (*fn)()) {
  g_case = name;
  g_fails = 0;
  fflush(stdout);
  fflush(stderr);
  pid_t pid = fork();
  if (pid == 0) {
    fn();
    fflush(stdout);
    _exit(g_fails ? 1 : 0);
  }
  int status = 0;
  const bool ok = pid > 0 && waitpid(pid, &status, 0) == pid && WIFEXITED(status) && WEXITSTATUS(status) == 0;
  printf("%-38s %s\n", name, ok ? "PASS" : "FAIL");
  if (!ok) ++g_main_fails;
}

}  // namespace

int main() {
  g_fails = 0;
  g_main_fails = 0;
  run("D93CpuProfileTest", testD93Profile);
  run("D93CpuFamilyTest", testD93Family);
  run("D93CpuSubfamilyTest", testD93Subfamily);
  run("D93CpuTopologyTest", testD93Topology);
  run("D93PerformanceLevelTest", testD93PerfLevels);
  run("D93L2CacheTest", testD93L2);
  run("D93CommpageTest", testD93Commpage);
  run("D93UnknownCpuFieldRejectedTest", testUnknownFieldsRejected);
  run("D27CpuRegressionTest", testD27Regression);
  return g_main_fails != 0;
}
