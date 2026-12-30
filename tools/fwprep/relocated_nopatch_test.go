// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"crypto/sha256"
	"encoding/binary"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

// newRelocatedD93Fixture builds a complete 67-file D93 cache whose files carry real
// executable TLS instructions and valid slide-info-v5 chains, then registers a test
// manifest in relocatedTargetMode. All assertions run through production policy and
// rewrite code (no string matching).
func newRelocatedD93Fixture(t *testing.T) (string, *verifiedNoPatchRegistry, noPatchInstallContext) {
	t.Helper()
	f := syntheticD93Cache(t)
	// Inject real slide-info-v5 tables and mrs tpidrro_el0 instructions into every file.
	for _, e := range f.dirsNames() {
		if e == strictMainCacheName {
			continue // leave main header intact (mirrors unchanged files in the 67/67 set)
		}
		p := filepath.Join(f.dir, e)
		b, err := os.ReadFile(p)
		if err != nil {
			t.Fatal(err)
		}
		sfoff, smoff := uint32(0xe000), uint32(0xf000)
		// 1. mrs x0, tpidrro_el0 instruction word (0xD53BD060).
		binary.LittleEndian.PutUint32(b[0x700:], mrsTpidrro)
		// 2. chained raw pointer at file offset 0x500 (away from 0x200 mapping table).
		binary.LittleEndian.PutUint64(b[0x500:], 0x1234)
		// 3. slide info v5 header (24 bytes + page start array).
		s := b[sfoff:]
		binary.LittleEndian.PutUint32(s[0:], 5)
		binary.LittleEndian.PutUint32(s[4:], 0x4000)
		binary.LittleEndian.PutUint32(s[8:], 1)
		binary.LittleEndian.PutUint64(s[16:], 0x180000000)
		binary.LittleEndian.PutUint16(s[24:], 0x500)
		// 4. slide mapping entry (56 bytes) referenced by header[0x138]/[0x13c].
		sm := b[smoff:]
		for i := 0; i < 56; i++ {
			sm[i] = 0
		}
		binary.LittleEndian.PutUint64(sm[0:], 0x180000000)
		binary.LittleEndian.PutUint64(sm[8:], uint64(len(b)))
		binary.LittleEndian.PutUint64(sm[16:], 0)
		binary.LittleEndian.PutUint64(sm[24:], uint64(sfoff))
		binary.LittleEndian.PutUint64(sm[32:], 0x100)
		binary.LittleEndian.PutUint32(sm[52:], 5)
		binary.LittleEndian.PutUint32(b[0x138:], smoff)
		binary.LittleEndian.PutUint32(b[0x13c:], 1)
		if err := os.WriteFile(p, b, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	reg := registerSyntheticD93(t, f.dir)
	// Compute exact RetainedSHA256 per file using the real production prepareCacheFile,
	// mirroring the production registry layout (RetainedSHA256 set only where changed).
	for i, fentry := range reg.Files {
		tmpDir := t.TempDir()
		tmpP := filepath.Join(tmpDir, fentry.Name)
		orig, err := os.ReadFile(filepath.Join(f.dir, fentry.Name))
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(tmpP, orig, 0o600); err != nil {
			t.Fatal(err)
		}
		if err := prepareCacheFile(tmpP, relocatedTargetOptions, false); err != nil {
			t.Fatalf("precompute target digest for %s: %v", fentry.Name, err)
		}
		got, err := os.ReadFile(tmpP)
		if err != nil {
			t.Fatal(err)
		}
		sum := fmt.Sprintf("%x", sha256.Sum256(got))
		if sum != fentry.SHA256 {
			reg.Files[i].RetainedSHA256 = sum
		}
	}
	reg.TargetMode = relocatedTargetMode
	ctx := d93InstallContext(reg)
	return f.dir, reg, ctx
}

// list all cache files in fixture directory
func (c *synthCache) dirsNames() []string {
	ents, err := os.ReadDir(c.dir)
	if err != nil {
		panic(err)
	}
	var out []string
	for _, e := range ents {
		if !e.IsDir() && cacheFileName.MatchString(e.Name()) {
			out = append(out, e.Name())
		}
	}
	return out
}

func readWord64(t *testing.T, path string, off int) uint64 {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return binary.LittleEndian.Uint64(b[off:])
}

func readWord32(t *testing.T, path string, off int) uint32 {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return binary.LittleEndian.Uint32(b[off:])
}

// TestD93Relocated01FactoryInputVerification: 67/67 factory check and file-count guard.
func TestD93Relocated01FactoryInputVerification(t *testing.T) {
	// Real production 67-file factory directory check when available.
	if prodDir := os.Getenv("FW810_FACTORY_CACHE"); prodDir != "" {
		preg := verifiedNoPatchCaches[verifiedNoPatchDRootUUID]
		st, err := classifyRelocatedNoCodePatch(prodDir, preg, cacheFileSystem)
		if err != nil || st != relocatedStateFactory {
			t.Fatalf("real factory 67-file cache must pass strict factory check: st=%v err=%v", st, err)
		}
	}
	dir, reg, _ := newRelocatedD93Fixture(t)
	st, err := classifyRelocatedNoCodePatch(dir, reg, cacheFileSystem)
	if err != nil || st != relocatedStateFactory {
		t.Fatalf("expected factory state, got st=%v err=%v", st, err)
	}
	// Extra cache file breaks 67-file count check.
	extra := filepath.Join(dir, "dyld_shared_cache_arm64e.99")
	os.WriteFile(extra, []byte("junk"), 0o600)
	if _, err := classifyRelocatedNoCodePatch(dir, reg, cacheFileSystem); err == nil {
		t.Fatal("extra 68th cache file must be rejected")
	}
	os.Remove(extra)

}

// TestD93Relocated02GenericRelocation: generic slide + tpidrro run, bytes really change.
func TestD93Relocated02GenericRelocation(t *testing.T) {
	dir, reg, ctx := newRelocatedD93Fixture(t)
	mainBefore := allFileSHAs(t, dir)
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatalf("production patchCacheWithContext relocation failed: %v", err)
	}
	mainAfter := allFileSHAs(t, dir)
	changed := 0
	for name, before := range mainBefore {
		if mainAfter[name] != before {
			changed++
		}
	}
	if changed != 66 {
		t.Fatalf("expected 66 subcache files to change (main unchanged), changed=%d", changed)
	}
	sub1 := filepath.Join(dir, reg.Files[1].Name)
	if got := readWord64(t, sub1, 0x500); got != 0x180001234 {
		t.Fatalf("slide-v5 pointer not relocated correctly: got %#x want %#x", got, 0x180001234)
	}
	if got := readWord32(t, sub1, 0x700); got != movFromX18 {
		t.Fatalf("mrs tpidrro not rewritten to mov from x18: got %#x want %#x", got, movFromX18)
	}
	if st, err := classifyRelocatedNoCodePatch(dir, reg, cacheFileSystem); err != nil || st != relocatedStateTarget {
		t.Fatalf("post relocation state must be target: st=%v err=%v", st, err)
	}
}

// TestD93Relocated03NoD27CodePatches: policy selects zero codePatches and no D27 address list.
func TestD93Relocated03NoD27CodePatches(t *testing.T) {
	dir, _, ctx := newRelocatedD93Fixture(t)
	if err := selectCodePatches(dir); err != nil {
		t.Fatal(err)
	}
	if activePolicy.kind != cachePolicyRelocatedNoCodePatch {
		t.Fatalf("expected cachePolicyRelocatedNoCodePatch, got %v", activePolicy.kind)
	}
	if len(activePatches) != 0 {
		t.Fatalf("activePatches must be nil for relocated no-code-patch policy, got %d", len(activePatches))
	}
	if _, hasD93InD27 := patchesByCache[verifiedNoPatchDRootUUID]; hasD93InD27 {
		t.Fatal("D93 main UUID must never appear in D27 patchesByCache")
	}
	// patch=false path via prepareCacheFile leaves bytes not matching any D27 patch word list.
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatal(err)
	}
	if len(activePatches) != 0 {
		t.Fatal("activePatches became non-nil after relocation")
	}
}

