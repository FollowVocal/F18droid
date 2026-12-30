// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"crypto/sha256"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// syntheticD93Cache builds a complete 1-main + 66-subcache multi-file cache with the
// production D93 main UUID and distinct, deterministic subcache UUIDs. It is a test-only
// manifest registered under the D93 key for the duration of one test; production
// registration is checked separately and on the real device.
func syntheticD93Cache(t *testing.T) *synthCache {
	t.Helper()
	const n = 66
	subUUIDs := make([]string, n)
	suffixes := make([]string, n)
	vmOff := make([]uint64, n)
	addrs := make([]uint64, n)
	sizes := make([]uint64, n)
	mapOffs := make([]uint32, n)
	mapFoffs := make([]uint64, n)
	mapProts := make([]uint32, n)
	fileSizes := make([]uint64, n)
	sharedStart := uint64(0x180000000)
	sharedSize := uint64(0x1000 + n*0x10000)
	for i := 0; i < n; i++ {
		subUUIDs[i] = fmt.Sprintf("%032x", 0x930000+i+1)
		suffixes[i] = fmt.Sprintf(".%02d", i+1)
		vmOff[i] = uint64(0x1000 + i*0x10000)
		addrs[i] = sharedStart + vmOff[i]
		sizes[i] = 0x10000
		mapOffs[i] = 0x200
		mapFoffs[i] = 0
		mapProts[i] = 5
		fileSizes[i] = 0x10000
	}
	return newSynthCache(t, func(c *synthCacheConfig) {
		c.mainUUID = verifiedNoPatchDRootUUID
		c.subUUIDs = subUUIDs
		c.suffixes = suffixes
		c.sharedStart = sharedStart
		c.sharedSize = sharedSize
		c.mainSize = 0x2000
		c.mainMapAddr = sharedStart
		c.mainMapSize = 0x1000
		c.mainMapOff = 0x200
		c.mainMapCount = 1
		c.mainMapProt = 5
		c.subVMOffsets = vmOff
		c.subMapAddrs = addrs
		c.subMapSizes = sizes
		c.subMapOffsets = mapOffs
		c.subMapFoffs = mapFoffs
		c.subMapProt = mapProts
		c.subFileSizes = fileSizes
	})
}

func registerSyntheticD93(t *testing.T, dir string) *verifiedNoPatchRegistry {
	t.Helper()
	reg, err := buildLiveNoPatchManifest(dir, cacheFileSystem)
	if err != nil {
		t.Fatalf("build live no-patch manifest: %v", err)
	}
	prod := verifiedNoPatchCaches[verifiedNoPatchDRootUUID]
	if prod == nil {
		t.Fatal("production D93 registration is missing")
	}
	reg.ProductType = prod.ProductType
	reg.ProductVersion = prod.ProductVersion
	reg.Build = prod.Build
	reg.BoardConfig = prod.BoardConfig
	reg.TargetType = prod.TargetType
	reg.ChipID = prod.ChipID
	reg.BoardID = prod.BoardID
	reg.Policy = prod.Policy
	reg.IPSWName = prod.IPSWName
	reg.IPSWSize = prod.IPSWSize
	reg.IPSWSHA256 = prod.IPSWSHA256
	reg.BuildManifestSHA256 = prod.BuildManifestSHA256
	if err := validateVerifiedNoPatchShape(reg, verifiedNoPatchDRootUUID); err != nil {
		t.Fatalf("synthetic D93 registration shape invalid: %v", err)
	}
	old, had := verifiedNoPatchCaches[verifiedNoPatchDRootUUID]
	verifiedNoPatchCaches[verifiedNoPatchDRootUUID] = reg
	t.Cleanup(func() {
		if had {
			verifiedNoPatchCaches[verifiedNoPatchDRootUUID] = old
		} else {
			delete(verifiedNoPatchCaches, verifiedNoPatchDRootUUID)
		}
	})
	return reg
}

func d93InstallContext(reg *verifiedNoPatchRegistry) noPatchInstallContext {
	return noPatchInstallContext{
		ProductType: reg.ProductType, BoardConfig: reg.BoardConfig, TargetType: reg.TargetType,
		ProductVersion: reg.ProductVersion, Build: reg.Build,
		ChipID: reg.ChipID, BoardID: reg.BoardID, IPSWSize: reg.IPSWSize,
	}
}

