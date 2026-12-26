// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"syscall"
	"testing"
)

// R118-C-FIX-02.2 crash-injection tests. All cache files are synthetic and live in
// t.TempDir(); no real D93 cache is ever opened or modified.

type simulatedCrash struct{ where string }

// crashFS is an independent fault-injection filesystem around the real osCacheTxFS.
// Panics model abrupt process exit: no deferred cleanup or rollback code runs, leaving
// the journal and cache files exactly as durable/visible at the crash point. Ordinary
// errors model disk-full, fsync/rename/permission failures.
type crashFS struct {
	osCacheTxFS

	mu            sync.Mutex
	writeCalls    int
	cacheSync     int
	tempSync      int
	dirSync       int
	renameCalls   int
	writeFiles    int
	chmodCalls    int
	removeCalls   int
	failedTarget  bool
	blockedClosed bool

	// Crash (panic) injection points.
	crashAfterWriteCall        int
	crashAfterCacheSyncCall    int
	crashAfterDirSyncCall      int
	crashAfterJournalPhaseSync strictJournalPhase
	crashBeforeRemoveJournal   bool

	// Ordinary error injection points.
	failWriteCall            int // return ENOSPC before this cache WriteAt call
	failWriteFileCall        int // return ENOSPC before this WriteFile call
	failRenameCall           int // return EIO before this Rename call
	failTempSyncCall         int // return EIO on this journal temp SyncFile call
	failCacheSyncCall        int // return EIO after this cache SyncFile call
	failDirSyncCall          int // return EIO after this SyncDir call
	failChmodCall            int // return EPERM before this Chmod call
	failTargetSHAPathSuffix  string
	failTargetSHAAfterWrites int

	// Blocking hook for the concurrency test.
	blockWriteCall int
	writeBlocked   chan struct{}
	writeResume    chan struct{}
}

func (f *crashFS) WriteAt(path string, off int64, b []byte) error {
	f.mu.Lock()
	f.writeCalls++
	call := f.writeCalls
	fail := f.failWriteCall > 0 && call == f.failWriteCall
	crash := f.crashAfterWriteCall > 0 && call == f.crashAfterWriteCall
	block := f.blockWriteCall > 0 && call == f.blockWriteCall && !f.blockedClosed
	var blocked, resume chan struct{}
	if block {
		f.blockedClosed = true
		blocked, resume = f.writeBlocked, f.writeResume
	}
	f.mu.Unlock()
	if block {
		close(blocked)
		<-resume
	}
	if fail {
		return &os.PathError{Op: "write", Path: path, Err: syscall.ENOSPC}
	}
	err := f.osCacheTxFS.WriteAt(path, off, b)
	if err == nil && crash {
		panic(simulatedCrash{where: fmt.Sprintf("after cache WriteAt call %d (%s @ %#x)", call, filepath.Base(path), off)})
	}
	return err
}

func (f *crashFS) SyncFile(path string) error {
	base := filepath.Base(path)
	isCache := strings.HasPrefix(base, strictMainCacheName)
	f.mu.Lock()
	var call int
	var fail, crash bool
	if isCache {
		f.cacheSync++
		call = f.cacheSync
		fail = f.failCacheSyncCall > 0 && call == f.failCacheSyncCall
		crash = f.crashAfterCacheSyncCall > 0 && call == f.crashAfterCacheSyncCall
	} else {
		f.tempSync++
		call = f.tempSync
		fail = f.failTempSyncCall > 0 && call == f.failTempSyncCall
	}
	f.mu.Unlock()
	err := f.osCacheTxFS.SyncFile(path)
	if err != nil {
		return err
	}
	if fail {
		return &os.PathError{Op: "fsync", Path: path, Err: syscall.EIO}
	}
	if crash {
		panic(simulatedCrash{where: fmt.Sprintf("after cache SyncFile call %d (%s)", call, base)})
	}
	return nil
}

