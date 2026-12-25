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

const char* identity_scope_relpath(const Profile& profile) {
  if (strcmp(profile.id, kD27.id) == 0) return "/private/var/db/idroid/device-identity";
  if (strcmp(profile.id, kD93.id) == 0)
    return "/private/var/db/idroid/device-identity-iPhone17_1";
  return nullptr;
}

}  // namespace idroid::device_profile
