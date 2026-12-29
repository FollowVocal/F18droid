// SPDX-License-Identifier: GPL-3.0-or-later

// Host test of kernel/identity.cpp: the upstream defaults, the version-only identity file
// fwprep writes for a verified iOS 18.6.2 / 22G100 root (os_version, os_build, os_release,
// kern_version), device identity fields preserved, and malformed/missing input fallback.
// The firmware version strings come from the root's SystemVersion.plist and kernelcache;
// identity.cpp reads only the file beside the registry.
//   c++ -std=gnu++20 -O2 -fno-exceptions -fno-rtti tests/host/identitytest.cpp \
//       kernel/identity.cpp kernel/device_profile.cpp -o build/host/identitytest
//
// This host test supplies path::resolve itself (only the identity path is mapped into a
// temporary root), so it links kernel/identity.cpp alone and runs on macOS or arm64 Linux:
// kernel/path.cpp and kernel/darwin.cpp carry host-Linux xattr/syscall code.
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#include "../../kernel/identity.h"
#include "../../kernel/path.h"

using namespace idroid;

// The temporary root the child's path::resolve is pointed at.
static std::string g_root;

namespace idroid::path {
int resolve(const char* guest, bool, char* host_out, char*, const char*, bool) {
  if (strcmp(guest, "/System/Library/Caches/idroid/identity") != 0) return ENOENT;
  int n = snprintf(host_out, kMax, "%s/System/Library/Caches/idroid/identity", g_root.c_str());
  return n > 0 && static_cast<size_t>(n) < kMax ? 0 : ENAMETOOLONG;
}
}  // namespace idroid::path

static const char* kIOS18KernelVersion =
    "Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110";
static const char* kIOS27KernelVersion =
    "Darwin Kernel Version 27.2.0: Tue Oct 13 21:26:30 PDT 2026; root:xnu-13432.42.3~28/RELEASE_ARM64_T8110";

static int failures;
static const char* current;

static void check(bool ok, const char* what) {
  if (ok) return;
  fprintf(stderr, "FAIL [%s] %s\n", current, what);
  ++failures;
}
static void checkStr(const char* got, const char* want, const char* what) {
  if (strcmp(got, want) == 0) return;
  fprintf(stderr, "FAIL [%s] %s: got \"%s\" want \"%s\"\n", current, what, got, want);
  ++failures;
}

static void writeFile(const std::string& path, const std::string& body) {
  size_t slash = path.find_last_of('/');
  if (slash != std::string::npos) {
    std::string dir = path.substr(0, slash);
    std::string cur;
    for (size_t i = 0; i < dir.size(); ++i) {
      cur.push_back(dir[i]);
      if (dir[i] == '/' && cur.size() > 1) mkdir(cur.c_str(), 0755);
    }
    if (!dir.empty()) mkdir(dir.c_str(), 0755);
  }
  FILE* f = fopen(path.c_str(), "w");
  if (!f) {
    perror(path.c_str());
    exit(2);
  }
  fwrite(body.data(), 1, body.size(), f);
  fclose(f);
}

static void expectDefaults(const identity::Identity& id) {
  checkStr(id.machine, "iPhone14,7", "machine default");
  checkStr(id.board, "D27AP", "board default");
  checkStr(id.target_type, "D27", "target_type default");
  checkStr(id.hostname, "iPhone", "hostname default");
  checkStr(id.os_build, "24B156", "os_build default");
  checkStr(id.os_version, "27.2.1", "os_version default");
  checkStr(id.os_release, "27.2.0", "os_release default");
  checkStr(id.kern_version, kIOS27KernelVersion, "kern_version default");
  check(identity::phone(), "phone default");
  check(identity::ios(), "ios default");
  check(identity::display_scale() == 3, "display_scale default");
}

// Each case gets a fresh process, because identity::get() is cached once per process.
static void runCase(const char* name, const std::string& identityBody, void (*checkFn)(const identity::Identity&)) {
  current = name;
  char tmpl[] = "/tmp/idroid-identity-XXXXXX";
  char* root = mkdtemp(tmpl);
  if (!root) {
    perror("mkdtemp");
    exit(2);
  }
  if (!identityBody.empty()) writeFile(std::string(root) + "/System/Library/Caches/idroid/identity", identityBody);
  pid_t pid = fork();
  if (pid < 0) {
    perror("fork");
    exit(2);
  }
  if (pid == 0) {
    g_root = root;
    const identity::Identity& id = identity::get();
    checkFn(id);
    if (failures) {
      fprintf(stderr, "case %s: %d failures\n", name, failures);
      _exit(1);
    }
    printf("ok %s\n", name);
    fflush(stdout);
    _exit(0);
  }
  int status = 0;
  if (waitpid(pid, &status, 0) < 0) {
    perror("waitpid");
    exit(2);
  }
  if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
    fprintf(stderr, "FAIL case %s (status %d)\n", name, status);
    std::exit(1);
  }
}

