// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// Synthetic multi-file cache fixtures. UUIDs and addresses here are test-only and are
// never registered in production policy maps.
const (
	synthMainUUID = "11111111111111111111111111111111"
	synthSub1UUID = "22222222222222222222222222222222"
	synthSub2UUID = "33333333333333333333333333333333"
	synthShared   = uint64(0x180000000)
	synthRegion   = uint64(0x40000)
)

type synthCacheConfig struct {
	mainUUID       string
	subUUIDs       []string
	subHeaderUUIDs []string
	suffixes       []string
	sharedStart    uint64
	sharedSize     uint64
	mainSize       int
	mainMapAddr    uint64
	mainMapSize    uint64
	mainMapOff     uint32
	mainMapProt    uint32
	mainMapCount   uint32
	subVMOffsets   []uint64
	subMapAddrs    []uint64
	subMapSizes    []uint64
	subMapOffsets  []uint32 // mapping table file offsets in each subcache
	subMapFoffs    []uint64
	subMapProt     []uint32
	subFileSizes   []uint64
	subExtraMaps   [][]mapping
}

func defaultSynthConfig() synthCacheConfig {
	return synthCacheConfig{
		mainUUID:      synthMainUUID,
		subUUIDs:      []string{synthSub1UUID, synthSub2UUID},
		suffixes:      []string{".01", ".21"},
		sharedStart:   synthShared,
		sharedSize:    synthRegion,
		mainSize:      0x1000,
		mainMapAddr:   synthShared,
		mainMapSize:   0x1000,
		mainMapOff:    0x200,
		mainMapProt:   5,
		mainMapCount:  1,
		subVMOffsets:  []uint64{0x1000, 0x11000},
		subMapAddrs:   []uint64{0x180001000, 0x180011000},
		subMapSizes:   []uint64{0x10000, 0x10000},
		subMapOffsets: []uint32{0x200, 0x200},
		subMapFoffs:   []uint64{0, 0},
		subMapProt:    []uint32{5, 5},
		subFileSizes:  []uint64{0x10000, 0x10000},
	}
}

func writeSynthHeader(b []byte, uuid string, cacheType uint64, platform uint32, sharedStart, sharedSize uint64, mapOff, mapCount, subOff, subCount uint32) {
	copy(b, "dyld_v1  arm64e")
	le.PutUint32(b[0x10:], mapOff)
	le.PutUint32(b[0x14:], mapCount)
	if raw, err := hex.DecodeString(uuid); err == nil {
		copy(b[strictCacheUUIDOffset:strictCacheUUIDOffset+16], raw)
	}
	le.PutUint64(b[strictCacheTypeOffset:], cacheType)
	le.PutUint32(b[strictPlatformOffset:], platform)
	le.PutUint64(b[strictSharedRegionStartOffset:], sharedStart)
	le.PutUint64(b[strictSharedRegionSizeOffset:], sharedSize)
	le.PutUint32(b[strictSubcacheArrayOffsetPos:], subOff)
	le.PutUint32(b[strictSubcacheArrayCountPos:], subCount)
}

func writeSynthMapping(b []byte, off int, m mapping) {
	p := b[off : off+strictMappingEntrySize]
	le.PutUint64(p[0:], m.addr)
	le.PutUint64(p[8:], m.size)
	le.PutUint64(p[16:], m.foff)
	le.PutUint32(p[24:], 5)
	le.PutUint32(p[28:], m.initp)
}