func (f *crashFS) SyncDir(dir string) error {
	f.mu.Lock()
	f.dirSync++
	call := f.dirSync
	fail := f.failDirSyncCall > 0 && call == f.failDirSyncCall
	crashCall := f.crashAfterDirSyncCall > 0 && call == f.crashAfterDirSyncCall
	phaseCrash := f.crashAfterJournalPhaseSync
	f.mu.Unlock()
	if err := f.osCacheTxFS.SyncDir(dir); err != nil {
		return err
	}
	if fail {
		return &os.PathError{Op: "fsync-dir", Path: dir, Err: syscall.EIO}
	}
	if phaseCrash != "" {
		if raw, err := f.osCacheTxFS.ReadFile(filepath.Join(dir, strictJournalFileName)); err == nil {
			if j, err := parseStrictJournal(raw); err == nil && j.Phase == phaseCrash {
				panic(simulatedCrash{where: fmt.Sprintf("after %s journal directory fsync", phaseCrash)})
			}
		}
	}
	if crashCall {
		panic(simulatedCrash{where: fmt.Sprintf("after SyncDir call %d (%s)", call, dir)})
	}
	return nil
}

func (f *crashFS) Rename(oldPath, newPath string) error {
	f.mu.Lock()
	f.renameCalls++
	call := f.renameCalls
	fail := f.failRenameCall > 0 && call == f.failRenameCall
	f.mu.Unlock()
	if fail {
		return &os.PathError{Op: "rename", Path: newPath, Err: syscall.EIO}
	}
	return f.osCacheTxFS.Rename(oldPath, newPath)
}

func (f *crashFS) WriteFile(path string, data []byte, perm os.FileMode) error {
	f.mu.Lock()
	f.writeFiles++
	call := f.writeFiles
	fail := f.failWriteFileCall > 0 && call == f.failWriteFileCall
	f.mu.Unlock()
	if fail {
		return &os.PathError{Op: "write", Path: path, Err: syscall.ENOSPC}
	}
	return f.osCacheTxFS.WriteFile(path, data, perm)
}

func (f *crashFS) Chmod(path string, mode os.FileMode) error {
	f.mu.Lock()
	f.chmodCalls++
	call := f.chmodCalls
	fail := f.failChmodCall > 0 && call == f.failChmodCall
	f.mu.Unlock()
	if fail {
		return &os.PathError{Op: "chmod", Path: path, Err: syscall.EPERM}
	}
	return f.osCacheTxFS.Chmod(path, mode)
}

func (f *crashFS) Remove(path string) error {
	f.mu.Lock()
	f.removeCalls++
	crash := f.crashBeforeRemoveJournal && filepath.Base(path) == strictJournalFileName
	f.mu.Unlock()
	if crash {
		panic(simulatedCrash{where: "before removing COMMITTED transaction journal"})
	}
	return f.osCacheTxFS.Remove(path)
}

func (f *crashFS) SHA256(path string) ([sha256.Size]byte, error) {
	f.mu.Lock()
	fail := f.failTargetSHAPathSuffix != "" && strings.HasSuffix(path, f.failTargetSHAPathSuffix) &&
		f.writeCalls >= f.failTargetSHAAfterWrites && !f.failedTarget
	if fail {
		f.failedTarget = true
	}
	f.mu.Unlock()
	if fail {
		return [sha256.Size]byte{}, &os.PathError{Op: "sha256", Path: path, Err: syscall.EIO}
	}
	return f.osCacheTxFS.SHA256(path)
}

func expectCrash(t *testing.T, fn func() error) {
	t.Helper()
	defer func() {
		r := recover()
		if r == nil {
			t.Fatalf("expected simulated process crash, but call returned normally")
		}
		if _, ok := r.(simulatedCrash); !ok {
			panic(r)
		}
	}()
	_ = fn()
}

