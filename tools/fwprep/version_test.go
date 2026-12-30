// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const testSystemVersionTemplate = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>ProductBuildVersion</key>
	<string>%BUILD%</string>
	<key>ProductVersion</key>
	<string>%VERSION%</string>
</dict>
</plist>
`

const (
	testIOS18Version = "18.6.2"
	testIOS18Build   = "22G100"
	testIOS27Version = "27.2.1"
	testIOS27Build   = "24B156"
	testKernIOS18    = "Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110"
	testKernIOS18D93 = "Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:57 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8140"
	testKernIOS27    = "Darwin Kernel Version 27.2.0: Tue Oct 13 21:26:30 PDT 2026; root:xnu-13432.42.3~28/RELEASE_ARM64_T8110"
)

// treeWithModel is a tiny flattened DeviceTree whose root has model, compatible and
// target-type, as a phone's has (smaller trees in registry_test.go have no model at all).
func treeWithModel(model string) []byte {
	props := [][2]string{
		{"name", "device-tree"},
		{"model", model},
		{"compatible", "D27AP\x00" + model + "\x00AppleARM"},
		{"target-type", "D27"},
	}
	b := append(u32(uint32(len(props))), u32(0)...)
	for _, p := range props {
		name := make([]byte, 32)
		copy(name, p[0])
		val := append([]byte(p[1]), 0)
		b = append(b, name...)
		b = append(b, u32(uint32(len(val)))...)
		b = append(b, val...)
		for len(b)%4 != 0 {
			b = append(b, 0)
		}
	}
	return b
}

func replaceSystemVersion(t *testing.T, root, version, build string) {
	t.Helper()
	dir := filepath.Join(root, "System/Library/CoreServices")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	b := []byte(strings.NewReplacer("%VERSION%", version, "%BUILD%", build).Replace(testSystemVersionTemplate))
	if err := os.WriteFile(filepath.Join(dir, "SystemVersion.plist"), b, 0o644); err != nil {
		t.Fatal(err)
	}
}

func removeSystemVersion(t *testing.T, root string) {
	t.Helper()
	path := filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist")
	if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
		t.Fatal(err)
	}
}

func corruptSystemVersion(t *testing.T, root string) {
	t.Helper()
	dir := filepath.Join(root, "System/Library/CoreServices")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "SystemVersion.plist"), []byte("<plist><dict><key>ProductVersion"), 0o644); err != nil {
		t.Fatal(err)
	}
}

// writeTestTree writes a tree file and returns its path; it does not install anything.
func writeTestTree(t *testing.T, tree []byte) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "DeviceTree")
	if err := os.WriteFile(path, tree, 0o644); err != nil {
		t.Fatal(err)
	}
	return path
}

func installTestTree(t *testing.T, root string, tree []byte) {
	t.Helper()
	// R61 tests use the single supported iOS 18.6.2 / 22G100 target unless a test
	// deliberately sets up abnormal version materials through installRegistry directly.
	if _, err := os.Stat(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist")); os.IsNotExist(err) {
		replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	}
	if err := installRegistry(root, writeTestTree(t, tree)); err != nil {
		t.Fatalf("installRegistry: %v", err)
	}
}

func installProfileTree(t *testing.T, root string, tree []byte, profile string) error {
	t.Helper()
	return installRegistryFor(root, writeTestTree(t, tree), profile)
}

func readIdentityMap(t *testing.T, root string) map[string]string {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(root, registryDir, identityFile))
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		t.Fatal(err)
	}
	out := map[string]string{}
	for _, line := range splitIdentityLines(b) {
		k, v, ok := cutIdentityLine(line)
		if !ok {
			t.Fatalf("identity line without '=': %q", line)
		}
		out[k] = v
	}
	return out
}

func writeIdentityMap(t *testing.T, root string, m map[string]string) {
	t.Helper()
	dir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	var lines []string
	for _, k := range []string{"machine", "board", "target_type", "hostname", "panel_width", "panel_height", "panel_ppi", "os_version", "os_build", "os_release", "kern_version"} {
		if v, ok := m[k]; ok {
			lines = append(lines, k+"="+v)
		}
	}
	if err := os.WriteFile(filepath.Join(dir, identityFile), []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		t.Fatal(err)
	}
}

func readRootBuildVersion(t *testing.T, root string) string {
	t.Helper()
	v, err := readRegistry(filepath.Join(root, registryDir, registryFile))
	if err != nil {
		t.Fatalf("readRegistry: %v", err)
	}
	node, _, ok := registryNodes(v)
	if !ok {
		t.Fatal("registry has no root node")
	}
	props, _ := node.get("props")
	pd, ok := props.(vDict)
	if !ok {
		t.Fatal("registry root has no props")
	}
	bv, _ := pd.get("IOKitBuildVersion")
	s, ok := bv.(vStr)
	if !ok {
		t.Fatalf("IOKitBuildVersion = %#v", bv)
	}
	return string(s)
}

func readStamp(t *testing.T, root string) string {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(root, registryDir, registryStamp))
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func identityBytes(t *testing.T, root string) ([]byte, bool) {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(root, registryDir, identityFile))
	if os.IsNotExist(err) {
		return nil, false
	}
	if err != nil {
		t.Fatal(err)
	}
	return b, true
}

func registryBytes(t *testing.T, root string) ([]byte, bool) {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(root, registryDir, registryFile))
	if os.IsNotExist(err) {
		return nil, false
	}
	if err != nil {
		t.Fatal(err)
	}
	return b, true
}

func stampBytes(t *testing.T, root string) ([]byte, bool) {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(root, registryDir, registryStamp))
	if os.IsNotExist(err) {
		return nil, false
	}
	if err != nil {
		t.Fatal(err)
	}
	return b, true
}

func assertNoVersionFiles(t *testing.T, root string) {
	t.Helper()
	for name, got := range map[string]bool{
		registryFile:  func() bool { _, ok := registryBytes(t, root); return ok }(),
		identityFile:  func() bool { _, ok := identityBytes(t, root); return ok }(),
		registryStamp: func() bool { _, ok := stampBytes(t, root); return ok }(),
	} {
		if got {
			t.Errorf("%s exists after an expected no-write failure", name)
		}
	}
}

type versionSnapshot struct {
	identity []byte
	hasID    bool
	registry []byte
	hasReg   bool
	stamp    []byte
	hasStamp bool
}

func snapVersionFiles(t *testing.T, root string) versionSnapshot {
	t.Helper()
	id, hasID := identityBytes(t, root)
	reg, hasReg := registryBytes(t, root)
	st, hasStamp := stampBytes(t, root)
	return versionSnapshot{id, hasID, reg, hasReg, st, hasStamp}
}

func assertVersionSnapshot(t *testing.T, root string, want versionSnapshot, what string) {
	t.Helper()
	id, hasID := identityBytes(t, root)
	reg, hasReg := registryBytes(t, root)
	st, hasStamp := stampBytes(t, root)
	if hasID != want.hasID || !bytes.Equal(id, want.identity) {
		t.Errorf("%s: identity changed (exists %v->%v)", what, want.hasID, hasID)
	}
	if hasReg != want.hasReg || !bytes.Equal(reg, want.registry) {
		t.Errorf("%s: registry changed (exists %v->%v)", what, want.hasReg, hasReg)
	}
	if hasStamp != want.hasStamp || !bytes.Equal(st, want.stamp) {
		t.Errorf("%s: stamp changed (exists %v->%v)", what, want.hasStamp, hasStamp)
	}
}

// failVersionWrite makes versionWriteFile fail for paths matching pred. Restoring a previous
// state uses writeFileAtomic directly, so the fault does not disable recovery.
func failVersionWrite(t *testing.T, pred func(path string) bool) {
	t.Helper()
	prev := versionWriteFile
	versionWriteFile = func(path string, data []byte) error {
		if pred(path) {
			return errors.New("injected version write failure")
		}
		return prev(path, data)
	}
	t.Cleanup(func() { versionWriteFile = prev })
}

func craftV7(t *testing.T, root string, removeTree, removeIdentity bool) {
	t.Helper()
	dir := filepath.Join(root, registryDir)
	v, err := readRegistry(filepath.Join(dir, registryFile))
	if err != nil {
		t.Fatal(err)
	}
	setRootIOKitBuildVersion(v, defaultIOKitBuildVersion)
	if err := writeRegistryAndStamp(dir, v, "7\n"); err != nil {
		t.Fatal(err)
	}
	if removeTree {
		if err := os.Remove(filepath.Join(dir, registryTree)); err != nil && !os.IsNotExist(err) {
			t.Fatal(err)
		}
	}
	if removeIdentity {
		if err := os.Remove(filepath.Join(dir, identityFile)); err != nil && !os.IsNotExist(err) {
			t.Fatal(err)
		}
	}
}

func TestFirmwareVersionLookup(t *testing.T) {
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	ver, ok := firmwareForRoot(root)
	if !ok {
		t.Fatal("18.6.2/22G100 was not recognised")
	}
	for _, c := range []struct{ name, got, want string }{
		{"ProductVersion", ver.ProductVersion, testIOS18Version},
		{"Build", ver.Build, testIOS18Build},
		{"Darwin", ver.Darwin, "24.6.0"},
		{"XNU", ver.XNU, "xnu-11417.140.69~16"},
		{"KernVersion", ver.KernVersion, testKernIOS18},
		{"iokitBuildVersion", ver.iokitBuildVersion(), "Darwin Kernel Version 24.6.0"},
	} {
		if c.got != c.want {
			t.Errorf("%s = %q, want %q", c.name, c.got, c.want)
		}
	}
	if len(firmwareVersions) != 2 {
		t.Errorf("firmwareVersions has %d builds, want D27 and D93 verified 22G100 entries", len(firmwareVersions))
	}
	for _, k := range []firmwareKey{{model: "iPhone14,7", build: "22G100"}, {model: "iPhone17,1", build: "22G100"}} {
		if _, ok := firmwareVersions[k]; !ok {
			t.Errorf("%+v missing from firmwareVersions", k)
		}
	}
	// Profile expectations: iPhone14,7-ios18 and iPhone17,1-ios18 are pinned to 18.6.2/22G100;
	// the legacy iOS 27 default profile was removed.
	for _, profile := range []string{"iPhone14,7-ios18", "iPhone17,1-ios18"} {
		if e, ok := expectedForProfile(profile); !ok || e.state != versionTarget || e.version != testIOS18Version || e.build != testIOS18Build {
			t.Errorf("%s expectation = %+v, ok=%v", profile, e, ok)
		}
	}
	if _, ok := expectedForProfile("iPhone14,7"); ok {
		t.Error("legacy iOS27 profile iPhone14,7 is still accepted")
	}
	if _, ok := expectedForProfile("iPhone99,1"); ok {
		t.Error("unknown profile accepted")
	}
}

func TestResolveRootVersionStates(t *testing.T) {
	// R61: a tree-less root without SystemVersion is invalid; there is no fallback target.
	legacy := t.TempDir()
	if rv := resolveRootVersion(legacy, filepath.Join(legacy, registryDir), ""); rv.state != versionInvalid || rv.err == nil {
		t.Errorf("legacy: state=%d err=%v", rv.state, rv.err)
	}

	// Target build.
	target := t.TempDir()
	replaceSystemVersion(t, target, testIOS18Version, testIOS18Build)
	if rv := resolveRootVersion(target, filepath.Join(target, registryDir), ""); rv.state != versionTarget || rv.err != nil || rv.fw.Build != testIOS18Build {
		t.Errorf("target: state=%d err=%v fw=%+v", rv.state, rv.err, rv.fw)
	}

	// R61: the removed iOS 27 default firmware is an explicit unknown error.
	def := t.TempDir()
	replaceSystemVersion(t, def, testIOS27Version, testIOS27Build)
	if rv := resolveRootVersion(def, filepath.Join(def, registryDir), ""); rv.state != versionUnknown || rv.err == nil {
		t.Errorf("ios27 default: state=%d err=%v", rv.state, rv.err)
	}

	// Unknown/unlisted builds and mismatched version/build are errors, not the default.
	for _, tc := range []struct{ version, build string }{
		{"18.6.0", "22F76"}, {"18.7", "22H123"}, {"18.6.2", "22F76"}, {"27.2.1", "22G100"}, {"19.0", "23A1"},
	} {
		r := t.TempDir()
		replaceSystemVersion(t, r, tc.version, tc.build)
		if rv := resolveRootVersion(r, filepath.Join(r, registryDir), ""); rv.state != versionUnknown || rv.err == nil {
			t.Errorf("unknown %s/%s: state=%d err=%v", tc.version, tc.build, rv.state, rv.err)
		}
	}

	// Missing SystemVersion on a real root (CoreServices exists) is invalid; with existing
	// identity metadata it is invalid even without CoreServices.
	realMissing := t.TempDir()
	if err := os.MkdirAll(filepath.Join(realMissing, "System/Library/CoreServices"), 0o755); err != nil {
		t.Fatal(err)
	}
	if rv := resolveRootVersion(realMissing, filepath.Join(realMissing, registryDir), ""); rv.state != versionInvalid || rv.err == nil {
		t.Errorf("real missing: state=%d err=%v", rv.state, rv.err)
	}
	withIdentity := t.TempDir()
	writeIdentityMap(t, withIdentity, map[string]string{"os_version": testIOS18Version, "os_build": testIOS18Build})
	if rv := resolveRootVersion(withIdentity, filepath.Join(withIdentity, registryDir), ""); rv.state != versionInvalid || rv.err == nil {
		t.Errorf("existing identity, missing materials: state=%d err=%v", rv.state, rv.err)
	}

	// Corrupt SystemVersion.
	bad := t.TempDir()
	corruptSystemVersion(t, bad)
	if rv := resolveRootVersion(bad, filepath.Join(bad, registryDir), ""); rv.state != versionInvalid || rv.err == nil {
		t.Errorf("corrupt: state=%d err=%v", rv.state, rv.err)
	}

	// Explicit profiles pin version and build.
	for _, tc := range []struct {
		name, version, build, profile string
		want                          versionState
		wantErr                       bool
	}{
		{"ios18 valid", testIOS18Version, testIOS18Build, "iPhone14,7-ios18", versionTarget, false},
		{"ios18 wrong default", testIOS27Version, testIOS27Build, "iPhone14,7-ios18", versionUnknown, true},
		{"ios18 unknown build", "18.6.0", "22F76", "iPhone14,7-ios18", versionUnknown, true},
		{"ios18 wrong version", "18.6.3", testIOS18Build, "iPhone14,7-ios18", versionUnknown, true},
		{"ios27 legacy profile refused", testIOS27Version, testIOS27Build, "iPhone14,7", versionInvalid, true},
		{"ios27 legacy profile refuses target too", testIOS18Version, testIOS18Build, "iPhone14,7", versionInvalid, true},
		{"unknown profile", testIOS18Version, testIOS18Build, "iPhone99,1", versionInvalid, true},
	} {
		r := t.TempDir()
		replaceSystemVersion(t, r, tc.version, tc.build)
		rv := resolveRootVersion(r, filepath.Join(r, registryDir), tc.profile)
		if rv.state != tc.want || (rv.err != nil) != tc.wantErr {
			t.Errorf("%s: state=%d err=%v (want state=%d err=%v)", tc.name, rv.state, rv.err, tc.want, tc.wantErr)
		}
	}
}

func TestIOS18VersionMetadata(t *testing.T) {
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	svBefore, err := os.ReadFile(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist"))
	if err != nil {
		t.Fatal(err)
	}
	installTestTree(t, root, treeWithModel("iPhone14,7"))

	id := readIdentityMap(t, root)
	if id == nil {
		t.Fatal("identity file was not written for 18.6.2/22G100")
	}
	want := map[string]string{
		"os_version":   testIOS18Version,
		"os_build":     testIOS18Build,
		"os_release":   "24.6.0",
		"kern_version": testKernIOS18,
	}
	if len(id) != len(want) {
		t.Fatalf("identity has %d fields %v, want only %v", len(id), id, want)
	}
	for k, v := range want {
		if id[k] != v {
			t.Errorf("identity %s = %q, want %q", k, id[k], v)
		}
	}
	for _, k := range []string{"machine", "board", "target_type", "hostname"} {
		if _, ok := id[k]; ok {
			t.Errorf("identity writes device identity field %q", k)
		}
	}
	if got := readRootBuildVersion(t, root); got != "Darwin Kernel Version 24.6.0" {
		t.Errorf("IOKitBuildVersion = %q", got)
	}
	if got := readStamp(t, root); got != registryVersion {
		t.Errorf("registry.version = %q, want %q", got, registryVersion)
	}
	svAfter, err := os.ReadFile(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist"))
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(svBefore, svAfter) {
		t.Error("SystemVersion.plist was modified")
	}
}

func TestProfileEnforcement(t *testing.T) {
	// Valid profile installs.
	t.Run("ios18 valid", func(t *testing.T) {
		root := t.TempDir()
		replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
		if err := installProfileTree(t, root, treeWithModel("iPhone14,7"), "iPhone14,7-ios18"); err != nil {
			t.Fatal(err)
		}
		if got := readRootBuildVersion(t, root); got != "Darwin Kernel Version 24.6.0" {
			t.Errorf("IOKitBuildVersion = %q", got)
		}
	})

	// Abnormal/mismatched materials for a selected profile fail and write no version files.
	for _, tc := range []struct {
		name, profile string
		setup         func(t *testing.T, root string)
	}{
		{"ios18 profile missing SystemVersion", "iPhone14,7-ios18", func(t *testing.T, root string) {
			if err := os.MkdirAll(filepath.Join(root, "System/Library/CoreServices"), 0o755); err != nil {
				t.Fatal(err)
			}
		}},
		{"ios18 profile corrupt SystemVersion", "iPhone14,7-ios18", corruptSystemVersion},
		{"ios18 profile gets ios27 firmware", "iPhone14,7-ios18", func(t *testing.T, root string) {
			replaceSystemVersion(t, root, testIOS27Version, testIOS27Build)
		}},
		{"ios18 profile gets unknown build", "iPhone14,7-ios18", func(t *testing.T, root string) {
			replaceSystemVersion(t, root, "18.6.0", "22F76")
		}},
		{"legacy ios27 profile refused", "iPhone14,7", func(t *testing.T, root string) {
			replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
		}},
		{"unknown profile", "iPhone99,1", func(t *testing.T, root string) {
			replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
		}},
		{"profile rejects non-phone tree", "iPhone14,7-ios18", func(t *testing.T, root string) {
			replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			root := t.TempDir()
			tc.setup(t, root)
			model := "iPhone14,7"
			if tc.name == "profile rejects non-phone tree" {
				model = "iPad14,1"
			}
			if err := installProfileTree(t, root, treeWithModel(model), tc.profile); err == nil {
				t.Fatal("profile install succeeded with abnormal materials")
			}
			assertNoVersionFiles(t, root)
		})
	}

	// With the profile selected, abnormal materials fail even when the root already has a
	// current registry; existing valid metadata is preserved unchanged.
	t.Run("ios18 profile fails on current root with corrupt materials, preserving config", func(t *testing.T) {
		root := t.TempDir()
		replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
		installTestTree(t, root, treeWithModel("iPhone14,7"))
		snap := snapVersionFiles(t, root)
		corruptSystemVersion(t, root)
		if _, err := refreshRegistryFor(root, "", "iPhone14,7-ios18"); err == nil {
			t.Fatal("refresh with ios18 profile accepted corrupt SystemVersion")
		}
		assertVersionSnapshot(t, root, snap, "profile corrupt materials")
	})
}

// Unknown/invalid materials preserve an existing valid version configuration; a stale
// stamp is an error, a current stamp is left alone (with a diagnostic), with or without a
// retained DeviceTree.
func TestVersionPreserveAndLegacyPaths(t *testing.T) {
	// R61: installTestTree supplies the sole iOS 18.6.2/22G100 target on a fresh root.
	t.Run("fresh root uses single iOS18 target", func(t *testing.T) {
		root := t.TempDir()
		installTestTree(t, root, treeWithModel("iPhone14,7"))
		id := readIdentityMap(t, root)
		if id["os_version"] != testIOS18Version || id["os_build"] != testIOS18Build {
			t.Errorf("root identity = %v", id)
		}
		if got := readRootBuildVersion(t, root); got != defaultIOKitBuildVersion {
			t.Errorf("IOKitBuildVersion = %q", got)
		}
		if got := readStamp(t, root); got != registryVersion {
			t.Errorf("stamp = %q", got)
		}
	})

	// Real root with missing/corrupt materials and no existing config: explicit error.
	for _, tc := range []struct {
		name  string
		setup func(t *testing.T, root string)
	}{
		{"missing on real root", func(t *testing.T, root string) {
			if err := os.MkdirAll(filepath.Join(root, "System/Library/CoreServices"), 0o755); err != nil {
				t.Fatal(err)
			}
		}},
		{"corrupt on fresh root", corruptSystemVersion},
		{"unknown build on fresh root", func(t *testing.T, root string) {
			replaceSystemVersion(t, root, "18.6.0", "22F76")
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			root := t.TempDir()
			tc.setup(t, root)
			if err := installRegistry(root, writeTestTree(t, treeWithModel("iPhone14,7"))); err == nil {
				t.Fatal("install accepted abnormal version materials")
			}
			assertNoVersionFiles(t, root)
		})
	}

	// Existing valid config + unknown/invalid materials: preserve; stale stamp errors, current
	// stamp is a diagnostic no-op.
	for _, tc := range []struct {
		name  string
		setup func(t *testing.T, root string)
	}{
		{"corrupt SystemVersion", corruptSystemVersion},
		{"missing SystemVersion on real root", func(t *testing.T, root string) { removeSystemVersion(t, root) }},
		{"unknown build", func(t *testing.T, root string) { replaceSystemVersion(t, root, "18.6.0", "22F76") }},
	} {
		for _, tree := range []bool{true, false} {
			for _, stale := range []bool{true, false} {
				name := tc.name + "/tree=" + map[bool]string{true: "yes", false: "no"}[tree] + "/stale=" + map[bool]string{true: "yes", false: "no"}[stale]
				t.Run(name, func(t *testing.T) {
					root := t.TempDir()
					replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
					installTestTree(t, root, treeWithModel("iPhone14,7"))
					if !tree {
						if err := os.Remove(filepath.Join(root, registryDir, registryTree)); err != nil {
							t.Fatal(err)
						}
					}
					if stale {
						if err := os.WriteFile(filepath.Join(root, registryDir, registryStamp), []byte("7\n"), 0o644); err != nil {
							t.Fatal(err)
						}
					}
					tc.setup(t, root)
					snap := snapVersionFiles(t, root)
					made, err := refreshRegistry(root, "")
					if stale {
						if err == nil {
							t.Fatal("stale refresh with abnormal materials succeeded")
						}
						assertVersionSnapshot(t, root, snap, "stale abnormal materials")
						return
					}
					// Current stamp: preserve without rewriting.
					if err != nil || made {
						t.Fatalf("current refresh with abnormal materials: made=%v err=%v", made, err)
					}
					assertVersionSnapshot(t, root, snap, "current abnormal materials")
				})
			}
		}
	}

	// Non-phone roots keep the upstream path when no profile is selected; a profile rejects
	// them (covered in TestProfileEnforcement).
	t.Run("non-phone legacy path", func(t *testing.T) {
		root := t.TempDir()
		replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
		installTestTree(t, root, treeWithModel("iPad14,1"))
		id := readIdentityMap(t, root)
		for k, want := range map[string]string{"machine": "iPad14,1", "os_version": testIOS18Version, "os_build": testIOS18Build} {
			if id[k] != want {
				t.Errorf("non-phone identity %s = %q, want %q", k, id[k], want)
			}
		}
		if _, ok := id["os_release"]; ok {
			t.Error("non-phone identity got os_release")
		}
		if got := readRootBuildVersion(t, root); got != defaultIOKitBuildVersion {
			t.Errorf("non-phone IOKitBuildVersion = %q", got)
		}
	})
}

func TestIdentityMergePreservesDeviceFields(t *testing.T) {
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	writeIdentityMap(t, root, map[string]string{
		"machine": "iPhone14,7", "board": "D27AP", "target_type": "D27", "hostname": "iPhone",
		"panel_width": "1170", "panel_height": "2532", "panel_ppi": "460",
		"os_version": testIOS27Version, "os_build": testIOS27Build, "os_release": "27.2.0",
	})
	installTestTree(t, root, treeWithModel("iPhone14,7"))
	id := readIdentityMap(t, root)
	for k, want := range map[string]string{
		"machine": "iPhone14,7", "board": "D27AP", "target_type": "D27", "hostname": "iPhone",
		"panel_width": "1170", "panel_height": "2532", "panel_ppi": "460",
		"os_version": testIOS18Version, "os_build": testIOS18Build, "os_release": "24.6.0",
		"kern_version": testKernIOS18,
	} {
		if id[k] != want {
			t.Errorf("identity %s = %q, want %q", k, id[k], want)
		}
	}
	if len(id) != 11 {
		t.Errorf("identity fields = %v", id)
	}
}

func TestRegistryV7Migration(t *testing.T) {
	t.Run("target with tree and without tree agree", func(t *testing.T) {
		results := map[string]struct {
			id    map[string]string
			ioKit string
			stamp string
		}{}
		for _, tree := range []bool{true, false} {
			root := t.TempDir()
			replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
			installTestTree(t, root, treeWithModel("iPhone14,7"))
			craftV7(t, root, !tree, true)
			made, err := refreshRegistry(root, "")
			if err != nil || !made {
				t.Fatalf("tree=%v: made=%v err=%v", tree, made, err)
			}
			key := map[bool]string{true: "tree", false: "notree"}[tree]
			results[key] = struct {
				id    map[string]string
				ioKit string
				stamp string
			}{readIdentityMap(t, root), readRootBuildVersion(t, root), readStamp(t, root)}
		}
		a, b := results["tree"], results["notree"]
		if a.ioKit != "Darwin Kernel Version 24.6.0" || b.ioKit != a.ioKit {
			t.Errorf("IOKitBuildVersion tree=%q notree=%q", a.ioKit, b.ioKit)
		}
		if a.stamp != registryVersion || b.stamp != registryVersion {
			t.Errorf("stamp tree=%q notree=%q", a.stamp, b.stamp)
		}
		for _, k := range []string{"os_version", "os_build", "os_release", "kern_version"} {
			if a.id[k] == "" || a.id[k] != b.id[k] {
				t.Errorf("identity %s tree=%q notree=%q", k, a.id[k], b.id[k])
			}
		}
		if _, ok := a.id["machine"]; ok {
			t.Error("migration wrote device identity field")
		}
	})

	// Stale v7 with unknown/missing materials and an existing valid config: both migration
	// paths error and preserve the previous files (including the stamp).
	for _, tc := range []struct {
		name  string
		setup func(t *testing.T, root string)
	}{
		{"unknown build", func(t *testing.T, root string) { replaceSystemVersion(t, root, "18.6.0", "22F76") }},
		{"corrupt SystemVersion", corruptSystemVersion},
		{"missing SystemVersion", func(t *testing.T, root string) { removeSystemVersion(t, root) }},
	} {
		for _, tree := range []bool{true, false} {
			name := tc.name + "/tree=" + map[bool]string{true: "yes", false: "no"}[tree]
			t.Run(name, func(t *testing.T) {
				root := t.TempDir()
				replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
				installTestTree(t, root, treeWithModel("iPhone14,7"))
				craftV7(t, root, !tree, false)
				tc.setup(t, root)
				snap := snapVersionFiles(t, root)
				if made, err := refreshRegistry(root, ""); err == nil || made {
					t.Fatalf("stale migration with abnormal materials: made=%v err=%v", made, err)
				}
				assertVersionSnapshot(t, root, snap, "abnormal stale migration")
			})
		}
	}

	t.Run("v7 without tree and corrupt registry fails", func(t *testing.T) {
		root := t.TempDir()
		dir := filepath.Join(root, registryDir)
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, registryFile), make([]byte, 64), 0o644); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, registryStamp), []byte("7\n"), 0o644); err != nil {
			t.Fatal(err)
		}
		if _, err := refreshRegistry(root, ""); err == nil {
			t.Fatal("corrupt v7 registry without a tree was accepted")
		}
		if got := readStamp(t, root); got != "7\n" {
			t.Errorf("failed migration changed stamp to %q", got)
		}
	})
}

// Registry/identity/stamp commits that fail part-way restore the previous state and can be
// retried. versionWriteFile is faulted to fail a chosen file.
func TestPartialWriteFailureAndRetry(t *testing.T) {
	dirOf := func(root string) string { return filepath.Join(root, registryDir) }
	isFile := func(name string) func(string) bool {
		return func(p string) bool {
			return filepath.Base(p) == name && filepath.Dir(p) == "" || strings.HasSuffix(p, "/"+name)
		}
	}
	_ = dirOf
	_ = isFile

	for _, tc := range []struct {
		name   string
		failOn string
	}{
		{"identity write fails", identityFile},
		{"registry write fails", registryFile},
		{"stamp write fails", registryStamp},
	} {
		t.Run("fresh target: "+tc.name, func(t *testing.T) {
			root := t.TempDir()
			replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
			tree := treeWithModel("iPhone14,7")
			snap := snapVersionFiles(t, root)
			failVersionWrite(t, func(p string) bool { return strings.HasSuffix(p, "/"+tc.failOn) })
			if err := installProfileTree(t, root, tree, "iPhone14,7-ios18"); err == nil {
				t.Fatal("install succeeded despite injected write failure")
			}
			// The failed commit must not leave a version config behind (old state was empty).
			assertVersionSnapshot(t, root, snap, "after failed commit")
			// Retry (no fault) produces the consistent target config.
			versionWriteFile = writeFileAtomic
			if err := installProfileTree(t, root, tree, "iPhone14,7-ios18"); err != nil {
				t.Fatalf("retry: %v", err)
			}
			if got := readRootBuildVersion(t, root); got != "Darwin Kernel Version 24.6.0" {
				t.Errorf("IOKitBuildVersion = %q", got)
			}
			if id := readIdentityMap(t, root); id["os_version"] != testIOS18Version || id["os_build"] != testIOS18Build {
				t.Errorf("identity = %v", id)
			}
			if got := readStamp(t, root); got != registryVersion {
				t.Errorf("stamp = %q", got)
			}
		})
	}

	// An existing valid config survives a failed rebuild and a failed transition.
	t.Run("existing config preserved on failed rebuild", func(t *testing.T) {
		root := t.TempDir()
		replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
		installTestTree(t, root, treeWithModel("iPhone14,7"))
		if err := os.WriteFile(filepath.Join(root, registryDir, registryStamp), []byte("7\n"), 0o644); err != nil {
			t.Fatal(err)
		}
		snap := snapVersionFiles(t, root)
		failVersionWrite(t, func(p string) bool { return strings.HasSuffix(p, "/"+registryFile) })
		if _, err := refreshRegistry(root, ""); err == nil {
			t.Fatal("stale rebuild succeeded despite injected registry failure")
		}
		assertVersionSnapshot(t, root, snap, "failed rebuild")
		versionWriteFile = writeFileAtomic
		if made, err := refreshRegistry(root, ""); err != nil || !made {
			t.Fatalf("retry rebuild: made=%v err=%v", made, err)
		}
		if got := readRootBuildVersion(t, root); got != "Darwin Kernel Version 24.6.0" {
			t.Errorf("IOKitBuildVersion after retry = %q", got)
		}
	})

	// v7 no-tree migration: a failed stamp/registry write restores the old v7 files; retry works.
	for _, failOn := range []string{registryFile, registryStamp} {
		t.Run("v7 migration failure on "+failOn, func(t *testing.T) {
			root := t.TempDir()
			replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
			installTestTree(t, root, treeWithModel("iPhone14,7"))
			craftV7(t, root, true, true)
			snap := snapVersionFiles(t, root)
			failVersionWrite(t, func(p string) bool { return strings.HasSuffix(p, "/"+failOn) })
			if _, err := refreshRegistry(root, ""); err == nil {
				t.Fatal("v7 migration succeeded despite injected failure")
			}
			assertVersionSnapshot(t, root, snap, "failed v7 migration")
			versionWriteFile = writeFileAtomic
			if made, err := refreshRegistry(root, ""); err != nil || !made {
				t.Fatalf("retry v7 migration: made=%v err=%v", made, err)
			}
			if got := readRootBuildVersion(t, root); got != "Darwin Kernel Version 24.6.0" {
				t.Errorf("IOKitBuildVersion = %q", got)
			}
			if id := readIdentityMap(t, root); id["os_version"] != testIOS18Version {
				t.Errorf("identity = %v", id)
			}
		})
	}

	// A current stamp with inconsistent metadata (simulating a cut-short external update) is
	// repaired in place, with or without the retained DeviceTree.
	for _, tree := range []bool{true, false} {
		t.Run("repair inconsistent current metadata/tree="+map[bool]string{true: "yes", false: "no"}[tree], func(t *testing.T) {
			root := t.TempDir()
			replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
			installTestTree(t, root, treeWithModel("iPhone14,7"))
			// Corrupt only the registry's version metadata while keeping stamp current/identity.
			v, err := readRegistry(filepath.Join(root, registryDir, registryFile))
			if err != nil {
				t.Fatal(err)
			}
			setRootIOKitBuildVersion(v, "Darwin Kernel Version 27.2.0")
			if err := writeRegistryAndStamp(filepath.Join(root, registryDir), v, registryVersion); err != nil {
				t.Fatal(err)
			}
			if !tree {
				if err := os.Remove(filepath.Join(root, registryDir, registryTree)); err != nil {
					t.Fatal(err)
				}
			}
			made, err := refreshRegistry(root, "")
			if err != nil || !made {
				t.Fatalf("repair: made=%v err=%v", made, err)
			}
			if got := readRootBuildVersion(t, root); got != "Darwin Kernel Version 24.6.0" {
				t.Errorf("IOKitBuildVersion after repair = %q", got)
			}
			if id := readIdentityMap(t, root); id["os_version"] != testIOS18Version {
				t.Errorf("identity after repair = %v", id)
			}
		})
	}
}
