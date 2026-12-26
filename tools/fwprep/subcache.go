// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strings"
)

// Strict multi-file dyld shared cache support (R118-C-FIX-02.1).
//
// The legacy D27 path (patchesByCache with plain codePatch values) is deliberately kept
// separate and unchanged. A strict subcache patch carries its complete ownership:
// main cache UUID, target subcache basename and UUID, target VA/file offset, the exact
// mapping it expects, the original instructions and their SHA-256. Nothing is inferred
// from a filename or an address alone.

const (
	strictCacheUUIDOffset         = 0x58
	strictCacheTypeOffset         = 0x68
	strictPlatformOffset          = 0xd8
	strictSharedRegionStartOffset = 0xe0
	strictSharedRegionSizeOffset  = 0xe8
	strictSubcacheArrayOffsetPos  = 0x188
	strictSubcacheArrayCountPos   = 0x18c
	strictHeaderSize              = 0x200
	strictSubcacheEntrySize       = 56
	strictMappingEntrySize        = 32
	strictMainCacheName           = "dyld_shared_cache_arm64e"
	maxStrictMappingCount         = 1 << 20
	maxStrictSubcacheCount        = 1024
	maxStrictMappingTableBytes    = 16 << 20
	maxStrictSubcacheArrayBytes   = 1 << 20
)

var strictSubcacheSuffixRE = regexp.MustCompile(`^\.[0-9]+(\.dyld[a-z]+)?$`)

// subcachePatchesByCache holds strict subcache patch policies keyed by the main cache's
// raw UUID (32 lowercase hex). It is intentionally empty for production: D93 22G100
// (62a1b003b9c43550a2ba6f731b533441) remains unregistered/fail-closed until its candidates
// are independently approved with runtime evidence. Tests install synthetic entries.
var subcachePatchesByCache = map[string][]codePatch{}

// Verified No-Patch caches are registered in verifiedNoPatchCaches (nopatch.go): a
// separate C-class policy with a complete per-file manifest. An unknown UUID is never
// treated as no-patch, and a no-patch cache is never classified as strict.

type cachePolicyKind int

const (
	cachePolicyNone cachePolicyKind = iota
	cachePolicyLegacy
	cachePolicyStrict
	cachePolicyNoPatch
	cachePolicyRelocatedNoCodePatch
)

type cachePolicy struct {
	kind     cachePolicyKind
	mainUUID string
	patches  []codePatch
	noPatch  *verifiedNoPatchRegistry
}

func canonicalCacheUUID(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	s = strings.ReplaceAll(s, "-", "")
	return s
}

func validCacheUUID(s string) bool {
	if len(s) != 32 {
		return false
	}
	_, err := hex.DecodeString(s)
	return err == nil
}

func isStrictCodePatch(p codePatch) bool {
	return p.mainUUID != "" || p.subcache != "" || p.subcacheUUID != "" ||
		p.fileOffset != 0 || p.mapAddr != 0 || p.mapSize != 0 || len(p.rollback) != 0
}

// classifyPatches distinguishes the untouched D27 legacy format from the strict subcache
// format. A mixture is refused rather than guess which ownership rules apply.
func classifyPatches(patches []codePatch) (cachePolicyKind, error) {
	if len(patches) == 0 {
		return cachePolicyLegacy, nil
	}
	strict := 0
	for _, p := range patches {
		if isStrictCodePatch(p) {
			strict++
		}
	}
	switch strict {
	case 0:
		return cachePolicyLegacy, nil
	case len(patches):
		return cachePolicyStrict, nil
	default:
		return cachePolicyNone, fmt.Errorf("cache policy mixes legacy and strict subcache patches")
	}
}

