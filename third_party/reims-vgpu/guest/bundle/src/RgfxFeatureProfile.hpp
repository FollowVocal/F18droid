// The feature profile the device answers (`featureProfile`, SPI). At device creation Metal reads
// it before anything else and keys three things on it: the device's limits, its GPU families and
// its feature queries. A guest's Metal that has no limits for the profile it reads leaves every
// limit 0 and ends the process at its first check of one. WindowServer is that process, so the
// guest has no desktop.
//
// The device answers the x86 Macs' profile, which the guest's Metal knows, on every host. Under
// macOS 26.7.1 both of the oracle's GPUs answer 10002 (the Radeon Pro 5300M and the UHD 630;
// measured, docs/graphics-kext/dgpu-oracle.md, Q11), and under macOS 12 both of their drivers
// answer 10001 (AMDRadeonX6000's and AppleIntelKBLGraphics' on 12.7.6), which
// 12's Metal has limits for (it has none for the M3 Max's 10: 12.7.6's WindowServer ends at
// device creation under it). macOS 11's Metal is taken to be 12's here: its boots stop in the
// kernel before WindowServer (Graft's to fix).
//
// Which of the two the guest's Metal knows is told by what it has, not by its version: Metal that
// has the MTLArchitecture class (macOS 13 and later) gets 10002, under which 26.7.2 boots to its
// desktop, and Metal without it (macOS 11 and 12) gets 10001. Under 10002, macOS 26's WindowServer
// asks for tiled textures of 6 and 7 levels over a buffer, which the host makes (RgfxBuffer.mm).

#ifndef RGFX_FEATURE_PROFILE_HPP
#define RGFX_FEATURE_PROFILE_HPP

#include <TargetConditionals.h>

#include <cstdint>

namespace rgfx_profile {

// The profile macOS 11 and 12's x86 GPU drivers answer.
constexpr uint64_t kX86Mac12 = 10001;

// The profile macOS 26's x86 GPU drivers answer.
constexpr uint64_t kX86Mac = 10002;

// The profile iOS 27.2.1's own driver answers on the A15 (AGXMetalG14's
// -[AGXG14FamilyDevice featureProfile], read from the iPhone14,7 firmware's shared cache). iOS's
// Metal has limits for the Apple GPUs' profiles alone (0 to 13 in 27.2.1's -[_MTLDevice
// initLimits]) and none for the x86 Macs': under 10002 its initLimits ends the process at
// "_limits.maxColorAttachments > 0" (measured under iDroid, 2026-12-08).
constexpr uint64_t kIPhoneA15 = 9;

// R118-D: the profile the D93 (iPhone17,1 / A18 Pro) AGXMetalG17P answers:
// -[AGXG17FamilyDevice featureProfile] is `mov w0, #0xb; ret` = 11
// (r118-iphone16pro/evidence/AGXMetalG17P, SHA-256
// 7abbe277f252f553411d2ff9cca37ee3ce760063915ac731e960f39da1f28fc9).
// The D93 DeviceTree gives graphics-featureset-class APPLE9 (Apple1..9 compatible),
// metal-standard 256, opengl-standard 768, memory class 8. Its exact Apple9
// feature-set matrix is NOT VERIFIED, so the conservative legacy iOS answer (0..16)
// is kept for both profiles; the host's device-info blob still supplies resource and
// Vulkan limits (RgfxCaps).
constexpr uint64_t kIPhoneA18Pro = 11;

struct iPhoneProfile
{
	uint64_t featureProfile;
	int64_t maxAppleFamily;   // raw MTLGPUFamily: 1008 = Apple8, 1009 = Apple9
	uint64_t maxFeatureSet;   // conservative legacy iOS answer
};

constexpr bool sameModel(const char *a, const char *b)
{
	if (!a || !b)
		return false;
	while (*a && *a == *b) {
		++a;
		++b;
	}
	return *a == *b;
}

// D27 / unknown models keep the pre-R118-D A15 answers byte-for-byte; only the
// explicit D93 product type opts into the A18 Pro profile.
constexpr iPhoneProfile profileForModel(const char *model)
{
	if (sameModel(model, "iPhone17,1"))
		return {kIPhoneA18Pro, 1009, 16};
	return {kIPhoneA15, 1008, 16};
}

constexpr uint64_t featureProfileForModel(const char *model)
{
	return profileForModel(model).featureProfile;
}

// Pure family classification (testable on any host). Apple families 1..max are
// true; the next Apple families, Mac/Mac Catalyst families are false; anything
// else (Common/Metal families and unnamed values) is the host's answer.
constexpr bool classifyIPhoneFamily(const char *model, int64_t family, bool *answer)
{
	const iPhoneProfile p = profileForModel(model);
	if (family >= 1001 && family <= p.maxAppleFamily)
		return *answer = true, true;
	if ((family > p.maxAppleFamily && family <= 1999) ||
	    (family >= 2001 && family <= 2999) || (family >= 4001 && family <= 4999))
		return *answer = false, true;
	return false;
}

constexpr bool classifyIPhoneFeatureSet(const char *model, uint64_t set, bool *answer)
{
	return *answer = set <= profileForModel(model).maxFeatureSet, true;
}

// The profile the device answers. On macOS: the x86 Macs' that the guest's Metal knows, 10002
// where it has the MTLArchitecture class, else 10001. On iOS: the product model's profile
// (A15 profile for D27 or no model, A18 Pro profile for iPhone17,1).
constexpr uint64_t forGuest(bool metalHasArchitecture, const char *model = nullptr)
{
#if TARGET_OS_IPHONE
	return featureProfileForModel(model);
#else
	(void)model;
	return metalHasArchitecture ? kX86Mac : kX86Mac12;
#endif
}

// On an iPhone the device is an A15's to the system's frameworks, as its profile says: they
// pick their paths by the Apple GPU families and the iOS feature sets (MetalPerformanceShaders
// makes no device of its own for one of no Apple family, and ends the process there), which a
// host's answers, a Mac GPU's, never hold. The A15's answers, by raw value: the Apple families
// 1 to 8 (1001 to 1008) and every iOS feature set (0 to 16) yes; the Mac and Mac Catalyst
// families (2001, 2002, 4001, 4002) and the macOS and tvOS feature sets (10000 and up) no.
// False where the A15's answer is the host's own (the Common and Metal families, and any value
// that names nothing here).
constexpr bool iPhoneFamily(int64_t family, bool *answer, const char *model = nullptr)
{
#if TARGET_OS_IPHONE
	return classifyIPhoneFamily(model, family, answer);
#else
	(void)model;
	(void)family;
	(void)answer;
	return false;
#endif
}

constexpr bool iPhoneFeatureSet(uint64_t set, bool *answer, const char *model = nullptr)
{
#if TARGET_OS_IPHONE
	return classifyIPhoneFeatureSet(model, set, answer);
#else
	(void)model;
	(void)set;
	(void)answer;
	return false;
#endif
}

} // namespace rgfx_profile

#endif
