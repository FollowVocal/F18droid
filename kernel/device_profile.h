// SPDX-License-Identifier: GPL-3.0-or-later

// Hardware model profiles for the Guest device identity system.
//
// R118 enables the verified D27 / iPhone 14 and D93 / iPhone 16 Pro hardware profiles.
// Identity generation is hardware-profile driven and must never be shared between
// profiles; see device_identity_scope_relpath(). Model-number/regulatory fields stay
// UNKNOWN until separate evidence research confirms them.
#pragma once

#include <cstddef>
#include <cstdint>

namespace idroid::device_profile {

// CPU platform identity for a Guest hardware profile.
//
// Every value that reaches commpage or BSD sysctl is taken from here. Fields whose
// evidence is missing stay explicitly UNKNOWN (`*_known == false`) and must be rendered
// fail-closed (never as an A15 default and never as an invented number).
//
// Evidence (R118-C):
//   A15 / D27: XNU CPUFAMILY_ARM_BLIZZARD_AVALANCHE 0xda33d83d; the existing D27
//              sysctl baseline keeps subfamily 2, L1I 128 KiB, L1D 64 KiB, L2 4 MiB.
//   A18 Pro / D93: 22G100 D93 kernelcache CPU-part -> family table (part 0x60/0x61 ->
//              CPUFAMILY_ARM_TAHITI 0x75d4acb9) and CPU-part -> subfamily table
//              (0x60/0x61 -> CPUSUBFAMILY_ARM_HP 1), cross-checked against Apple XNU
//              cpuid.h/machine.h ("H17P Tahiti", A18 Pro). Topology from the stock D93
//              DeviceTree: 4 E cores (apple,sawtooth) + 2 P cores (apple,everest).
//              P-core L2 is the H17P property 16 MiB (l2-cache-size-h17p); H17A/H17P
//              are the A18 / A18 Pro variants identified by the same XNU headers.
//              L1 instruction/data sizes are not in the DeviceTree and stay UNKNOWN.

inline constexpr uint32_t kCpuFamilyBlizzardAvalanche = 0xda33d83du;  // A15 (D27)
inline constexpr uint32_t kCpuFamilyTahiti = 0x75d4acb9u;              // A18 Pro / H17P (D93)
inline constexpr uint32_t kCpuSubfamilyArmHp = 1;                      // CPUSUBFAMILY_ARM_HP
inline constexpr uint32_t kD27CpuSubfamily = 2;                        // existing D27 baseline

// Architectural baseline flags. These describe the Guest profile; runtime instructions
// are still gated by the host HWCAPs in commpage/sysctl and are never invented here.
inline constexpr uint32_t kCpuFeatureArmV8 = 1u << 0;
inline constexpr uint32_t kCpuFeatureAdvSimd = 1u << 1;
inline constexpr uint32_t kCpuFeatureFp = 1u << 2;
inline constexpr uint32_t kCpuFeatureKnownMask =
    kCpuFeatureArmV8 | kCpuFeatureAdvSimd | kCpuFeatureFp;

struct CpuPerfLevel {
  const char* name;          // XNU cluster_type_names: "Performance" / "Efficiency"; nullptr if not exposed
  uint32_t physical_cores;   // cores in this performance level
  uint32_t logical_cores;    // Apple ARM64 has no SMT: equals physical_cores
  uint32_t cpus_per_l2;      // cores sharing the L2 of this cluster; 0 if unknown
  bool l1i_known;
  uint64_t l1i_cache;
  bool l1d_known;
  uint64_t l1d_cache;
  bool l2_known;
  uint64_t l2_cache;
};

struct CpuProfile {
  bool present;
  bool family_known;
  uint32_t family;           // hw.cpufamily
  bool subfamily_known;
  uint32_t subfamily;        // hw.cpusubfamily
  bool topology_known;       // E/P split confirmed by DeviceTree
  uint32_t e_cores;
  uint32_t p_cores;
  uint32_t physical_cores;
  uint32_t logical_cores;
  uint32_t clusters;         // _COMM_PAGE_CPU_CLUSTERS
  uint32_t nperflevels;      // hw.nperflevels
  // D27 preserves the pre-R118-C host-driven CPU counts (hw.ncpu/commpage ncpu and
  // perflevel0 counts follow sysconf; commpage clusters stay 1; no perflevel1 keys).
  // D93 uses the fixed DeviceTree topology and exposes the full perflevel surface.
  bool legacy_host_counts;
  bool extended_perflevel_sysctl;
  CpuPerfLevel perflevels[2];
  bool l1i_known;            // global hw.l1icachesize (XNU: lowest perflevel)
  uint64_t l1i_cache;
  bool l1d_known;
  uint64_t l1d_cache;
  bool l2_known;             // global hw.l2cachesize (XNU: lowest perflevel)
  uint64_t l2_cache;
  uint32_t feature_flags;    // kCpuFeature* baseline bits
};

struct Profile {
  const char* id;                 // internal stable key, e.g. "D27"
  const char* product_name;       // marketing name shown in Settings
  const char* product_type;       // DeviceTree model / hw.product, e.g. "iPhone14,7"
  const char* board_config;       // DeviceTree board / hw.model, e.g. "D27AP"
  const char* soc;                // "A15 / T8110"
  uint32_t chip_id;               // SoC chip-id, e.g. 0x8110 (D27) / 0x8140 (D93); NOT the random ECID
  uint32_t board_id;              // SoC board-id, e.g. 0x0E (D27) / 0x0C (D93)
  const char* model_number;       // regional part number, nullptr when unverified
  const char* model_number_source; // provenance, nullptr when unverified
  const char* regulatory_model;   // regulatory model, nullptr when unverified
  const char* region_info;        // DeviceTree region-info
  bool enabled;                   // whether this release may select the profile
  CpuProfile cpu;                 // CPU platform identity/topology; see cpu_profile_consistent()
};

const Profile* d27();
const Profile* d93();
const Profile* for_model(const char* product_type);

// CPU profile for a ProductType; nullptr for an unknown model (never falls back to D27).
const CpuProfile* cpu_profile_for_model(const char* product_type);

// Validates the CPU profile fields that production code relies on. Unknown cache/L1
// values are allowed when their *_known flag is false; unverified family/subfamily,
// inconsistent topology or impossible perflevels are rejected with a short reason.
bool cpu_profile_consistent(const CpuProfile& cpu, char* why, size_t cap);

// Stable namespace for a profile's persisted identity. D27 keeps upstream's canonical
// path; any other profile gets its own path suffix so switching models cannot inherit
// another profile's serial, UUID, or ECID.
const char* identity_scope_relpath(const Profile& profile);

}  // namespace idroid::device_profile
