// SPDX-License-Identifier: GPL-3.0-or-later

// Host-side unit tests for the R117.5 Guest device identity subsystem.
// These are HOST MOCK PASS results only; they do not exercise a booted iOS Guest or a
// real device. Names match the R117.5 test matrix.
#include <sys/stat.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <set>
#include <string>
#include <vector>

#include "../../kernel/device_id.h"
#include "../../kernel/device_identity.h"
#include "../../kernel/device_profile.h"
#include "../../kernel/identity.h"
#include "../../kernel/path.h"

using namespace idroid;

// Host-only mapping of guest paths to the test root, avoiding Android-only path/darwin code.
namespace idroid::path {
static std::string g_test_root;
void set_root(const char* r) { g_test_root = r ? r : ""; }
int resolve(const char* guest, bool, char* host_out, char*, const char*, bool) {
  if (!guest || guest[0] != '/') return 22;
  snprintf(host_out, kMax, "%s%s", g_test_root.c_str(), guest);
  return 0;
}
}  // namespace idroid::path

static int failures;
static const char* current_test;

static void check(bool ok, const char* what) {
  if (ok) return;
  fprintf(stderr, "FAIL [%s] %s\n", current_test, what);
  ++failures;
}

static void mkdirs(const std::string& path) {
  std::string cur;
  for (size_t i = 0; i < path.size(); ++i) {
    cur.push_back(path[i]);
    if (path[i] == '/' && cur.size() > 1) mkdir(cur.c_str(), 0755);
  }
  mkdir(path.c_str(), 0755);
}

static std::string tempRoot() {
  char tmpl[] = "/tmp/idroid-deviceid-XXXXXX";
  char* p = mkdtemp(tmpl);
  if (!p) { perror("mkdtemp"); exit(2); }
  std::string root = p;
  mkdirs(root + "/private/var");
  return root;
}

static void writeFile(const std::string& path, const std::string& body) {
  size_t slash = path.find_last_of('/');
  if (slash != std::string::npos) mkdirs(path.substr(0, slash));
  FILE* f = fopen(path.c_str(), "w");
  if (!f) { perror(path.c_str()); exit(2); }
  fwrite(body.data(), 1, body.size(), f);
  fclose(f);
}

static std::string readFile(const std::string& path) {
  FILE* f = fopen(path.c_str(), "rb");
  if (!f) return {};
  std::string s;
  char b[512];
  size_t n;
  while ((n = fread(b, 1, sizeof b, f)) > 0) s.append(b, n);
  fclose(f);
  return s;
}

static bool validSerial(const char* s) {
  if (!s || strlen(s) != 12) return false;
  const char* first = "CDFGHJKMNP";
  const char* rest = "0123456789ACDEFGHJKLMNPQRTUVWXYZ";
  if (!strchr(first, s[0])) return false;
  for (int i = 1; i < 12; ++i)
    if (!strchr(rest, s[i])) return false;
  return true;
}

static bool validUuid(const char* u) {
  if (!u || strlen(u) != 36) return false;
  for (int i = 0; i < 36; ++i) {
    if (i == 8 || i == 13 || i == 18 || i == 23) {
      if (u[i] != '-') return false;
    } else if (!strchr("0123456789ABCDEF", u[i])) {
      return false;
    }
  }
  if (u[14] != '4') return false;                 // version 4
  if (!strchr("89AB", u[19])) return false;       // variant 1
  return strcmp(u, "00000000-0000-0000-0000-000000000000") != 0;
}