func writeSynthCache(t *testing.T, dir string, cfg synthCacheConfig) {
	t.Helper()
	main := make([]byte, cfg.mainSize)
	writeSynthHeader(main, cfg.mainUUID, 2, 2, cfg.sharedStart, cfg.sharedSize, cfg.mainMapOff, cfg.mainMapCount, 0x300, uint32(len(cfg.subUUIDs)))
	writeSynthMapping(main, int(cfg.mainMapOff), mapping{addr: cfg.mainMapAddr, size: cfg.mainMapSize, foff: 0, initp: cfg.mainMapProt})
	for i := range cfg.subUUIDs {
		entry := main[0x300+i*strictSubcacheEntrySize:]
		raw, _ := hex.DecodeString(cfg.subUUIDs[i])
		copy(entry[0:16], raw)
		le.PutUint64(entry[16:], cfg.subVMOffsets[i])
		copy(entry[24:56], cfg.suffixes[i])
	}
	if err := os.WriteFile(filepath.Join(dir, strictMainCacheName), main, 0o644); err != nil {
		t.Fatal(err)
	}
	for i := range cfg.subUUIDs {
		uuidHdr := cfg.subUUIDs[i]
		if cfg.subHeaderUUIDs != nil {
			uuidHdr = cfg.subHeaderUUIDs[i]
		}
		size := cfg.subFileSizes[i]
		b := make([]byte, size)
		maps := []mapping{{addr: cfg.subMapAddrs[i], size: cfg.subMapSizes[i], foff: cfg.subMapFoffs[i], initp: cfg.subMapProt[i]}}
		if cfg.subExtraMaps != nil {
			maps = append(maps, cfg.subExtraMaps[i]...)
		}
		writeSynthHeader(b, uuidHdr, 2, 2, cfg.sharedStart, cfg.sharedSize, cfg.subMapOffsets[i], uint32(len(maps)), 0, 0)
		for j, m := range maps {
			writeSynthMapping(b, int(cfg.subMapOffsets[i])+j*strictMappingEntrySize, m)
		}
		path := filepath.Join(dir, strictMainCacheName+cfg.suffixes[i])
		if err := os.WriteFile(path, b, 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

type synthCache struct {
	t   *testing.T
	dir string
	cfg synthCacheConfig
}

func newSynthCache(t *testing.T, mutate ...func(*synthCacheConfig)) *synthCache {
	t.Helper()
	cfg := defaultSynthConfig()
	for _, fn := range mutate {
		fn(&cfg)
	}
	dir := t.TempDir()
	writeSynthCache(t, dir, cfg)
	return &synthCache{t: t, dir: dir, cfg: cfg}
}

func (f *synthCache) subPath(i int) string {
	return filepath.Join(f.dir, strictMainCacheName+f.cfg.suffixes[i])
}

func (f *synthCache) putWords(sub int, off uint64, words []uint32) {
	f.t.Helper()
	path := f.subPath(sub)
	fh, err := os.OpenFile(path, os.O_RDWR, 0)
	if err != nil {
		f.t.Fatal(err)
	}
	defer fh.Close()
	if _, err := fh.WriteAt(strictBytesFromWords(words), int64(off)); err != nil {
		f.t.Fatal(err)
	}
}

func (f *synthCache) patch(sub int, addr uint64, expect, words []uint32) codePatch {
	f.t.Helper()
	off := addr - f.cfg.subMapAddrs[sub] + f.cfg.subMapFoffs[sub]
	sum := sha256.Sum256(strictBytesFromWords(expect))
	return codePatch{
		addr:         addr,
		expect:       slices.Clone(expect),
		words:        slices.Clone(words),
		sum:          hex.EncodeToString(sum[:]),
		mainUUID:     f.cfg.mainUUID,
		subcache:     strictMainCacheName + f.cfg.suffixes[sub],
		subcacheUUID: f.cfg.subUUIDs[sub],
		fileOffset:   off,
		mapAddr:      f.cfg.subMapAddrs[sub],
		mapSize:      f.cfg.subMapSizes[sub],
		rollback:     slices.Clone(expect),
	}
}

func (f *synthCache) candidatePatches() (codePatch, codePatch, codePatch) {
	pA := f.patch(0, 0x180002000, []uint32{0xD503237F}, []uint32{0x14000000})
	pB := f.patch(0, 0x180004000, []uint32{0xD503237F, 0xA9BE4FF4}, []uint32{0xD2800000, 0xD65F03C0})
	pC := f.patch(1, 0x180012000, []uint32{0xD503237F}, []uint32{0xB42A0DE1})
	return pA, pB, pC
}

func (f *synthCache) seedCandidates() (codePatch, codePatch, codePatch) {
	f.t.Helper()
	pA, pB, pC := f.candidatePatches()
	f.putWords(0, pA.fileOffset, pA.expect)
	f.putWords(0, pB.fileOffset, pB.expect)
	f.putWords(1, pC.fileOffset, pC.expect)
	return pA, pB, pC
}

func readWordsAt(t *testing.T, path string, off uint64, n int) []uint32 {
	t.Helper()
	fh, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer fh.Close()
	b := make([]byte, n*4)
	if _, err := fh.ReadAt(b, int64(off)); err != nil {
		t.Fatal(err)
	}
	w, err := strictWordsFromBytes(b)
	if err != nil {
		t.Fatal(err)
	}
	return w
}

func fileSHA(t *testing.T, path string) [sha256.Size]byte {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return sha256.Sum256(b)
}

func allFileSHAs(t *testing.T, dir string) map[string][sha256.Size]byte {
	t.Helper()
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	out := map[string][sha256.Size]byte{}
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		out[e.Name()] = fileSHA(t, filepath.Join(dir, e.Name()))
	}
	return out
}

func assertSHAsEqual(t *testing.T, want, got map[string][sha256.Size]byte) {
	t.Helper()
	if len(want) != len(got) {
		t.Fatalf("file count changed: got %d want %d", len(got), len(want))
	}
	for name, sum := range want {
		if got[name] != sum {
			t.Errorf("%s changed: SHA-256 %x != original %x", name, got[name], sum)
		}
	}
}

func TestStrictSubcacheCacheIdentity(t *testing.T) {
	t.Run("correct main and subcache UUIDs", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		if _, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil); err != nil {
			t.Fatalf("valid identity rejected: %v", err)
		}
	})
	t.Run("wrong main UUID in patch", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		p.mainUUID = "99999999999999999999999999999999"
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "main UUID") {
			t.Fatalf("wrong main UUID not rejected: %v", err)
		}
	})
	t.Run("wrong expected main UUID", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		_, _, err := planStrictSubcachePatches(f.dir, "99999999999999999999999999999999", []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "does not match expected") {
			t.Fatalf("wrong expected main UUID not rejected: %v", err)
		}
	})
	t.Run("wrong subcache UUID in patch", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		p.subcacheUUID = synthSub2UUID
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "UUID") {
			t.Fatalf("wrong subcache UUID not rejected: %v", err)
		}
	})
	t.Run("file content UUID does not match filename entry", func(t *testing.T) {
		f := newSynthCache(t, func(c *synthCacheConfig) {
			c.subHeaderUUIDs = []string{synthSub2UUID, synthSub2UUID}
		})
		p, _, _ := f.seedCandidates()
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "header UUID") || !strings.Contains(err.Error(), "does not match") {
			t.Fatalf("filename/UUID mismatch not rejected: %v", err)
		}
	})
	t.Run("missing subcache", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		if err := os.Remove(f.subPath(1)); err != nil {
			t.Fatal(err)
		}
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "subcache") {
			t.Fatalf("missing subcache not rejected: %v", err)
		}
	})
	t.Run("corrupt subcache header magic", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		fh, err := os.OpenFile(f.subPath(0), os.O_RDWR, 0)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := fh.WriteAt([]byte("BADMAGIC"), 0); err != nil {
			t.Fatal(err)
		}
		fh.Close()
		_, _, err = planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "bad cache magic") {
			t.Fatalf("corrupt header not rejected: %v", err)
		}
	})
	t.Run("truncated subcache header", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		if err := os.Truncate(f.subPath(0), 0x100); err != nil {
			t.Fatal(err)
		}
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "header too short") {
			t.Fatalf("truncated header not rejected: %v", err)
		}
	})
	t.Run("wrong cacheVMOffset", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		mainPath := filepath.Join(f.dir, strictMainCacheName)
		fh, err := os.OpenFile(mainPath, os.O_RDWR, 0)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := fh.WriteAt([]byte{0, 0, 0, 0, 0, 0, 0, 0}, 0x300+16); err != nil {
			t.Fatal(err)
		}
		fh.Close()
		_, _, err = planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "cacheVMOffset") {
			t.Fatalf("wrong cacheVMOffset not rejected: %v", err)
		}
	})
}

