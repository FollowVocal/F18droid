// SPDX-License-Identifier: GPL-3.0-or-later

package main

// Relocated No-Code-Patch cache policy (R118-D2-FIX-08.10 candidate design).
//
// D93's guest dyld cannot execute raw factory cache bytes because ikernel maps shared
// cache files without slide-v5 relocation, TLS (mrs tpidrro -> mov x18) or generic PAC
// instruction rewriting. This policy performs exactly ONE generic relocation pass via
// prepareCacheFile(..., opts, false) — patch=false means zero D27 Apple codePatches —
// into a sibling staging directory, verifies all 67 target digests, and atomically
// swaps the directory into place. It never relocates an already-relocated directory,
// never guesses a half-converted directory, and rejects mixed/corrupt/foreign inputs.

import (
	"fmt"
	"io"
	"os"
	"path/filepath"
)

const relocatedTargetMode = "RELOCATED_NO_CODE_PATCH"
const relocatedPolicyLogName = "RELOCATED_NO_CODE_PATCH"
const relocatedJournalName = ".dyld-reloc-journal"

// relocatedTargetOptions is the exact generic compatibility option set proven to
// produce the registered RetainedSHA256 digests for this D93 profile (NoPauth=true:
// DEV-B lacks ARMv8.3 PAuth; Ldar=false, NoLse2=false, SoftPacga=false). It is pinned
// rather than derived from the Mac's HostOptions() so offline staging matches the
// phone's target bytes deterministically; output hashes are still verified 67/67.
var relocatedTargetOptions = Options{NoPauth: true}

type relocatedCacheState int

const (
	relocatedStateInvalid relocatedCacheState = iota
	relocatedStateFactory
	relocatedStateTarget
)

// relocatedTargetFileSHA256 returns the expected post-generic-relocation SHA-256:
// RetainedSHA256 where the file changes under the target options, SHA256 otherwise.
func relocatedTargetFileSHA256(f noPatchFile) string {
	if f.RetainedSHA256 != "" {
		return f.RetainedSHA256
	}
	return f.SHA256
}

// relocatedJournalPath returns the sibling crash-marker path for a cache directory.
func relocatedJournalPath(dir string) string {
	return filepath.Join(filepath.Dir(dir), relocatedJournalName)
}

