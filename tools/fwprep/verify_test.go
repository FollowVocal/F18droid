// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func validTargetRoot(t *testing.T) string {
	t.Helper()
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	installTestTree(t, root, treeWithModel("iPhone14,7"))
	return root
}

func TestVerifyValidStates(t *testing.T) {
	target := validTargetRoot(t)
	if err := verifyRoot(target, "iPhone14,7-ios18"); err != nil {
		t.Fatalf("valid target: %v", err)
	}
	if err := verifyRoot(target, ""); err != nil {
		t.Fatalf("valid target (no profile): %v", err)
	}
	legacy := t.TempDir()
	installTestTree(t, legacy, treeWithModel("iPhone14,7"))
	if err := verifyRoot(legacy, ""); err != nil {
		t.Fatalf("valid fresh target root: %v", err)
	}
	// The retained DeviceTree is optional once the registry is built: a v7 root migrated in
	// place without a tree is still consistent and boots.
	if err := os.Remove(filepath.Join(target, registryDir, registryTree)); err != nil {
		t.Fatal(err)
	}
	if err := verifyRoot(target, "iPhone14,7-ios18"); err != nil {
		t.Fatalf("target without retained tree: %v", err)
	}
}

func TestVerifyRejectsWrongProfile(t *testing.T) {
	target := validTargetRoot(t)
	if err := verifyRoot(target, "iPhone14,7"); err == nil {
		t.Error("target root accepted as default profile")
	}
	if err := verifyRoot(target, "iPhone99,1"); err == nil {
		t.Error("target root accepted unknown profile")
	}
}

func TestVerifyRejectsBadVersionMaterials(t *testing.T) {
	// SystemVersion missing/corrupt/unknown and profile mismatch are rejected by resolve.
	for _, tc := range []struct {
		name  string
		setup func(t *testing.T, root string)
	}{
		{"missing SystemVersion", func(t *testing.T, root string) { removeSystemVersion(t, root) }},
		{"corrupt SystemVersion", corruptSystemVersion},
		{"unknown build", func(t *testing.T, root string) { replaceSystemVersion(t, root, "18.6.0", "22F76") }},
		{"wrong version", func(t *testing.T, root string) { replaceSystemVersion(t, root, "18.6.3", testIOS18Build) }},
	} {
		t.Run(tc.name, func(t *testing.T) {
			root := validTargetRoot(t)
			tc.setup(t, root)
			if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil {
				t.Fatal("verify accepted abnormal SystemVersion")
			}
		})
	}
}

func TestVerifyRejectsBadRegistryAndStamp(t *testing.T) {
	t.Run("missing stamp", func(t *testing.T) {
		root := validTargetRoot(t)
		os.Remove(filepath.Join(root, registryDir, registryStamp))
		if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil || !strings.Contains(err.Error(), "registry.version") {
			t.Fatalf("got %v", err)
		}
	})
	t.Run("stale stamp", func(t *testing.T) {
		root := validTargetRoot(t)
		os.WriteFile(filepath.Join(root, registryDir, registryStamp), []byte("7\n"), 0o644)
		if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil || !strings.Contains(err.Error(), "registry.version") {
			t.Fatalf("got %v", err)
		}
	})
	t.Run("corrupt registry", func(t *testing.T) {
		root := validTargetRoot(t)
		os.WriteFile(filepath.Join(root, registryDir, registryFile), []byte("not a registry"), 0o644)
		if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil || !strings.Contains(err.Error(), "registry.bin") {
			t.Fatalf("got %v", err)
		}
	})
	t.Run("missing registry", func(t *testing.T) {
		root := validTargetRoot(t)
		os.Remove(filepath.Join(root, registryDir, registryFile))
		if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil {
			t.Fatal("verify accepted missing registry")
		}
	})
	t.Run("wrong IOKitBuildVersion", func(t *testing.T) {
		root := validTargetRoot(t)
		v, err := readRegistry(filepath.Join(root, registryDir, registryFile))
		if err != nil {
			t.Fatal(err)
		}
		setRootIOKitBuildVersion(v, "Darwin Kernel Version 27.2.0")
		writeRegistryAndStamp(filepath.Join(root, registryDir), v, registryVersion)
		if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil || !strings.Contains(err.Error(), "IOKitBuildVersion") {
			t.Fatalf("got %v", err)
		}
	})
	t.Run("corrupt retained tree", func(t *testing.T) {
		root := validTargetRoot(t)
		os.WriteFile(filepath.Join(root, registryDir, registryTree), []byte("bad tree"), 0o644)
		if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil || !strings.Contains(err.Error(), "device tree") {
			t.Fatalf("got %v", err)
		}
	})
}