// cachePolicyForDir reads the main cache UUID and selects exactly one registered policy:
// legacy D27 patches, strict subcache patches, an explicit no-patch registration, or a
// fail-closed error for every unknown UUID. A missing main file or non-dyld main file is
// the existing no-op case.
func cachePolicyForDir(dir string) (cachePolicy, error) {
	path := filepath.Join(dir, strictMainCacheName)
	f, err := os.Open(path)
	if os.IsNotExist(err) {
		return cachePolicy{kind: cachePolicyNone}, nil
	}
	if err != nil {
		return cachePolicy{}, err
	}
	header := make([]byte, 0x68)
	_, err = f.ReadAt(header, 0)
	f.Close()
	if err != nil {
		return cachePolicy{kind: cachePolicyNone}, nil // too short to be a cache header: leave non-cache files alone
	}
	if !bytes.HasPrefix(header[:7], []byte("dyld_v1")) {
		return cachePolicy{kind: cachePolicyNone}, nil
	}
	id := hex.EncodeToString(header[strictCacheUUIDOffset : strictCacheUUIDOffset+16])

	if p, ok := patchesByCache[id]; ok {
		kind, err := classifyPatches(p)
		if err != nil {
			return cachePolicy{}, fmt.Errorf("dyld shared cache UUID %s: %w", id, err)
		}
		if kind == cachePolicyLegacy {
			// D27: legacy patches live in the subcaches of the split cache; check each
			// target maps into the cache set (main + subcaches), not the main file alone.
			if err := validatePatchMappingsDir(dir, p); err != nil {
				return cachePolicy{}, fmt.Errorf("dyld shared cache UUID %s: %w", id, err)
			}
			return cachePolicy{kind: cachePolicyLegacy, mainUUID: id, patches: p}, nil
		}
		for _, patch := range p {
			if err := validateStrictPatchShape(patch); err != nil {
				return cachePolicy{}, fmt.Errorf("dyld shared cache UUID %s: %w", id, err)
			}
		}
		return cachePolicy{kind: cachePolicyStrict, mainUUID: id, patches: p}, nil
	}
	if p, ok := subcachePatchesByCache[id]; ok {
		if len(p) == 0 {
			return cachePolicy{}, fmt.Errorf("dyld shared cache UUID %s: strict subcache policy has no patches; register explicit no-patch evidence instead", id)
		}
		for _, patch := range p {
			if err := validateStrictPatchShape(patch); err != nil {
				return cachePolicy{}, fmt.Errorf("dyld shared cache UUID %s: %w", id, err)
			}
		}
		return cachePolicy{kind: cachePolicyStrict, mainUUID: id, patches: p}, nil
	}
	if reg, ok := verifiedNoPatchCaches[id]; ok {
		if err := validateVerifiedNoPatchShape(reg, id); err != nil {
			return cachePolicy{}, fmt.Errorf("dyld shared cache UUID %s: invalid verified no-patch registration: %w", id, err)
		}
		if reg.TargetMode == relocatedTargetMode {
			return cachePolicy{kind: cachePolicyRelocatedNoCodePatch, mainUUID: id, noPatch: reg}, nil
		}
		return cachePolicy{kind: cachePolicyNoPatch, mainUUID: id, noPatch: reg}, nil
	}
	return cachePolicy{}, fmt.Errorf("dyld shared cache UUID %s is not registered: refusing Apple cache code patches (fail-closed)", id)
}

func validateStrictPatchShape(p codePatch) error {
	if p.cpuSubcache != "" {
		return fmt.Errorf("strict subcache patch at %#x must not use cpuSubcache", p.addr)
	}
	if p.mainUUID == "" || p.subcache == "" || p.subcacheUUID == "" || p.mapAddr == 0 || p.mapSize == 0 {
		return fmt.Errorf("strict subcache patch at %#x is missing ownership fields", p.addr)
	}
	if canonicalCacheUUID(p.mainUUID) == "" || !validCacheUUID(canonicalCacheUUID(p.mainUUID)) {
		return fmt.Errorf("strict subcache patch at %#x has invalid main UUID %q", p.addr, p.mainUUID)
	}
	if !validCacheUUID(canonicalCacheUUID(p.subcacheUUID)) {
		return fmt.Errorf("strict subcache patch at %#x has invalid subcache UUID %q", p.addr, p.subcacheUUID)
	}
	if p.subcache != filepath.Base(p.subcache) || p.subcache == strictMainCacheName || !cacheFileName.MatchString(p.subcache) {
		return fmt.Errorf("strict subcache patch at %#x has invalid subcache filename %q", p.addr, p.subcache)
	}
	if len(p.words) == 0 {
		return fmt.Errorf("strict subcache patch at %#x has no replacement instructions", p.addr)
	}
	if len(p.expect) == 0 || len(p.expect) != len(p.words) {
		return fmt.Errorf("strict subcache patch at %#x: expect length %d does not match words length %d", p.addr, len(p.expect), len(p.words))
	}
	if len(p.rollback) != len(p.expect) || !slices.Equal(p.rollback, p.expect) {
		return fmt.Errorf("strict subcache patch at %#x: rollback instructions must equal original expect instructions", p.addr)
	}
	if slices.Equal(p.words, p.expect) {
		return fmt.Errorf("strict subcache patch at %#x does not change the instructions", p.addr)
	}
	if len(p.sum) != 64 {
		return fmt.Errorf("strict subcache patch at %#x has invalid SHA-256 %q", p.addr, p.sum)
	}
	if _, err := hex.DecodeString(p.sum); err != nil {
		return fmt.Errorf("strict subcache patch at %#x has invalid SHA-256 %q", p.addr, p.sum)
	}
	return nil
}

type strictCacheHeader struct {
	UUID              string
	CacheType         uint64
	Platform          uint32
	MappingOffset     uint32
	MappingCount      uint32
	SharedRegionStart uint64
	SharedRegionSize  uint64
	SubcacheOffset    uint32
	SubcacheCount     uint32
}

type strictSubcacheEntry struct {
	UUID          string
	CacheVMOffset uint64
	Suffix        string
	Filename      string
}

type strictCacheTopology struct {
	Dir          string
	MainPath     string
	MainUUID     string
	MainHeader   strictCacheHeader
	MainMappings []mapping
	Entries      []strictSubcacheEntry
	ByName       map[string]int
	Mappings     map[string][]mapping
	Sizes        map[string]int64
}