func cacheFileSHAs(t *testing.T, dir string) map[string][sha256.Size]byte {
	t.Helper()
	all := allFileSHAs(t, dir)
	out := map[string][sha256.Size]byte{}
	for name, sum := range all {
		if strings.HasPrefix(name, strictMainCacheName) {
			out[name] = sum
		}
	}
	return out
}

func assertNoJournal(t *testing.T, dir string) {
	t.Helper()
	path := filepath.Join(dir, strictJournalFileName)
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatalf("transaction journal should not exist: err=%v", err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), strictJournalTempPrefix) {
			t.Fatalf("stale temporary journal %s remains", e.Name())
		}
	}
}

func assertJournalPhase(t *testing.T, dir string, want strictJournalPhase) *strictJournal {
	t.Helper()
	raw, err := os.ReadFile(filepath.Join(dir, strictJournalFileName))
	if err != nil {
		t.Fatalf("read journal: %v", err)
	}
	j, err := parseStrictJournal(raw)
	if err != nil {
		t.Fatalf("parse journal: %v", err)
	}
	if j.Phase != want {
		t.Fatalf("journal phase %s, want %s", j.Phase, want)
	}
	return j
}

func allWords(t *testing.T, f *synthCache, p codePatch) []uint32 {
	t.Helper()
	sub := 0
	if strings.HasSuffix(p.subcache, ".21") {
		sub = 1
	}
	return readWordsAt(t, f.subPath(sub), p.fileOffset, len(p.words))
}

func assertPatchWords(t *testing.T, f *synthCache, p codePatch, want []uint32) {
	t.Helper()
	got := allWords(t, f, p)
	if !slices.Equal(got, want) {
		t.Fatalf("%s @ %#x words %#x, want %#x", p.subcache, p.fileOffset, got, want)
	}
}

func TestStrictRecoveryCrashPoints(t *testing.T) {
	t.Run("1 PREPARED persisted crash clears journal without cache writes", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{crashAfterDirSyncCall: 1}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhasePrepared)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if fs.writeCalls != 0 {
			t.Fatalf("PREPARED crash performed %d cache writes", fs.writeCalls)
		}
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("2 APPLYING journal persisted crash verifies originals and clears", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{crashAfterDirSyncCall: 2}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseApplying)
		if fs.writeCalls != 0 {
			t.Fatalf("APPLYING crash performed %d cache writes", fs.writeCalls)
		}
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("3 crash after first subcache write restores partial file checkpoint", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{crashAfterWriteCall: 1}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseApplying)
		assertPatchWords(t, f, pA, pA.words) // first patch written
		assertPatchWords(t, f, pB, pB.expect)
		assertPatchWords(t, f, pC, pC.expect)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("4a crash after first subcache file complete and synced", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{crashAfterCacheSyncCall: 1}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseApplying)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		assertPatchWords(t, f, pC, pC.expect) // second file untouched
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("4b crash after second subcache write restores all files", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{crashAfterWriteCall: 3}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseApplying)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		assertPatchWords(t, f, pC, pC.words)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("5 crash after file fsync before read-back", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{crashAfterCacheSyncCall: 1}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseApplying)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("6 read-back failure rolls back all files and clears journal", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &faultTxFS{corruptAfterWriteCall: 3}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "read back") || !strings.Contains(err.Error(), "rollback restored all modified files and SHA-256 verified") {
			t.Fatalf("read-back failure not rolled back cleanly: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("7 COMMITTED journal crash before cleanup verifies target and clears", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		fs := &crashFS{crashBeforeRemoveJournal: true}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseCommitted)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		assertPatchWords(t, f, pC, pC.words)
		targetSHAs := cacheFileSHAs(t, f.dir)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("COMMITTED recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, targetSHAs, cacheFileSHAs(t, f.dir))
	})

	t.Run("8 ROLLING_BACK journal persisted crash restores original", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failTargetSHAPathSuffix: ".21", failTargetSHAAfterWrites: 3, crashAfterJournalPhaseSync: strictPhaseRollingBack}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseRollingBack)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("ROLLING_BACK recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("9 rollback crash after first file restores remaining on restart", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failTargetSHAPathSuffix: ".21", failTargetSHAAfterWrites: 3, crashAfterCacheSyncCall: 3}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseRollingBack)
		// Reverse file order: .21 was restored and synced before the crash; .01 is still target.
		assertPatchWords(t, f, pC, pC.expect)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("10 rollback crash after second file finishes cleanup on restart", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failTargetSHAPathSuffix: ".21", failTargetSHAAfterWrites: 3, crashAfterCacheSyncCall: 4}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseRollingBack)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("ROLLED_BACK persisted crash before cleanup clears on restart", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failTargetSHAPathSuffix: ".21", failTargetSHAAfterWrites: 3, crashAfterJournalPhaseSync: strictPhaseRolledBack}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseRolledBack)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("ROLLED_BACK recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})
}