func TestVerifyRejectsBadIdentity(t *testing.T) {
	t.Run("missing identity", func(t *testing.T) {
		root := validTargetRoot(t)
		os.Remove(filepath.Join(root, registryDir, identityFile))
		if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil || !strings.Contains(err.Error(), "identity missing") {
			t.Fatalf("got %v", err)
		}
	})
	for _, field := range []struct{ key, bad string }{
		{"os_version", "18.6.3"}, {"os_build", "22F76"}, {"os_release", "27.2.0"},
		{"kern_version", "Darwin Kernel Version 27.2.0: wrong"},
	} {
		t.Run("wrong "+field.key, func(t *testing.T) {
			root := validTargetRoot(t)
			id := readIdentityMap(t, root)
			id[field.key] = field.bad
			writeIdentityMap(t, root, id)
			if err := verifyRoot(root, "iPhone14,7-ios18"); err == nil || !strings.Contains(err.Error(), "identity "+field.key) {
				t.Fatalf("got %v", err)
			}
		})
	}
	t.Run("device/panel fields tolerated", func(t *testing.T) {
		root := validTargetRoot(t)
		id := readIdentityMap(t, root)
		id["machine"] = "iPhone14,7"
		id["hostname"] = "iPhone"
		writeIdentityMap(t, root, id)
		if err := verifyRoot(root, "iPhone14,7-ios18"); err != nil {
			t.Fatalf("valid identity with device fields rejected: %v", err)
		}
	})
}

// Camera publishing rewrites the registry (camera services) after the version metadata is
// written; it must not change stamp, IOKitBuildVersion or identity, and verify must still pass.
func TestVerifySurvivesCameraPublish(t *testing.T) {
	root := validTargetRoot(t)
	beforeIOKit := readRootBuildVersion(t, root)
	beforeID := readIdentityMap(t, root)
	beforeStamp := readStamp(t, root)
	if err := publishCameraServices(filepath.Join(root, registryDir, registryFile)); err != nil {
		t.Fatalf("publishCameraServices: %v", err)
	}
	if got := readRootBuildVersion(t, root); got != beforeIOKit {
		t.Errorf("camera publish changed IOKitBuildVersion: %q -> %q", beforeIOKit, got)
	}
	afterID := readIdentityMap(t, root)
	if len(afterID) != len(beforeID) {
		t.Errorf("camera publish changed identity: %v -> %v", beforeID, afterID)
	}
	for k, v := range beforeID {
		if afterID[k] != v {
			t.Errorf("identity %s changed: %q -> %q", k, v, afterID[k])
		}
	}
	if got := readStamp(t, root); got != beforeStamp {
		t.Errorf("camera publish changed stamp: %q -> %q", beforeStamp, got)
	}
	if err := verifyRoot(root, "iPhone14,7-ios18"); err != nil {
		t.Fatalf("verify after camera publish: %v", err)
	}
}

func TestVerifyCmd(t *testing.T) {
	root := validTargetRoot(t)
	if err := verifyCmd([]string{"-root", root, "-device", "iPhone14,7-ios18"}); err != nil {
		t.Fatalf("verifyCmd valid: %v", err)
	}
	if err := verifyCmd([]string{"-root", root, "-device", "iPhone14,7"}); err == nil {
		t.Fatal("verifyCmd accepted wrong profile")
	}
}
