// SPDX-License-Identifier: GPL-3.0-or-later

package main

// Verified No-Patch cache policy (R118-D2-FIX-01).
//
// A Verified No-Patch cache is a third, explicit cache policy class: it is neither an
// unknown cache nor a strict-patch cache with an empty patch list. Its registration binds
// the main UUID, every subcache UUID/name, cache type, platform, subcache count, every
// mapping, every file length and raw SHA-256, and the firmware provenance (IPSW and
// BuildManifest). The policy may inspect and verify, but it never rewrites a byte and
// never enters a code-patch transaction.

import (
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

const (
	verifiedNoPatchPolicyName = "VERIFIED_NO_PATCH"
	verifiedNoPatchDRootUUID  = "62a1b003b9c43550a2ba6f731b533441"
	verifiedNoPatchBuild      = "22G100"
)

type noPatchMapping struct {
	Addr       uint64 `json:"addr"`
	Size       uint64 `json:"size"`
	FileOffset uint64 `json:"file_offset"`
	InitProt   uint32 `json:"init_prot"`
}

type noPatchSubcacheEntry struct {
	UUID          string `json:"uuid"`
	CacheVMOffset uint64 `json:"cache_vm_offset"`
	Suffix        string `json:"suffix"`
}

type noPatchFile struct {
	Name           string           `json:"name"`
	UUID           string           `json:"uuid"`
	Size           int64            `json:"size"`
	SHA256         string           `json:"sha256"`
	RetainedSHA256 string           `json:"retained_sha256,omitempty"`
	Mappings       []noPatchMapping `json:"mappings"`
}

// verifiedNoPatchRegistry is the complete, explicit registration of one cache. All
// provenance fields are part of the registration: a cache with a matching file list but
// another build/product is still rejected.
type verifiedNoPatchRegistry struct {
	MainUUID            string                 `json:"main_uuid"`
	ProductType         string                 `json:"product_type,omitempty"`
	ProductVersion      string                 `json:"product_version,omitempty"`
	Build               string                 `json:"build,omitempty"`
	BoardConfig         string                 `json:"board_config,omitempty"`
	TargetType          string                 `json:"target_type,omitempty"`
	ChipID              uint32                 `json:"chip_id,omitempty"`
	BoardID             uint32                 `json:"board_id,omitempty"`
	Policy              string                 `json:"policy,omitempty"`
	TargetMode          string                 `json:"target_mode,omitempty"`
	IPSWName            string                 `json:"ipsw_name,omitempty"`
	IPSWSize            int64                  `json:"ipsw_size,omitempty"`
	IPSWSHA256          string                 `json:"ipsw_sha256,omitempty"`
	BuildManifestSHA256 string                 `json:"build_manifest_sha256,omitempty"`
	CacheType           uint64                 `json:"cache_type"`
	Platform            uint32                 `json:"platform"`
	SharedRegionStart   uint64                 `json:"shared_region_start"`
	SharedRegionSize    uint64                 `json:"shared_region_size"`
	SubcacheCount       int                    `json:"subcache_count"`
	SubcacheEntries     []noPatchSubcacheEntry `json:"subcache_entries"`
	Files               []noPatchFile          `json:"files"`
}

// verifiedNoPatchCaches is the C-class registry. D27 has no entry here and keeps its
// legacy policy; unknown UUIDs never inherit a no-patch policy.
var verifiedNoPatchCaches = buildVerifiedNoPatchCaches()

type noPatchInstallContext struct {
	ProductType    string
	BoardConfig    string
	TargetType     string
	ProductVersion string
	Build          string
	ChipID         uint32
	BoardID        uint32
	IPSWSize       int64
	FreshExtract   bool
}

func validNoPatchSHA256(s string) bool {
	if len(s) != 64 || s != strings.ToLower(s) {
		return false
	}
	_, err := hex.DecodeString(s)
	return err == nil
}

func noPatchMappingsFromTopology(m []mapping) []noPatchMapping {
	out := make([]noPatchMapping, len(m))
	for i, x := range m {
		out[i] = noPatchMapping{Addr: x.addr, Size: x.size, FileOffset: x.foff, InitProt: x.initp}
	}
	return out
}

func noPatchMappingsMatch(want []noPatchMapping, got []mapping) bool {
	if len(want) != len(got) {
		return false
	}
	for i := range want {
		if want[i].Addr != got[i].addr || want[i].Size != got[i].size ||
			want[i].FileOffset != got[i].foff || want[i].InitProt != got[i].initp {
			return false
		}
	}
	return true
}

func validateVerifiedNoPatchShape(reg *verifiedNoPatchRegistry, id string) error {
	if reg == nil {
		return fmt.Errorf("no-patch registry entry is nil")
	}
	id = canonicalCacheUUID(id)
	if !validCacheUUID(id) || canonicalCacheUUID(reg.MainUUID) != id {
		return fmt.Errorf("main UUID %q does not match registration key %q", reg.MainUUID, id)
	}
	if reg.Policy != verifiedNoPatchPolicyName {
		return fmt.Errorf("policy %q is not %s", reg.Policy, verifiedNoPatchPolicyName)
	}
	if reg.TargetMode != "" && reg.TargetMode != relocatedTargetMode {
		return fmt.Errorf("unsupported target_mode %q", reg.TargetMode)
	}
	if reg.ProductType == "" || reg.ProductVersion == "" || reg.Build == "" ||
		reg.BoardConfig == "" || reg.TargetType == "" || reg.ChipID == 0 || reg.BoardID == 0 {
		return fmt.Errorf("registration lacks product/build provenance")
	}
	if reg.IPSWName == "" || reg.IPSWSize <= 0 || !validNoPatchSHA256(reg.IPSWSHA256) ||
		!validNoPatchSHA256(reg.BuildManifestSHA256) {
		return fmt.Errorf("registration lacks IPSW/BuildManifest identity")
	}
	if reg.CacheType != 2 {
		return fmt.Errorf("cache type %d is not 2", reg.CacheType)
	}
	if reg.Platform == 0 {
		return fmt.Errorf("platform is zero")
	}
	if reg.SubcacheCount <= 0 || len(reg.SubcacheEntries) != reg.SubcacheCount {
		return fmt.Errorf("subcache count %d does not match registered entries %d", reg.SubcacheCount, len(reg.SubcacheEntries))
	}
	if len(reg.Files) != reg.SubcacheCount+1 {
		return fmt.Errorf("file count %d is not main+%d subcaches", len(reg.Files), reg.SubcacheCount)
	}
	main := reg.Files[0]
	if main.Name != strictMainCacheName || canonicalCacheUUID(main.UUID) != id {
		return fmt.Errorf("first file %q/%s is not main cache %s", main.Name, main.UUID, id)
	}
	if main.Size <= 0 || !validNoPatchSHA256(main.SHA256) || len(main.Mappings) == 0 {
		return fmt.Errorf("main cache registration lacks size/hash/mappings")
	}
	seenName := map[string]bool{main.Name: true}
	seenUUID := map[string]bool{id: true}
	for m, x := range main.Mappings {
		if x.Size == 0 {
			return fmt.Errorf("main mapping %d has zero size", m)
		}
	}
	for i, se := range reg.SubcacheEntries {
		u := canonicalCacheUUID(se.UUID)
		if !validCacheUUID(u) || u == strings.Repeat("0", 32) {
			return fmt.Errorf("subcache entry %d has invalid UUID %q", i, se.UUID)
		}
		if seenUUID[u] {
			return fmt.Errorf("subcache entry %d duplicates UUID %s", i, u)
		}
		seenUUID[u] = true
		if !strictSubcacheSuffixRE.MatchString(se.Suffix) {
			return fmt.Errorf("subcache entry %d has invalid suffix %q", i, se.Suffix)
		}
		name := strictMainCacheName + se.Suffix
		if !cacheFileName.MatchString(name) || seenName[name] {
			return fmt.Errorf("subcache entry %d has invalid or duplicate filename %q", i, name)
		}
		seenName[name] = true
		f := reg.Files[i+1]
		if f.Name != name || canonicalCacheUUID(f.UUID) != u {
			return fmt.Errorf("subcache file %d %q/%s does not match main array entry %s/%s", i+1, f.Name, f.UUID, name, u)
		}
		if f.Size <= 0 || !validNoPatchSHA256(f.SHA256) || len(f.Mappings) == 0 {
			return fmt.Errorf("subcache %s registration lacks size/hash/mappings", name)
		}
		for m, x := range f.Mappings {
			if x.Size == 0 {
				return fmt.Errorf("subcache %s mapping %d has zero size", name, m)
			}
		}
	}
	for _, f := range reg.Files {
		if f.RetainedSHA256 != "" && (id != verifiedNoPatchDRootUUID ||
			!validNoPatchSHA256(f.RetainedSHA256) || f.RetainedSHA256 == f.SHA256) {
			return fmt.Errorf("invalid retained cache digest for %s", f.Name)
		}
	}
	if id == verifiedNoPatchDRootUUID {
		p := d93Profile()
		if reg.ProductType != p.ProductType || reg.BoardConfig != p.BoardConfig || reg.TargetType != p.TargetType ||
			reg.ProductVersion != "18.6.2" || reg.Build != verifiedNoPatchBuild ||
			reg.ChipID != p.ChipID || reg.BoardID != p.BoardID {
			return fmt.Errorf("D93 registration product/build does not match the D93 profile")
		}
	}
	return nil
}

func validateVerifiedNoPatchContext(reg *verifiedNoPatchRegistry, ctx noPatchInstallContext) error {
	if reg.ProductType != ctx.ProductType {
		return fmt.Errorf("ProductType %q does not match installed profile %q", reg.ProductType, ctx.ProductType)
	}
	if reg.BoardConfig != ctx.BoardConfig || reg.TargetType != ctx.TargetType {
		return fmt.Errorf("board/target %q/%q does not match profile %q/%q", reg.BoardConfig, reg.TargetType, ctx.BoardConfig, ctx.TargetType)
	}
	if reg.ProductVersion != ctx.ProductVersion || reg.Build != ctx.Build {
		return fmt.Errorf("iOS build %s (%s) does not match selected firmware %s (%s)", reg.ProductVersion, reg.Build, ctx.ProductVersion, ctx.Build)
	}
	if reg.ChipID != ctx.ChipID || reg.BoardID != ctx.BoardID {
		return fmt.Errorf("chip/board ID %#x/%#x does not match profile %#x/%#x", reg.ChipID, reg.BoardID, ctx.ChipID, ctx.BoardID)
	}
	if reg.IPSWSize != ctx.IPSWSize {
		return fmt.Errorf("IPSW size %d does not match selected firmware %d", reg.IPSWSize, ctx.IPSWSize)
	}
	return nil
}

// buildLiveNoPatchManifest reads a cache directory without writing and returns the live
// topology with full per-file SHA-256. The D93 registry is generated from this output.
func buildLiveNoPatchManifest(dir string, fs cacheTxFS) (*verifiedNoPatchRegistry, error) {
	if fs == nil {
		fs = cacheFileSystem
	}
	mainPath := filepath.Join(dir, strictMainCacheName)
	st, err := fs.Stat(mainPath)
	if err != nil {
		return nil, fmt.Errorf("main cache %s: %w", strictMainCacheName, err)
	}
	hdr, err := readStrictHeader(fs, mainPath, st.Size())
	if err != nil {
		return nil, fmt.Errorf("main cache %s: %w", strictMainCacheName, err)
	}
	top, err := parseStrictTopology(dir, hdr.UUID, fs)
	if err != nil {
		return nil, err
	}
	reg := &verifiedNoPatchRegistry{
		MainUUID:          top.MainHeader.UUID,
		CacheType:         top.MainHeader.CacheType,
		Platform:          top.MainHeader.Platform,
		SharedRegionStart: top.MainHeader.SharedRegionStart,
		SharedRegionSize:  top.MainHeader.SharedRegionSize,
		SubcacheCount:     int(top.MainHeader.SubcacheCount),
	}
	for _, e := range top.Entries {
		reg.SubcacheEntries = append(reg.SubcacheEntries, noPatchSubcacheEntry{UUID: e.UUID, CacheVMOffset: e.CacheVMOffset, Suffix: e.Suffix})
	}
	names := append([]string{strictMainCacheName}, make([]string, 0, len(top.Entries))...)
	for _, e := range top.Entries {
		names = append(names, e.Filename)
	}
	for _, name := range names {
		path := filepath.Join(dir, name)
		sum, err := fs.SHA256(path)
		if err != nil {
			return nil, fmt.Errorf("%s SHA-256: %w", name, err)
		}
		uuid := top.MainHeader.UUID
		if name != strictMainCacheName {
			uuid = top.Entries[top.ByName[name]].UUID
		}
		reg.Files = append(reg.Files, noPatchFile{
			Name:     name,
			UUID:     uuid,
			Size:     top.Sizes[name],
			SHA256:   hex.EncodeToString(sum[:]),
			Mappings: noPatchMappingsFromTopology(top.Mappings[name]),
		})
	}
	return reg, nil
}

func listCacheDirFiles(dir string) ([]string, error) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, err
	}
	var names []string
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		if cacheFileName.MatchString(e.Name()) {
			names = append(names, e.Name())
		}
	}
	sort.Strings(names)
	return names, nil
}