static void testProfile() {
  const auto* d27 = device_profile::d27();
  const auto* d93 = device_profile::d93();
  check(d27 && d93, "profiles exist");
  check(!strcmp(d27->id, "D27"), "D27 id");
  check(!strcmp(d27->product_name, "iPhone 14"), "D27 product name");
  check(!strcmp(d27->product_type, "iPhone14,7"), "D27 product type");
  check(!strcmp(d27->board_config, "D27AP"), "D27 board");
  check(!strcmp(d27->soc, "A15 / T8110"), "D27 SoC");
  check(d27->chip_id == 0x8110, "D27 chip-id");
  check(d27->board_id == 0x0E, "D27 board-id unchanged");
  check(d27->enabled, "D27 enabled");
  check(!strcmp(d27->model_number ? d27->model_number : "", "MPUX3"), "D27 model number unchanged");
  check(!strcmp(d27->regulatory_model ? d27->regulatory_model : "", "A2649"), "D27 regulatory unchanged");
  check(!strcmp(d27->region_info ? d27->region_info : "", "CH/A"), "D27 region unchanged");
  check(!strcmp(d93->product_name, "iPhone 16 Pro"), "D93 product name");
  check(!strcmp(d93->product_type, "iPhone17,1"), "D93 product type");
  check(!strcmp(d93->board_config, "D93AP"), "D93 board");
  check(!strcmp(d93->soc, "A18 Pro / T8140"), "D93 SoC");
  check(d93->enabled, "D93 enabled in R118-B");
  check(d93->chip_id == 0x8140, "D93 chip-id 0x8140");
  check(d93->board_id == 0x0C, "D93 board-id 0x0C");
  check(d93->model_number == nullptr, "D93 model number UNKNOWN, not fabricated");
  check(d93->regulatory_model == nullptr, "D93 regulatory model UNKNOWN, not fabricated");
  check(d93->region_info == nullptr, "D93 region info UNKNOWN, not fabricated");
  check(device_profile::identity_scope_relpath(*d27) != nullptr, "D27 scope helper");
  check(device_profile::identity_scope_relpath(*d93) != nullptr, "D93 scope helper");
  check(strcmp(device_profile::identity_scope_relpath(*d27), device_profile::identity_scope_relpath(*d93)) != 0,
        "D27 and D93 identity scopes differ");
  check(!strcmp(device_profile::identity_scope_relpath(*d93),
                "/private/var/db/idroid/device-identity-iPhone17_1"),
        "D93 identity scope path");
}

static void testProductType() {
  check(device_profile::for_model("iPhone14,7") == device_profile::d27(), "ProductType selects D27");
  check(device_profile::for_model("iPhone17,1") == device_profile::d93(), "ProductType selects D93");
  check(device_profile::for_model("iPhone99,9") == nullptr, "unknown ProductType rejected");
  check(!strcmp(identity::get().machine, "iPhone14,7"), "kernel identity default machine");
}

static void testBoardConfig() {
  check(!strcmp(device_profile::d27()->board_config, "D27AP"), "BoardConfig is D27AP");
  check(!strcmp(identity::get().board, "D27AP"), "kernel identity default board");
  check(!strcmp(identity::get().target_type, "D27"), "kernel identity default target");
}

static void testModelName() {
  const auto* p = device_profile::d27();
  check(!strcmp(p->product_name, "iPhone 14"), "Product Name iPhone 14");
  check(!strcmp(p->model_number ? p->model_number : "", "MPUX3"), "Model Number body MPUX3");
  check(!strcmp(p->region_info ? p->region_info : "", "CH/A"), "Region CH/A");
}

static void testModelNumberSource() {
  const auto* p = device_profile::d27();
  check(p->model_number && !strcmp(p->model_number, "MPUX3"), "Model Number from upstream D27 fill");
  check(p->model_number_source && strstr(p->model_number_source, "edd386c3"), "source records upstream commit");
  check(p->model_number_source && strstr(p->model_number_source, "registry.go"), "source records file");
  check(p->model_number_source && strstr(p->model_number_source, "vary"), "source warns part numbers vary by region/color/storage");
  check(p->regulatory_model && !strcmp(p->regulatory_model, "A2649"), "regulatory model recorded separately");
}

static void testSerialGeneration() {
  device_id::Data d{};
  for (int i = 0; i < 200; ++i) {
    check(device_id::generate(&d), "generate succeeds");
    check(validSerial(d.serial), "serial 12 uppercase legal chars");
    check(strlen(d.mlb) == 17, "MLB 17 chars");
  }
}