func readStrictHeader(fs cacheTxFS, path string, size int64) (strictCacheHeader, error) {
	var h strictCacheHeader
	if size < strictHeaderSize {
		return h, fmt.Errorf("cache header too short (%d bytes)", size)
	}
	b, err := fs.ReadAt(path, 0, strictHeaderSize)
	if err != nil {
		return h, fmt.Errorf("read header: %w", err)
	}
	if len(b) != strictHeaderSize {
		return h, fmt.Errorf("short header read (%d bytes)", len(b))
	}
	if !bytes.HasPrefix(b[:7], []byte("dyld_v1")) {
		return h, fmt.Errorf("bad cache magic %q", string(b[:7]))
	}
	uuid := hex.EncodeToString(b[strictCacheUUIDOffset : strictCacheUUIDOffset+16])
	if !validCacheUUID(uuid) || uuid == strings.Repeat("0", 32) {
		return h, fmt.Errorf("invalid cache UUID %q", uuid)
	}
	h.UUID = uuid
	h.MappingOffset = le.Uint32(b[0x10:])
	h.MappingCount = le.Uint32(b[0x14:])
	h.CacheType = le.Uint64(b[strictCacheTypeOffset:])
	h.Platform = le.Uint32(b[strictPlatformOffset:])
	h.SharedRegionStart = le.Uint64(b[strictSharedRegionStartOffset:])
	h.SharedRegionSize = le.Uint64(b[strictSharedRegionSizeOffset:])
	h.SubcacheOffset = le.Uint32(b[strictSubcacheArrayOffsetPos:])
	h.SubcacheCount = le.Uint32(b[strictSubcacheArrayCountPos:])
	if h.MappingCount == 0 {
		return h, fmt.Errorf("cache has no mappings")
	}
	if h.MappingCount > maxStrictMappingCount {
		return h, fmt.Errorf("cache mapping count %d is unreasonable", h.MappingCount)
	}
	tableBytes := uint64(h.MappingCount) * strictMappingEntrySize
	if tableBytes > maxStrictMappingTableBytes {
		return h, fmt.Errorf("cache mapping table is too large (%d bytes)", tableBytes)
	}
	tableOff := uint64(h.MappingOffset)
	if tableOff > uint64(size) || tableBytes > uint64(size)-tableOff {
		return h, fmt.Errorf("mapping table %#x+%d is outside the %d-byte file", tableOff, tableBytes, size)
	}
	if h.SubcacheCount > maxStrictSubcacheCount {
		return h, fmt.Errorf("cache subcache count %d is unreasonable", h.SubcacheCount)
	}
	if h.SubcacheCount > 0 {
		arrayBytes := uint64(h.SubcacheCount) * strictSubcacheEntrySize
		if arrayBytes > maxStrictSubcacheArrayBytes {
			return h, fmt.Errorf("cache subcache array is too large (%d bytes)", arrayBytes)
		}
		arrayOff := uint64(h.SubcacheOffset)
		if arrayOff > uint64(size) || arrayBytes > uint64(size)-arrayOff {
			return h, fmt.Errorf("subcache array %#x+%d is outside the %d-byte file", arrayOff, arrayBytes, size)
		}
	}
	return h, nil
}

func parseStrictMappingsBytes(b []byte) ([]mapping, error) {
	if len(b)%strictMappingEntrySize != 0 {
		return nil, fmt.Errorf("mapping table length %d is not a multiple of %d", len(b), strictMappingEntrySize)
	}
	maps := make([]mapping, 0, len(b)/strictMappingEntrySize)
	for i := 0; i < len(b); i += strictMappingEntrySize {
		p := b[i : i+strictMappingEntrySize]
		m := mapping{
			addr:  le.Uint64(p[0:]),
			size:  le.Uint64(p[8:]),
			foff:  le.Uint64(p[16:]),
			initp: le.Uint32(p[28:]),
		}
		if m.size == 0 {
			return nil, fmt.Errorf("mapping %d has zero size", len(maps))
		}
		if m.addr > math.MaxUint64-m.size {
			return nil, fmt.Errorf("mapping %d VA range overflows", len(maps))
		}
		if m.foff > math.MaxUint64-m.size {
			return nil, fmt.Errorf("mapping %d file range overflows", len(maps))
		}
		maps = append(maps, m)
	}
	byAddr := slices.Clone(maps)
	sort.Slice(byAddr, func(i, j int) bool { return byAddr[i].addr < byAddr[j].addr })
	for i := 1; i < len(byAddr); i++ {
		prev := byAddr[i-1]
		if byAddr[i].addr < prev.addr+prev.size {
			return nil, fmt.Errorf("mapping overlap: [%#x,%#x) and [%#x,%#x)", prev.addr, prev.addr+prev.size, byAddr[i].addr, byAddr[i].addr+byAddr[i].size)
		}
	}
	byFile := slices.Clone(maps)
	sort.Slice(byFile, func(i, j int) bool { return byFile[i].foff < byFile[j].foff })
	for i := 1; i < len(byFile); i++ {
		prev := byFile[i-1]
		if byFile[i].foff < prev.foff+prev.size {
			return nil, fmt.Errorf("file mapping overlap: [%#x,%#x) and [%#x,%#x)", prev.foff, prev.foff+prev.size, byFile[i].foff, byFile[i].foff+byFile[i].size)
		}
	}
	return maps, nil
}