// classifyRelocatedNoCodePatch performs read-only topology, mapping, UUID, size and
// per-file SHA-256 classification. Only uniform factory (67/67) or uniform target
// (67/67) states are accepted; every partial, mixed, corrupt or unknown state fails.
func classifyRelocatedNoCodePatch(dir string, reg *verifiedNoPatchRegistry, fs cacheTxFS) (relocatedCacheState, error) {
	if fs == nil {
		fs = cacheFileSystem
	}
	// Reuse the exact topology/header/mapping/file-list validation of the read-only
	// manifest verifier by inspecting hashes without passing its per-generation gate:
	// we run its structural half via validateVerifiedNoPatchShape + parseStrictTopology.
	if err := validateVerifiedNoPatchShape(reg, reg.MainUUID); err != nil {
		return relocatedStateInvalid, err
	}
	top, err := parseStrictTopology(dir, reg.MainUUID, fs)
	if err != nil {
		return relocatedStateInvalid, fmt.Errorf("cache topology rejected: %w", err)
	}
	hdr := top.MainHeader
	if hdr.CacheType != reg.CacheType || hdr.Platform != reg.Platform ||
		hdr.SharedRegionStart != reg.SharedRegionStart || hdr.SharedRegionSize != reg.SharedRegionSize ||
		int(hdr.SubcacheCount) != reg.SubcacheCount {
		return relocatedStateInvalid, fmt.Errorf("main cache header does not match registration")
	}
	if !noPatchMappingsMatch(reg.Files[0].Mappings, top.MainMappings) {
		return relocatedStateInvalid, fmt.Errorf("main cache mapping list does not match registration")
	}
	if len(top.Entries) != len(reg.SubcacheEntries) {
		return relocatedStateInvalid, fmt.Errorf("subcache array count mismatch")
	}
	for i, e := range top.Entries {
		w := reg.SubcacheEntries[i]
		if canonicalCacheUUID(e.UUID) != canonicalCacheUUID(w.UUID) || e.CacheVMOffset != w.CacheVMOffset || e.Suffix != w.Suffix {
			return relocatedStateInvalid, fmt.Errorf("subcache array entry %d does not match registration", i)
		}
	}
	liveNames, err := listCacheDirFiles(dir)
	if err != nil {
		return relocatedStateInvalid, err
	}
	if len(liveNames) != len(reg.Files) {
		return relocatedStateInvalid, fmt.Errorf("cache directory has %d cache files, registration requires %d", len(liveNames), len(reg.Files))
	}
	for i, name := range liveNames {
		if name != reg.Files[i].Name {
			return relocatedStateInvalid, fmt.Errorf("cache file list mismatch at %d: found %s, want %s", i, name, reg.Files[i].Name)
		}
	}

	allFactory, allTarget := true, true
	mismatches := make([]string, 0, 4)
	for _, f := range reg.Files {
		path := filepath.Join(dir, f.Name)
		st, err := fs.Stat(path)
		if err != nil {
			return relocatedStateInvalid, fmt.Errorf("%s: %w", f.Name, err)
		}
		if !st.Mode().IsRegular() || st.Size() != f.Size {
			return relocatedStateInvalid, fmt.Errorf("%s size/type mismatch", f.Name)
		}
		if !noPatchMappingsMatch(f.Mappings, top.Mappings[f.Name]) {
			return relocatedStateInvalid, fmt.Errorf("%s mapping list mismatch", f.Name)
		}
		sum, err := fs.SHA256(path)
		if err != nil {
			return relocatedStateInvalid, fmt.Errorf("%s SHA-256: %w", f.Name, err)
		}
		got := fmt.Sprintf("%x", sum[:])
		mf := got == f.SHA256
		mt := got == relocatedTargetFileSHA256(f)
		allFactory = allFactory && mf
		allTarget = allTarget && mt
		if !mf && !mt && len(mismatches) < 4 {
			mismatches = append(mismatches, f.Name)
		}
	}
	if allFactory {
		return relocatedStateFactory, nil
	}
	if allTarget {
		return relocatedStateTarget, nil
	}
	return relocatedStateInvalid, fmt.Errorf("cache directory is in a mixed, partially relocated or corrupted state (sample mismatched files: %v); refusing relocation (fail-closed)", mismatches)
}

// verifyRelocatedNoCodePatchOnly verifies read-only that dir is already in the target
// generic-relocated state (67/67 target digests) and performs zero writes.
func verifyRelocatedNoCodePatchOnly(dir string, reg *verifiedNoPatchRegistry) error {
	state, err := classifyRelocatedNoCodePatch(dir, reg, cacheFileSystem)
	if err != nil {
		return err
	}
	if state != relocatedStateTarget {
		return fmt.Errorf("cache is not in the generic-relocated target state (state=%v); refusing boot/verify", state)
	}
	fmt.Printf("D93_CACHE_POLICY=%s\nCACHE_CODE_PATCHES=DISABLED\nCACHE_RELOCATED_VERIFIED=PASS\nCACHE_MUTATION=NONE\n", relocatedPolicyLogName)
	return nil
}

func copyRegularFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	st, err := in.Stat()
	if err != nil {
		return err
	}
	out, err := os.OpenFile(dst, os.O_CREATE|os.O_TRUNC|os.O_RDWR, st.Mode().Perm())
	if err != nil {
		return err
	}
	_, cpErr := io.Copy(out, in)
	syncErr := out.Sync()
	closeErr := out.Close()
	if cpErr != nil {
		return cpErr
	}
	if syncErr != nil {
		return syncErr
	}
	return closeErr
}

