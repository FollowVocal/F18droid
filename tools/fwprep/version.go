// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"fmt"
	"os"
	"path/filepath"

	"github.com/blacktop/go-plist"
)

// The OS version the guest sees (kern.osversion, kern.osproductversion, kern.osrelease,
// kern.version and IOKitBuildVersion) is the target firmware's compatibility metadata, not
// ikernel's own version. ProductVersion and ProductBuildVersion come from the root's
// SystemVersion.plist; the kernel release strings come from the matching firmware's
// kernelcache. Only builds whose kernel version was read from actual firmware material are
// listed, and an unlisted build is never mapped to another release's Darwin version.
type firmwareVersion struct {
	Model          string // verified DeviceTree model (iPhone14,7 / iPhone17,1)
	ProductVersion string // SystemVersion.plist ProductVersion
	Build          string // SystemVersion.plist ProductBuildVersion
	Darwin         string // kern.osrelease
	XNU            string // xnu tag embedded in KernVersion
	KernVersion    string // exact Darwin Kernel Version string from the firmware kernelcache
}

// firmwareKey distinguishes same-build firmware across models: D27 and D93 both use
// 22G100 but their verified kernel strings differ (T8110 vs T8140).
type firmwareKey struct {
	model string
	build string
}

// firmwareVersions is keyed by (model, ProductBuildVersion). Provenance for 22G100:
//   - iPhone14,7_18.6.2_22G100_Restore.ipsw: BuildManifest ProductVersion 18.6.2,
//     ProductBuildVersion 22G100; kernelcache.release.iphone14b kernel string ends
//     RELEASE_ARM64_T8110 (D27).
//   - iPhone17,1_18.6.2_22G100_Restore.ipsw: BuildManifest 18.6.2 / 22G100;
//     kernelcache kernel string ends RELEASE_ARM64_T8140 (D93).
//
// Do not add an entry for a whole iOS release: every model/build must have its own
// verified kernel version, because Darwin and XNU differ between releases and builds.
var firmwareVersions = map[firmwareKey]firmwareVersion{
	{"iPhone14,7", "22G100"}: {
		Model:          "iPhone14,7",
		ProductVersion: "18.6.2",
		Build:          "22G100",
		Darwin:         "24.6.0",
		XNU:            "xnu-11417.140.69~16",
		KernVersion:    "Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110",
	},
	{"iPhone17,1", "22G100"}: {
		Model:          "iPhone17,1",
		ProductVersion: "18.6.2",
		Build:          "22G100",
		Darwin:         "24.6.0",
		XNU:            "xnu-11417.140.69~16",
		KernVersion:    "Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:57 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8140",
	},
}

// Supported product targets are iPhone14,7-ios18 and iPhone17,1-ios18 (both 18.6.2 /
// 22G100 / Darwin 24.6.0). No root is silently mapped to another model or iOS release.
const defaultIOKitBuildVersion = "Darwin Kernel Version 24.6.0"

// versionWriteFile is the atomic writer for the version-bearing files (identity, registry,
// registry.version). Tests replace it to simulate a failure part-way through a commit.
// Restoring a previous state always uses writeFileAtomic directly, so a simulated write
// fault cannot disable recovery.
var versionWriteFile = writeFileAtomic

func writeVersionFile(path string, data []byte) error { return versionWriteFile(path, data) }

// versionState is the firmware-version state of a root. Only the verified iOS 18.6.2 /
// 22G100 target is supported; an unknown or invalid root keeps any existing valid version
// metadata and never falls back to another iOS release.
type versionState int

const (
	versionTarget  versionState = iota // verified target build (18.6.2/22G100)
	versionUnknown                     // valid SystemVersion but unlisted/mismatched build
	versionInvalid                     // SystemVersion missing, unreadable, malformed or incomplete
)

// rootVersion is the resolved version state of a root; err is non-nil for unknown/invalid
// states (and for profile mismatches), in which case callers must not rewrite version files.
type rootVersion struct {
	state versionState
	fw    firmwareVersion // verified target config when state == versionTarget
	read  firmwareVersion // values read from SystemVersion.plist when readable
	err   error
}