func makeApplyingCrashState(t *testing.T, f *synthCache, patches []codePatch) {
	t.Helper()
	fs := &crashFS{crashAfterWriteCall: 1}
	expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, patches, fs) })
	assertJournalPhase(t, f.dir, strictPhaseApplying)
}

func TestStrictRecoveryIntegrityAndUnknownStates(t *testing.T) {
	t.Run("11 corrupt journal stops and does not modify files", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		makeApplyingCrashState(t, f, []codePatch{pA, pB, pC})
		jp := filepath.Join(f.dir, strictJournalFileName)
		raw, err := os.ReadFile(jp)
		if err != nil {
			t.Fatal(err)
		}
		corrupt := append([]byte("{corrupt"), raw[:len(raw)/2]...)
		if err := os.WriteFile(jp, corrupt, 0o600); err != nil {
			t.Fatal(err)
		}
		before := cacheFileSHAs(t, f.dir)
		err = recoverStrictSubcacheTransaction(f.dir, nil)
		if err == nil || !strings.Contains(err.Error(), "integrity failure") || !strings.Contains(err.Error(), "corrupt") {
			t.Fatalf("corrupt journal not rejected: %v", err)
		}
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		after, _ := os.ReadFile(jp)
		if string(after) != string(corrupt) {
			t.Fatalf("corrupt journal was modified by recovery")
		}
	})

	t.Run("12 journal record SHA-256 mismatch stops", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		makeApplyingCrashState(t, f, []codePatch{pA, pB, pC})
		jp := filepath.Join(f.dir, strictJournalFileName)
		raw, _ := os.ReadFile(jp)
		j, err := parseStrictJournal(raw)
		if err != nil {
			t.Fatal(err)
		}
		j.CreatedAt = "2000-01-01T00:00:00Z"
		// Write changed payload while retaining the old recordSHA256.
		bad, err := json.MarshalIndent(j, "", "  ")
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(jp, append(bad, '\n'), 0o600); err != nil {
			t.Fatal(err)
		}
		before := cacheFileSHAs(t, f.dir)
		err = recoverStrictSubcacheTransaction(f.dir, nil)
		if err == nil || !strings.Contains(err.Error(), "record SHA-256 mismatch") {
			t.Fatalf("journal checksum mismatch not rejected: %v", err)
		}
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("13 journal original SHA mismatch with valid checksum fails closed without writes", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		fs := &crashFS{crashAfterDirSyncCall: 1}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		jp := filepath.Join(f.dir, strictJournalFileName)
		raw, _ := os.ReadFile(jp)
		j, err := parseStrictJournal(raw)
		if err != nil {
			t.Fatal(err)
		}
		wrongOrig := strings.Repeat("a", 64)
		j.Files[0].OriginalSHA256 = wrongOrig
		j.Files[0].CheckpointSHA256[0] = wrongOrig
		data, err := encodeStrictJournal(j)
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(jp, data, 0o600); err != nil {
			t.Fatal(err)
		}
		before := cacheFileSHAs(t, f.dir)
		err = recoverStrictSubcacheTransaction(f.dir, nil)
		if err == nil || !strings.Contains(err.Error(), "CRITICAL") || !strings.Contains(err.Error(), "RECOVERY_REQUIRED") {
			t.Fatalf("original SHA mismatch not fail-closed: %v", err)
		}
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		assertJournalPhase(t, f.dir, strictPhaseRecoveryRequired)
	})

	t.Run("14 file neither original nor target state is never overwritten", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		makeApplyingCrashState(t, f, []codePatch{pA, pB, pC})
		// Modify an unrelated byte inside the target subcache, matching no checkpoint.
		path := f.subPath(0)
		fh, err := os.OpenFile(path, os.O_RDWR, 0)
		if err != nil {
			t.Fatal(err)
		}
		var one [1]byte
		if _, err := fh.ReadAt(one[:], 0x3000); err != nil {
			fh.Close()
			t.Fatal(err)
		}
		one[0] ^= 0x5a
		if _, err := fh.WriteAt(one[:], 0x3000); err != nil {
			fh.Close()
			t.Fatal(err)
		}
		fh.Close()
		modified := cacheFileSHAs(t, f.dir)
		err = recoverStrictSubcacheTransaction(f.dir, nil)
		if err == nil || !strings.Contains(err.Error(), "CRITICAL") || !strings.Contains(err.Error(), "RECOVERY_REQUIRED") {
			t.Fatalf("unknown state not fail-closed: %v", err)
		}
		assertSHAsEqual(t, modified, cacheFileSHAs(t, f.dir))
		assertJournalPhase(t, f.dir, strictPhaseRecoveryRequired)
		// Further recovery and cache processing must stop without touching files.
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err == nil || !strings.Contains(err.Error(), "RECOVERY_REQUIRED") {
			t.Fatalf("RECOVERY_REQUIRED did not stop repeated recovery: %v", err)
		}
		if err := patchCache(f.dir); err == nil || !strings.Contains(err.Error(), "RECOVERY_REQUIRED") {
			t.Fatalf("patchCache did not stop on RECOVERY_REQUIRED: %v", err)
		}
		assertSHAsEqual(t, modified, cacheFileSHAs(t, f.dir))
	})
}