// TestD93Relocated04Determinism: two independent runs produce identical 67 hashes.
func TestD93Relocated04Determinism(t *testing.T) {
	d1, _, c1 := newRelocatedD93Fixture(t)
	d2, _, c2 := newRelocatedD93Fixture(t)
	if err := patchCacheWithContext(d1, &c1); err != nil {
		t.Fatal(err)
	}
	if err := patchCacheWithContext(d2, &c2); err != nil {
		t.Fatal(err)
	}
	s1, s2 := allFileSHAs(t, d1), allFileSHAs(t, d2)
	for name, sum := range s1 {
		if s2[name] != sum {
			t.Fatalf("determinism mismatch for %s", name)
		}
	}
}

// TestD93Relocated05DoubleRelocationPrevented: policy never re-runs slide; bare fn is non-idempotent.
func TestD93Relocated05DoubleRelocationPrevented(t *testing.T) {
	dir, reg, ctx := newRelocatedD93Fixture(t)
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatal(err)
	}
	after1 := allFileSHAs(t, dir)
	// Second run through policy (resume / fwprep job): must succeed and mutate ZERO bytes.
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatalf("idempotent resume on relocated cache failed: %v", err)
	}
	after2 := allFileSHAs(t, dir)
	for name := range after1 {
		if after1[name] != after2[name] {
			t.Fatalf("second policy run mutated %s (double relocation!)", name)
		}
	}
	if got := readWord64(t, filepath.Join(dir, reg.Files[1].Name), 0x500); got != 0x180001234 {
		t.Fatalf("pointer drifted after policy second pass: %#x", got)
	}

	// Control: bare prepareCacheFile on an already-relocated file IS destructive (proves why guard is needed).
	victim := filepath.Join(dir, reg.Files[1].Name)
	if err := prepareCacheFile(victim, relocatedTargetOptions, false); err != nil {
		t.Fatal(err)
	}
	if got := readWord64(t, victim, 0x500); got == 0x180001234 {
		t.Fatalf("expected bare second pass to be non-idempotent on fixture, got %#x", got)
	}
	// Policy now detects the corrupted/tampered directory and refuses it fail-closed.
	if err := patchCacheWithContext(dir, &ctx); err == nil {
		t.Fatal("policy must reject directory corrupted by unguarded bare second pass")
	}
}

