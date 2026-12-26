// SPDX-License-Identifier: GPL-3.0-or-later

package main

// Behavioral tests for R118-D2-FIX-08.13 D93 verify fail-closed hardening.
// All assertions exercise real production functions (verifyRoot, verifyCmd,
// verifyRelocatedNoCodePatchOnly) against the real 67 dyld cache files.
// Assertions check error vs nil and exact file-set/SHA-256 preservation (never string matching).

import (
	"os"
	"path/filepath"
	"testing"
)

func TestD93VerifyFailClosedMissingAndSubsetReal67(t *testing.T) {
	src := os.Getenv("FW810_FACTORY_CACHE")
	if src == "" {
		t.Skip("FW810_FACTORY_CACHE not set")
	}
	reg := verifiedNoPatchCaches[verifiedNoPatchDRootUUID]
	if reg == nil || reg.TargetMode != relocatedTargetMode {
		t.Fatal("production D93 registration must be RELOCATED_NO_CODE_PATCH")
	}

	newRootWithTarget := func(t *testing.T) (string, string) {
		root := buildValidD93VerifyRoot(t)
		cdir := filepath.Join(root, "private/preboot/Cryptexes/OS", iosCacheDir)
		cloneRealFactoryIntoDir(t, src, cdir)
		ctx := noPatchInstallContext{
			ProductType: reg.ProductType, BoardConfig: reg.BoardConfig, TargetType: reg.TargetType,
			ProductVersion: reg.ProductVersion, Build: reg.Build,
			ChipID: reg.ChipID, BoardID: reg.BoardID, IPSWSize: reg.IPSWSize, FreshExtract: true,
		}
		if err := patchCacheWithContext(cdir, &ctx); err != nil {
			t.Fatalf("prepare target cache: %v", err)
		}
		if err := verifyRoot(root, "iPhone17,1-ios18"); err != nil {
			t.Fatalf("clean target must pass verifyRoot: %v", err)
		}
		return root, cdir
	}

	mustRejectUnchanged := func(t *testing.T, root, cdir, label string, wantPassCheck bool) {
		t.Helper()
		var before map[string][32]byte
		if _, err := os.Stat(cdir); err == nil {
			before = dirFileSHAs(t, cdir)
		}
		if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
			t.Fatalf("%s: verifyRoot unexpectedly passed", label)
		}
		if err := verifyRoot(root, ""); err == nil {
			// profile "" with modelHint iPhone17,1 (from retained tree or resolved D93 profile) must also reject
			t.Fatalf("%s: verifyRoot(profile=\"\") unexpectedly passed", label)
		}
		if err := verifyCmd([]string{"-root", root, "-device", "iPhone17,1-ios18"}); err == nil {
			t.Fatalf("%s: verifyCmd unexpectedly passed", label)
		}
		if before != nil {
			assertDirUnchanged(t, cdir, before)
		}
	}

	t.Run("01_missing_cache_directory", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		if err := os.RemoveAll(cdir); err != nil {
			t.Fatal(err)
		}
		mustRejectUnchanged(t, root, cdir, "missing cache directory", true)
	})

	t.Run("02_empty_cache_directory", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		if err := os.RemoveAll(cdir); err != nil {
			t.Fatal(err)
		}
		if err := os.MkdirAll(cdir, 0o755); err != nil {
			t.Fatal(err)
		}
		mustRejectUnchanged(t, root, cdir, "empty cache directory", true)
	})

	t.Run("03_main_only_missing_66_subcaches", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		for _, f := range reg.Files {
			if f.Name != strictMainCacheName {
				if err := os.Remove(filepath.Join(cdir, f.Name)); err != nil {
					t.Fatal(err)
				}
			}
		}
		mustRejectUnchanged(t, root, cdir, "only main cache present (66 subcaches missing)", true)
	})

	t.Run("04_missing_one_subcache", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		// pick a subcache file
		victim := ""
		for _, f := range reg.Files {
			if f.Name != strictMainCacheName {
				victim = f.Name
				break
			}
		}
		if err := os.Remove(filepath.Join(cdir, victim)); err != nil {
			t.Fatal(err)
		}
		mustRejectUnchanged(t, root, cdir, "one missing subcache ("+victim+")", true)
	})

	t.Run("05_empty_dir_replaces_cryptex_and_root_cache", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		if err := os.RemoveAll(cdir); err != nil {
			t.Fatal(err)
		}
		if err := os.MkdirAll(cdir, 0o755); err != nil {
			t.Fatal(err)
		}
		rootCache := filepath.Join(root, iosCacheDir)
		if err := os.MkdirAll(rootCache, 0o755); err != nil {
			t.Fatal(err)
		}
		mustRejectUnchanged(t, root, cdir, "both candidate cache dirs exist but are empty", true)
	})

	t.Run("06_cache_dir_symlink_rejected", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		parent := filepath.Dir(cdir)
		if err := os.RemoveAll(cdir); err != nil {
			t.Fatal(err)
		}
		// symlink com.apple.dyld -> an external clean target dir: must be rejected by Lstat real-dir check
		external := filepath.Join(root, "external-target-cache")
		cloneRealFactoryIntoDir(t, src, external)
		ctx := noPatchInstallContext{
			ProductType: reg.ProductType, BoardConfig: reg.BoardConfig, TargetType: reg.TargetType,
			ProductVersion: reg.ProductVersion, Build: reg.Build,
			ChipID: reg.ChipID, BoardID: reg.BoardID, IPSWSize: reg.IPSWSize, FreshExtract: true,
		}
		if err := patchCacheWithContext(external, &ctx); err != nil {
			t.Fatal(err)
		}
		if err := os.Symlink(external, cdir); err != nil {
			t.Fatal(err)
		}
		if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
			t.Fatal("verifyRoot accepted symlink cache directory")
		}
		_ = parent
	})

	t.Run("07_factory_cache_rejected_and_not_relocated_by_verify", func(t *testing.T) {
		root := buildValidD93VerifyRoot(t)
		cdir := filepath.Join(root, "private/preboot/Cryptexes/OS", iosCacheDir)
		cloneRealFactoryIntoDir(t, src, cdir)
		mustRejectUnchanged(t, root, cdir, "pure factory cache verify", true)
	})

	t.Run("08_target_cache_readonly_verify_never_relocates", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		before := dirFileSHAs(t, cdir)
		for i := 0; i < 3; i++ {
			if err := verifyRoot(root, "iPhone17,1-ios18"); err != nil {
				t.Fatalf("iteration %d verifyRoot target failed: %v", i, err)
			}
			if err := verifyRelocatedNoCodePatchOnly(cdir, reg); err != nil {
				t.Fatalf("iteration %d verifyRelocatedNoCodePatchOnly failed: %v", i, err)
			}
		}
		assertDirUnchanged(t, cdir, before)
	})

	// D27 legacy profile without any cache directory must keep passing verifyRoot unchanged.
	t.Run("09_D27_legacy_verify_without_cache_unchanged", func(t *testing.T) {
		root := validTargetRoot(t)
		if err := verifyRoot(root, "iPhone14,7-ios18"); err != nil {
			t.Fatalf("D27 verifyRoot without cache must remain unchanged (PASS): %v", err)
		}
		if err := verifyRoot(root, ""); err != nil {
			t.Fatalf("D27 verifyRoot without profile/cache must remain unchanged (PASS): %v", err)
		}
	})

	// Unknown main cache UUID in target state must be rejected by verify without any writes.
	t.Run("10_unknown_main_uuid_rejected", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		mpath := filepath.Join(cdir, strictMainCacheName)
		f, err := os.OpenFile(mpath, os.O_WRONLY, 0)
		if err != nil {
			t.Fatal(err)
		}
		newUUID := []byte{0x10, 0x32, 0x54, 0x76, 0x98, 0xba, 0xdc, 0xfe, 0x01, 0x23, 0x45, 0x67, 0x89, 0xab, 0xcd, 0xef}
		if _, err := f.WriteAt(newUUID, strictCacheUUIDOffset); err != nil {
			f.Close()
			t.Fatal(err)
		}
		f.Close()
		mustRejectUnchanged(t, root, cdir, "unknown main UUID in target cache", true)
	})

	// Unknown subcache (.01) UUID in target state must be rejected by verify without any writes.
	t.Run("11_unknown_subcache_uuid_rejected", func(t *testing.T) {
		root, cdir := newRootWithTarget(t)
		spath := filepath.Join(cdir, strictMainCacheName+".01")
		f, err := os.OpenFile(spath, os.O_WRONLY, 0)
		if err != nil {
			t.Fatal(err)
		}
		newUUID := []byte{0xef, 0xcd, 0xab, 0x89, 0x67, 0x45, 0x23, 0x01, 0xfe, 0xdc, 0xba, 0x98, 0x76, 0x54, 0x32, 0x10}
		if _, err := f.WriteAt(newUUID, strictCacheUUIDOffset); err != nil {
			f.Close()
			t.Fatal(err)
		}
		f.Close()
		mustRejectUnchanged(t, root, cdir, "unknown subcache UUID in target cache", true)
	})

	t.Log("FW813_VERIFY_FAILCLOSED_REAL67=PASS")
}