func capturePolicyOutput(t *testing.T, fn func() error) (string, error) {
	t.Helper()
	oldOut, oldErr := os.Stdout, os.Stderr
	rOut, wOut, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	rErr, wErr, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	os.Stdout, os.Stderr = wOut, wErr
	rerr := fn()
	_ = wOut.Close()
	_ = wErr.Close()
	os.Stdout, os.Stderr = oldOut, oldErr
	out, _ := io.ReadAll(rOut)
	errOut, _ := io.ReadAll(rErr)
	_ = rOut.Close()
	_ = rErr.Close()
	return string(out) + string(errOut), rerr
}

func TestD93VerifiedNoPatchAllowAndZeroMutation(t *testing.T) {
	f := syntheticD93Cache(t)
	_, _, _ = f.seedCandidates() // prove candidate-like code is present and must not be patched
	reg := registerSyntheticD93(t, f.dir)
	before := allFileSHAs(t, f.dir)
	beforeEntries, _ := os.ReadDir(f.dir)

	// patchCache is the install path; prepareCache is the standalone cache path.
	for _, op := range []struct {
		name string
		fn   func() error
	}{
		{"patchCache", func() error { return patchCache(f.dir) }},
		{"prepareCache", func() error { return prepareCache(f.dir, Options{}, nil) }},
	} {
		t.Run(op.name, func(t *testing.T) {
			out, err := capturePolicyOutput(t, op.fn)
			if err != nil {
				t.Fatalf("%s rejected verified no-patch D93 cache: %v", op.name, err)
			}
			for _, want := range []string{
				"D93_CACHE_POLICY=VERIFIED_NO_PATCH",
				"CACHE_CODE_PATCHES=DISABLED",
				"CACHE_INTEGRITY=PASS",
				"CACHE_MUTATION=NONE",
			} {
				if !strings.Contains(out, want) {
					t.Errorf("%s output missing %q:\n%s", op.name, want, out)
				}
			}
			assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
			afterEntries, _ := os.ReadDir(f.dir)
			if len(afterEntries) != len(beforeEntries) {
				t.Fatalf("%s changed directory entries: got %d want %d", op.name, len(afterEntries), len(beforeEntries))
			}
			for i := range beforeEntries {
				if beforeEntries[i].Name() != afterEntries[i].Name() {
					t.Errorf("%s created/renamed entry %q", op.name, afterEntries[i].Name())
				}
			}
		})
	}
	if reg == nil {
		t.Fatal("nil registration")
	}
}