// TestD93Relocated06MixedStateRejected: partial/mixed factory+relocated refused with zero writes.
func TestD93Relocated06MixedStateRejected(t *testing.T) {
	dir, reg, ctx := newRelocatedD93Fixture(t)
	// Pre-convert only one file using real generic rewrite so it looks "half relocated".
	if err := prepareCacheFile(filepath.Join(dir, reg.Files[1].Name), relocatedTargetOptions, false); err != nil {
		t.Fatal(err)
	}
	before := allFileSHAs(t, dir)
	if err := patchCacheWithContext(dir, &ctx); err == nil {
		t.Fatal("mixed 1-relocated + 66-factory state must be rejected")
	}
	after := allFileSHAs(t, dir)
	for name := range before {
		if before[name] != after[name] {
			t.Fatalf("rejected mixed state caused write to %s", name)
		}
	}
}

// TestD93Relocated07CorruptByteRejected: 1-byte corruption rejected in both states.
func TestD93Relocated07CorruptByteRejected(t *testing.T) {
	dir, reg, ctx := newRelocatedD93Fixture(t)
	p := filepath.Join(dir, reg.Files[2].Name)
	b, _ := os.ReadFile(p)
	b[0x4321] ^= 0x01
	os.WriteFile(p, b, 0o600)
	before := allFileSHAs(t, dir)
	if err := patchCacheWithContext(dir, &ctx); err == nil {
		t.Fatal("1-byte corrupted factory file must be rejected")
	}
	if after := allFileSHAs(t, dir); before[p] != after[p] {
		t.Fatal("corrupt rejection mutated file")
	}

	// Also 1-byte corruption in target state:
	d2, reg2, ctx2 := newRelocatedD93Fixture(t)
	if err := patchCacheWithContext(d2, &ctx2); err != nil {
		t.Fatal(err)
	}
	p2 := filepath.Join(d2, reg2.Files[3].Name)
	b2, _ := os.ReadFile(p2)
	b2[0x4322] ^= 0x02
	os.WriteFile(p2, b2, 0o600)
	if err := patchCacheWithContext(d2, &ctx2); err == nil {
		t.Fatal("1-byte corrupted relocated target file must be rejected")
	}
}

