// SPDX-License-Identifier: GPL-3.0-or-later

package main

// Additional production-behavior tests for R118-D2-FIX-08.12:
// exercise the real verifyRoot, verifyCmd, cacheCmd and refreshCachePatches entry points
// on a structurally valid D93 root containing the real 67 cache files.
// Assertions are behavioral (error vs nil, exit result, SHA-256 mutation checks), not string matching.

import (
	"crypto/sha256"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

func cloneRealFactoryIntoDir(t *testing.T, src string, dst string) {
	t.Helper()
	if err := os.MkdirAll(dst, 0o755); err != nil {
		t.Fatal(err)
	}
	entries, err := os.ReadDir(src)
	if err != nil {
		t.Fatal(err)
	}
	count := 0
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		s := filepath.Join(src, e.Name())
		d := filepath.Join(dst, e.Name())
		if err := exec.Command("/bin/cp", "-c", s, d).Run(); err != nil {
			if err := copyRegularFile(s, d); err != nil {
				t.Fatal(err)
			}
		}
		count++
	}
	if count != 67 {
		t.Fatalf("expected to copy 67 cache files from %s, copied %d", src, count)
	}
}

func buildValidD93VerifyRoot(t *testing.T) string {
	t.Helper()
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	if err := installProfileTree(t, root, d93TinyTree(), "iPhone17,1-ios18"); err != nil {
		t.Fatalf("install D93 test tree: %v", err)
	}
	if _, err := verifyRootMetadata(root, "iPhone17,1-ios18"); err != nil {
		t.Fatalf("baseline D93 root metadata check failed: %v", err)
	}
	if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
		t.Fatal("verifyRoot accepted D93 root with no cache directory")
	}
	return root
}

func dirFileSHAs(t *testing.T, dir string) map[string][32]byte {
	t.Helper()
	out := map[string][32]byte{}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		b, err := os.ReadFile(filepath.Join(dir, e.Name()))
		if err != nil {
			t.Fatal(err)
		}
		out[e.Name()] = sha256.Sum256(b)
	}
	return out
}

func assertDirUnchanged(t *testing.T, dir string, before map[string][32]byte) {
	t.Helper()
	after := dirFileSHAs(t, dir)
	if len(after) != len(before) {
		t.Fatalf("file count changed: %d -> %d", len(before), len(after))
	}
	for k, v := range before {
		if after[k] != v {
			t.Fatalf("file mutated unexpectedly: %s", k)
		}
	}
}