func TestStrictSubcacheMappingValidation(t *testing.T) {
	t.Run("correct VA and file offset", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		plans, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err != nil || len(plans) != 1 || plans[0].already {
			t.Fatalf("valid mapping rejected: plans=%v err=%v", plans, err)
		}
	})
	t.Run("VA not in mapping", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		p.addr = 0x180030000
		p.fileOffset = 0x2000
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "not in any mapping") {
			t.Fatalf("unmapped VA not rejected: %v", err)
		}
	})
	t.Run("mapping overlap across files", func(t *testing.T) {
		f := newSynthCache(t, func(c *synthCacheConfig) {
			c.subVMOffsets[0] = 0x800
			c.subMapAddrs[0] = synthShared + 0x800
		})
		p, _, _ := f.seedCandidates()
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "overlap") {
			t.Fatalf("overlapping mapping not rejected: %v", err)
		}
	})
	t.Run("mapping overlap inside one file", func(t *testing.T) {
		f := newSynthCache(t, func(c *synthCacheConfig) {
			c.subExtraMaps = [][]mapping{nil, {{addr: c.subMapAddrs[1] + 0x8000, size: 0x8000, foff: 0x8000, initp: 5}}}
		})
		p, _, _ := f.seedCandidates()
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "mapping overlap") {
			t.Fatalf("overlapping mappings not rejected: %v", err)
		}
	})
	t.Run("mapping outside shared region", func(t *testing.T) {
		f := newSynthCache(t, func(c *synthCacheConfig) {
			c.subVMOffsets[1] = 0x30000
			c.subMapAddrs[1] = synthShared + 0x30000
			c.subMapSizes[1] = 0x20000
			c.subFileSizes[1] = 0x20000
		})
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, nil, nil)
		if err == nil || !strings.Contains(err.Error(), "outside shared region") {
			t.Fatalf("out-of-region mapping not rejected: %v", err)
		}
	})
	t.Run("file shorter than mapping", func(t *testing.T) {
		f := newSynthCache(t, func(c *synthCacheConfig) {
			c.subFileSizes[0] = 0x800
		})
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, nil, nil)
		if err == nil || !strings.Contains(err.Error(), "exceeds file size") {
			t.Fatalf("short file not rejected: %v", err)
		}
	})
	t.Run("mapping table outside file", func(t *testing.T) {
		f := newSynthCache(t)
		mainPath := filepath.Join(f.dir, strictMainCacheName)
		fh, err := os.OpenFile(mainPath, os.O_RDWR, 0)
		if err != nil {
			t.Fatal(err)
		}
		var buf [4]byte
		le.PutUint32(buf[:], 0xFFFF0)
		if _, err := fh.WriteAt(buf[:], 0x10); err != nil {
			t.Fatal(err)
		}
		fh.Close()
		_, _, err = planStrictSubcachePatches(f.dir, synthMainUUID, nil, nil)
		if err == nil || !strings.Contains(err.Error(), "outside") {
			t.Fatalf("mapping table out of file not rejected: %v", err)
		}
	})
	t.Run("wrong file ownership (UUID belongs to other subcache)", func(t *testing.T) {
		f := newSynthCache(t)
		_, _, pC := f.seedCandidates()
		pC.subcache = strictMainCacheName + f.cfg.suffixes[0]
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{pC}, nil)
		if err == nil || !strings.Contains(err.Error(), "does not match main cache subcache array UUID") {
			t.Fatalf("wrong file ownership not rejected: %v", err)
		}
	})
	t.Run("wrong subcache index/name not in array", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		p.subcache = strictMainCacheName + ".99"
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "not listed in the main cache subcache array") {
			t.Fatalf("wrong subcache index not rejected: %v", err)
		}
	})
	t.Run("declared mapping does not match parsed mapping", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		p.mapSize = 0x20000
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "declared mapping") {
			t.Fatalf("declared mapping mismatch not rejected: %v", err)
		}
	})
	t.Run("declared fileOffset does not match mapping conversion", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		p.fileOffset++
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "declared file offset") {
			t.Fatalf("file offset mismatch not rejected: %v", err)
		}
	})
	t.Run("non-executable mapping", func(t *testing.T) {
		f := newSynthCache(t, func(c *synthCacheConfig) {
			c.subMapProt[0] = 1
		})
		p, _, _ := f.seedCandidates()
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "not executable") {
			t.Fatalf("non-executable mapping not rejected: %v", err)
		}
	})
	t.Run("main cache is never a valid subcache patch target", func(t *testing.T) {
		f := newSynthCache(t)
		p, _, _ := f.seedCandidates()
		p.subcache = strictMainCacheName
		_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{p}, nil)
		if err == nil || !strings.Contains(err.Error(), "invalid subcache filename") {
			t.Fatalf("main cache patch target not rejected: %v", err)
		}
	})
}