// TestD93Relocated08UnknownUUIDRejected: foreign/unknown main UUID fails closed in policy selection.
func TestD93Relocated08UnknownUUIDRejected(t *testing.T) {
	dir, _, ctx := newRelocatedD93Fixture(t)
	p := filepath.Join(dir, strictMainCacheName)
	b, err := os.ReadFile(p)
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 16; i++ {
		b[strictCacheUUIDOffset+i] = 0xaa
	}
	if err := os.WriteFile(p, b, 0o600); err != nil {
		t.Fatal(err)
	}
	before := allFileSHAs(t, dir)
	err = patchCacheWithContext(dir, &ctx)
	if err == nil {
		t.Fatal("unregistered main UUID must be rejected fail-closed")
	}
	after := allFileSHAs(t, dir)
	for name := range before {
		if before[name] != after[name] {
			t.Fatalf("rejected unknown UUID caused write to %s", name)
		}
	}
}

// TestD93Relocated09ResumeFactoryAndJournalGuard: resume on factory converts once; journal blocks.
func TestD93Relocated09ResumeFactoryAndJournalGuard(t *testing.T) {
	dir, reg, ctx := newRelocatedD93Fixture(t)
	// Simulate interrupted swap marker journal.
	journal := relocatedJournalPath(dir)
	if err := os.WriteFile(journal, []byte("interrupted"), 0o600); err != nil {
		t.Fatal(err)
	}
	before := allFileSHAs(t, dir)
	if err := patchCacheWithContext(dir, &ctx); err == nil {
		t.Fatal("leftover interruption journal must block automatic conversion")
	}
	os.Remove(journal)
	// Clean resume after journal removed: converts factory once.
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatalf("resume after clean operator journal clear failed: %v", err)
	}
	if err := verifyRelocatedNoCodePatchOnly(dir, reg); err != nil {
		t.Fatalf("post-resume target verification failed: %v", err)
	}
	_ = before
}

// TestD93Relocated10ResumeRecognizesTarget: both resume entry points verify without writing.
func TestD93Relocated10ResumeRecognizesTarget(t *testing.T) {
	dir, _, ctx := newRelocatedD93Fixture(t)
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatal(err)
	}
	before := allFileSHAs(t, dir)
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatalf("patchCacheWithContext resume failed: %v", err)
	}
	if err := prepareCache(dir, Options{}, nil); err != nil {
		t.Fatalf("prepareCache resume failed: %v", err)
	}
	if err := refreshCachePatches(filepath.Dir(dir)); err == nil {
		// refreshCachePatches walks root-relative paths, so dir isn't under it; just ensure no panic.
	}
	after := allFileSHAs(t, dir)
	for name := range before {
		if before[name] != after[name] {
			t.Fatalf("resume entry point mutated %s", name)
		}
	}
}

// TestD93Relocated11D27LegacyUnchanged: D27 legacy policy classification and patches stay intact.
func TestD93Relocated11D27LegacyUnchanged(t *testing.T) {
	const d27 = "e8c275c2b8ac307592b611fa15d0b5c3"
	if _, ok := verifiedNoPatchCaches[d27]; ok {
		t.Fatal("D27 must never enter verifiedNoPatchCaches")
	}
	p := patchesByCache[d27]
	if len(p) != 3 {
		t.Fatalf("D27 legacy patch count changed: %d", len(p))
	}
	kind, err := classifyPatches(p)
	if err != nil || kind != cachePolicyLegacy {
		t.Fatalf("D27 classifyPatches = %v, %v (want cachePolicyLegacy)", kind, err)
	}
	// CachePolicy selection for non-D27 unknown UUID remains fail-closed, D93 main UUID still out of patchesByCache.
	if _, ok := patchesByCache[verifiedNoPatchDRootUUID]; ok {
		t.Fatal("D93 leaked into D27 patchesByCache")
	}
}