func readStrictMappings(fs cacheTxFS, path string, size int64, h strictCacheHeader) ([]mapping, error) {
	if size < 0 {
		return nil, fmt.Errorf("negative file size")
	}
	tableOff := int64(h.MappingOffset)
	tableBytes := int64(h.MappingCount) * strictMappingEntrySize
	if tableOff < 0 || tableBytes <= 0 || tableOff > size || tableBytes > size-tableOff {
		return nil, fmt.Errorf("mapping table outside file")
	}
	b, err := fs.ReadAt(path, tableOff, int(tableBytes))
	if err != nil {
		return nil, fmt.Errorf("read mapping table: %w", err)
	}
	maps, err := parseStrictMappingsBytes(b)
	if err != nil {
		return nil, err
	}
	for i, m := range maps {
		if m.foff > uint64(size) || m.size > uint64(size)-m.foff {
			return nil, fmt.Errorf("mapping %d [%#x,%#x) file range [%#x,%#x) exceeds file size %d", i, m.addr, m.addr+m.size, m.foff, m.foff+m.size, size)
		}
	}
	return maps, nil
}

// parseStrictTopology reads the main header and full subcache array from disk, then reads
// every listed subcache's own header and mapping table. It verifies UUIDs, cacheVMOffset,
// mapping bounds, executable ownership data and that the mappings across the whole cache
// do not overlap. Nothing is taken from constants: every check uses bytes just read.
func parseStrictTopology(dir, expectedMainUUID string, fs cacheTxFS) (*strictCacheTopology, error) {
	if fs == nil {
		fs = cacheFileSystem
	}
	expectedMainUUID = canonicalCacheUUID(expectedMainUUID)
	if !validCacheUUID(expectedMainUUID) {
		return nil, fmt.Errorf("invalid expected main cache UUID %q", expectedMainUUID)
	}
	top := &strictCacheTopology{
		Dir:      dir,
		MainPath: filepath.Join(dir, strictMainCacheName),
		MainUUID: expectedMainUUID,
		ByName:   map[string]int{},
		Mappings: map[string][]mapping{},
		Sizes:    map[string]int64{},
	}
	st, err := fs.Stat(top.MainPath)
	if err != nil {
		return nil, fmt.Errorf("main cache %s: %w", strictMainCacheName, err)
	}
	if !st.Mode().IsRegular() {
		return nil, fmt.Errorf("main cache %s is not a regular file", strictMainCacheName)
	}
	mainSize := st.Size()
	mainHdr, err := readStrictHeader(fs, top.MainPath, mainSize)
	if err != nil {
		return nil, fmt.Errorf("main cache %s: %w", strictMainCacheName, err)
	}
	if mainHdr.UUID != expectedMainUUID {
		return nil, fmt.Errorf("main cache UUID %s does not match expected %s", mainHdr.UUID, expectedMainUUID)
	}
	if mainHdr.CacheType != 2 {
		return nil, fmt.Errorf("main cache type %d is not a multi-file dyld cache (2)", mainHdr.CacheType)
	}
	if mainHdr.SharedRegionStart == 0 || mainHdr.SharedRegionSize == 0 {
		return nil, fmt.Errorf("main cache has an empty shared region")
	}
	regionEnd := mainHdr.SharedRegionStart + mainHdr.SharedRegionSize
	if regionEnd < mainHdr.SharedRegionStart {
		return nil, fmt.Errorf("main cache shared region overflows")
	}
	top.MainHeader = mainHdr
	mainMaps, err := readStrictMappings(fs, top.MainPath, mainSize, mainHdr)
	if err != nil {
		return nil, fmt.Errorf("main cache mappings: %w", err)
	}
	top.MainMappings = mainMaps
	top.Mappings[strictMainCacheName] = mainMaps
	top.Sizes[strictMainCacheName] = mainSize
	var allRanges []mapping
	for i, m := range mainMaps {
		if m.addr < mainHdr.SharedRegionStart || m.addr+m.size > regionEnd {
			return nil, fmt.Errorf("main mapping %d [%#x,%#x) is outside shared region [%#x,%#x)", i, m.addr, m.addr+m.size, mainHdr.SharedRegionStart, regionEnd)
		}
		allRanges = append(allRanges, m)
	}

	if mainHdr.SubcacheCount == 0 {
		return top, nil
	}
	arrayOff := int64(mainHdr.SubcacheOffset)
	arrayBytes := int64(mainHdr.SubcacheCount) * strictSubcacheEntrySize
	if arrayOff < 0 || arrayBytes <= 0 || arrayOff > mainSize || arrayBytes > mainSize-arrayOff {
		return nil, fmt.Errorf("subcache array outside main cache file")
	}
	arr, err := fs.ReadAt(top.MainPath, arrayOff, int(arrayBytes))
	if err != nil {
		return nil, fmt.Errorf("read subcache array: %w", err)
	}
	for idx := 0; idx < int(mainHdr.SubcacheCount); idx++ {
		raw := arr[idx*strictSubcacheEntrySize : (idx+1)*strictSubcacheEntrySize]
		entryUUID := hex.EncodeToString(raw[0:16])
		if !validCacheUUID(entryUUID) || entryUUID == strings.Repeat("0", 32) {
			return nil, fmt.Errorf("subcache array entry %d has invalid UUID %q", idx, entryUUID)
		}
		vmOff := le.Uint64(raw[16:24])
		suffixField := raw[24:56]
		nul := bytes.IndexByte(suffixField, 0)
		if nul <= 0 {
			return nil, fmt.Errorf("subcache array entry %d has an empty or unterminated suffix", idx)
		}
		suffix := string(suffixField[:nul])
		if !strictSubcacheSuffixRE.MatchString(suffix) {
			return nil, fmt.Errorf("subcache array entry %d has invalid suffix %q", idx, suffix)
		}
		filename := strictMainCacheName + suffix
		if !cacheFileName.MatchString(filename) {
			return nil, fmt.Errorf("subcache array entry %d has invalid filename %q", idx, filename)
		}
		if _, dup := top.ByName[filename]; dup {
			return nil, fmt.Errorf("subcache array entry %d duplicates filename %s", idx, filename)
		}
		for _, existing := range top.Entries {
			if existing.UUID == entryUUID {
				return nil, fmt.Errorf("subcache array entry %d duplicates UUID %s", idx, entryUUID)
			}
		}
		if vmOff > math.MaxUint64-mainHdr.SharedRegionStart {
			return nil, fmt.Errorf("subcache %s cacheVMOffset %#x overflows", filename, vmOff)
		}
		wantFirst := mainHdr.SharedRegionStart + vmOff
		subPath := filepath.Join(dir, filename)
		subSt, err := fs.Stat(subPath)
		if err != nil {
			return nil, fmt.Errorf("subcache %s: %w", filename, err)
		}
		if !subSt.Mode().IsRegular() {
			return nil, fmt.Errorf("subcache %s is not a regular file", filename)
		}
		subSize := subSt.Size()
		subHdr, err := readStrictHeader(fs, subPath, subSize)
		if err != nil {
			return nil, fmt.Errorf("subcache %s header: %w", filename, err)
		}
		if subHdr.UUID != entryUUID {
			return nil, fmt.Errorf("subcache %s header UUID %s does not match main subcache array UUID %s", filename, subHdr.UUID, entryUUID)
		}
		if subHdr.CacheType != 2 {
			return nil, fmt.Errorf("subcache %s cache type %d is not 2", filename, subHdr.CacheType)
		}
		if subHdr.Platform != mainHdr.Platform {
			return nil, fmt.Errorf("subcache %s platform %d does not match main platform %d", filename, subHdr.Platform, mainHdr.Platform)
		}
		maps, err := readStrictMappings(fs, subPath, subSize, subHdr)
		if err != nil {
			return nil, fmt.Errorf("subcache %s mappings: %w", filename, err)
		}
		if len(maps) == 0 {
			return nil, fmt.Errorf("subcache %s has no mappings", filename)
		}
		if maps[0].addr != wantFirst {
			return nil, fmt.Errorf("subcache %s cacheVMOffset %#x expects first mapping %#x, file has %#x", filename, vmOff, wantFirst, maps[0].addr)
		}
		for i, m := range maps {
			if m.addr < mainHdr.SharedRegionStart || m.addr+m.size > regionEnd {
				return nil, fmt.Errorf("subcache %s mapping %d [%#x,%#x) is outside shared region [%#x,%#x)", filename, i, m.addr, m.addr+m.size, mainHdr.SharedRegionStart, regionEnd)
			}
			allRanges = append(allRanges, m)
		}
		top.ByName[filename] = len(top.Entries)
		top.Entries = append(top.Entries, strictSubcacheEntry{UUID: entryUUID, CacheVMOffset: vmOff, Suffix: suffix, Filename: filename})
		top.Mappings[filename] = maps
		top.Sizes[filename] = subSize
	}

	// All mappings in the main file and every subcache must cover disjoint VM ranges.
	sort.Slice(allRanges, func(i, j int) bool { return allRanges[i].addr < allRanges[j].addr })
	for i := 1; i < len(allRanges); i++ {
		prev := allRanges[i-1]
		if allRanges[i].addr < prev.addr+prev.size {
			return nil, fmt.Errorf("cache mapping overlap across files: [%#x,%#x) and [%#x,%#x)", prev.addr, prev.addr+prev.size, allRanges[i].addr, allRanges[i].addr+allRanges[i].size)
		}
	}
	return top, nil
}