func TestStrictSubcacheTransaction(t *testing.T) {
	t.Run("all prechecks pass multi-file write and idempotent repeat", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := allFileSHAs(t, f.dir)
		mainBefore := before[strictMainCacheName]
		if err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, nil); err != nil {
			t.Fatalf("valid transaction failed: %v", err)
		}
		if got := readWordsAt(t, f.subPath(0), pA.fileOffset, 1); !slices.Equal(got, pA.words) {
			t.Fatalf("A not written: %#x", got)
		}
		if got := readWordsAt(t, f.subPath(0), pB.fileOffset, 2); !slices.Equal(got, pB.words) {
			t.Fatalf("B not written: %#x", got)
		}
		if got := readWordsAt(t, f.subPath(1), pC.fileOffset, 1); !slices.Equal(got, pC.words) {
			t.Fatalf("C not written: %#x", got)
		}
		if got := fileSHA(t, filepath.Join(f.dir, strictMainCacheName)); got != mainBefore {
			t.Fatalf("main cache was modified")
		}
		after := allFileSHAs(t, f.dir)
		if err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, nil); err != nil {
			t.Fatalf("idempotent repeat failed: %v", err)
		}
		assertSHAsEqual(t, after, allFileSHAs(t, f.dir))
	})
	t.Run("expect failure rejects whole transaction", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		f.putWords(0, pA.fileOffset, []uint32{0xD503201F}) // wrong first word (already nop)
		before := allFileSHAs(t, f.dir)
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, nil)
		if err == nil || !strings.Contains(err.Error(), "expect failed") {
			t.Fatalf("expect failure not rejected: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("sum failure rejects whole transaction", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		pB.sum = strings.Repeat("0", 64)
		before := allFileSHAs(t, f.dir)
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, nil)
		if err == nil || !strings.Contains(err.Error(), "SHA-256") {
			t.Fatalf("sum failure not rejected: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("overlapping targets rejected before write", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		_ = pB
		dup := pA
		dup.words = []uint32{0xD2800000}
		dup.rollback = slices.Clone(pA.expect)
		before := allFileSHAs(t, f.dir)
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, dup, pC}, nil)
		if err == nil || !strings.Contains(err.Error(), "overlapping patch targets") {
			t.Fatalf("overlapping targets not rejected: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("mid-commit write failure rolls back all files and verifies SHA-256", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := allFileSHAs(t, f.dir)
		fs := &faultTxFS{failWriteCalls: map[int]bool{3: true}}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "rollback restored all modified files and SHA-256 verified") {
			t.Fatalf("mid-write failure not rolled back: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("write failure within first file rolls back earlier patch", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := allFileSHAs(t, f.dir)
		fs := &faultTxFS{failWriteCalls: map[int]bool{2: true}}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "rollback restored all modified files and SHA-256 verified") {
			t.Fatalf("intra-file failure not rolled back: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("read-back mismatch rolls back already committed files", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := allFileSHAs(t, f.dir)
		fs := &faultTxFS{corruptAfterWriteCall: 3}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "read back") || !strings.Contains(err.Error(), "rollback restored") {
			t.Fatalf("read-back mismatch not rolled back: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("rollback failure reports severe error", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		fs := &faultTxFS{failWriteFrom: 3}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "CRITICAL severe rollback failure") {
			t.Fatalf("rollback failure not reported as severe: %v", err)
		}
	})
	t.Run("sum failure in later patch means no partial write", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		_ = pB
		pC.sum = strings.Repeat("f", 64)
		before := allFileSHAs(t, f.dir)
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pC}, nil)
		if err == nil || !strings.Contains(err.Error(), "SHA-256") {
			t.Fatalf("later-patch sum failure not rejected: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
}

type faultTxFS struct {
	osCacheTxFS
	writeCalls            int
	failWriteCalls        map[int]bool
	failWriteFrom         int
	corruptAfterWriteCall int
	pendingCorrupt        bool
	corrupted             bool
}

func (f *faultTxFS) WriteAt(path string, off int64, b []byte) error {
	f.writeCalls++
	if f.failWriteCalls[f.writeCalls] || (f.failWriteFrom > 0 && f.writeCalls >= f.failWriteFrom) {
		return fmt.Errorf("injected write failure at call %d", f.writeCalls)
	}
	if err := f.osCacheTxFS.WriteAt(path, off, b); err != nil {
		return err
	}
	if f.corruptAfterWriteCall > 0 && f.writeCalls == f.corruptAfterWriteCall && !f.corrupted {
		f.pendingCorrupt = true
	}
	return nil
}

func (f *faultTxFS) ReadAt(path string, off int64, n int) ([]byte, error) {
	b, err := f.osCacheTxFS.ReadAt(path, off, n)
	if err != nil {
		return b, err
	}
	if f.pendingCorrupt {
		f.pendingCorrupt = false
		f.corrupted = true
		out := slices.Clone(b)
		out[0] ^= 0x01
		return out, nil
	}
	return b, nil
}

func TestStrictSubcachePolicyFailClosed(t *testing.T) {
	t.Run("unknown cache UUID fails closed and writes nothing", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := allFileSHAs(t, f.dir)
		err := patchCache(f.dir)
		if err == nil || !strings.Contains(err.Error(), "not registered") || !strings.Contains(err.Error(), "fail-closed") {
			t.Fatalf("unknown UUID not fail-closed: %v", err)
		}
		if activePatches != nil {
			t.Fatalf("activePatches not cleared on refusal")
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
		_ = pA
		_ = pB
		_ = pC
	})
	t.Run("explicit no-patch registration requires evidence and skips writes", func(t *testing.T) {
		f := newSynthCache(t)
		_, _, _ = f.seedCandidates()
		before := allFileSHAs(t, f.dir)
		noPatchCacheEvidence[synthMainUUID] = ""
		err := patchCache(f.dir)
		delete(noPatchCacheEvidence, synthMainUUID)
		if err == nil || !strings.Contains(err.Error(), "lacks evidence") {
			t.Fatalf("empty no-patch evidence accepted: %v", err)
		}
		noPatchCacheEvidence[synthMainUUID] = "HOST-TESTS: synthetic no-patch evidence"
		err = patchCache(f.dir)
		delete(noPatchCacheEvidence, synthMainUUID)
		if err != nil {
			t.Fatalf("explicit no-patch cache failed: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
	})
	t.Run("explicit no-patch registration still validates topology", func(t *testing.T) {
		f := newSynthCache(t)
		if err := os.Remove(f.subPath(1)); err != nil {
			t.Fatal(err)
		}
		noPatchCacheEvidence[synthMainUUID] = "HOST-TESTS: synthetic no-patch evidence"
		err := patchCache(f.dir)
		delete(noPatchCacheEvidence, synthMainUUID)
		if err == nil || !strings.Contains(err.Error(), "subcache") {
			t.Fatalf("malformed no-patch cache accepted: %v", err)
		}
	})
	t.Run("strict policy dispatches through patchCache", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		subcachePatchesByCache[synthMainUUID] = []codePatch{pA, pB, pC}
		defer delete(subcachePatchesByCache, synthMainUUID)
		if err := patchCache(f.dir); err != nil {
			t.Fatalf("strict patchCache failed: %v", err)
		}
		if got := readWordsAt(t, f.subPath(0), pA.fileOffset, 1); !slices.Equal(got, pA.words) {
			t.Fatalf("A not written through patchCache")
		}
		if got := readWordsAt(t, f.subPath(1), pC.fileOffset, 1); !slices.Equal(got, pC.words) {
			t.Fatalf("C not written through patchCache")
		}
	})
	t.Run("strict policy rejects missing ownership fields", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		bad := pA
		bad.fileOffset = 0
		bad.mapAddr = 0
		subcachePatchesByCache[synthMainUUID] = []codePatch{bad}
		defer delete(subcachePatchesByCache, synthMainUUID)
		before := allFileSHAs(t, f.dir)
		err := patchCache(f.dir)
		if err == nil || !strings.Contains(err.Error(), "missing ownership fields") {
			t.Fatalf("strict patch missing fields not rejected: %v", err)
		}
		assertSHAsEqual(t, before, allFileSHAs(t, f.dir))
		_ = pB
		_ = pC
	})
	t.Run("D93 main UUID is not registered in production policies", func(t *testing.T) {
		const d93 = "62a1b003b9c43550a2ba6f731b533441"
		if _, ok := subcachePatchesByCache[d93]; ok {
			t.Fatal("D93 strict patch policy must remain unregistered/BLOCKED")
		}
		if _, ok := noPatchCacheEvidence[d93]; ok {
			t.Fatal("D93 must not be registered as no-patch without explicit approval")
		}
		if _, ok := patchesByCache[d93]; ok {
			t.Fatal("D93 must not be in legacy patchesByCache")
		}
	})
}

func TestStrictD27RegressionAndIsolation(t *testing.T) {
	const d27 = "e8c275c2b8ac307592b611fa15d0b5c3"
	p, ok := patchesByCache[d27]
	if !ok || len(p) != 3 {
		t.Fatalf("D27 registry changed: ok=%v len=%d", ok, len(p))
	}
	wantAddr := []uint64{0x18476B7C4, 0x18488CFE4, 0x1C42A7314}
	wantWords := [][]uint32{
		{branch(0x18476B7C4, 0x1849CF1A0)},
		{0xD2800000, 0xD65F03C0},
		{cbz64(0x1C42A7314, 1, 0x1C42FB4D0)},
	}
	wantExpect := [][]uint32{{0xD503237F}, nil, {0xD503237F}}
	for i := range p {
		if p[i].addr != wantAddr[i] {
			t.Errorf("D27 patch %d addr %#x != %#x", i, p[i].addr, wantAddr[i])
		}
		if !slices.Equal(p[i].words, wantWords[i]) {
			t.Errorf("D27 patch %d words %#x != %#x", i, p[i].words, wantWords[i])
		}
		if !slices.Equal(p[i].expect, wantExpect[i]) {
			t.Errorf("D27 patch %d expect %#x != %#x", i, p[i].expect, wantExpect[i])
		}
		if p[i].sum != "" {
			t.Errorf("D27 patch %d sum changed to %q", i, p[i].sum)
		}
		if isStrictCodePatch(p[i]) {
			t.Errorf("D27 patch %d gained strict ownership fields", i)
		}
	}
	// D27's legacy cachePatchesForDir behavior and cache mapping checks are exercised by
	// r118b_d93_test.go / image_test.go; here verify the policy classification stays legacy.
	kind, err := classifyPatches(p)
	if err != nil || kind != cachePolicyLegacy {
		t.Fatalf("D27 classified as %v, err=%v", kind, err)
	}
}

func TestStrictSubcacheReadBackVerifiesAllWords(t *testing.T) {
	// Candidate B-like two-word patch: both expect words and the 8-byte sum must match.
	f := newSynthCache(t)
	pA, pB, _ := f.seedCandidates()
	f.putWords(0, pB.fileOffset+4, []uint32{0xAA000000}) // corrupt second word only
	_, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{pB}, nil)
	if err == nil || !strings.Contains(err.Error(), "word 1") {
		t.Fatalf("second expect word not verified: %v", err)
	}
	f.putWords(0, pB.fileOffset+4, pB.expect[1:2])
	f.putWords(0, pB.fileOffset, pB.expect[:1])
	sum8 := sha256.Sum256(strictBytesFromWords(pB.expect))
	if hex.EncodeToString(sum8[:]) != pB.sum {
		t.Fatalf("fixture B sum mismatch")
	}
	if _, _, err := planStrictSubcachePatches(f.dir, synthMainUUID, []codePatch{pA, pB}, nil); err != nil {
		t.Fatalf("valid two-word patch rejected: %v", err)
	}
}

func TestStrictSubcacheNoPatchWithoutRegistrationIsUnknown(t *testing.T) {
	f := newSynthCache(t)
	_, _, _ = f.seedCandidates()
	// Explicitly prove an unregistered UUID is not silently treated as no-patch.
	if _, err := cachePolicyForDir(f.dir); err == nil || !strings.Contains(err.Error(), "not registered") {
		t.Fatalf("unregistered cache not rejected by policy: %v", err)
	}
	if bytes.Contains([]byte(fmt.Sprintf("%v", allFileSHAs(t, f.dir))), []byte("not registered")) {
		t.Fatal("unreachable")
	}
}

func TestStrictSubcachePrepareCacheDispatch(t *testing.T) {
	f := newSynthCache(t)
	pA, pB, pC := f.seedCandidates()
	subcachePatchesByCache[synthMainUUID] = []codePatch{pA, pB, pC}
	defer delete(subcachePatchesByCache, synthMainUUID)
	mainSHA := fileSHA(t, filepath.Join(f.dir, strictMainCacheName))
	if err := prepareCache(f.dir, Options{}, nil); err != nil {
		t.Fatalf("strict prepareCache failed: %v", err)
	}
	if got := readWordsAt(t, f.subPath(0), pA.fileOffset, 1); !slices.Equal(got, pA.words) {
		t.Fatalf("prepareCache did not apply A transactionally")
	}
	if got := readWordsAt(t, f.subPath(0), pB.fileOffset, 2); !slices.Equal(got, pB.words) {
		t.Fatalf("prepareCache did not apply B transactionally")
	}
	if got := readWordsAt(t, f.subPath(1), pC.fileOffset, 1); !slices.Equal(got, pC.words) {
		t.Fatalf("prepareCache did not apply C transactionally")
	}
	if got := fileSHA(t, filepath.Join(f.dir, strictMainCacheName)); got != mainSHA {
		t.Fatalf("prepareCache modified the main cache")
	}
}