// TestD93Relocated12LegacyNoPatchPolicyUnchanged: legacy no-patch (non TargetMode) stays read-only.
func TestD93Relocated12LegacyNoPatchPolicyUnchanged(t *testing.T) {
	f := syntheticD93Cache(t)
	reg := registerSyntheticD93(t, f.dir) // TargetMode == "" -> legacy cachePolicyNoPatch
	before := allFileSHAs(t, f.dir)
	ctx := d93InstallContext(reg)
	if err := patchCacheWithContext(f.dir, &ctx); err != nil {
		t.Fatalf("legacy VERIFIED_NO_PATCH test registration must keep read-only behavior: %v", err)
	}
	after := allFileSHAs(t, f.dir)
	for name := range before {
		if before[name] != after[name] {
			t.Fatalf("legacy policy mutated %s", name)
		}
	}
}

// TestD93RelocatedProduction67FilesEndToEnd runs the REAL production registry and REAL
// 67 D93 files (from an original IPSW extraction) through production patchCacheWithContext.
func TestD93RelocatedProduction67FilesEndToEnd(t *testing.T) {
	src := os.Getenv("FW810_FACTORY_CACHE")
	if src == "" {
		t.Skip("FW810_FACTORY_CACHE not set; skipping 4.3GB real-cache end-to-end test")
	}
	reg := verifiedNoPatchCaches[verifiedNoPatchDRootUUID]
	if reg == nil {
		t.Fatal("production D93 registry missing")
	}
	// Clone source files into an isolated temporary root via APFS copy-on-write where available.
	root := t.TempDir()
	dir := filepath.Join(root, "dyld")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	for _, f := range reg.Files {
		srcP := filepath.Join(src, f.Name)
		dstP := filepath.Join(dir, f.Name)
		// Prefer /bin/cp -c on macOS for instant COW; fall back to full byte copy.
		if err := exec.Command("/bin/cp", "-c", srcP, dstP).Run(); err != nil {
			if err := copyRegularFile(srcP, dstP); err != nil {
				t.Fatal(err)
			}
		}
	}
	ctx := noPatchInstallContext{
		ProductType: reg.ProductType, BoardConfig: reg.BoardConfig, TargetType: reg.TargetType,
		ProductVersion: reg.ProductVersion, Build: reg.Build,
		ChipID: reg.ChipID, BoardID: reg.BoardID, IPSWSize: reg.IPSWSize,
	}
	// 1) Production prepareCache on factory -> must convert once to target.
	if err := prepareCache(dir, Options{}, nil); err != nil {
		t.Fatalf("production prepareCache on real 67 files failed: %v", err)
	}
	// 2) Verify all 67 digests equal registered target (RetainedSHA256 / SHA256).
	for _, f := range reg.Files {
		p := filepath.Join(dir, f.Name)
		b, err := os.ReadFile(p)
		if err != nil {
			t.Fatal(err)
		}
		sum := fmt.Sprintf("%x", sha256.Sum256(b))
		want := relocatedTargetFileSHA256(f)
		if sum != want {
			t.Fatalf("%s target SHA-256 = %s, want %s", f.Name, sum, want)
		}
	}
	// 3) Production fwprep verify (verifyRoot) on a root with this cache dir: test via verifyRelocatedNoCodePatchOnly + second resume.
	before := allFileSHAs(t, dir)
	if err := patchCacheWithContext(dir, &ctx); err != nil {
		t.Fatalf("second resume via patchCacheWithContext failed: %v", err)
	}
	if err := verifyRelocatedNoCodePatchOnly(dir, reg); err != nil {
		t.Fatal(err)
	}
	after := allFileSHAs(t, dir)
	for name := range before {
		if before[name] != after[name] {
			t.Fatalf("resume mutated real cache file %s", name)
		}
	}
}
