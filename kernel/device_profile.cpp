// SPDX-License-Identifier: GPL-3.0-or-later

#include "device_profile.h"

#include <cstdio>
#include <cstring>

namespace idroid::device_profile {
namespace {

const CpuProfile kD27Cpu = {
    /*present=*/true,
    /*family_known=*/true,
    kCpuFamilyBlizzardAvalanche,
    /*subfamily_known=*/true,
    kD27CpuSubfamily,
    /*topology_known=*/true,
    /*e_cores=*/4,
    /*p_cores=*/2,
    /*physical_cores=*/6,
    /*logical_cores=*/6,
    /*clusters=*/2,
    /*nperflevels=*/1,  // existing D27 sysctl baseline
    /*legacy_host_counts=*/true,
    /*extended_perflevel_sysctl=*/false,
    {
        {nullptr, 0, 0, 0, false, 0, false, 0, false, 0},
        {nullptr, 0, 0, 0, false, 0, false, 0, false, 0},
    },
    /*l1i_known=*/true,
    131072,  // existing D27 hw.l1icachesize baseline
    /*l1d_known=*/true,
    65536,  // existing D27 hw.l1dcachesize baseline
    /*l2_known=*/true,
    4194304,  // existing D27 hw.l2cachesize baseline (E-cluster L2)
    kCpuFeatureArmV8 | kCpuFeatureAdvSimd | kCpuFeatureFp,
};

const CpuProfile kD93Cpu = {
    /*present=*/true,
    /*family_known=*/true,
    kCpuFamilyTahiti,
    /*subfamily_known=*/true,
    kCpuSubfamilyArmHp,
    /*topology_known=*/true,
    /*e_cores=*/4,
    /*p_cores=*/2,
    /*physical_cores=*/6,
    /*logical_cores=*/6,
    /*clusters=*/2,
    /*nperflevels=*/2,
    /*legacy_host_counts=*/false,
    /*extended_perflevel_sysctl=*/true,
    {
        // hw.perflevel0 = P cluster. DT: 2 cores share l2-cache-id 0; H17P L2 = 16 MiB.
        {"Performance", 2, 2, 2, false, 0, false, 0, true, 0x1000000},
        // hw.perflevel1 = E cluster. DT: 4 cores share l2-cache-id 0; L2 = 4 MiB.
        {"Efficiency", 4, 4, 4, false, 0, false, 0, true, 0x400000},
    },
    // L1 sizes are not in the DeviceTree and need runtime CLIDR/CCSIDR evidence.
    /*l1i_known=*/false,
    0,
    /*l1d_known=*/false,
    0,
    /*l2_known=*/true,
    4194304,  // global hw.l2cachesize = lowest perflevel (E cluster), XNU semantics
    kCpuFeatureArmV8 | kCpuFeatureAdvSimd | kCpuFeatureFp,
};

constexpr DisplayProfile kD27Display = {
    /*present=*/true,
    /*default_points=*/390,
    {320, 346, 360, 390, 406, 460, 520},
    /*allowed_count=*/7,
    /*native_width=*/1170,
    /*native_height=*/2532,
    /*native_ppi=*/460,
    /*min_aspect_num=*/844,
    /*min_aspect_den=*/390,
    /*max_aspect_num=*/21,
    /*max_aspect_den=*/9,
};

// R118-D: D93 native panel 402x874 pt = 1206x2622 px @3x, 460 ppi (fwprep writes the
// native panel from the D93 build profile). 402 pt is added to the allowed widths;
// 390 pt and the other upstream widths remain selectable without changing D27 defaults.
// R118.4-6: 360 pt is an optional width on both profiles; defaults stay 390/402.
constexpr DisplayProfile kD93Display = {
    /*present=*/true,
    /*default_points=*/402,
    {320, 346, 360, 390, 402, 406, 460, 520},
    /*allowed_count=*/8,
    /*native_width=*/1206,
    /*native_height=*/2622,
    /*native_ppi=*/460,
    /*min_aspect_num=*/874,
    /*min_aspect_den=*/402,
    /*max_aspect_num=*/21,
    /*max_aspect_den=*/9,
};

// D27's GPU profile is the pre-R118-D Reims answer set, preserved verbatim:
// featureProfile 9 (kIPhoneA15), Apple families 1001..1008, iOS feature sets 0..16.
constexpr GpuProfile kD27Gpu = {
    /*present=*/true,
    "D27",
    "gpu,t8110",
    "Apple A15 GPU",
    "APPLE8",
    "APPLE7:APPLE6:APPLE5:APPLE4:APPLE3:APPLE3v1:APPLE2:APPLE1:GLES2,0",
    /*feature_profile=*/9,
    /*feature_profile_verified=*/true,
    /*max_apple_family=*/1008,
    /*max_ios_feature_set=*/16,
    /*feature_set_detail_verified=*/false,
    /*memory_class=*/6,
    /*memory_class_verified=*/true,
    /*metal_standard=*/256,
    /*opengl_standard=*/768,
    /*perf_states=*/0,  // not recorded for D27 in this profile
    /*reg_count=*/2,
    {0x4000000, 0x4d00000},
    {0x4000000, 0x20000},
    /*artwork_scale=*/3,
    /*framebuffer_identifier=*/nullptr,
    /*legacy_a15_answers=*/true,
};

// R118-D D93/A18 Pro GPU profile. Evidence: original D93 DeviceTree (gpu,t8140,
// APPLE9, memory class 8, metal 256, opengl 768, 2 perf states, 3x artwork scale,
// regs 0x270000000/0x4000000 and 0x270d00000/0x12c000) and AGXMetalG17P
// -[AGXG17FamilyDevice featureProfile] = 11 (R118-D evidence). The exact Apple9
// feature-set matrix is NOT VERIFIED; legacy answer 0..16 is kept conservative.
constexpr GpuProfile kD93Gpu = {
    /*present=*/true,
    "D93",
    "gpu,t8140",
    "Apple A18 Pro GPU",
    "APPLE9",
    "APPLE8:APPLE7:APPLE6:APPLE5:APPLE4:APPLE3:APPLE3v1:APPLE2:APPLE1:GLES2,0",
    /*feature_profile=*/11,
    /*feature_profile_verified=*/true,
    /*max_apple_family=*/1009,
    /*max_ios_feature_set=*/16,
    /*feature_set_detail_verified=*/false,
    /*memory_class=*/8,
    /*memory_class_verified=*/true,
    /*metal_standard=*/256,
    /*opengl_standard=*/768,
    /*perf_states=*/2,
    /*reg_count=*/2,
    {0x270000000ull, 0x270d00000ull},
    {0x4000000ull, 0x12c000ull},
    /*artwork_scale=*/3,
    /*framebuffer_identifier=*/"4E5532ED-1470-47D1-BDF4-7AA90C26957A",
    /*legacy_a15_answers=*/false,
};

const Profile kD27 = {
    "D27",
    "iPhone 14",
    "iPhone14,7",
    "D27AP",
    "A15 / T8110",
    0x8110,
    0x0E,
    "MPUX3",       // upstream D27 stock default; region CH/A -> displayed as MPUX3CH/A
    "tiann/iDroid edd386c3405703e831058254b095f45d197e5b71 tools/fwprep/registry.go stock D27 fill; regional/color/storage part numbers vary",
    "A2649",       // upstream D27 stock default
    "CH/A",
    true,
    kD27Cpu,
    kD27Display,
    kD27Gpu,
};

// R118-B: D93 / iPhone 16 Pro enabled from the D93AP 22G100 DeviceTree and build
// manifest (chip-id 0x8140, board-id 0x0C). Model number / regulatory model remain
// UNKNOWN until confirmed; RegionInfo is not invented.
const Profile kD93 = {
    "D93",
    "iPhone 16 Pro",
    "iPhone17,1",
    "D93AP",
    "A18 Pro / T8140",
    0x8140,
    0x0C,
    nullptr,
    nullptr,
    nullptr,
    nullptr,
    true,
    kD93Cpu,
    kD93Display,
    kD93Gpu,
};

}  // namespace

const Profile* d27() { return &kD27; }
const Profile* d93() { return &kD93; }

const Profile* for_model(const char* product_type) {
  if (!product_type) return nullptr;
  if (strcmp(product_type, kD27.product_type) == 0) return &kD27;
  if (strcmp(product_type, kD93.product_type) == 0) return &kD93;
  return nullptr;
}

const CpuProfile* cpu_profile_for_model(const char* product_type) {
  const Profile* p = for_model(product_type);
  return p ? &p->cpu : nullptr;
}

const GpuProfile* gpu_profile_for_model(const char* product_type) {
  const Profile* p = for_model(product_type);
  return p ? &p->gpu : nullptr;
}

const DisplayProfile* display_profile_for_model(const char* product_type) {
  const Profile* p = for_model(product_type);
  return p ? &p->display : nullptr;
}

bool cpu_profile_consistent(const CpuProfile& c, char* why, size_t cap) {
  auto fail = [&](const char* msg) {
    if (why && cap) snprintf(why, cap, "%s", msg);
    return false;
  };
  if (!c.present) return fail("cpu profile is missing");
  if (!c.family_known || c.family == 0) return fail("cpu family is UNKNOWN");
  if (!c.subfamily_known) return fail("cpu subfamily is UNKNOWN");
  if (!c.topology_known) {
    if (!c.legacy_host_counts) return fail("cpu topology is UNKNOWN");
  } else {
    if (c.e_cores == 0 || c.p_cores == 0) return fail("cpu topology has an empty cluster");
    if (c.physical_cores != c.e_cores + c.p_cores) return fail("cpu physical count does not match E+P");
    if (c.logical_cores != c.physical_cores) return fail("Apple ARM64 logical count must equal physical");
    if (c.clusters == 0) return fail("cpu clusters is zero");
  }
  if (c.nperflevels == 0 || c.nperflevels > 2) return fail("cpu nperflevels must be 1 or 2");
  if (c.legacy_host_counts) {
    if (c.nperflevels != 1) return fail("legacy host counts require nperflevels == 1");
    if (c.extended_perflevel_sysctl) return fail("legacy host counts cannot expose extended perflevels");
  } else {
    if (!c.topology_known) return fail("non-legacy CPU profile needs DeviceTree topology");
    uint32_t total = 0;
    for (uint32_t i = 0; i < c.nperflevels; ++i) {
      const CpuPerfLevel& p = c.perflevels[i];
      if (!p.name || !p.name[0]) return fail("perflevel name is missing");
      if (p.physical_cores == 0 || p.logical_cores != p.physical_cores)
        return fail("perflevel core counts are invalid");
      if (p.cpus_per_l2 == 0 || p.cpus_per_l2 > p.physical_cores)
        return fail("perflevel cpusperl2 is invalid");
      if (p.l1i_known && p.l1i_cache == 0) return fail("perflevel L1I is marked known but zero");
      if (p.l1d_known && p.l1d_cache == 0) return fail("perflevel L1D is marked known but zero");
      if (p.l2_known && p.l2_cache == 0) return fail("perflevel L2 is marked known but zero");
      total += p.physical_cores;
    }
    if (total != c.physical_cores) return fail("perflevel core sum does not match topology");
    if (c.logical_cores != total) return fail("cpu logical count does not match perflevels");
    // XNU's global cache sysctls report the lowest performance level. If both sides are
    // known they must agree; an unknown global value stays fail-closed instead of guessed.
    const CpuPerfLevel& low = c.perflevels[c.nperflevels - 1];
    if (c.l2_known && low.l2_known && c.l2_cache != low.l2_cache)
      return fail("global L2 must match lowest perflevel");
    if (c.l1i_known && low.l1i_known && c.l1i_cache != low.l1i_cache)
      return fail("global L1I must match lowest perflevel");
    if (c.l1d_known && low.l1d_known && c.l1d_cache != low.l1d_cache)
      return fail("global L1D must match lowest perflevel");
  }
  if (c.l1i_known && c.l1i_cache == 0) return fail("global L1I is marked known but zero");
  if (c.l1d_known && c.l1d_cache == 0) return fail("global L1D is marked known but zero");
  if (c.l2_known && c.l2_cache == 0) return fail("global L2 is marked known but zero");
  if (c.feature_flags == 0 || (c.feature_flags & ~kCpuFeatureKnownMask) != 0)
    return fail("cpu feature flags are invalid");
  if (why && cap) why[0] = '\0';
  return true;
}

bool gpu_profile_consistent(const GpuProfile& g, char* why, size_t cap) {
  auto fail = [&](const char* msg) {
    if (why && cap) snprintf(why, cap, "%s", msg);
    return false;
  };
  if (!g.present) return fail("gpu profile is missing");
  if (!g.id || !g.id[0] || !g.compatible || !g.compatible[0]) return fail("gpu identity is missing");
  if (!g.feature_set_class || !g.feature_set_class[0]) return fail("gpu feature-set class is missing");
  if (!g.feature_profile_verified || g.feature_profile == 0) return fail("gpu featureProfile is UNKNOWN");
  if (g.max_apple_family < 1001 || g.max_apple_family > 1999)
    return fail("gpu Apple family out of range");
  if (g.max_ios_feature_set > 16) return fail("gpu iOS feature-set answer exceeds legacy bound");
  if (!g.memory_class_verified || g.memory_class == 0) return fail("gpu memory class is UNKNOWN");
  if (g.metal_standard == 0 || g.opengl_standard == 0) return fail("gpu standards are UNKNOWN");
  if (g.reg_count == 0 || g.reg_count > 2) return fail("gpu register count invalid");
  for (uint32_t i = 0; i < g.reg_count; ++i)
    if (g.reg_base[i] == 0 || g.reg_size[i] == 0) return fail("gpu register region invalid");
  if (g.artwork_scale == 0) return fail("gpu artwork scale invalid");
  if (g.legacy_a15_answers && (g.feature_profile != 9 || g.max_apple_family != 1008))
    return fail("legacy A15 answers must keep featureProfile 9 / Apple8");
  if (why && cap) why[0] = '\0';
  return true;
}

bool display_profile_consistent(const DisplayProfile& d, char* why, size_t cap) {
  auto fail = [&](const char* msg) {
    if (why && cap) snprintf(why, cap, "%s", msg);
    return false;
  };
  if (!d.present) return fail("display profile is missing");
  if (d.allowed_count == 0 || d.allowed_count > 8) return fail("display width list invalid");
  bool hasDefault = false;
  for (uint32_t i = 0; i < d.allowed_count; ++i) {
    if (d.allowed_points[i] < 320 || d.allowed_points[i] > 520)
      return fail("display width out of supported range");
    if (d.allowed_points[i] == d.default_points) hasDefault = true;
  }
  if (!hasDefault) return fail("display default width is not allowed");
  if (d.native_width == 0 || d.native_height == 0 || d.native_ppi == 0)
    return fail("display native panel is missing");
  if (d.min_aspect_den == 0 || d.max_aspect_den == 0 ||
      d.min_aspect_num * d.max_aspect_den > d.max_aspect_num * d.min_aspect_den)
    return fail("display aspect bounds invalid");
  if (why && cap) why[0] = '\0';
  return true;
}

const char* identity_scope_relpath(const Profile& profile) {
  if (strcmp(profile.id, kD27.id) == 0) return "/private/var/db/idroid/device-identity";
  if (strcmp(profile.id, kD93.id) == 0)
    return "/private/var/db/idroid/device-identity-iPhone17_1";
  return nullptr;
}

}  // namespace idroid::device_profile