func TestD93VerifiedNoPatchRejections(t *testing.T) {
	t.Run("wrong main UUID is rejected", func(t *testing.T) {
		f := syntheticD93Cache(t)
		reg := registerSyntheticD93(t, f.dir)
		// Corrupt the main header UUID to a valid but unregistered UUID.
		mainPath := filepath.Join(f.dir, strictMainCacheName)
		b, err := os.ReadFile(mainPath)
		if err != nil {
			t.Fatal(err)
		}
		copy(b[strictCacheUUIDOffset:strictCacheUUIDOffset+16], []byte{0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44})
		if err := os.WriteFile(mainPath, b, 0o644); err != nil {
			t.Fatal(err)
		}
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return patchCache(f.dir) })
		if err == nil || !strings.Contains(err.Error(), "not registered") {
			t.Fatalf("wrong main UUID not rejected fail-closed: %v", err)
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
		_ = reg
	})
	t.Run("any wrong subcache UUID is rejected", func(t *testing.T) {
		f := syntheticD93Cache(t)
		_ = registerSyntheticD93(t, f.dir)
		path := filepath.Join(f.dir, strictMainCacheName+f.cfg.suffixes[16])
		b, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		copy(b[strictCacheUUIDOffset:strictCacheUUIDOffset+16], []byte{0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55})
		if err := os.WriteFile(path, b, 0o644); err != nil {
			t.Fatal(err)
		}
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return patchCache(f.dir) })
		if err == nil || !strings.Contains(err.Error(), "UUID") {
			t.Fatalf("wrong subcache UUID not rejected: %v", err)
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("missing subcache is rejected", func(t *testing.T) {
		f := syntheticD93Cache(t)
		_ = registerSyntheticD93(t, f.dir)
		if err := os.Remove(f.subPath(32)); err != nil {
			t.Fatal(err)
		}
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return patchCache(f.dir) })
		if err == nil || !strings.Contains(err.Error(), "subcache") {
			t.Fatalf("missing subcache not rejected: %v", err)
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("cache corruption with same UUID/size is rejected by SHA-256", func(t *testing.T) {
		f := syntheticD93Cache(t)
		_ = registerSyntheticD93(t, f.dir)
		path := f.subPath(5)
		b, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		b[len(b)-1] ^= 0x01 // outside header/mapping table: topology stays valid, hash changes
		if err := os.WriteFile(path, b, 0o644); err != nil {
			t.Fatal(err)
		}
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return patchCache(f.dir) })
		if err == nil || !strings.Contains(err.Error(), "SHA-256") {
			t.Fatalf("corrupted cache not rejected by SHA-256: %v", err)
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("wrong Build is rejected", func(t *testing.T) {
		f := syntheticD93Cache(t)
		reg := registerSyntheticD93(t, f.dir)
		ctx := d93InstallContext(reg)
		ctx.Build = "23A000"
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return verifyNoPatchPolicy(f.dir, reg, &ctx) })
		if err == nil || !strings.Contains(err.Error(), "build") {
			t.Fatalf("wrong Build not rejected: %v", err)
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("wrong ProductType is rejected", func(t *testing.T) {
		f := syntheticD93Cache(t)
		reg := registerSyntheticD93(t, f.dir)
		ctx := d93InstallContext(reg)
		ctx.ProductType = d27Profile().ProductType
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return verifyNoPatchPolicy(f.dir, reg, &ctx) })
		if err == nil || !strings.Contains(err.Error(), "ProductType") {
			t.Fatalf("wrong ProductType not rejected: %v", err)
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("unknown cache is rejected and cannot inherit D93", func(t *testing.T) {
		f := syntheticD93Cache(t)
		_ = registerSyntheticD93(t, f.dir)
		mainPath := filepath.Join(f.dir, strictMainCacheName)
		b, err := os.ReadFile(mainPath)
		if err != nil {
			t.Fatal(err)
		}
		copy(b[strictCacheUUIDOffset:strictCacheUUIDOffset+16], []byte{0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66, 0x66})
		if err := os.WriteFile(mainPath, b, 0o644); err != nil {
			t.Fatal(err)
		}
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return patchCache(f.dir) })
		if err == nil || !strings.Contains(err.Error(), "not registered") {
			t.Fatalf("unknown cache not rejected fail-closed: %v", err)
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("extra cache file is rejected as incomplete manifest", func(t *testing.T) {
		f := syntheticD93Cache(t)
		_ = registerSyntheticD93(t, f.dir)
		if err := os.WriteFile(filepath.Join(f.dir, strictMainCacheName+".99"), []byte("unexpected"), 0o644); err != nil {
			t.Fatal(err)
		}
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return patchCache(f.dir) })
		if err == nil {
			t.Fatal("extra cache file not rejected")
		}
		if strings.Contains(out, "CACHE_INTEGRITY=PASS") {
			t.Fatalf("failed policy emitted PASS marker:\n%s", out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
}

func TestD93VerifiedNoPatchRegistrationShape(t *testing.T) {
	const d93 = verifiedNoPatchDRootUUID
	reg, ok := verifiedNoPatchCaches[d93]
	if !ok || reg == nil {
		t.Fatal("D93 registration missing")
	}
	if reg.Policy != "VERIFIED_NO_PATCH" || reg.ProductType != "iPhone17,1" || reg.Build != "22G100" || reg.BoardConfig != "D93AP" {
		t.Fatalf("unexpected registration metadata: %+v", reg)
	}
	if reg.SubcacheCount != 66 || len(reg.SubcacheEntries) != 66 || len(reg.Files) != 67 {
		t.Fatalf("unexpected registration counts: sub=%d entries=%d files=%d", reg.SubcacheCount, len(reg.SubcacheEntries), len(reg.Files))
	}
	if reg.IPSWSHA256 != "561850526fccc92ecb49bf95aadb652425a0709c5d4e927807bb7a98fda68c73" ||
		reg.BuildManifestSHA256 != "f757c62b79b1440bdbccfbe2f2af616638b3b9e9483320da1baf2cc4324994f8" || reg.IPSWSize != 9850511772 {
		t.Fatalf("IPSW/BuildManifest identity changed: %s %s %d", reg.IPSWName, reg.IPSWSHA256, reg.IPSWSize)
	}
	if !validNoPatchSHA256(reg.Files[0].SHA256) {
		t.Fatal("main SHA invalid")
	}
	if reg.Files[0].Name != strictMainCacheName || reg.Files[0].UUID != d93 || reg.Files[0].Size != 573440 {
		t.Fatalf("main file registration changed: %+v", reg.Files[0])
	}
	ctx := d93InstallContext(reg)
	if err := validateVerifiedNoPatchContext(reg, ctx); err != nil {
		t.Fatalf("D93 context rejected: %v", err)
	}
	if bytes.Contains([]byte(reg.IPSWName), []byte("\x00")) {
		t.Fatal("unreachable")
	}
}

func TestD93SeedXartGigalockerUsesOwnIdentityOnly(t *testing.T) {
	root := t.TempDir()
	id, err := generateDeviceIdentity()
	if err != nil {
		t.Fatal(err)
	}
	dst := filepath.Join(root, "private/var/db/idroid/device-identity-iPhone17_1")
	if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dst, id.marshal(), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := seedXartGigalocker(root); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(root, "private/xarts", id.UUID+".gl")); err != nil {
		t.Fatalf("own gigalocker missing: %v", err)
	}
	if _, err := os.Stat(filepath.Join(root, "private/xarts", "6B0E3C9A-1D27-4F2A-9C11-D27A00000001.gl")); !os.IsNotExist(err) {
		t.Fatalf("D27 platform UUID leaked into D93 root: %v", err)
	}
}

func TestD93CacheGenerations(t *testing.T) {
	f := syntheticD93Cache(t)
	reg := registerSyntheticD93(t, f.dir)
	ctx := d93InstallContext(reg)
	ctx.FreshExtract = true
	// Vary bytes outside the headers so both generations have identical topology.
	var factoryBytes, retainedBytes [2][]byte
	for i := range factoryBytes {
		entry := &reg.Files[i+1]
		path := filepath.Join(f.dir, entry.Name)
		buf, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		factoryBytes[i] = buf
		retainedBytes[i] = append([]byte(nil), buf...)
		retainedBytes[i][len(buf)-1] ^= 1
		entry.RetainedSHA256 = fmt.Sprintf("%x", sha256.Sum256(retainedBytes[i]))
	}
	write := func(i int, content []byte) {
		t.Helper()
		if err := os.WriteFile(filepath.Join(f.dir, reg.Files[i+1].Name), content, 0600); err != nil {
			t.Fatal(err)
		}
	}
	check := func(name string, fresh, accept bool) {
		t.Helper()
		ctx.FreshExtract = fresh
		before := allFileSHAs(t, f.dir)
		out, err := capturePolicyOutput(t, func() error { return patchCacheWithContext(f.dir, &ctx) })
		if (err == nil) != accept || strings.Contains(out, "CACHE_INTEGRITY=PASS") != accept {
			t.Fatalf("%s: err=%v, output=%q", name, err, out)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	}
	check("factory fresh", true, true)
	check("factory resume", false, true)
	write(0, retainedBytes[0])
	check("mixed resume", false, false)
	write(1, retainedBytes[1])
	check("retained fresh", true, false)
	check("retained resume", false, true)
	write(0, factoryBytes[0])
	check("reverse mix", false, false)
	factoryBytes[0][len(factoryBytes[0])-1] ^= 2
	write(0, factoryBytes[0])
	check("corruption", false, false)
}