static void checkDefaultsCase(const identity::Identity& id) { expectDefaults(id); }

static void checkIOS18(const identity::Identity& id) {
  // Device identity defaults are unchanged: the identity file contains no device fields.
  checkStr(id.machine, "iPhone14,7", "machine stays default");
  checkStr(id.board, "D27AP", "board stays default");
  checkStr(id.target_type, "D27", "target_type stays default");
  checkStr(id.hostname, "iPhone", "hostname stays default");
  checkStr(id.os_version, "18.6.2", "os_version");
  checkStr(id.os_build, "22G100", "os_build");
  checkStr(id.os_release, "24.6.0", "os_release");
  checkStr(id.kern_version, kIOS18KernelVersion, "kern_version");
  check(identity::phone(), "phone");
  check(identity::ios(), "ios");
  check(identity::display_scale() == 3, "display_scale");
}

static void checkIOS18Merged(const identity::Identity& id) {
  // Existing device identity and panel lines are preserved; only the version fields change.
  checkStr(id.machine, "iPhone14,7", "machine preserved");
  checkStr(id.board, "D27AP", "board preserved");
  checkStr(id.target_type, "D27", "target_type preserved");
  checkStr(id.hostname, "iPhone", "hostname preserved");
  check(id.panel_width == 1170 && id.panel_height == 2532 && id.panel_ppi == 460, "panel preserved");
  checkStr(id.os_version, "18.6.2", "os_version");
  checkStr(id.os_build, "22G100", "os_build");
  checkStr(id.os_release, "24.6.0", "os_release");
  checkStr(id.kern_version, kIOS18KernelVersion, "kern_version");
}

static void checkPartial(const identity::Identity& id) {
  // Unknown keys and a malformed line are ignored; absent fields keep their defaults.
  checkStr(id.os_version, "18.6.2", "os_version");
  checkStr(id.os_build, "22G100", "os_build");
  checkStr(id.os_release, "24.6.0", "os_release");
  checkStr(id.kern_version, kIOS27KernelVersion, "absent kern_version keeps default");
  checkStr(id.machine, "iPhone14,7", "machine default");
}

static void checkEmptyValues(const identity::Identity& id) {
  // Empty values are ignored, so nothing is overwritten with an empty string.
  checkStr(id.os_version, "27.2.1", "empty os_version ignored");
  checkStr(id.os_build, "24B156", "empty os_build ignored");
  checkStr(id.os_release, "27.2.0", "empty os_release ignored");
  checkStr(id.kern_version, kIOS27KernelVersion, "empty kern_version ignored");
}

static void checkTruncated(const identity::Identity& id) {
  // A truncated file without a key=value line leaves every default in place.
  expectDefaults(id);
}

static void checkPhoneDisplay(const identity::Identity& id) {
  // Upstream #1860/#1896: configure_display accepts canonical widths 320/346/390/406/460/520,
  // scale 2/3, even-point heights from stock through 21:9, and rejects everything else.
  check(id.panel_width == 1170 && id.panel_height == 2532 && id.panel_ppi == 460,
        "initial zero-host panel defaults");
  check(identity::display_scale() == 3, "initial scale");
  check(identity::configure_display("1170x2604@3"), "tall 390@3 accepted");
  check(id.panel_width == 1170 && id.panel_height == 2604 && id.panel_ppi == 460,
        "tall 390@3 geometry");
  check(identity::display_scale() == 3, "tall 390@3 scale");
  check(identity::configure_display("1218x2634@3"), "406@3 stock accepted");
  check(id.panel_width == 1218 && id.panel_height == 2634 && id.panel_ppi == 479,
        "406@3 stock geometry");
  check(identity::configure_display("1218x2706@3"), "406@3 tall accepted");
  check(id.panel_width == 1218 && id.panel_height == 2706, "406@3 tall geometry");
  check(identity::configure_display("1170x2730@3"), "21:9 upper bound accepted");
  check(identity::display_scale() == 3, "21:9 scale");
  check(!identity::configure_display("1170x2732@3"), "above 21:9 rejected");
  check(!identity::configure_display("1170x2596@3"), "height not multiple of 2*scale rejected");
  check(identity::configure_display("1170x2598@3"), "even-point 20:9 height accepted");
  check(identity::configure_display("780x1688@2"), "390@2 stock accepted");
  check(id.panel_width == 780 && id.panel_height == 1688 && identity::display_scale() == 2,
        "390@2 geometry and scale");
  check(identity::configure_display("780x1736@2"), "390@2 tall accepted");
  check(!identity::configure_display("780x1738@2"), "390@2 bad parity rejected");
  check(identity::configure_display("1080x2340@3"), "D27 optional 360@3 accepted");
  check(id.panel_width == 1080 && id.panel_height == 2340 && id.panel_ppi == 425,
        "D27 360@3 geometry/ppi");
  check(!identity::configure_display("1080x2334@3"), "D27 360 shorter than stock rejected");
  check(!identity::configure_display("1170x2532@4"), "scale 4 rejected");
  check(!identity::configure_display("999x2532@3"), "unknown width rejected");
  check(!identity::configure_display("abc"), "malformed spec rejected");
}

