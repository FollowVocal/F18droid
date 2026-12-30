// SPDX-License-Identifier: GPL-3.0-or-later
// R118-D host test: D93GpuProfile / D93 DisplayProfile and preserved D27 baseline.
#include <cstdio>
#include <cstring>

#include "../../kernel/device_profile.h"

using namespace idroid;

static int failures;
static const char* current = "";

static void check(bool ok, const char* what) {
  if (ok) return;
  fprintf(stderr, "FAIL [%s] %s\n", current, what);
  ++failures;
}

static void checkGpuBaseline(const device_profile::GpuProfile& g) {
  check(g.present, "present");
  check(g.legacy_a15_answers, "legacy A15 flag");
  check(g.feature_profile == 9, "D27 featureProfile stays 9");
  check(g.max_apple_family == 1008, "D27 Apple8 maximum");
  check(g.max_ios_feature_set == 16, "D27 legacy feature-set answer");
  check(strcmp(g.feature_set_class, "APPLE8") == 0, "D27 APPLE8 class");
  check(g.memory_class == 6, "D27 memory class 6");
  check(g.metal_standard == 256 && g.opengl_standard == 768, "D27 standards");
  check(strcmp(g.compatible, "gpu,t8110") == 0, "D27 compatible");
}

static void checkGpuD93(const device_profile::GpuProfile& g) {
  check(g.present, "present");
  check(!g.legacy_a15_answers, "not the legacy A15 profile");
  check(g.feature_profile == 11, "D93 featureProfile is 11");
  check(g.feature_profile_verified, "featureProfile=11 verified from AGXMetalG17P");
  check(g.max_apple_family == 1009, "D93 Apple9 maximum");
  check(g.max_ios_feature_set == 16, "D93 conservative legacy feature-set answer");
  check(!g.feature_set_detail_verified, "Apple9 feature-set detail remains NOT VERIFIED");
  check(strcmp(g.feature_set_class, "APPLE9") == 0, "D93 APPLE9 class");
  check(strcmp(g.feature_set_fallbacks, "APPLE8:APPLE7:APPLE6:APPLE5:APPLE4:APPLE3:APPLE3v1:APPLE2:APPLE1:GLES2,0") == 0,
        "D93 fallback chain");
  check(g.memory_class == 8, "D93 memory class 8");
  check(g.metal_standard == 256 && g.opengl_standard == 768, "D93 standards");
  check(g.perf_states == 2, "D93 gpu-num-perf-states");
  check(g.reg_count == 2, "D93 register regions");
  check(g.reg_base[0] == 0x270000000ull && g.reg_size[0] == 0x4000000ull, "D93 GPU regs");
  check(g.reg_base[1] == 0x270d00000ull && g.reg_size[1] == 0x12c000ull, "D93 GFX1 regs (not R118-A typo)");
  check(g.artwork_scale == 3, "D93 3x artwork scale");
  check(strcmp(g.compatible, "gpu,t8140") == 0, "D93 compatible");
  check(g.framebuffer_identifier &&
            strcmp(g.framebuffer_identifier, "4E5532ED-1470-47D1-BDF4-7AA90C26957A") == 0,
        "D93 framebuffer identifier");
}

static void checkDisplayD93(const device_profile::DisplayProfile& d) {
  check(d.present, "present");
  check(d.default_points == 402, "D93 default 402 pt");
  check(d.native_width == 1206 && d.native_height == 2622 && d.native_ppi == 460, "D93 native panel");
  check(d.min_aspect_num == 874 && d.min_aspect_den == 402, "D93 native aspect 874/402");
  bool has402 = false, has406 = false, has390 = false, has360 = false;
  for (uint32_t i = 0; i < d.allowed_count; ++i) {
    has402 |= d.allowed_points[i] == 402;
    has406 |= d.allowed_points[i] == 406;
    has390 |= d.allowed_points[i] == 390;
    has360 |= d.allowed_points[i] == 360;
  }
  check(has402 && has406 && has390 && has360, "D93 allowed widths include 360/390/402/406");
  check(d.allowed_count == 8, "D93 allowed width count");
}

