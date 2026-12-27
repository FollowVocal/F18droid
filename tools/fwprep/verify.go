// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"flag"
	"fmt"
	"os"
	"path/filepath"
)

// verifyRoot validates the root's version metadata and the structural integrity of the
// registry and identity that ikernel will read at boot. It is the same validation the
// registry refresh/repair uses (resolveRootVersion, readRegistry/readIdentityLines, the
// shared verifyVersionMetadata), not a textual search: a malformed registry.bin, a wrong
// stamp, a missing/mismatched identity field, a wrong IOKitBuildVersion, a mismatched
// SystemVersion profile, or an unreadable retained DeviceTree all fail with a specific
// error. A retained DeviceTree is optional (a v7 root without one can migrate in place),
// but when present it must parse.
//
// With -device MODEL the selected profile is pinned to iPhone14,7-ios18 or
// iPhone17,1-ios18 and the verified 18.6.2/22G100 target. Without -device the root itself
// must still resolve to a verified D27/D93 target.
func verifyRoot(root, profile string) error {
	modelHint, err := verifyRootMetadata(root, profile)
	if err != nil {
		return err
	}
	if profile == "iPhone17,1-ios18" || (profile == "" && modelHint == "iPhone17,1") {
		reg, ok := verifiedNoPatchCaches[verifiedNoPatchDRootUUID]
		if !ok || reg == nil || reg.TargetMode != relocatedTargetMode {
			return fmt.Errorf("D93 relocated cache policy registration missing or not enabled")
		}
		for _, rel := range []string{"private/preboot/Cryptexes/OS/" + iosCacheDir, iosCacheDir} {
			cdir := filepath.Join(root, rel)
			mainPath := filepath.Join(cdir, strictMainCacheName)
			if _, err := os.Lstat(mainPath); err != nil {
				if os.IsNotExist(err) {
					continue
				}
				return fmt.Errorf("D93 main cache stat failed (%s): %w", mainPath, err)
			}
			// Reject symlink escape on the cache directory or the main cache file itself.
			dst, err := os.Lstat(cdir)
			if err != nil || !dst.IsDir() || dst.Mode()&os.ModeSymlink != 0 {
				return fmt.Errorf("D93 cache directory %s is not a real directory", cdir)
			}
			mst, err := os.Lstat(mainPath)
			if err != nil || !mst.Mode().IsRegular() {
				return fmt.Errorf("D93 main cache %s is not a regular file", mainPath)
			}
			if err := verifyRelocatedNoCodePatchOnly(cdir, reg); err != nil {
				return fmt.Errorf("D93 relocated cache verification: %w", err)
			}
			return nil
		}
		return fmt.Errorf("D93 relocated cache verification: main dyld cache (%s) missing from expected cache directories; refusing verify", strictMainCacheName)
	}
	return nil
}

// verifyRootMetadata checks the root's version metadata, registry stamp, and identity
// without inspecting dyld cache contents. It returns modelHint from a retained tree.
func verifyRootMetadata(root, profile string) (string, error) {
	dir := filepath.Join(root, registryDir)
	modelHint := ""
	treePath := filepath.Join(dir, registryTree)
	if _, err := os.Stat(treePath); err == nil {
		dt, _, err := readDeviceTree(treePath)
		if err != nil {
			return "", fmt.Errorf("retained device tree invalid: %w", err)
		}
		if m, ok := dt.prop("model"); ok {
			modelHint = cstr(m)
		}
	} else if !os.IsNotExist(err) {
		return "", fmt.Errorf("retained device tree unreadable: %w", err)
	}
	rv := resolveRootVersionForModel(root, dir, profile, modelHint)
	if rv.err != nil {
		return "", rv.err
	}
	if profile != "" {
		exp, ok := expectedForProfile(profile)
		if !ok {
			return "", fmt.Errorf("unknown device profile %q", profile)
		}
		if exp.state == versionTarget && rv.state != versionTarget {
			return "", fmt.Errorf("device profile %q: firmware state is not the verified target %s/%s", profile, exp.version, exp.build)
		}
	}
	stamp, err := os.ReadFile(filepath.Join(dir, registryStamp))
	if err != nil {
		return "", fmt.Errorf("registry.version unreadable: %w", err)
	}
	if string(stamp) != registryVersion {
		return "", fmt.Errorf("registry.version is %q, want %q", string(stamp), registryVersion)
	}
	if err := verifyVersionMetadata(dir, rv); err != nil {
		return "", err
	}
	return modelHint, nil
}