static void checkD93(const identity::Identity& id) {
  checkStr(id.machine, "iPhone17,1", "D93 machine");
  checkStr(id.board, "D93AP", "D93 board");
  checkStr(id.target_type, "D93", "D93 target type");
  check(id.panel_width == 1206 && id.panel_height == 2622 && id.panel_ppi == 460,
        "D93 native panel from fwprep identity");
  check(identity::phone(), "D93 is phone");
  // 402 pt is the D93 native width; 1206x2622@3 is accepted and keeps PPI 460.
  check(identity::configure_display("1206x2622@3"), "D93 402@3 native accepted");
  check(id.panel_width == 1206 && id.panel_height == 2622 && id.panel_ppi == 460,
        "D93 402@3 native geometry/ppi");
  check(identity::display_scale() == 3, "D93 402@3 scale");
  check(identity::configure_display("804x1748@2"), "D93 402@2 native accepted");
  check(id.panel_width == 804 && id.panel_height == 1748 && identity::display_scale() == 2,
        "D93 402@2 geometry");
  check(identity::configure_display("1080x2346@3"), "D93 optional 360@3 native aspect accepted");
  check(id.panel_width == 1080 && id.panel_height == 2346 && id.panel_ppi == 412,
        "D93 360@3 geometry/ppi");
  check(!identity::configure_display("1080x2340@3"), "D93 360 below native aspect rejected");
  check(!identity::configure_display("1206x2616@3"), "D93 shorter than native aspect rejected");
  check(identity::configure_display("1206x2796@3"), "D93 taller within 21:9 accepted");
  check(!identity::configure_display("1206x2820@3"), "D93 beyond 21:9 rejected");
  check(identity::configure_display("1170x2544@3"), "D93 explicit 390 pt follows D93 native aspect");
  check(!identity::configure_display("1170x2532@3"), "D93 old 390@3 stock height rejected by D93 profile");
  check(!identity::configure_display("999x2532@3"), "D93 unknown width rejected");
}

static void checkNonPhone(const identity::Identity& id) {
  checkStr(id.machine, "Watch7,1", "machine from file");
  checkStr(id.board, "Watch7,1", "board from file");
  checkStr(id.target_type, "Watch7", "target_type from file");
  checkStr(id.os_version, "11.0", "os_version from file");
  checkStr(id.os_build, "22A1", "os_build from file");
  checkStr(id.os_release, "27.2.0", "os_release default when absent");
  check(!identity::phone(), "not a phone");
  check(!identity::ios(), "not iOS");
  check(!identity::configure_display("1170x2532@3"), "display override refused on non-phone");
  checkStr(id.kern_version, kIOS27KernelVersion, "kern_version default");
}

int main() {
  runCase("ios27 defaults (no identity file)", "", checkDefaultsCase);
  runCase("ios18 version-only identity (fwprep output)",
          "os_version=18.6.2\nos_build=22G100\nos_release=24.6.0\n"
          "kern_version=Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110\n",
          checkIOS18);
  runCase("ios18 identity merged with existing device fields",
          "machine=iPhone14,7\nboard=D27AP\ntarget_type=D27\nhostname=iPhone\n"
          "panel_width=1170\npanel_height=2532\npanel_ppi=460\n"
          "os_version=18.6.2\nos_build=22G100\nos_release=24.6.0\n"
          "kern_version=Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110\n",
          checkIOS18Merged);
  runCase("unknown keys, malformed line, missing trailing newline",
          "os_version=18.6.2\nos_build=22G100\nos_release=24.6.0\nunknown=value\ngarbage",
          checkPartial);
  runCase("empty values ignored",
          "os_version=\nos_build=\nos_release=\nkern_version=\n", checkEmptyValues);
  runCase("truncated identity", "os_version", checkTruncated);
  runCase("phone display mode parser (#1860/#1896)", "", checkPhoneDisplay);
  runCase("D93 identity and 402pt display profile",
          "machine=iPhone17,1\nboard=D93AP\ntarget_type=D93\n"
          "panel_width=1206\npanel_height=2622\npanel_ppi=460\n"
          "os_version=18.6.2\nos_build=22G100\nos_release=24.6.0\n"
          "kern_version=Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8140\n",
          checkD93);
  runCase("non-phone identity keeps upstream fields",
          "machine=Watch7,1\nboard=Watch7,1\ntarget_type=Watch7\nos_version=11.0\nos_build=22A1\n",
          checkNonPhone);
  if (failures) {
    fprintf(stderr, "identitytest: %d failures\n", failures);
    return 1;
  }
  printf("identitytest: 9/9 PASS\n");
  return 0;
}