// validateVerifiedNoPatchCache is the complete read-only verification: live topology,
// provenance shape, each header field and mapping list, every file length, and full
// per-file SHA-256. It never writes or opens a file writable.
func validateVerifiedNoPatchCache(dir string, reg *verifiedNoPatchRegistry, fs cacheTxFS, factoryOnly bool) (*strictCacheTopology, error) {
	if fs == nil {
		fs = cacheFileSystem
	}
	if err := validateVerifiedNoPatchShape(reg, reg.MainUUID); err != nil {
		return nil, err
	}
	top, err := parseStrictTopology(dir, reg.MainUUID, fs)
	if err != nil {
		return nil, err
	}
	hdr := top.MainHeader
	if hdr.CacheType != reg.CacheType || hdr.Platform != reg.Platform ||
		hdr.SharedRegionStart != reg.SharedRegionStart || hdr.SharedRegionSize != reg.SharedRegionSize ||
		int(hdr.SubcacheCount) != reg.SubcacheCount {
		return nil, fmt.Errorf("main cache header does not match the verified no-patch registration")
	}
	if !noPatchMappingsMatch(reg.Files[0].Mappings, top.MainMappings) {
		return nil, fmt.Errorf("main cache mapping list does not match the verified no-patch registration")
	}
	if len(top.Entries) != len(reg.SubcacheEntries) {
		return nil, fmt.Errorf("subcache array has %d entries, registration has %d", len(top.Entries), len(reg.SubcacheEntries))
	}
	for i, e := range top.Entries {
		w := reg.SubcacheEntries[i]
		if canonicalCacheUUID(e.UUID) != canonicalCacheUUID(w.UUID) || e.CacheVMOffset != w.CacheVMOffset || e.Suffix != w.Suffix {
			return nil, fmt.Errorf("subcache array entry %d does not match the verified no-patch registration", i)
		}
	}
	// The directory must hold exactly the registered cache files: no missing file and no
	// extra same-name-pattern cache file that is not in the manifest.
	liveNames, err := listCacheDirFiles(dir)
	if err != nil {
		return nil, err
	}
	if len(liveNames) != len(reg.Files) {
		return nil, fmt.Errorf("cache directory has %d cache files, registration requires %d", len(liveNames), len(reg.Files))
	}
	for i, name := range liveNames {
		if name != reg.Files[i].Name {
			return nil, fmt.Errorf("cache file list mismatch at %d: found %s, registration expects %s", i, name, reg.Files[i].Name)
		}
	}
	// Match a whole cache generation in one pass. A mixture of individually
	// known subcaches still fails, and fresh extraction can only be factory.
	factory, retained := true, !factoryOnly
	for _, f := range reg.Files {
		path := filepath.Join(dir, f.Name)
		st, err := fs.Stat(path)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", f.Name, err)
		}
		if !st.Mode().IsRegular() {
			return nil, fmt.Errorf("%s is not a regular file", f.Name)
		}
		if st.Size() != f.Size {
			return nil, fmt.Errorf("%s length %d does not match registered %d", f.Name, st.Size(), f.Size)
		}
		maps, ok := top.Mappings[f.Name]
		if !ok {
			return nil, fmt.Errorf("%s is not present in live topology", f.Name)
		}
		if !noPatchMappingsMatch(f.Mappings, maps) {
			return nil, fmt.Errorf("%s mapping list does not match the verified no-patch registration", f.Name)
		}
		sum, err := fs.SHA256(path)
		if err != nil {
			return nil, fmt.Errorf("%s SHA-256: %w", f.Name, err)
		}
		got := hex.EncodeToString(sum[:])
		matchesFactory := got == f.SHA256
		matchesRetained := matchesFactory
		if f.RetainedSHA256 != "" {
			matchesRetained = got == f.RetainedSHA256
		}
		if !matchesFactory && (factoryOnly || !matchesRetained) {
			return nil, fmt.Errorf("%s SHA-256 %s does not match registered %s (cache corruption or modification)", f.Name, got, f.SHA256)
		}
		factory = factory && matchesFactory
		retained = retained && matchesRetained
		if !factory && !retained {
			return nil, fmt.Errorf("%s mixes factory and retained cache generations", f.Name)
		}
	}
	return top, nil
}