static void testSerialUniqueness() {
  std::set<std::string> serials, uuids;
  device_id::Data d{};
  for (int i = 0; i < 2000; ++i) {
    check(device_id::generate(&d), "generate succeeds");
    serials.insert(d.serial);
    uuids.insert(d.uuid_str);
    check(d.ecid != 0, "ECID non-zero");
  }
  check(serials.size() == 2000, "2000 generated serials unique");
  check(uuids.size() == 2000, "2000 generated UUIDs unique");
}

static void testSerialPersistence() {
  std::string root = tempRoot();
  path::set_root(root.c_str());
  device_id::reset_for_test();
  bool created = false;
  device_id::init(&created);
  check(created, "first init created identity");
  check(device_id::active(), "identity active");
  std::string first = device_id::serial();
  check(validSerial(first.c_str()), "persisted serial valid");
  std::string file = readFile(root + "/private/var/db/idroid/device-identity");
  check(file.find("serial=" + first + "\n") != std::string::npos, "serial stored in identity file");
  bool created2 = true;
  device_id::reset_for_test();
  device_id::init(&created2);
  check(!created2, "second init reused identity");
  check(first == device_id::serial(), "serial same after restart");
}

static void testUuidPersistence() {
  std::string root = tempRoot();
  path::set_root(root.c_str());
  device_id::reset_for_test();
  device_id::init();
  std::string first = device_id::uuid_str();
  check(validUuid(first.c_str()), "UUID v4 canonical");
  check(device_id::uuid_bytes()[0] == static_cast<uint8_t>(strtoul(first.substr(0, 2).c_str(), nullptr, 16)),
        "uuid_bytes matches uuid_str");
  device_id::reset_for_test();
  device_id::init();
  check(first == device_id::uuid_str(), "UUID same after restart");
  std::string file = readFile(root + "/private/var/db/idroid/device-identity");
  check(file.find("uuid=" + first + "\n") != std::string::npos, "UUID stored in identity file");
}

static void testChipId() {
  std::string root = tempRoot();
  path::set_root(root.c_str());
  device_id::reset_for_test();
  device_id::init();
  check(device_identity::chip_id() == 0x8110, "D27 chip-id 0x8110");
  check(device_identity::chip_id() != device_identity::ecid(), "chip-id distinct from random ECID");
  check(device_identity::ecid() != 0, "ECID non-zero");
  char why[128];
  check(device_identity::consistent(why, sizeof why), "active identity consistent with D27 profile");
}

static void testRestart() {
  std::string root = tempRoot();
  path::set_root(root.c_str());
  device_id::reset_for_test();
  device_id::init();
  std::string s = device_identity::serial(), u = device_identity::uuid_str();
  uint64_t e = device_identity::ecid();
  std::string file1 = readFile(root + "/private/var/db/idroid/device-identity");
  device_id::reset_for_test();
  device_id::init();
  check(s == device_identity::serial() && u == device_identity::uuid_str() && e == device_identity::ecid(),
        "serial/UUID/ECID unchanged across restart");
  check(file1 == readFile(root + "/private/var/db/idroid/device-identity"), "identity file unchanged across restart");
}

static void testUpgradePersistence() {
  std::string root = tempRoot();
  path::set_root(root.c_str());
  device_id::reset_for_test();
  device_id::init();
  std::string s = device_identity::serial(), u = device_identity::uuid_str();
  uint64_t e = device_identity::ecid();
  // APK in-place upgrade replaces code but keeps Guest Data volume: simulate a new root
  // containing the same Data volume identity file (plus unrelated new files).
  std::string upgraded = tempRoot();
  std::string dst = upgraded + "/private/var/db/idroid/device-identity";
  mkdirs(upgraded + "/private/var/db/idroid");
  writeFile(dst, readFile(root + "/private/var/db/idroid/device-identity"));
  writeFile(upgraded + "/private/var/new-code-marker", "apk-upgrade");
  path::set_root(upgraded.c_str());
  device_id::reset_for_test();
  bool created = true;
  device_id::init(&created);
  check(!created, "upgrade did not regenerate identity");
  check(s == device_identity::serial() && u == device_identity::uuid_str() && e == device_identity::ecid(),
        "serial/UUID/ECID unchanged after simulated in-place upgrade");
}

