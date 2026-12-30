// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"encoding/hex"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// FIX-08.14: the real D27 (iPhone 14, 22G100) cache is a split cache of 67 files. Its main
// file (dyld_shared_cache_arm64e, 557056 bytes) holds only the header mapping
// [0x180000000, 0x84000); the three legacy patches live in subcaches:
//   0x18476B7C4 (QuartzCore)      -> dyld_shared_cache_arm64e.01 @ file offset 0x46E77C4
//   0x18488CFE4 (CAMetalContextCreate) -> dyld_shared_cache_arm64e.01 @ file offset 0x4808FE4
//   0x1C42A7314 (PencilKit)       -> dyld_shared_cache_arm64e.21 @ file offset 0x2A1B314
// (DEVICE OBSERVED via the D27 preview cache headers captured on DEV-B, see
// raw/d27/d27-cache-topology.json.) R118-B (7256c399c) validated the legacy patches against
// the main file's mappings only, so every real D27 prepare failed with
// "shared cache: dyld shared cache UUID e8c275c2...: patch at 0x18476b7c4 does not map into
// the cache (wrong mapping)" before any patch was made. These tests pin the split-cache
// behavior: the patch set is validated over the cache set and each patch lands in the file
// whose mapping holds its address.

const (
	d27SplitMainUUID  = "e8c275c2b8ac307592b611fa15d0b5c3"
	d27SplitSub01UUID = "a7d7e82e74af3850b0acc5d4d39f9c6c"
	d27SplitSub21UUID = "112b6b30c970302bbf0e70b080cfcf78"
)

func r118SplitCacheFile(t *testing.T, size int, uuidHex string, maps []mapping) []byte {
	t.Helper()
	b := make([]byte, size)
	copy(b, "dyld_v1  arm64e")
	le.PutUint32(b[0x10:], 0x200)
	le.PutUint32(b[0x14:], uint32(len(maps)))
	uid, err := hex.DecodeString(uuidHex)
	if err != nil || len(uid) != 16 {
		t.Fatalf("bad uuid fixture %q", uuidHex)
	}
	copy(b[0x58:], uid)
	for i, m := range maps {
		p := b[0x200+i*32:]
		le.PutUint64(p, m.addr)
		le.PutUint64(p[8:], m.size)
		le.PutUint64(p[16:], m.foff)
		le.PutUint32(p[28:], 5)
	}
	return b
}