// prepareRelocatedNoCodePatch converts a uniform factory cache exactly once via a
// sibling staging directory and atomic rename swap, or read-only verifies a cache
// that is already in the target state. Mixed/corrupt/foreign states and leftover
// crash journals are rejected fail-closed before any byte in dir is modified.
func prepareRelocatedNoCodePatch(dir string, reg *verifiedNoPatchRegistry, progress func(done, total int)) error {
	if reg == nil {
		return fmt.Errorf("relocated no-code-patch policy has no registration")
	}
	// 1. Crash-journal guard: a journal from an interrupted swap must be resolved
	// explicitly by an operator; never auto-continue or overwrite automatically.
	journal := relocatedJournalPath(dir)
	if _, err := os.Stat(journal); err == nil {
		return fmt.Errorf("found interrupted relocation journal %s: refusing automatic resume/overwrite; inspect backup directory and restore explicitly", journal)
	} else if !os.IsNotExist(err) {
		return err
	}

	// 2. Input state recognition (read-only on dir).
	state, err := classifyRelocatedNoCodePatch(dir, reg, cacheFileSystem)
	if err != nil {
		return err
	}
	if state == relocatedStateTarget {
		// Already relocated: idempotent read-only verification, never re-run slide.
		return verifyRelocatedNoCodePatchOnly(dir, reg)
	}

	// 3. State == factory: build a completely independent staged copy and run the
	// production generic rewrite with patch=false on each staged file.
	parent := filepath.Dir(dir)
	staging, err := os.MkdirTemp(parent, ".dyld-reloc-staging-")
	if err != nil {
		return fmt.Errorf("create cache staging directory: %w", err)
	}
	defer os.RemoveAll(staging) // no-op after successful rename

	for _, f := range reg.Files {
		if err := copyRegularFile(filepath.Join(dir, f.Name), filepath.Join(staging, f.Name)); err != nil {
			return fmt.Errorf("stage %s: %w", f.Name, err)
		}
	}
	// Prove the staged inputs are 67/67 factory before touching any byte.
	if st, err := classifyRelocatedNoCodePatch(staging, reg, cacheFileSystem); err != nil || st != relocatedStateFactory {
		return fmt.Errorf("staged input failed factory pre-check: %v", err)
	}

	total := len(reg.Files)
	for i, f := range reg.Files {
		path := filepath.Join(staging, f.Name)
		// Production generic compatibility rewrite only: slide-v5, tpidrro, code; NO codePatches.
		if err := prepareCacheFile(path, relocatedTargetOptions, false); err != nil {
			return fmt.Errorf("generic relocation of staged %s: %w", f.Name, err)
		}
		if progress != nil {
			progress(i+1, total)
		}
	}

	// 4. Verify staged outputs 67/67 against target digests before committing.
	if st, err := classifyRelocatedNoCodePatch(staging, reg, cacheFileSystem); err != nil || st != relocatedStateTarget {
		return fmt.Errorf("staged relocation output failed 67/67 target digest verification: %v", err)
	}

	// 5. Atomic commit with crash journal for fail-closed operator recovery.
	backup := filepath.Join(parent, "."+filepath.Base(dir)+".pre-reloc-backup")
	if _, err := os.Stat(backup); err == nil {
		return fmt.Errorf("stale backup path %s already exists; refusing commit", backup)
	}
	journalData := []byte(fmt.Sprintf("dir=%s\nbackup=%s\nstaging=%s\n", dir, backup, staging))
	if err := os.WriteFile(journal, journalData, 0o600); err != nil {
		return err
	}
	commit := false
	defer func() {
		if !commit {
			// Only reached if a subsequent error return occurs after this block starts.
			_ = os.Remove(journal)
		}
	}()
	if err := os.Rename(dir, backup); err != nil {
		os.Remove(journal)
		return fmt.Errorf("rename original cache to backup: %w", err)
	}
	if err := os.Rename(staging, dir); err != nil {
		// Roll back original immediately.
		rbErr := os.Rename(backup, dir)
		os.Remove(journal)
		if rbErr != nil {
			return fmt.Errorf("commit failed (%v) AND rollback failed (%v); manual restore from %s required", err, rbErr, backup)
		}
		return fmt.Errorf("commit rename failed (original cache restored): %w", err)
	}
	commit = true
	os.Remove(journal)
	// Remove the brief swap backup (full root backup before production apply is a
	// separate mandatory operator step in the DEV-B plan).
	os.RemoveAll(backup)

	fmt.Printf("D93_CACHE_POLICY=%s\nCACHE_CODE_PATCHES=DISABLED\nCACHE_GENERIC_RELOCATION=EXECUTED_ONCE\nCACHE_RELOCATED_VERIFIED=PASS\n", relocatedPolicyLogName)
	fmt.Fprintf(os.Stderr, "fwprep: %s: converted 67 factory cache files once (slide+TLS+generic code, patch=false) and verified target digests\n", dir)
	return nil
}
