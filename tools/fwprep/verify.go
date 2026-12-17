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
// With -device MODEL the selected profile is pinned to iPhone14,7-ios18 and the verified
// 18.6.2/22G100 target. Without -device the root itself must still be the verified target.
func verifyRoot(root, profile string) error {
	dir := filepath.Join(root, registryDir)
	rv := resolveRootVersion(root, dir, profile)
	if rv.err != nil {
		return rv.err
	}
	if profile != "" {
		exp, ok := expectedForProfile(profile)
		if !ok {
			return fmt.Errorf("unknown device profile %q", profile)
		}
		if exp.state == versionTarget && rv.state != versionTarget {
			return fmt.Errorf("device profile %q: firmware state is not the verified target %s/%s", profile, exp.version, exp.build)
		}
	}
	// The retained tree is not required for an already-built registry (a v7 root without a
	// tree migrates its metadata in place), but if one is kept it must be structurally valid.
	treePath := filepath.Join(dir, registryTree)
	if _, err := os.Stat(treePath); err == nil {
		if _, _, err := readDeviceTree(treePath); err != nil {
			return fmt.Errorf("retained device tree invalid: %w", err)
		}
	} else if !os.IsNotExist(err) {
		return fmt.Errorf("retained device tree unreadable: %w", err)
	}
	stamp, err := os.ReadFile(filepath.Join(dir, registryStamp))
	if err != nil {
		return fmt.Errorf("registry.version unreadable: %w", err)
	}
	if string(stamp) != registryVersion {
		return fmt.Errorf("registry.version is %q, want %q", string(stamp), registryVersion)
	}
	if err := verifyVersionMetadata(dir, rv); err != nil {
		return err
	}
	return nil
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
	for _, line := range versionIdentityLines(rv.fw) {
		k, want, _ := cutIdentityLine(line)
		if id[k] != want {
			return fmt.Errorf("identity %s is %q, want %q", k, id[k], want)
		}
	}
	return nil
}

func verifyCmd(args []string) error {
	fl := flag.NewFlagSet("verify", flag.ExitOnError)
	root := fl.String("root", "", "the root whose version metadata and registry to validate")
	device := fl.String("device", "", "the selected device profile (e.g. iPhone14,7-ios18); pins the expected firmware version")
	fl.Parse(args)
	if *root == "" || fl.NArg() != 0 {
		usage()
	}
	if err := verifyRoot(*root, *device); err != nil {
		return err
	}
	fmt.Println("verify: ok")
	return nil
}