func logVerifiedNoPatch(cacheDir string) {
	fmt.Println("D93_CACHE_POLICY=" + verifiedNoPatchPolicyName)
	fmt.Println("CACHE_CODE_PATCHES=DISABLED")
	fmt.Println("CACHE_INTEGRITY=PASS")
	fmt.Println("CACHE_MUTATION=NONE")
	fmt.Fprintf(os.Stderr, "fwprep: %s: verified no-patch cache (%d files) passed; no bytes written\n", cacheDir, verifiedNoPatchDRootFileCount)
}

// verifiedNoPatchDRootFileCount is fixed by the D93 registration (1 main + 66 subcaches).
const verifiedNoPatchDRootFileCount = 67

func cacheManifestCmd(args []string) error {
	if len(args) != 1 {
		usage()
	}
	dir := args[0]
	reg, err := buildLiveNoPatchManifest(dir, cacheFileSystem)
	if err != nil {
		return err
	}
	enc := json.NewEncoder(os.Stdout)
	enc.SetIndent("", "  ")
	return enc.Encode(reg)
}

// verifyNoPatchPolicy is the single entry for the C-class policy. It only reads and
// verifies; on success it logs the required policy/integrity fields, and on failure it
// returns fail-closed before any caller can write.
func verifyNoPatchPolicy(dir string, reg *verifiedNoPatchRegistry, ctx *noPatchInstallContext) error {
	if reg == nil {
		return fmt.Errorf("no-patch policy has no registration")
	}
	if ctx != nil {
		if err := validateVerifiedNoPatchContext(reg, *ctx); err != nil {
			return err
		}
	}
	if _, err := validateVerifiedNoPatchCache(dir, reg, cacheFileSystem, ctx != nil && ctx.FreshExtract); err != nil {
		return err
	}
	logVerifiedNoPatch(dir)
	return nil
}
