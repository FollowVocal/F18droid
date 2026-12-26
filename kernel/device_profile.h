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

// Display limits for one Guest hardware profile. Every width accepted by the App
// (PhoneDisplay) and by kernel/identity.cpp::configure_display() comes from here; D27
// keeps its upstream {320,346,390,406,460,520} / 390 pt default, D93 adds the D93
// native 402 pt (1206x2622 @3x) and defaults to it.
struct DisplayProfile {
  bool present;
  uint32_t default_points;            // default logical width in points
  uint32_t allowed_points[8];
  uint32_t allowed_count;
  uint32_t native_width;              // native panel pixels (D27 1170, D93 1206)
  uint32_t native_height;             // native panel pixels (D27 2532, D93 2622)
  uint32_t native_ppi;                // panel pixels per inch at native_width
  uint32_t min_aspect_num;            // shortest accepted aspect (height/width)
  uint32_t min_aspect_den;
  uint32_t max_aspect_num;            // tallest accepted aspect (21:9)
  uint32_t max_aspect_den;
};

// GPU identity and capability limits for one Guest hardware profile. Values are
// descriptive/verified where marked; unverified feature-set detail stays explicitly
// NOT VERIFIED and is never invented. D27 keeps its pre-R118-D A15 profile unchanged
// (featureProfile 9, Apple families 1..8, iOS feature sets 0..16). D93 uses the
// AGXMetalG17P featureProfile 11 and the D93 DeviceTree APPLE9 class/memory class 8,
// with the legacy iOS feature-set answer (0..16) kept conservative because the exact
// Apple9 feature-set matrix has not been verified.
struct GpuProfile {
  bool present;
  const char* id;                     // "D27" / "D93"
  const char* compatible;             // DeviceTree GPU compatible, e.g. "gpu,t8140"
  const char* marketing_name;         // "Apple A15 GPU" / "Apple A18 Pro GPU"
  const char* feature_set_class;      // DeviceTree graphics-featureset-class
  const char* feature_set_fallbacks;  // DeviceTree graphics-featureset-fallbacks
  uint64_t feature_profile;           // -[AGXG*FamilyDevice featureProfile]
  bool feature_profile_verified;      // true when the value came from the original binary
  uint64_t max_apple_family;          // raw MTLGPUFamily: 1008 (Apple8) / 1009 (Apple9)
  uint64_t max_ios_feature_set;       // conservative legacy answer (16 for both)
  bool feature_set_detail_verified;   // false: Apple9-specific matrix is NOT VERIFIED
  uint32_t memory_class;              // DeviceTree device-perf-memory-class
  bool memory_class_verified;
  uint32_t metal_standard;
  uint32_t opengl_standard;
  uint32_t perf_states;
  uint32_t reg_count;
  uint64_t reg_base[2];
  uint64_t reg_size[2];
  uint32_t artwork_scale;
  const char* framebuffer_identifier; // D93 DT UUID; nullptr when not recorded
  bool legacy_a15_answers;            // true only for the unchanged D27 path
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
  DisplayProfile display;         // profile-driven display limits (D27 upstream / D93 402pt)
  GpuProfile gpu;                 // GPU identity/feature limits; D27 preserved
};

const Profile* d27();
const Profile* d93();
const Profile* for_model(const char* product_type);

// CPU profile for a ProductType; nullptr for an unknown model (never falls back to D27).
const CpuProfile* cpu_profile_for_model(const char* product_type);

// GPU profile for a ProductType; nullptr for an unknown model.
const GpuProfile* gpu_profile_for_model(const char* product_type);
// Display profile for a ProductType; nullptr for an unknown model.
const DisplayProfile* display_profile_for_model(const char* product_type);

// Validates the CPU profile fields that production code relies on. Unknown cache/L1
// values are allowed when their *_known flag is false; unverified family/subfamily,
// inconsistent topology or impossible perflevels are rejected with a short reason.
bool cpu_profile_consistent(const CpuProfile& cpu, char* why, size_t cap);

// Validates the GPU and Display profile fields that production code relies on.
bool gpu_profile_consistent(const GpuProfile& gpu, char* why, size_t cap);
bool display_profile_consistent(const DisplayProfile& display, char* why, size_t cap);

// Stable namespace for a profile's persisted identity. D27 keeps upstream's canonical
// path; any other profile gets its own path suffix so switching models cannot inherit
// another profile's serial, UUID, or ECID.
const char* identity_scope_relpath(const Profile& profile);

}  // namespace idroid::device_profile