static void testAboutPage() {
  std::string root = tempRoot();
  path::set_root(root.c_str());
  device_id::reset_for_test();
  device_id::init();
  const auto* p = device_identity::profile().product_name ? &device_identity::profile() : nullptr;
  check(p != nullptr, "profile available");
  if (!p) return;
  check(!strcmp(p->product_name, "iPhone 14"), "About Model Name = iPhone 14");
  check(!strcmp(p->product_type, "iPhone14,7"), "About ProductType/Model Identifier = iPhone14,7");
  check(!strcmp(p->model_number, "MPUX3") && !strcmp(p->region_info, "CH/A"),
        "About Model Number source = MPUX3 + CH/A");
  check(validSerial(device_identity::serial()), "About Serial Number = valid per-install serial");
  check(device_identity::consistent(nullptr, 0), "identity consistency gate passes");
}

static void testMobileGestaltCache() {
  std::string parent = tempRoot();  // marker is written beside the Guest root directory
  std::string root = parent + "/data";
  mkdirs(root + "/private/var");
  const std::string cache = root +
      "/private/var/containers/Shared/SystemGroup/systemgroup.com.apple.mobilegestaltcache"
      "/Library/Caches/com.apple.MobileGestalt.plist";
  writeFile(cache, "stale-mobilegestalt-cache");
  path::set_root(root.c_str());
  device_id::reset_for_test();
  device_id::init();
  check(device_id::sync_mobilegestalt_cache(root.c_str()), "first sync applies identity");
  check(access(cache.c_str(), F_OK) != 0, "stale MobileGestalt.plist removed");
  std::string marker = readFile(parent + "/device-identity.applied");
  std::string want = std::string(device_id::serial()) + " " + device_id::uuid_str() + "\n";
  check(marker == want, "marker records serial and uuid");
  // Same identity on next boot: do not invalidate a cache rebuilt after first boot.
  writeFile(cache, "fresh-mobilegestalt-cache");
  check(!device_id::sync_mobilegestalt_cache(root.c_str()), "same identity does not resync");
  check(access(cache.c_str(), F_OK) == 0, "fresh cache preserved when identity unchanged");
}


static bool fileExists(const std::string& path) {
  struct stat st;
  return stat(path.c_str(), &st) == 0;
}

static void resetKernelIdentity() {
  identity::reset_for_test();
  device_id::reset_for_test();
  path::set_root("");
}

static void testD93Identity() {
  std::string root = tempRoot();
  const std::string d27_file = root + "/private/var/db/idroid/device-identity";
  writeFile(d27_file, "D27-SENTINEL-MUST-NOT-CHANGE");
  writeFile(root + "/System/Library/Caches/idroid/identity",
            "machine=iPhone17,1\n"
            "board=D93AP\n"
            "target_type=D93\n"
            "panel_width=1206\n"
            "panel_height=2622\n"
            "panel_ppi=460\n"
            "os_version=18.6.2\n"
            "os_build=22G100\n"
            "os_release=24.6.0\n"
            "kern_version=Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:57 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8140\n");
  path::set_root(root.c_str());
  identity::reset_for_test();
  device_id::reset_for_test();
  bool created = false;
  device_id::init(&created);
  check(created, "D93 first init created independent identity");
  check(device_id::active(), "D93 identity active");
  check(!strcmp(identity::get().machine, "iPhone17,1"), "D93 identity machine");
  check(!strcmp(identity::get().board, "D93AP"), "D93 identity board");
  check(!strcmp(identity::get().target_type, "D93"), "D93 identity target type");
  check(identity::get().panel_width == 1206 && identity::get().panel_height == 2622 &&
            identity::get().panel_ppi == 460,
        "D93 panel identity 1206x2622@460");
  check(!strcmp(device_identity::profile().id, "D93"), "D93 active profile selected");
  check(device_identity::chip_id() == 0x8140, "D93 chip-id via identity facade");
  check(device_identity::chip_id() != device_identity::ecid(), "D93 chip-id distinct from ECID");
  check(device_identity::ecid() != 0, "D93 ECID non-zero");
  check(validSerial(device_identity::serial()), "D93 generated serial valid");
  check(strcmp(device_identity::serial(), "F2LXJ0NN0D27") != 0, "D93 serial not D27 fallback");
  check(strncmp(device_identity::uuid_str(), "6B0E3C9A-1D27", 13) != 0, "D93 UUID not D27 fallback");
  const uint8_t* mw = device_identity::mac_wifi();
  check(!(mw[0] == 0x02 && mw[1] == 0xd2 && mw[2] == 0x7a), "D93 MAC not D27 seed");
  char why[128] = {};
  check(device_identity::consistent(why, sizeof why), "D93 identity consistent");
  const std::string d93_file = root + "/private/var/db/idroid/device-identity-iPhone17_1";
  check(fileExists(d93_file), "D93 identity written to independent namespace");
  check(readFile(d93_file).find("serial=" + std::string(device_identity::serial()) + "\n") != std::string::npos,
        "D93 serial persisted in D93 file");
  check(readFile(d27_file) == "D27-SENTINEL-MUST-NOT-CHANGE", "D93 did not touch D27 identity file");
  // Restart re-reads the D93 namespace and never generates a second identity.
  std::string serial = device_identity::serial();
  identity::reset_for_test();
  device_id::reset_for_test();
  bool created2 = true;
  device_id::init(&created2);
  check(!created2, "D93 restart reused identity");
  check(serial == device_identity::serial(), "D93 serial same after restart");
  resetKernelIdentity();
}