// writeD27SplitDir writes a small split cache with the real D27 topology: a main file whose
// only mapping is the header page, subcache .01 owning the first two legacy patches and
// subcache .21 owning the third.
func writeD27SplitDir(t *testing.T) (string, []byte, []byte, []byte) {
	t.Helper()
	dir := t.TempDir()
	main := r118SplitCacheFile(t, 0x4000, d27SplitMainUUID, []mapping{
		{addr: 0x180000000, size: 0x4000, foff: 0},
	})
	sub01 := r118SplitCacheFile(t, 0x3000, d27SplitSub01UUID, []mapping{
		{addr: 0x18476B000, size: 0x1000, foff: 0x1000},
		{addr: 0x18488C000, size: 0x1000, foff: 0x2000},
	})
	sub21 := r118SplitCacheFile(t, 0x2000, d27SplitSub21UUID, []mapping{
		{addr: 0x1C42A7000, size: 0x1000, foff: 0x1000},
	})
	// Firmware words at the three D27 22G100 patch targets.
	le.PutUint32(sub01[0x1000+0x7C4:], 0xD503237F)
	le.PutUint32(sub01[0x2000+0xFE4:], 0x11111111)
	le.PutUint32(sub01[0x2000+0xFE8:], 0x22222222)
	le.PutUint32(sub21[0x1000+0x314:], 0xD503237F)
	for name, b := range map[string][]byte{
		"dyld_shared_cache_arm64e":    main,
		"dyld_shared_cache_arm64e.01": sub01,
		"dyld_shared_cache_arm64e.21": sub21,
	} {
		if err := os.WriteFile(filepath.Join(dir, name), b, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	return dir, main, sub01, sub21
}

func TestFIX0814D27SplitCacheLegacyPrepare(t *testing.T) {
	old := activePatches
	defer func() { activePatches = old }()
	dir, mainBefore, _, _ := writeD27SplitDir(t)

	pol, err := cachePolicyForDir(dir)
	if err != nil {
		t.Fatalf("D27 split cache refused: %v", err)
	}
	if pol.kind != cachePolicyLegacy {
		t.Fatalf("D27 split cache policy = %v, want legacy", pol.kind)
	}
	if len(pol.patches) != 3 {
		t.Fatalf("D27 patch set = %d patches, want 3", len(pol.patches))
	}

	if err := patchCache(dir); err != nil {
		t.Fatalf("D27 split patchCache: %v", err)
	}
	main, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e"))
	if !bytes.Equal(main, mainBefore) {
		t.Fatal("main cache file changed by D27 legacy patches (they belong to subcaches)")
	}
	sub01, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e.01"))
	if w := le.Uint32(sub01[0x1000+0x7C4:]); w != branch(0x18476B7C4, 0x1849CF1A0) {
		t.Errorf("D27 QuartzCore patch in .01 = %#x, want %#x", w, branch(0x18476B7C4, 0x1849CF1A0))
	}
	if w0, w1 := le.Uint32(sub01[0x2000+0xFE4:]), le.Uint32(sub01[0x2000+0xFE8:]); w0 != 0xD2800000 || w1 != 0xD65F03C0 {
		t.Errorf("D27 CAMetalContextCreate patch in .01 = %#x %#x", w0, w1)
	}
	sub21, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e.21"))
	if w := le.Uint32(sub21[0x1000+0x314:]); w != cbz64(0x1C42A7314, 1, 0x1C42FB4D0) {
		t.Errorf("D27 PencilKit patch in .21 = %#x, want %#x", w, cbz64(0x1C42A7314, 1, 0x1C42FB4D0))
	}
	// Second run is idempotent.
	if err := patchCache(dir); err != nil {
		t.Fatalf("second D27 split patchCache: %v", err)
	}
	sub01b, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e.01"))
	if !bytes.Equal(sub01, sub01b) {
		t.Fatal("second D27 split patchCache changed .01")
	}
}

func TestFIX0814D27SplitCacheMissingOwnerFailsClosed(t *testing.T) {
	old := activePatches
	defer func() { activePatches = old }()
	dir, _, sub01Before, _ := writeD27SplitDir(t)
	if err := os.Remove(filepath.Join(dir, "dyld_shared_cache_arm64e.21")); err != nil {
		t.Fatal(err)
	}
	err := patchCache(dir)
	if err == nil || !strings.Contains(err.Error(), "wrong mapping") {
		t.Fatalf("missing owner subcache: err=%v, want wrong mapping refusal", err)
	}
	sub01, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e.01"))
	if !bytes.Equal(sub01, sub01Before) {
		t.Fatal("subcache .01 changed after refused split-cache patch")
	}
	if activePatches != nil {
		t.Fatal("activePatches left non-nil after refusal")
	}
}

func TestFIX0814D27SplitCacheUnknownUUIDFailsClosed(t *testing.T) {
	old := activePatches
	defer func() { activePatches = old }()
	dir, _, sub01Before, sub21Before := writeD27SplitDir(t)
	mainPath := filepath.Join(dir, "dyld_shared_cache_arm64e")
	main, _ := os.ReadFile(mainPath)
	copy(main[0x58:], bytes.Repeat([]byte{0x5a}, 16))
	if err := os.WriteFile(mainPath, main, 0o600); err != nil {
		t.Fatal(err)
	}
	err := patchCache(dir)
	if err == nil || !strings.Contains(err.Error(), "not registered") || !strings.Contains(err.Error(), "fail-closed") {
		t.Fatalf("unknown UUID split cache: err=%v, want fail-closed refusal", err)
	}
	sub01, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e.01"))
	sub21, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e.21"))
	if !bytes.Equal(sub01, sub01Before) || !bytes.Equal(sub21, sub21Before) {
		t.Fatal("subcache changed after unknown UUID refusal")
	}
}

// TestFIX0814D27RealHeaderTopology replays validatePatchMappingsDir over the real 67 D27
// cache headers captured read-only from the DEV-B D27 preview cache. Each header is written
// at offset 0 of a sparse file sized to the file's declared mappings. Set
// FIX0814_D27_HEADERS to the directory of *.hdr files to run it.
func TestFIX0814D27RealHeaderTopology(t *testing.T) {
	root := os.Getenv("FIX0814_D27_HEADERS")
	if root == "" {
		t.Skip("FIX0814_D27_HEADERS not set")
	}
	dir := t.TempDir()
	entries, err := os.ReadDir(root)
	if err != nil {
		t.Fatal(err)
	}
	n := 0
	for _, e := range entries {
		if !strings.HasSuffix(e.Name(), ".hdr") {
			continue
		}
		hdr, err := os.ReadFile(filepath.Join(root, e.Name()))
		if err != nil {
			t.Fatal(err)
		}
		name := strings.TrimSuffix(e.Name(), ".hdr")
		size := int64(len(hdr))
		if bytes.HasPrefix(hdr, []byte("dyld_v1")) && len(hdr) >= 0x18 {
			off := int(le.Uint32(hdr[0x10:]))
			count := int(le.Uint32(hdr[0x14:]))
			for i := 0; i < count; i++ {
				p := hdr[off+i*32:]
				foff, msz := le.Uint64(p[16:]), le.Uint64(p[8:])
				if end := foff + msz; end > uint64(size) {
					size = int64(end)
				}
			}
		}
		f, err := os.Create(filepath.Join(dir, name))
		if err != nil {
			t.Fatal(err)
		}
		if err := f.Truncate(size); err != nil {
			t.Fatal(err)
		}
		if _, err := f.WriteAt(hdr, 0); err != nil {
			t.Fatal(err)
		}
		f.Close()
		n++
	}
	if n != 67 {
		t.Fatalf("real D27 header files = %d, want 67", n)
	}
	pol, err := cachePolicyForDir(dir)
	if err != nil {
		t.Fatalf("real D27 header topology refused: %v", err)
	}
	if pol.kind != cachePolicyLegacy {
		t.Fatalf("real D27 topology policy = %v, want legacy", pol.kind)
	}
	if len(pol.patches) != 3 {
		t.Fatalf("real D27 topology patch set = %d, want 3", len(pol.patches))
	}
	if err := validatePatchMappingsDir(dir, pol.patches); err != nil {
		t.Fatalf("real D27 topology mapping validation: %v", err)
	}
}