func TestStrictRecoveryCrashDuringRecovery(t *testing.T) {
	t.Run("15 crash during recovery is resumable from ROLLING_BACK", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		makeApplyingCrashState(t, f, []codePatch{pA, pB, pC})
		// Recovery writes: persist ROLLING_BACK (journal only), then restore .01 patch A.
		fs2 := &crashFS{crashAfterWriteCall: 1}
		expectCrash(t, func() error { return recoverStrictSubcacheTransaction(f.dir, fs2) })
		assertJournalPhase(t, f.dir, strictPhaseRollingBack)
		assertPatchWords(t, f, pA, pA.expect)
		// Restart again: restore rest reaches checkpoint 0 and cleans up.
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("second recovery after crash failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})
}

func TestStrictRecoveryDiskAndFilesystemFailures(t *testing.T) {
	t.Run("16a disk full writing temporary journal fails before any cache write", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failWriteFileCall: 1}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "no space left on device") {
			t.Fatalf("disk full journal write not reported: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if fs.writeCalls != 0 {
			t.Fatalf("cache writes occurred despite journal disk-full: %d", fs.writeCalls)
		}
	})

	t.Run("16b disk full during cache write rolls back and clears journal", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failWriteCall: 3}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "no space left on device") || !strings.Contains(err.Error(), "rollback restored all modified files and SHA-256 verified") {
			t.Fatalf("disk full cache write not rolled back: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("17 atomic rename failure leaves no journal and no cache writes", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failRenameCall: 1}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "atomic rename journal") {
			t.Fatalf("rename failure not reported: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if fs.writeCalls != 0 {
			t.Fatalf("cache writes occurred despite rename failure")
		}
	})

	t.Run("18a fsync temporary journal failure leaves no journal", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failTempSyncCall: 1}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "fsync temporary journal") {
			t.Fatalf("temp journal fsync failure not reported: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("18b fsync cache directory failure at PREPARED stops before writes", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failDirSyncCall: 1}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "fsync cache directory") {
			t.Fatalf("PREPARED dir fsync failure not reported: %v", err)
		}
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if fs.writeCalls != 0 {
			t.Fatalf("cache writes occurred before PREPARED directory fsync succeeded")
		}
		assertJournalPhase(t, f.dir, strictPhasePrepared)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery after PREPARED dir fsync failure failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("18c fsync cache directory failure at APPLYING stops before cache writes", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failDirSyncCall: 2}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "persist APPLYING transaction journal") {
			t.Fatalf("APPLYING dir fsync failure not reported: %v", err)
		}
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		if fs.writeCalls != 0 {
			t.Fatalf("cache writes occurred before APPLYING directory fsync succeeded")
		}
		assertJournalPhase(t, f.dir, strictPhaseApplying)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery after APPLYING dir fsync failure failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("18d cache file fsync failure rolls back", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		fs := &crashFS{failCacheSyncCall: 1}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "sync .01") && !strings.Contains(err.Error(), "sync dyld_shared_cache_arm64e.01") || !strings.Contains(err.Error(), "rollback restored all modified files and SHA-256 verified") {
			t.Fatalf("cache fsync failure not rolled back: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("permission restore failure leaves COMMITTED journal and recovery finishes", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		for i := range f.cfg.subUUIDs {
			if err := os.Chmod(f.subPath(i), 0o444); err != nil {
				t.Fatal(err)
			}
		}
		// chmod #1/#2 make files writable; chmod #3 restores .01 mode and fails.
		fs := &crashFS{failChmodCall: 3}
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		if err == nil || !strings.Contains(err.Error(), "restoring file modes failed") {
			t.Fatalf("mode restore failure not reported: %v", err)
		}
		assertJournalPhase(t, f.dir, strictPhaseCommitted)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		assertPatchWords(t, f, pC, pC.words)
		targetSHAs := cacheFileSHAs(t, f.dir)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("recovery after mode restore failure failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, targetSHAs, cacheFileSHAs(t, f.dir))
		for i := range f.cfg.subUUIDs {
			st, err := os.Stat(f.subPath(i))
			if err != nil {
				t.Fatal(err)
			}
			if st.Mode().Perm() != 0o444 {
				t.Fatalf("subcache %d mode %v, want 0444", i, st.Mode().Perm())
			}
		}
	})
}