// profileExpectation pins the single supported device profile to its firmware version and
// build. The legacy 27.2.1/24B156 phone profile was removed in R61.
type profileExpectation struct {
	model, version, build string
	state                 versionState
}

var profileExpectations = map[string]profileExpectation{
	"iPhone14,7-ios18": {model: "iPhone14,7", version: "18.6.2", build: "22G100", state: versionTarget},
	"iPhone17,1-ios18": {model: "iPhone17,1", version: "18.6.2", build: "22G100", state: versionTarget},
}

// expectedForProfile returns the pinned expectation for a selected device profile.
func expectedForProfile(profile string) (profileExpectation, bool) {
	e, ok := profileExpectations[profile]
	return e, ok
}

// readSystemVersion reads the root's actual firmware version (the restore image's
// SystemVersion.plist). A missing, unreadable, malformed or incomplete file is an error to
// this helper; resolveRootVersion decides whether it is a legacy tree-less root or a real
// root whose materials are invalid.
func readSystemVersion(root string) (firmwareVersion, error) {
	b, err := os.ReadFile(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist"))
	if err != nil {
		return firmwareVersion{}, err
	}
	var sv struct {
		ProductVersion      string `plist:"ProductVersion"`
		ProductBuildVersion string `plist:"ProductBuildVersion"`
	}
	if _, err := plist.Unmarshal(b, &sv); err != nil {
		return firmwareVersion{}, err
	}
	if sv.ProductVersion == "" || sv.ProductBuildVersion == "" {
		return firmwareVersion{}, fmt.Errorf("SystemVersion.plist: missing ProductVersion or ProductBuildVersion")
	}
	return firmwareVersion{ProductVersion: sv.ProductVersion, Build: sv.ProductBuildVersion}, nil
}

// firmwareForRoot returns the verified target metadata only when the root's SystemVersion
// names exactly one listed product version and build for the given model (default D27 for
// legacy callers). It is the narrow lookup used by tests; resolveRootVersion also
// distinguishes the known default and unknown states.
func firmwareForRoot(root string, models ...string) (firmwareVersion, bool) {
	sv, err := readSystemVersion(root)
	if err != nil {
		return firmwareVersion{}, false
	}
	model := d27Profile().ProductType
	if len(models) > 0 && models[0] != "" {
		model = models[0]
	}
	v, ok := firmwareVersions[firmwareKey{model, sv.Build}]
	if !ok || v.ProductVersion != sv.ProductVersion {
		return firmwareVersion{}, false
	}
	return v, true
}

func (v firmwareVersion) iokitBuildVersion() string { return "Darwin Kernel Version " + v.Darwin }

// iokitBuildVersionForRegistry is the root-level IOKitBuildVersion property for the
// verified iOS 18 target; unsupported roots have no fallback to another release.
func iokitBuildVersionForRegistry(root string, models ...string) string {
	if v, ok := firmwareForRoot(root, models...); ok {
		return v.iokitBuildVersion()
	}
	return defaultIOKitBuildVersion
}

// iokitBuildVersionForState is IOKitBuildVersion for a resolved state.
func iokitBuildVersionForState(rv rootVersion) string {
	if rv.state == versionTarget {
		return rv.fw.iokitBuildVersion()
	}
	return defaultIOKitBuildVersion
}

func hasCoreServicesDir(root string) bool {
	st, err := os.Stat(filepath.Join(root, "System/Library/CoreServices"))
	return err == nil && st.IsDir()
}

// existingVersionConfig reports whether the root already holds version metadata that a
// later unknown/invalid SystemVersion must not silently discard: an identity with OS
// version fields, or a registry whose IOKitBuildVersion is not the upstream default.
func existingVersionConfig(dir string) bool {
	if b, err := os.ReadFile(filepath.Join(dir, identityFile)); err == nil {
		for _, line := range splitIdentityLines(b) {
			if k, v, ok := cutIdentityLine(line); ok && v != "" && (k == "os_version" || k == "os_build" || k == "os_release" || k == "kern_version") {
				return true
			}
		}
	}
	if v, err := readRegistry(filepath.Join(dir, registryFile)); err == nil {
		if node, _, ok := registryNodes(v); ok {
			if props, i := node.get("props"); i >= 0 {
				if pd, ok := props.(vDict); ok {
					if bv, _ := pd.get("IOKitBuildVersion"); bv != nil {
						if s, ok := bv.(vStr); ok && s != "" && string(s) != defaultIOKitBuildVersion {
							return true
						}
					}
				}
			}
		}
	}
	return false
}

// rootModelHint reads the retained DeviceTree model, or the identity's explicit machine,
// so a profile-less verify/registry call still distinguishes iPhone14,7 from iPhone17,1.
func rootModelHint(dir string) string {
	if dt, _, err := readDeviceTree(filepath.Join(dir, registryTree)); err == nil {
		if m, _ := dt.prop("model"); m != nil {
			if s := cstr(m); s != "" {
				return s
			}
		}
	}
	if id, err := readIdentityLines(dir); err == nil {
		if m := id["machine"]; m != "" {
			return m
		}
	}
	return ""
}

// resolveRootVersion determines the firmware-version state of root without changing any
// files. profile is the selected device profile ("iPhone14,7-ios18" / "iPhone17,1-ios18")
// or "" when omitted. Only verified 18.6.2/22G100 targets for D27 or D93 are accepted.
func resolveRootVersion(root, dir, profile string) rootVersion {
	return resolveRootVersionForModel(root, dir, profile, "")
}

func resolveRootVersionForModel(root, dir, profile, modelHint string) rootVersion {
	if profile != "" {
		exp, ok := expectedForProfile(profile)
		if !ok {
			return rootVersion{state: versionInvalid, err: fmt.Errorf("unknown device profile %q", profile)}
		}
		if modelHint != "" && modelHint != exp.model {
			return rootVersion{state: versionUnknown,
				err: fmt.Errorf("device profile %q expects model %s, root device tree has %s", profile, exp.model, modelHint)}
		}
		sv, err := readSystemVersion(root)
		if err != nil {
			return rootVersion{state: versionInvalid, err: fmt.Errorf("device profile %q: firmware version materials unavailable: %w", profile, err)}
		}
		if sv.ProductVersion != exp.version || sv.Build != exp.build {
			return rootVersion{state: versionUnknown, read: sv,
				err: fmt.Errorf("device profile %q expects %s/%s, root SystemVersion is %s/%s", profile, exp.version, exp.build, sv.ProductVersion, sv.Build)}
		}
		v, ok := firmwareVersions[firmwareKey{exp.model, exp.build}]
		if !ok || v.ProductVersion != exp.version {
			return rootVersion{state: versionInvalid, err: fmt.Errorf("device profile %q: no verified version configuration for %s/%s", profile, exp.version, exp.build)}
		}
		return rootVersion{state: versionTarget, fw: v, read: sv}
	}

	sv, err := readSystemVersion(root)
	if err != nil {
		return rootVersion{state: versionInvalid, err: fmt.Errorf("firmware version materials invalid: %w", err)}
	}
	model := modelHint
	if model == "" {
		model = rootModelHint(dir)
	}
	if model == "" {
		// Legacy roots have no tree/identity model; keep the historical D27 default.
		model = d27Profile().ProductType
	}
	if v, ok := firmwareVersions[firmwareKey{model, sv.Build}]; ok && v.ProductVersion == sv.ProductVersion {
		return rootVersion{state: versionTarget, fw: v, read: sv}
	}
	return rootVersion{state: versionUnknown, read: sv,
		err: fmt.Errorf("unrecognised firmware %s %s/%s: only verified D27/D93 iOS 18.6.2/22G100 is supported", model, sv.ProductVersion, sv.Build)}
}