func TestD93VerifyRootReal67FactoryRejectedTargetPass(t *testing.T) {
	src := os.Getenv("FW810_FACTORY_CACHE")
	if src == "" {
		t.Skip("FW810_FACTORY_CACHE not set")
	}
	reg := verifiedNoPatchCaches[verifiedNoPatchDRootUUID]
	if reg == nil || reg.TargetMode != relocatedTargetMode {
		t.Fatal("production D93 registration not in RELOCATED_NO_CODE_PATCH mode")
	}
	root := buildValidD93VerifyRoot(t)
	cacheDir := filepath.Join(root, "private/preboot/Cryptexes/OS", iosCacheDir)
	cloneRealFactoryIntoDir(t, src, cacheDir)

	// (12) fwprep verify on pure factory must be rejected by verifyRoot and verifyCmd, with zero writes.
	beforeFactory := dirFileSHAs(t, cacheDir)
	if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
		t.Fatal("verifyRoot accepted pure factory D93 cache")
	}
	if err := verifyCmd([]string{"-root", root, "-device", "iPhone17,1-ios18"}); err == nil {
		t.Fatal("verifyCmd accepted pure factory D93 cache")
	}
	assertDirUnchanged(t, cacheDir, beforeFactory)

	// Convert via the production install step-cache entry point patchCacheWithContext.
	ctx := noPatchInstallContext{
		ProductType: reg.ProductType, BoardConfig: reg.BoardConfig, TargetType: reg.TargetType,
		ProductVersion: reg.ProductVersion, Build: reg.Build,
		ChipID: reg.ChipID, BoardID: reg.BoardID, IPSWSize: reg.IPSWSize, FreshExtract: true,
	}
	if err := patchCacheWithContext(cacheDir, &ctx); err != nil {
		t.Fatalf("patchCacheWithContext on real 67 factory cache failed: %v", err)
	}
	if st, err := classifyRelocatedNoCodePatch(cacheDir, reg, cacheFileSystem); err != nil || st != relocatedStateTarget {
		t.Fatalf("after conversion state=%v err=%v, want target", st, err)
	}

	// (13) fwprep verify on target must pass via verifyRoot and verifyCmd.
	if err := verifyRoot(root, "iPhone17,1-ios18"); err != nil {
		t.Fatalf("verifyRoot rejected target D93 cache: %v", err)
	}
	if err := verifyCmd([]string{"-root", root, "-device", "iPhone17,1-ios18"}); err != nil {
		t.Fatalf("verifyCmd rejected target D93 cache: %v", err)
	}

	// Production cacheCmd CLI function on target root is a no-op read-only pass.
	beforeTarget := dirFileSHAs(t, cacheDir)
	if err := cacheCmd([]string{cacheDir}); err != nil {
		t.Fatalf("cacheCmd rejected target cache: %v", err)
	}
	assertDirUnchanged(t, cacheDir, beforeTarget)

	// Production refreshCachePatches (job entry): run on root, verify target remains unchanged.
	if err := refreshCachePatches(root); err != nil {
		t.Fatalf("refreshCachePatches failed on target root: %v", err)
	}
	assertDirUnchanged(t, cacheDir, beforeTarget)

	// Mixed state (one changed file reverted to factory bytes) rejected by verifyRoot and patchCacheWithContext.
	changedName := ""
	for _, f := range reg.Files {
		if relocatedTargetFileSHA256(f) != f.SHA256 {
			changedName = f.Name
			break
		}
	}
	if changedName == "" {
		t.Fatal("expected at least one changed file in registration")
	}
	if err := copyRegularFile(filepath.Join(src, changedName), filepath.Join(cacheDir, changedName)); err != nil {
		t.Fatal(err)
	}
	beforeMixed := dirFileSHAs(t, cacheDir)
	if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
		t.Fatal("verifyRoot accepted mixed D93 cache")
	}
	if err := patchCacheWithContext(cacheDir, &ctx); err == nil {
		t.Fatal("patchCacheWithContext accepted mixed D93 cache")
	}
	assertDirUnchanged(t, cacheDir, beforeMixed)

	// Restore clean target state by overwriting all 67 files from a clean target copy, then verify again.
	cleanDir := filepath.Join(t.TempDir(), "clean-target")
	cloneRealFactoryIntoDir(t, src, cleanDir)
	if err := patchCacheWithContext(cleanDir, &ctx); err != nil {
		t.Fatal(err)
	}
	for _, f := range reg.Files {
		if err := copyRegularFile(filepath.Join(cleanDir, f.Name), filepath.Join(cacheDir, f.Name)); err != nil {
			t.Fatal(err)
		}
	}
	if err := verifyRoot(root, "iPhone17,1-ios18"); err != nil {
		t.Fatalf("restored target cache failed verifyRoot: %v", err)
	}

	// Single-byte corruption in target state rejected by verifyRoot and patchCacheWithContext.
	p := filepath.Join(cacheDir, changedName)
	b, err := os.ReadFile(p)
	if err != nil {
		t.Fatal(err)
	}
	b[len(b)/2] ^= 0x01
	if err := os.WriteFile(p, b, 0o644); err != nil {
		t.Fatal(err)
	}
	beforeCorrupt := dirFileSHAs(t, cacheDir)
	if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
		t.Fatal("verifyRoot accepted single-byte corrupted target cache")
	}
	if err := patchCacheWithContext(cacheDir, &ctx); err == nil {
		t.Fatal("patchCacheWithContext accepted single-byte corrupted target cache")
	}
	assertDirUnchanged(t, cacheDir, beforeCorrupt)

	fmt.Println("FW812_VERIFY_ROOT_BEHAVIOR=PASS")
}
