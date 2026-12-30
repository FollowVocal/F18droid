// SPDX-License-Identifier: GPL-3.0-or-later
// R118-D host test of Reims guest feature-profile classification: D27 stays A15 (9,
// Apple8, featureSet 0..16), D93 (iPhone17,1) gets A18 Pro (11, Apple9, 0..16).
#include <cstdio>
#include <initializer_list>

#include "../../third_party/reims-vgpu/guest/bundle/src/RgfxFeatureProfile.hpp"

static int checks;
static int failures;

static void check(bool ok, const char* what) {
  ++checks;
  if (ok) return;
  fprintf(stderr, "FAIL %s\n", what);
  ++failures;
}

int main() {
  using namespace rgfx_profile;
  check(kIPhoneA15 == 9 && kIPhoneA18Pro == 11, "profile constants");
  check(featureProfileForModel("iPhone14,7") == 9, "D27 featureProfile stays 9");
  check(featureProfileForModel("iPhone17,1") == 11, "D93 featureProfile is 11");
  check(featureProfileForModel(nullptr) == 9, "missing model keeps A15 fallback");
  check(featureProfileForModel("iPhone99,1") == 9, "unknown model keeps A15 fallback");

  bool answer = false;
  check(classifyIPhoneFamily("iPhone14,7", 1001, &answer) && answer, "D27 Apple1 true");
  check(classifyIPhoneFamily("iPhone14,7", 1008, &answer) && answer, "D27 Apple8 true");
  check(classifyIPhoneFamily("iPhone14,7", 1009, &answer) && !answer, "D27 Apple9 false");
  check(classifyIPhoneFamily("iPhone14,7", 2001, &answer) && !answer, "D27 Mac1 false");
  check(!classifyIPhoneFamily("iPhone14,7", 1000, &answer), "unnamed family falls through");
  check(!classifyIPhoneFamily("iPhone14,7", 5000, &answer), "Metal family falls through");

  check(classifyIPhoneFamily("iPhone17,1", 1001, &answer) && answer, "D93 Apple1 true");
  check(classifyIPhoneFamily("iPhone17,1", 1009, &answer) && answer, "D93 Apple9 true");
  check(classifyIPhoneFamily("iPhone17,1", 1010, &answer) && !answer, "D93 Apple10 false");
  check(classifyIPhoneFamily("iPhone17,1", 1999, &answer) && !answer, "D93 unnamed Apple family false");
  check(classifyIPhoneFamily("iPhone17,1", 2001, &answer) && !answer, "D93 Mac1 false");
  check(classifyIPhoneFamily("iPhone17,1", 2002, &answer) && !answer, "D93 Mac2 false");
  check(classifyIPhoneFamily("iPhone17,1", 4001, &answer) && !answer, "D93 MacCatalyst1 false");
  check(classifyIPhoneFamily("iPhone17,1", 4002, &answer) && !answer, "D93 MacCatalyst2 false");
  check(!classifyIPhoneFamily("iPhone17,1", 1000, &answer), "D93 Common family falls through");

  for (const char* model : {"iPhone14,7", "iPhone17,1"}) {
    for (uint64_t set = 0; set <= 16; ++set)
      check(classifyIPhoneFeatureSet(model, set, &answer) && answer, "feature set 0..16 true");
    check(classifyIPhoneFeatureSet(model, 17, &answer) && !answer, "feature set 17 false");
    check(classifyIPhoneFeatureSet(model, 10000, &answer) && !answer, "macOS feature set false");
  }

  if (failures) return 1;
  printf("reimsprofiletest: PASS checks=%d\n", checks);
  return 0;
}