func strictWordsFromBytes(b []byte) ([]uint32, error) {
	if len(b)%4 != 0 {
		return nil, fmt.Errorf("instruction bytes length %d is not a multiple of 4", len(b))
	}
	w := make([]uint32, len(b)/4)
	for i := range w {
		w[i] = le.Uint32(b[i*4:])
	}
	return w, nil
}

func strictBytesFromWords(w []uint32) []byte {
	b := make([]byte, len(w)*4)
	for i, v := range w {
		le.PutUint32(b[i*4:], v)
	}
	return b
}

// cacheTxFS is the minimal file interface needed by the strict validator and two-phase
// transaction. The production implementation is osCacheTxFS; tests inject faults by
// wrapping it (mid-commit write failure, read-back mismatch, rollback write failure).
type cacheTxFS interface {
	Stat(path string) (os.FileInfo, error)
	ReadAt(path string, off int64, n int) ([]byte, error)
	WriteAt(path string, off int64, b []byte) error
	SHA256(path string) ([sha256.Size]byte, error)
	Chmod(path string, mode os.FileMode) error
	// Persistent journal primitives (R118-C-FIX-02.2). Callers write a temporary
	// journal, fsync it, atomically rename it, and fsync the containing directory.
	ReadFile(path string) ([]byte, error)
	WriteFile(path string, data []byte, perm os.FileMode) error
	SyncFile(path string) error
	Rename(oldPath, newPath string) error
	SyncDir(dir string) error
	Remove(path string) error
}