static void checkDisplayD27(const device_profile::DisplayProfile& d) {
  check(d.present, "present");
  check(d.default_points == 390, "D27 default 390 pt unchanged");
  check(d.allowed_count == 7, "D27 width list includes optional 360");
  const uint32_t want[] = {320, 346, 360, 390, 406, 460, 520};
  for (uint32_t i = 0; i < 7; ++i) check(d.allowed_points[i] == want[i], "D27 width list");
  check(d.native_width == 1170 && d.native_height == 2532 && d.native_ppi == 460, "D27 native panel");
  check(d.min_aspect_num == 844 && d.min_aspect_den == 390, "D27 aspect unchanged");
}

int main() {
  char why[128];

  current = "model lookup";
  const auto* d27 = device_profile::for_model("iPhone14,7");
  const auto* d93 = device_profile::for_model("iPhone17,1");
  check(d27 != nullptr && d93 != nullptr, "both models resolve");
  check(device_profile::for_model("iPhone99,1") == nullptr, "unknown model returns null");
  check(device_profile::gpu_profile_for_model("iPhone99,1") == nullptr, "unknown GPU profile null");
  check(device_profile::display_profile_for_model("iPhone99,1") == nullptr, "unknown display profile null");

  current = "D27 baseline";
  checkGpuBaseline(device_profile::gpu_profile_for_model("iPhone14,7") != nullptr
                       ? *device_profile::gpu_profile_for_model("iPhone14,7")
                       : device_profile::GpuProfile{});
  checkDisplayD27(*device_profile::display_profile_for_model("iPhone14,7"));
  check(device_profile::gpu_profile_consistent(*device_profile::gpu_profile_for_model("iPhone14,7"), why, sizeof why),
        "D27 GPU consistent");
  check(device_profile::display_profile_consistent(*device_profile::display_profile_for_model("iPhone14,7"), why, sizeof why),
        "D27 display consistent");

  current = "D93 GPU";
  checkGpuD93(*device_profile::gpu_profile_for_model("iPhone17,1"));
  check(device_profile::gpu_profile_consistent(*device_profile::gpu_profile_for_model("iPhone17,1"), why, sizeof why),
        "D93 GPU consistent");

  current = "D93 Display";
  checkDisplayD93(*device_profile::display_profile_for_model("iPhone17,1"));
  check(device_profile::display_profile_consistent(*device_profile::display_profile_for_model("iPhone17,1"), why, sizeof why),
        "D93 display consistent");

  current = "fail-closed validators";
  device_profile::GpuProfile badGpu = *device_profile::gpu_profile_for_model("iPhone17,1");
  badGpu.feature_profile_verified = false;
  check(!device_profile::gpu_profile_consistent(badGpu, why, sizeof why), "unverified featureProfile rejected");
  badGpu = *device_profile::gpu_profile_for_model("iPhone17,1");
  badGpu.max_ios_feature_set = 17;
  check(!device_profile::gpu_profile_consistent(badGpu, why, sizeof why), "feature-set >16 rejected");
  badGpu = *device_profile::gpu_profile_for_model("iPhone17,1");
  badGpu.memory_class_verified = false;
  check(!device_profile::gpu_profile_consistent(badGpu, why, sizeof why), "unknown memory class rejected");
  device_profile::DisplayProfile badDisplay = *device_profile::display_profile_for_model("iPhone17,1");
  badDisplay.default_points = 402;
  badDisplay.allowed_points[4] = 400;
  check(!device_profile::display_profile_consistent(badDisplay, why, sizeof why), "default width not allowed rejected");

  if (failures) {
    fprintf(stderr, "d93gpuprofiletest: %d failed\n", failures);
    return 1;
  }
  printf("d93gpuprofiletest: PASS\n");
  return 0;
}