static void testD93UnknownIdentityRejected() {
  std::string root = tempRoot();
  writeFile(root + "/System/Library/Caches/idroid/identity",
            "machine=iPhone99,1\nboard=UNKNOWN\ntarget_type=UNKNOWN\n");
  path::set_root(root.c_str());
  identity::reset_for_test();
  device_id::reset_for_test();
  device_id::init();
  check(!device_id::active(), "unknown device identity is not active");
  char why[128] = {};
  check(!device_identity::consistent(why, sizeof why), "unknown device identity rejected");
  check(strstr(why, "unknown") != nullptr, "unknown device identity reason");
  check(!fileExists(root + "/private/var/db/idroid/device-identity"), "unknown device did not inherit D27 file");
  check(!fileExists(root + "/private/var/db/idroid/device-identity-iPhone17_1"),
        "unknown device did not inherit D93 file");
  check(!strcmp(device_id::serial(), ""), "unknown device has no D27 serial fallback");
  check(!strcmp(device_id::mlb(), ""), "unknown device has no D27 MLB fallback");
  resetKernelIdentity();
}

struct TestCase { const char* name; void (*fn)(); };
static const TestCase kTests[] = {
    {"DeviceIdentityProfileTest", testProfile},
    {"D27ProductTypeTest", testProductType},
    {"D27BoardConfigTest", testBoardConfig},
    {"ModelNameTest", testModelName},
    {"ModelNumberSourceTest", testModelNumberSource},
    {"SerialGenerationTest", testSerialGeneration},
    {"SerialUniquenessTest", testSerialUniqueness},
    {"SerialPersistenceTest", testSerialPersistence},
    {"UUIDPersistenceTest", testUuidPersistence},
    {"ChipIdConsistencyTest", testChipId},
    {"IdentityRestartTest", testRestart},
    {"IdentityUpgradePersistenceTest", testUpgradePersistence},
    {"AboutPageIdentityTest", testAboutPage},
    {"MobileGestaltCacheInvalidationTest", testMobileGestaltCache},
    {"D93IdentityNamespaceTest", testD93Identity},
    {"D93UnknownIdentityRejectedTest", testD93UnknownIdentityRejected},
};

int main() {
  for (const auto& t : kTests) {
    current_test = t.name;
    int before = failures;
    t.fn();
    printf("%s %s\n", failures == before ? "PASS" : "FAIL", t.name);
  }
  if (failures) {
    fprintf(stderr, "%d failures\n", failures);
    return 1;
  }
  printf("HOST MOCK PASS: %zu identity tests\n", sizeof kTests / sizeof kTests[0]);
  return 0;
}