type osCacheTxFS struct{}

var cacheFileSystem cacheTxFS = osCacheTxFS{}

func (osCacheTxFS) Stat(path string) (os.FileInfo, error) { return os.Stat(path) }

func (osCacheTxFS) ReadAt(path string, off int64, n int) ([]byte, error) {
	if off < 0 || n < 0 {
		return nil, fmt.Errorf("invalid read range off=%d n=%d", off, n)
	}
	if n == 0 {
		return []byte{}, nil
	}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	buf := make([]byte, n)
	if _, err := io.ReadFull(io.NewSectionReader(f, off, int64(n)), buf); err != nil {
		return nil, err
	}
	return buf, nil
}

func (osCacheTxFS) WriteAt(path string, off int64, b []byte) error {
	if off < 0 {
		return fmt.Errorf("invalid write offset %d", off)
	}
	f, err := os.OpenFile(path, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	n, err := f.WriteAt(b, off)
	if err == nil && n != len(b) {
		err = io.ErrShortWrite
	}
	if err == nil {
		err = f.Sync()
	}
	cerr := f.Close()
	if err != nil {
		return err
	}
	return cerr
}

func (osCacheTxFS) SHA256(path string) ([sha256.Size]byte, error) {
	var out [sha256.Size]byte
	f, err := os.Open(path)
	if err != nil {
		return out, err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return out, err
	}
	copy(out[:], h.Sum(nil))
	return out, nil
}

func (osCacheTxFS) Chmod(path string, mode os.FileMode) error { return os.Chmod(path, mode) }

func (osCacheTxFS) ReadFile(path string) ([]byte, error) { return os.ReadFile(path) }

func (osCacheTxFS) WriteFile(path string, data []byte, perm os.FileMode) error {
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, perm)
	if err != nil {
		return err
	}
	n, err := f.Write(data)
	if err == nil && n != len(data) {
		err = io.ErrShortWrite
	}
	cerr := f.Close()
	if err != nil {
		return err
	}
	return cerr
}

func (osCacheTxFS) SyncFile(path string) error {
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	err = f.Sync()
	cerr := f.Close()
	if err != nil {
		return err
	}
	return cerr
}

func (osCacheTxFS) Rename(oldPath, newPath string) error { return os.Rename(oldPath, newPath) }

func (osCacheTxFS) SyncDir(dir string) error {
	d, err := os.Open(dir)
	if err != nil {
		return err
	}
	err = d.Sync()
	cerr := d.Close()
	if err != nil {
		return err
	}
	return cerr
}

func (osCacheTxFS) Remove(path string) error { return os.Remove(path) }

type strictPatchPlan struct {
	patch         codePatch
	filename      string
	path          string
	offset        uint64
	originalBytes []byte
	newBytes      []byte
	already       bool
}

type strictTxFile struct {
	name         string
	path         string
	originalMode os.FileMode
	changedMode  bool
	originalSHA  [sha256.Size]byte
	patches      []*strictPatchPlan
	started      bool
}

type strictTxRecord struct {
	mainUUID string
	files    []*strictTxFile
}