func TestStrictRecoveryStartupBeforeCacheProcessing(t *testing.T) {
	t.Run("patchCache recovers unfinished APPLYING before applying policy", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		makeApplyingCrashState(t, f, []codePatch{pA, pB, pC})
		subcachePatchesByCache[synthMainUUID] = []codePatch{pA, pB, pC}
		defer delete(subcachePatchesByCache, synthMainUUID)
		if err := patchCache(f.dir); err != nil {
			t.Fatalf("patchCache did not recover and apply cleanly: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		assertPatchWords(t, f, pC, pC.words)
	})

	t.Run("prepareCache recovers unfinished ROLLING_BACK before processing", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		// Trigger a rollback then crash after the first restore file via cache sync call 3.
		fs := &crashFS{failTargetSHAPathSuffix: ".21", failTargetSHAAfterWrites: 3, crashAfterCacheSyncCall: 3}
		expectCrash(t, func() error { return applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs) })
		assertJournalPhase(t, f.dir, strictPhaseRollingBack)
		// No strict policy registered: recovery still runs before fail-closed policy selection.
		err := patchCache(f.dir)
		if err == nil || !strings.Contains(err.Error(), "not registered") {
			t.Fatalf("expected fail-closed after recovery, got: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})
}

func TestStrictRecoveryConcurrencyAndIdempotence(t *testing.T) {
	t.Run("19b directory OS lock held conflict fails closed", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		heldUnlock, err := lockStrictDirOS(f.dir)
		if err != nil {
			t.Fatalf("acquire held OS lock: %v", err)
		}
		defer heldUnlock()
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err == nil || !strings.Contains(err.Error(), "concurrent strict cache transaction conflict") {
			t.Fatalf("recovery under held OS lock: got %v, want concurrency conflict", err)
		}
		if err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, nil); err == nil || !strings.Contains(err.Error(), "concurrent strict cache transaction conflict") {
			t.Fatalf("apply under held OS lock: got %v, want concurrency conflict", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("19 concurrent transaction conflict fails closed", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		blocked := make(chan struct{})
		resume := make(chan struct{})
		fs := &crashFS{blockWriteCall: 1, writeBlocked: blocked, writeResume: resume}
		done := make(chan error, 1)
		go func() {
			done <- applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, fs)
		}()
		<-blocked
		err := applyStrictSubcacheTransaction(f.dir, synthMainUUID, []codePatch{pA, pB, pC}, nil)
		if err == nil || !strings.Contains(err.Error(), "concurrent strict cache transaction conflict") {
			close(resume)
			t.Fatalf("concurrent transaction not rejected: %v", err)
		}
		close(resume)
		if err := <-done; err != nil {
			t.Fatalf("first transaction failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertPatchWords(t, f, pA, pA.words)
		assertPatchWords(t, f, pB, pB.words)
		assertPatchWords(t, f, pC, pC.words)
	})

	t.Run("20 repeated recovery is idempotent", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		before := cacheFileSHAs(t, f.dir)
		makeApplyingCrashState(t, f, []codePatch{pA, pB, pC})
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
			t.Fatalf("first recovery failed: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
		for i := 0; i < 3; i++ {
			if err := recoverStrictSubcacheTransaction(f.dir, nil); err != nil {
				t.Fatalf("repeat recovery %d failed: %v", i, err)
			}
			assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
			assertNoJournal(t, f.dir)
		}
	})

	t.Run("journal missing mixed patch state is rejected fail-closed", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		f.putWords(0, pA.fileOffset, pA.words) // A applied, B/C original, no journal
		before := cacheFileSHAs(t, f.dir)
		subcachePatchesByCache[synthMainUUID] = []codePatch{pA, pB, pC}
		defer delete(subcachePatchesByCache, synthMainUUID)
		err := patchCache(f.dir)
		if err == nil || !strings.Contains(err.Error(), "mixed patch state") || !strings.Contains(err.Error(), "fail-closed") {
			t.Fatalf("mixed state without journal not rejected: %v", err)
		}
		assertNoJournal(t, f.dir)
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})

	t.Run("journal metadata rejects unknown fields and schema", func(t *testing.T) {
		f := newSynthCache(t)
		pA, pB, pC := f.seedCandidates()
		makeApplyingCrashState(t, f, []codePatch{pA, pB, pC})
		jp := filepath.Join(f.dir, strictJournalFileName)
		raw, _ := os.ReadFile(jp)
		// Add unknown field without updating recordSHA256.
		var m map[string]any
		if err := json.Unmarshal(raw, &m); err != nil {
			t.Fatal(err)
		}
		m["unexpected"] = true
		bad, _ := json.Marshal(m)
		if err := os.WriteFile(jp, bad, 0o600); err != nil {
			t.Fatal(err)
		}
		before := cacheFileSHAs(t, f.dir)
		if err := recoverStrictSubcacheTransaction(f.dir, nil); err == nil || !strings.Contains(err.Error(), "integrity failure") {
			t.Fatalf("unknown journal field not rejected: %v", err)
		}
		assertSHAsEqual(t, before, cacheFileSHAs(t, f.dir))
	})
}