// verifyVersionMetadata checks the structural registry/identity version metadata for rv.
// The checks are shared by verifyRoot and versionMetadataMatches (which drives in-place
// repair when the stamp is already current but the files disagree).
func verifyVersionMetadata(dir string, rv rootVersion) error {
	wantIOKit := iokitBuildVersionForState(rv)
	v, err := readRegistry(filepath.Join(dir, registryFile))
	if err != nil {
		return fmt.Errorf("registry.bin unreadable or invalid: %w", err)
	}
	node, _, ok := registryNodes(v)
	if !ok {
		return fmt.Errorf("registry.bin has no root node")
	}
	props, _ := node.get("props")
	pd, ok := props.(vDict)
	if !ok {
		return fmt.Errorf("registry.bin root has no properties")
	}
	bv, _ := pd.get("IOKitBuildVersion")
	got, ok := bv.(vStr)
	if !ok {
		return fmt.Errorf("registry.bin root IOKitBuildVersion missing or not a string")
	}
	if string(got) != wantIOKit {
		return fmt.Errorf("registry.bin IOKitBuildVersion is %q, want %q", string(got), wantIOKit)
	}
	id, err := readIdentityLines(dir)
	if err != nil && !os.IsNotExist(err) {
		return fmt.Errorf("identity unreadable: %w", err)
	}
	if rv.state != versionTarget {
		return fmt.Errorf("unsupported firmware version state %d", rv.state)
	}
	if err != nil {
		return fmt.Errorf("identity missing for target %s/%s: want %s", rv.fw.ProductVersion, rv.fw.Build, rv.fw.KernVersion)
	}
	p, knownProfile := deviceProfileForModel(rv.fw.Model)
	if !knownProfile {
		return fmt.Errorf("no enabled device profile for verified model %q", rv.fw.Model)
	}
	wantLines := versionIdentityLines(rv.fw)
	if p.ID != d27DeviceProfile.ID {
		// D93 and future profiles must carry explicit device and panel identity; ikernel's
		// built-in defaults are D27 and must never be inherited.
		wantLines = phoneIdentityLines(p, rv.fw)
	}
	for _, line := range wantLines {
		k, want, _ := cutIdentityLine(line)
		if id[k] != want {
			return fmt.Errorf("identity %s is %q, want %q", k, id[k], want)
		}
	}
	// Reject an identity that explicitly names another device even when D27 only stores
	// version fields. Empty/present device fields are tolerated for legacy D27 roots.
	for _, field := range []struct{ key, want string }{
		{"machine", p.ProductType},
		{"board", p.BoardConfig},
		{"target_type", p.TargetType},
	} {
		if got := id[field.key]; got != "" && got != field.want {
			return fmt.Errorf("identity %s is %q, want %q", field.key, got, field.want)
		}
	}
	if p.ID != d27DeviceProfile.ID {
		if registryHasClass(v, "AppleH13CamIn") {
			return fmt.Errorf("D93 registry must not contain D27/H13 camera services")
		}
		if p.ID == d93DeviceProfile.ID && !registryHasClass(v, "AppleH16CamIn") {
			return fmt.Errorf("D93 registry missing AppleH16CamIn camera service")
		}
	}
	return nil
}

func registryHasClass(v value, class string) bool {
	node, children, ok := registryNodes(v)
	if !ok {
		return false
	}
	if c, _ := node.get("class"); c == vStr(class) {
		return true
	}
	for _, child := range children {
		if registryHasClass(child, class) {
			return true
		}
	}
	return false
}

func verifyCmd(args []string) error {
	fl := flag.NewFlagSet("verify", flag.ExitOnError)
	root := fl.String("root", "", "the root whose version metadata and registry to validate")
	device := fl.String("device", "", "the selected device profile (e.g. iPhone14,7-ios18); pins the expected firmware version")
	exclaveOS := fl.Bool("exclaveos", false, "for D93: also validate the complete factory ExclaveOS tree and System link")
	fl.Parse(args)
	if *root == "" || fl.NArg() != 0 {
		usage()
	}
	if err := verifyRoot(*root, *device); err != nil {
		return err
	}
	if *exclaveOS && *device == "iPhone17,1-ios18" {
		if err := verifyD93ExclaveOS(*root); err != nil {
			return err
		}
	}
	fmt.Println("verify: ok")
	return nil
}