// planStrictSubcachePatches is phase A: all validation is read-only, against real bytes
// parsed from the main file and every listed subcache. Any mismatch rejects the whole
// transaction and returns before anything can be written.
func planStrictSubcachePatches(dir, mainUUID string, patches []codePatch, fs cacheTxFS) ([]*strictPatchPlan, *strictCacheTopology, error) {
	if fs == nil {
		fs = cacheFileSystem
	}
	mainUUID = canonicalCacheUUID(mainUUID)
	top, err := parseStrictTopology(dir, mainUUID, fs)
	if err != nil {
		return nil, nil, err
	}
	plans := make([]*strictPatchPlan, 0, len(patches))
	type interval struct {
		filename string
		start    uint64
		end      uint64
	}
	var intervals []interval
	for i, p := range patches {
		if err := validateStrictPatchShape(p); err != nil {
			return nil, nil, err
		}
		if canonicalCacheUUID(p.mainUUID) != mainUUID {
			return nil, nil, fmt.Errorf("patch %d at %#x: main UUID %s does not match selected main UUID %s", i, p.addr, p.mainUUID, mainUUID)
		}
		entryIdx, ok := top.ByName[p.subcache]
		if !ok {
			return nil, nil, fmt.Errorf("patch %d at %#x: subcache %s is not listed in the main cache subcache array", i, p.addr, p.subcache)
		}
		entry := top.Entries[entryIdx]
		if canonicalCacheUUID(p.subcacheUUID) != entry.UUID {
			return nil, nil, fmt.Errorf("patch %d at %#x: subcache %s UUID %s does not match main cache subcache array UUID %s", i, p.addr, p.subcache, p.subcacheUUID, entry.UUID)
		}
		maps := top.Mappings[p.subcache]
		wordBytes := uint64(len(p.words)) * 4
		var targetMap *mapping
		for j := range maps {
			m := &maps[j]
			if p.addr >= m.addr && p.addr < m.addr+m.size {
				targetMap = m
				break
			}
		}
		if targetMap == nil {
			return nil, nil, fmt.Errorf("patch %d at %#x: target VA is not in any mapping of %s (wrong mapping)", i, p.addr, p.subcache)
		}
		if p.mapAddr != targetMap.addr || p.mapSize != targetMap.size {
			return nil, nil, fmt.Errorf("patch %d at %#x: declared mapping [%#x,+%#x) does not match parsed mapping [%#x,+%#x) of %s", i, p.addr, p.mapAddr, p.mapSize, targetMap.addr, targetMap.size, p.subcache)
		}
		if targetMap.initp&4 == 0 {
			return nil, nil, fmt.Errorf("patch %d at %#x: mapping [%#x,+%#x) of %s is not executable", i, p.addr, targetMap.addr, targetMap.size, p.subcache)
		}
		if p.addr < targetMap.addr || wordBytes > targetMap.size || p.addr-targetMap.addr > targetMap.size-wordBytes {
			return nil, nil, fmt.Errorf("patch %d at %#x: target range exceeds mapping [%#x,+%#x) of %s", i, p.addr, targetMap.addr, targetMap.size, p.subcache)
		}
		if targetMap.foff > math.MaxUint64-(p.addr-targetMap.addr) {
			return nil, nil, fmt.Errorf("patch %d at %#x: file offset overflows", i, p.addr)
		}
		off := targetMap.foff + (p.addr - targetMap.addr)
		if off != p.fileOffset {
			return nil, nil, fmt.Errorf("patch %d at %#x: declared file offset %#x does not match mapping conversion %#x", i, p.addr, p.fileOffset, off)
		}
		fileSize := uint64(top.Sizes[p.subcache])
		if off > fileSize || wordBytes > fileSize-off {
			return nil, nil, fmt.Errorf("patch %d at %#x: target range [%#x,+%d) exceeds %s size %d", i, p.addr, off, wordBytes, p.subcache, fileSize)
		}
		if off > math.MaxInt64 || wordBytes > math.MaxInt64 {
			return nil, nil, fmt.Errorf("patch %d at %#x: target range cannot be addressed", i, p.addr)
		}
		intervals = append(intervals, interval{filename: p.subcache, start: off, end: off + wordBytes})

		path := filepath.Join(dir, p.subcache)
		raw, err := fs.ReadAt(path, int64(off), int(wordBytes))
		if err != nil {
			return nil, nil, fmt.Errorf("patch %d at %#x: read %s at %#x: %w", i, p.addr, p.subcache, off, err)
		}
		current, err := strictWordsFromBytes(raw)
		if err != nil {
			return nil, nil, fmt.Errorf("patch %d at %#x: %w", i, p.addr, err)
		}
		already := slices.Equal(current, p.words)
		if !already {
			if !slices.Equal(current, p.expect) {
				for j, want := range p.expect {
					if current[j] != want {
						return nil, nil, fmt.Errorf("patch %d at %#x: expect failed at word %d: found %#x, want %#x", i, p.addr, j, current[j], want)
					}
				}
				return nil, nil, fmt.Errorf("patch %d at %#x: expect failed", i, p.addr)
			}
			sum := sha256.Sum256(raw)
			gotSum := hex.EncodeToString(sum[:])
			if !strings.EqualFold(gotSum, p.sum) {
				return nil, nil, fmt.Errorf("patch %d at %#x: SHA-256 %s does not match expected %s", i, p.addr, gotSum, p.sum)
			}
		}
		plans = append(plans, &strictPatchPlan{
			patch:         p,
			filename:      p.subcache,
			path:          path,
			offset:        off,
			originalBytes: strictBytesFromWords(p.expect),
			newBytes:      strictBytesFromWords(p.words),
			already:       already,
		})
	}
	sort.Slice(intervals, func(i, j int) bool {
		if intervals[i].filename != intervals[j].filename {
			return intervals[i].filename < intervals[j].filename
		}
		return intervals[i].start < intervals[j].start
	})
	for i := 1; i < len(intervals); i++ {
		prev := intervals[i-1]
		cur := intervals[i]
		if prev.filename == cur.filename && cur.start < prev.end {
			return nil, nil, fmt.Errorf("overlapping patch targets in %s: [%#x,%#x) and [%#x,%#x)", cur.filename, prev.start, prev.end, cur.start, cur.end)
		}
	}
	return plans, top, nil
}

func verifyStrictTxRecord(record *strictTxRecord, fs cacheTxFS) error {
	for _, f := range record.files {
		got, err := fs.SHA256(f.path)
		if err != nil {
			return fmt.Errorf("transaction record verify %s SHA-256: %w", f.name, err)
		}
		if got != f.originalSHA {
			return fmt.Errorf("transaction record verify %s: file SHA-256 changed before commit", f.name)
		}
		for _, p := range f.patches {
			raw, err := fs.ReadAt(f.path, int64(p.offset), len(p.originalBytes))
			if err != nil {
				return fmt.Errorf("transaction record verify %s at %#x: %w", f.name, p.offset, err)
			}
			if !bytes.Equal(raw, p.originalBytes) {
				return fmt.Errorf("transaction record verify %s at %#x: original instructions changed before commit", f.name, p.offset)
			}
		}
	}
	return nil
}

// applyStrictSubcacheTransaction is the persistent two-phase strict patch transaction.
// Phase A validates topology, ownership, mappings, expect and sum for every patch without
// writing anything. Phase B persists a checksummed journal (PREPARED), persists APPLYING,
// writes grouped by file with fsync and read-back/SHA-256 verification, persists COMMITTED
// and only then removes the journal. Any failure after APPLYING enters rollback using the
// journal, restores every modified file, verifies full-file SHA-256 and records
// ROLLED_BACK or RECOVERY_REQUIRED. Already-applied patches are an idempotent no-op.
func applyStrictSubcacheTransaction(dir, mainUUID string, patches []codePatch, fs cacheTxFS) error {
	if fs == nil {
		fs = cacheFileSystem
	}
	unlock, err := tryLockStrictDir(dir)
	if err != nil {
		return err
	}
	defer unlock()
	unlockOS, err := lockStrictDirOS(dir)
	if err != nil {
		return err
	}
	defer unlockOS()
	journalPath := filepath.Join(dir, strictJournalFileName)
	if _, err := fs.Stat(journalPath); err == nil {
		return fmt.Errorf("unfinished strict transaction journal exists in %s: run recovery before applying patches", dir)
	} else if !os.IsNotExist(err) {
		return fmt.Errorf("stat transaction journal: %w", err)
	}
	plans, top, err := planStrictSubcachePatches(dir, mainUUID, patches, fs)
	if err != nil {
		return err
	}
	anyAlready, anyPending := false, false
	for _, p := range plans {
		if p.already {
			anyAlready = true
		} else {
			anyPending = true
		}
	}
	if anyAlready && anyPending {
		return fmt.Errorf("unknown mixed patch state without a transaction journal (some patches already applied, others not): refusing to continue (fail-closed)")
	}
	if !anyPending {
		return nil // all patches already made: idempotent no-op
	}
	journal, record, err := buildStrictJournal(dir, canonicalCacheUUID(mainUUID), plans, top, fs)
	if err != nil {
		return err
	}
	if err := verifyStrictTxRecord(record, fs); err != nil {
		return err
	}
	if err := persistStrictJournal(dir, journal, fs); err != nil {
		return fmt.Errorf("persist PREPARED transaction journal: %w", err)
	}
	// PREPARED is durable and verified; only now may file modes or contents change.
	if err := makeStrictJournalWritable(dir, journal, fs); err != nil {
		if cleanupErr := abortPreparedStrictJournal(dir, journal, fs); cleanupErr != nil {
			return fmt.Errorf("make cache files writable: %v; %w", err, cleanupErr)
		}
		return fmt.Errorf("make cache files writable: %w", err)
	}
	journal.Phase = strictPhaseApplying
	if err := persistStrictJournal(dir, journal, fs); err != nil {
		if problems := restoreStrictJournalModes(dir, journal, fs); len(problems) > 0 {
			return fmt.Errorf("persist APPLYING transaction journal: %v; CRITICAL: restoring file modes after aborted journal transition failed: %s", err, strings.Join(problems, "; "))
		}
		return fmt.Errorf("persist APPLYING transaction journal: %w; journal left for recovery", err)
	}
	if err := commitStrictJournal(dir, journal, fs); err != nil {
		return handleStrictCommitFailure(dir, journal, fs, err)
	}
	journal.Phase = strictPhaseCommitted
	if err := persistStrictJournal(dir, journal, fs); err != nil {
		return handleStrictCommitFailure(dir, journal, fs, fmt.Errorf("persist COMMITTED transaction journal: %w", err))
	}
	// COMMITTED is durable and verified; verify all target states again before deleting the
	// journal, then restore modes, then atomically remove the journal and fsync the dir.
	if err := verifyStrictJournalTerminalState(dir, journal, true, fs); err != nil {
		return markStrictRecoveryRequired(dir, journal, fs, fmt.Errorf("verify COMMITTED state: %w", err))
	}
	if problems := restoreStrictJournalModes(dir, journal, fs); len(problems) > 0 {
		return fmt.Errorf("CRITICAL: patches committed and COMMITTED journal persisted, but restoring file modes failed: %s", strings.Join(problems, "; "))
	}
	if err := cleanupStrictJournal(dir, journal.TransactionID, fs); err != nil {
		return fmt.Errorf("patches committed but clearing transaction journal failed: %w", err)
	}
	return nil
}
