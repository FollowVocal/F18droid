// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"syscall"
	"time"
)

// Persistent transaction journal and startup recovery for the strict multi-file
// subcache path (R118-C-FIX-02.2). The legacy D27 cache path never uses this journal.

const (
	strictJournalSchemaVersion = 1
	strictJournalFileName      = "dyld-patch-transaction.json"
	strictJournalTempPrefix    = ".dyld-patch-transaction.json.tmp-"
)

type strictJournalPhase string

const (
	strictPhasePrepared         strictJournalPhase = "PREPARED"
	strictPhaseApplying         strictJournalPhase = "APPLYING"
	strictPhaseCommitted        strictJournalPhase = "COMMITTED"
	strictPhaseRollingBack      strictJournalPhase = "ROLLING_BACK"
	strictPhaseRolledBack       strictJournalPhase = "ROLLED_BACK"
	strictPhaseRecoveryRequired strictJournalPhase = "RECOVERY_REQUIRED"
)

type strictJournal struct {
	SchemaVersion int                 `json:"schemaVersion"`
	TransactionID string              `json:"transactionID"`
	MainCacheUUID string              `json:"mainCacheUUID"`
	CreatedAt     string              `json:"createdAt"`
	Phase         strictJournalPhase  `json:"phase"`
	Files         []strictJournalFile `json:"files"`
	RecordSHA256  string              `json:"recordSHA256"`
}

type strictJournalFile struct {
	Filename         string               `json:"filename"`
	SubcacheUUID     string               `json:"subcacheUUID"`
	OriginalSHA256   string               `json:"originalSHA256"`
	TargetSHA256     string               `json:"targetSHA256"`
	CheckpointSHA256 []string             `json:"checkpointSHA256"`
	OriginalMode     uint32               `json:"originalMode"`
	Length           int64                `json:"length"`
	Patches          []strictJournalPatch `json:"patches"`
}

type strictJournalPatch struct {
	VA           uint64 `json:"va"`
	FileOffset   uint64 `json:"fileOffset"`
	MapAddr      uint64 `json:"mapAddr"`
	MapSize      uint64 `json:"mapSize"`
	SubcacheUUID string `json:"subcacheUUID"`
	OriginalHex  string `json:"originalBytes"`
	TargetHex    string `json:"targetBytes"`
}

// strictDirLocks serializes transactions/recovery for one cache directory inside this
// process. Concurrent attempts fail closed instead of interleaving writes or journals.
var strictDirLocks sync.Map // canonical dir string -> *sync.Mutex

func strictDirKey(dir string) string {
	if abs, err := filepath.Abs(dir); err == nil {
		return filepath.Clean(abs)
	}
	return filepath.Clean(dir)
}

func tryLockStrictDir(dir string) (func(), error) {
	key := strictDirKey(dir)
	v, _ := strictDirLocks.LoadOrStore(key, &sync.Mutex{})
	m := v.(*sync.Mutex)
	if !m.TryLock() {
		return nil, fmt.Errorf("concurrent strict cache transaction conflict: another transaction or recovery is active for %s", dir)
	}
	return m.Unlock, nil
}

// lockStrictDirOS takes a non-blocking advisory flock on the cache directory itself,
// serializing transactions/recovery across processes without adding a lock file. The
// kernel releases the lock automatically if the process crashes. Unsupported filesystems
// fail closed before any cache or journal write.
func lockStrictDirOS(dir string) (func(), error) {
	f, err := os.Open(dir)
	if err != nil {
		return nil, fmt.Errorf("open cache directory for lock: %w", err)
	}
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		_ = f.Close()
		if errors.Is(err, syscall.EWOULDBLOCK) || errors.Is(err, syscall.EAGAIN) {
			return nil, fmt.Errorf("concurrent strict cache transaction conflict: another process holds the cache directory lock for %s", dir)
		}
		return nil, fmt.Errorf("acquire cache directory lock %s: %w", dir, err)
	}
	return func() {
		_ = syscall.Flock(int(f.Fd()), syscall.LOCK_UN)
		_ = f.Close()
	}, nil
}

func validStrictSHA256(s string) bool {
	if len(s) != 64 {
		return false
	}
	_, err := hex.DecodeString(s)
	return err == nil
}

func strictJournalPhaseValid(p strictJournalPhase) bool {
	switch p {
	case strictPhasePrepared, strictPhaseApplying, strictPhaseCommitted,
		strictPhaseRollingBack, strictPhaseRolledBack, strictPhaseRecoveryRequired:
		return true
	}
	return false
}

func strictJournalPayloadSHA256(j *strictJournal) (string, error) {
	copy := *j
	copy.RecordSHA256 = ""
	payload, err := json.Marshal(&copy)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(payload)
	return hex.EncodeToString(sum[:]), nil
}

func encodeStrictJournal(j *strictJournal) ([]byte, error) {
	checksum, err := strictJournalPayloadSHA256(j)
	if err != nil {
		return nil, err
	}
	j.RecordSHA256 = checksum
	data, err := json.MarshalIndent(j, "", "  ")
	if err != nil {
		return nil, err
	}
	return append(data, '\n'), nil
}

func validateStrictJournalMetadata(j *strictJournal) error {
	if j.SchemaVersion != strictJournalSchemaVersion {
		return fmt.Errorf("unsupported transaction journal schemaVersion %d", j.SchemaVersion)
	}
	if strings.TrimSpace(j.TransactionID) == "" || strings.ContainsAny(j.TransactionID, `/\`) {
		return fmt.Errorf("invalid transactionID %q", j.TransactionID)
	}
	j.MainCacheUUID = canonicalCacheUUID(j.MainCacheUUID)
	if !validCacheUUID(j.MainCacheUUID) {
		return fmt.Errorf("invalid journal mainCacheUUID %q", j.MainCacheUUID)
	}
	if _, err := time.Parse(time.RFC3339Nano, j.CreatedAt); err != nil {
		return fmt.Errorf("invalid journal createdAt %q: %w", j.CreatedAt, err)
	}
	if !strictJournalPhaseValid(j.Phase) {
		return fmt.Errorf("invalid journal phase %q", j.Phase)
	}
	if len(j.Files) == 0 {
		return fmt.Errorf("journal has no target files")
	}
	seenFiles := map[string]bool{}
	for fi := range j.Files {
		f := &j.Files[fi]
		if f.Filename == "" || f.Filename != filepath.Base(f.Filename) || f.Filename == strictMainCacheName || !cacheFileName.MatchString(f.Filename) {
			return fmt.Errorf("journal file %d has invalid filename %q", fi, f.Filename)
		}
		if seenFiles[f.Filename] {
			return fmt.Errorf("journal duplicates target file %s", f.Filename)
		}
		seenFiles[f.Filename] = true
		f.SubcacheUUID = canonicalCacheUUID(f.SubcacheUUID)
		if !validCacheUUID(f.SubcacheUUID) {
			return fmt.Errorf("journal file %s has invalid subcacheUUID %q", f.Filename, f.SubcacheUUID)
		}
		if !validStrictSHA256(f.OriginalSHA256) || !validStrictSHA256(f.TargetSHA256) {
			return fmt.Errorf("journal file %s has invalid original/target SHA-256", f.Filename)
		}
		if f.OriginalSHA256 == f.TargetSHA256 {
			return fmt.Errorf("journal file %s original and target SHA-256 are equal", f.Filename)
		}
		if f.OriginalMode > 0o7777 {
			return fmt.Errorf("journal file %s has invalid originalMode %#o", f.Filename, f.OriginalMode)
		}
		if f.Length < strictHeaderSize {
			return fmt.Errorf("journal file %s has invalid length %d", f.Filename, f.Length)
		}
		if len(f.Patches) == 0 {
			return fmt.Errorf("journal file %s has no patches", f.Filename)
		}
		if len(f.CheckpointSHA256) != len(f.Patches)+1 {
			return fmt.Errorf("journal file %s has %d checkpoints for %d patches", f.Filename, len(f.CheckpointSHA256), len(f.Patches))
		}
		for ci, cp := range f.CheckpointSHA256 {
			if !validStrictSHA256(cp) {
				return fmt.Errorf("journal file %s checkpoint %d has invalid SHA-256 %q", f.Filename, ci, cp)
			}
		}
		if f.CheckpointSHA256[0] != f.OriginalSHA256 {
			return fmt.Errorf("journal file %s checkpoint[0] does not equal originalSHA256", f.Filename)
		}
		if f.CheckpointSHA256[len(f.CheckpointSHA256)-1] != f.TargetSHA256 {
			return fmt.Errorf("journal file %s last checkpoint does not equal targetSHA256", f.Filename)
		}
		prevEnd := uint64(0)
		for pi := range f.Patches {
			p := &f.Patches[pi]
			if p.VA == 0 || p.MapAddr == 0 || p.MapSize == 0 {
				return fmt.Errorf("journal file %s patch %d has incomplete mapping/VA metadata", f.Filename, pi)
			}
			p.SubcacheUUID = canonicalCacheUUID(p.SubcacheUUID)
			if p.SubcacheUUID != f.SubcacheUUID {
				return fmt.Errorf("journal file %s patch %d subcacheUUID %s does not match file UUID %s", f.Filename, pi, p.SubcacheUUID, f.SubcacheUUID)
			}
			orig, err := hex.DecodeString(p.OriginalHex)
			if err != nil || len(orig) == 0 || len(orig)%4 != 0 {
				return fmt.Errorf("journal file %s patch %d has invalid originalBytes", f.Filename, pi)
			}
			target, err := hex.DecodeString(p.TargetHex)
			if err != nil || len(target) != len(orig) {
				return fmt.Errorf("journal file %s patch %d has invalid targetBytes", f.Filename, pi)
			}
			if bytes.Equal(orig, target) {
				return fmt.Errorf("journal file %s patch %d does not change bytes", f.Filename, pi)
			}
			if p.FileOffset > uint64(f.Length) || uint64(len(orig)) > uint64(f.Length)-p.FileOffset {
				return fmt.Errorf("journal file %s patch %d exceeds file length", f.Filename, pi)
			}
			if p.FileOffset < prevEnd {
				return fmt.Errorf("journal file %s patch %d overlaps or is unsorted (offset %#x < %#x)", f.Filename, pi, p.FileOffset, prevEnd)
			}
			prevEnd = p.FileOffset + uint64(len(orig))
		}
	}
	return nil
}

func parseStrictJournal(data []byte) (*strictJournal, error) {
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.DisallowUnknownFields()
	var j strictJournal
	if err := dec.Decode(&j); err != nil {
		return nil, fmt.Errorf("transaction journal is corrupt: %w", err)
	}
	var extra any
	if err := dec.Decode(&extra); err != io.EOF {
		return nil, fmt.Errorf("transaction journal is corrupt: trailing data after JSON document")
	}
	if !validStrictSHA256(j.RecordSHA256) {
		return nil, fmt.Errorf("transaction journal record SHA-256 is missing or malformed")
	}
	if err := validateStrictJournalMetadata(&j); err != nil {
		return nil, fmt.Errorf("transaction journal metadata invalid: %w", err)
	}
	got, err := strictJournalPayloadSHA256(&j)
	if err != nil {
		return nil, err
	}
	if !strings.EqualFold(got, j.RecordSHA256) {
		return nil, fmt.Errorf("transaction journal record SHA-256 mismatch: got %s, recorded %s", got, j.RecordSHA256)
	}
	return &j, nil
}

func newStrictTransactionID() (string, error) {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	return hex.EncodeToString(b[:]), nil
}

// buildStrictJournal computes checkpoints for every target file: checkpoint[k] is the
// full-file SHA-256 after the first k patches (sorted by file offset) are applied.
// checkpoint[0] is the original file and the last checkpoint is the target file. This
// lets recovery distinguish every legitimate intermediate file state from unknown content.
func buildStrictJournal(dir, mainUUID string, plans []*strictPatchPlan, top *strictCacheTopology, fs cacheTxFS) (*strictJournal, *strictTxRecord, error) {
	txnID, err := newStrictTransactionID()
	if err != nil {
		return nil, nil, fmt.Errorf("create transaction ID: %w", err)
	}
	j := &strictJournal{
		SchemaVersion: strictJournalSchemaVersion,
		TransactionID: txnID,
		MainCacheUUID: mainUUID,
		CreatedAt:     time.Now().UTC().Format(time.RFC3339Nano),
		Phase:         strictPhasePrepared,
	}
	record := &strictTxRecord{mainUUID: mainUUID}
	byFile := map[string]*strictTxFile{}
	var fileNames []string
	for _, p := range plans {
		if p.already {
			continue
		}
		if byFile[p.filename] == nil {
			byFile[p.filename] = &strictTxFile{name: p.filename, path: p.path, started: true}
			fileNames = append(fileNames, p.filename)
		}
		byFile[p.filename].patches = append(byFile[p.filename].patches, p)
	}
	sort.Strings(fileNames)
	for _, name := range fileNames {
		f := byFile[name]
		sort.Slice(f.patches, func(i, k int) bool { return f.patches[i].offset < f.patches[k].offset })
		st, err := fs.Stat(f.path)
		if err != nil {
			return nil, nil, fmt.Errorf("stat %s: %w", name, err)
		}
		if !st.Mode().IsRegular() || st.Size() != top.Sizes[name] {
			return nil, nil, fmt.Errorf("%s changed size before transaction (stat=%d parsed=%d)", name, st.Size(), top.Sizes[name])
		}
		f.originalMode = st.Mode().Perm()
		origSum, err := fs.SHA256(f.path)
		if err != nil {
			return nil, nil, fmt.Errorf("record %s original SHA-256: %w", name, err)
		}
		f.originalSHA = origSum
		record.files = append(record.files, f)
		jf := strictJournalFile{
			Filename:       name,
			SubcacheUUID:   canonicalCacheUUID(top.Entries[top.ByName[name]].UUID),
			OriginalSHA256: hex.EncodeToString(origSum[:]),
			OriginalMode:   uint32(f.originalMode),
			Length:         st.Size(),
		}
		jf.CheckpointSHA256 = append(jf.CheckpointSHA256, jf.OriginalSHA256)
		for k := 1; k <= len(f.patches); k++ {
			sum, err := strictPatchedSHA256(fs, f.path, st.Size(), f.patches, k)
			if err != nil {
				return nil, nil, fmt.Errorf("compute %s checkpoint %d SHA-256: %w", name, k, err)
			}
			jf.CheckpointSHA256 = append(jf.CheckpointSHA256, hex.EncodeToString(sum[:]))
		}
		jf.TargetSHA256 = jf.CheckpointSHA256[len(jf.CheckpointSHA256)-1]
		for _, p := range f.patches {
			jf.Patches = append(jf.Patches, strictJournalPatch{
				VA:           p.patch.addr,
				FileOffset:   p.offset,
				MapAddr:      p.patch.mapAddr,
				MapSize:      p.patch.mapSize,
				SubcacheUUID: canonicalCacheUUID(p.patch.subcacheUUID),
				OriginalHex:  hex.EncodeToString(p.originalBytes),
				TargetHex:    hex.EncodeToString(p.newBytes),
			})
		}
		j.Files = append(j.Files, jf)
	}
	if err := validateStrictJournalMetadata(j); err != nil {
		return nil, nil, fmt.Errorf("build transaction journal: %w", err)
	}
	return j, record, nil
}

// strictPatchedSHA256 streams the file and overlays the first applied patches (sorted by
// file offset) with their target bytes.
func strictPatchedSHA256(fs cacheTxFS, path string, length int64, patches []*strictPatchPlan, applied int) ([sha256.Size]byte, error) {
	var out [sha256.Size]byte
	h := sha256.New()
	const chunk = 64 * 1024
	for off := int64(0); off < length; {
		n := int64(chunk)
		if n > length-off {
			n = length - off
		}
		b, err := fs.ReadAt(path, off, int(n))
		if err != nil {
			return out, err
		}
		if len(b) != int(n) {
			return out, io.ErrShortWrite
		}
		for i := 0; i < applied; i++ {
			p := patches[i]
			start := int64(p.offset)
			end := start + int64(len(p.newBytes))
			lo := off
			if start > lo {
				lo = start
			}
			hi := off + n
			if end < hi {
				hi = end
			}
			if lo < hi {
				copy(b[lo-off:hi-off], p.newBytes[lo-start:hi-start])
			}
		}
		if _, err := h.Write(b); err != nil {
			return out, err
		}
		off += n
	}
	copy(out[:], h.Sum(nil))
	return out, nil
}

func persistStrictJournal(dir string, j *strictJournal, fs cacheTxFS) error {
	if err := validateStrictJournalMetadata(j); err != nil {
		return err
	}
	data, err := encodeStrictJournal(j)
	if err != nil {
		return err
	}
	txid := j.TransactionID
	if strings.ContainsAny(txid, `/\`) {
		return fmt.Errorf("invalid transaction ID")
	}
	tmp := filepath.Join(dir, strictJournalTempPrefix+txid)
	final := filepath.Join(dir, strictJournalFileName)
	if err := fs.WriteFile(tmp, data, 0o600); err != nil {
		return fmt.Errorf("write temporary journal: %w", err)
	}
	if err := fs.SyncFile(tmp); err != nil {
		_ = fs.Remove(tmp)
		return fmt.Errorf("fsync temporary journal: %w", err)
	}
	if err := fs.Rename(tmp, final); err != nil {
		_ = fs.Remove(tmp)
		return fmt.Errorf("atomic rename journal: %w", err)
	}
	if err := fs.SyncDir(dir); err != nil {
		return fmt.Errorf("fsync cache directory after journal rename: %w", err)
	}
	raw, err := fs.ReadFile(final)
	if err != nil {
		return fmt.Errorf("read back journal: %w", err)
	}
	got, err := parseStrictJournal(raw)
	if err != nil {
		return fmt.Errorf("verify persisted journal: %w", err)
	}
	if got.TransactionID != j.TransactionID || got.Phase != j.Phase || got.RecordSHA256 != j.RecordSHA256 {
		return fmt.Errorf("verify persisted journal: content does not match written record")
	}
	return nil
}

func makeStrictJournalWritable(dir string, j *strictJournal, fs cacheTxFS) error {
	for _, f := range j.Files {
		path := filepath.Join(dir, f.Filename)
		mode := os.FileMode(f.OriginalMode)
		if mode&0o200 == 0 {
			if err := fs.Chmod(path, mode|0o200); err != nil {
				return fmt.Errorf("%s: %w", f.Filename, err)
			}
		}
	}
	return nil
}

func restoreStrictJournalModes(dir string, j *strictJournal, fs cacheTxFS) []string {
	var problems []string
	for _, f := range j.Files {
		path := filepath.Join(dir, f.Filename)
		st, err := fs.Stat(path)
		if err != nil {
			problems = append(problems, fmt.Sprintf("%s: stat for mode restore: %v", f.Filename, err))
			continue
		}
		want := os.FileMode(f.OriginalMode)
		if st.Mode().Perm() != want {
			if err := fs.Chmod(path, want); err != nil {
				problems = append(problems, fmt.Sprintf("%s: restore mode %v: %v", f.Filename, want, err))
				continue
			}
			// Make the restored mode durable before a COMMITTED/ROLLED_BACK journal is removed.
			if err := fs.SyncFile(path); err != nil {
				problems = append(problems, fmt.Sprintf("%s: fsync restored mode %v: %v", f.Filename, want, err))
			}
		}
	}
	return problems
}

func abortPreparedStrictJournal(dir string, j *strictJournal, fs cacheTxFS) error {
	states, err := inspectStrictJournalFiles(dir, j, fs)
	if err != nil {
		return markStrictRecoveryRequired(dir, j, fs, err)
	}
	for _, idx := range states {
		if idx != 0 {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("PREPARED journal found a cache file not in original state"))
		}
	}
	if problems := restoreStrictJournalModes(dir, j, fs); len(problems) > 0 {
		return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("restore modes: %s", strings.Join(problems, "; ")))
	}
	if err := cleanupStrictJournal(dir, j.TransactionID, fs); err != nil {
		return fmt.Errorf("clear PREPARED journal: %w", err)
	}
	return nil
}

func commitStrictJournal(dir string, j *strictJournal, fs cacheTxFS) error {
	for _, f := range j.Files {
		path := filepath.Join(dir, f.Filename)
		for _, p := range f.Patches {
			target, _ := hex.DecodeString(p.TargetHex)
			if err := fs.WriteAt(path, int64(p.FileOffset), target); err != nil {
				return fmt.Errorf("write %s at %#x: %w", f.Filename, p.FileOffset, err)
			}
		}
		if err := fs.SyncFile(path); err != nil {
			return fmt.Errorf("sync %s after writes: %w", f.Filename, err)
		}
		for _, p := range f.Patches {
			target, _ := hex.DecodeString(p.TargetHex)
			got, err := fs.ReadAt(path, int64(p.FileOffset), len(target))
			if err != nil {
				return fmt.Errorf("read back %s at %#x: %w", f.Filename, p.FileOffset, err)
			}
			if !bytes.Equal(got, target) {
				return fmt.Errorf("read back %s at %#x: written instructions do not verify", f.Filename, p.FileOffset)
			}
		}
		gotSum, err := fs.SHA256(path)
		if err != nil {
			return fmt.Errorf("verify target SHA-256 %s: %w", f.Filename, err)
		}
		if hex.EncodeToString(gotSum[:]) != f.TargetSHA256 {
			return fmt.Errorf("verify target SHA-256 %s: got %s, want %s", f.Filename, hex.EncodeToString(gotSum[:]), f.TargetSHA256)
		}
	}
	return nil
}

// inspectStrictJournalFiles verifies each target file's size, bytes and SHA-256 against
// the journal's recorded checkpoints. It returns the checkpoint index per file (0 =
// original, len(patches) = target), or an error for any unknown state. It never writes.
func inspectStrictJournalFiles(dir string, j *strictJournal, fs cacheTxFS) ([]int, error) {
	states := make([]int, len(j.Files))
	for fi, f := range j.Files {
		path := filepath.Join(dir, f.Filename)
		st, err := fs.Stat(path)
		if err != nil {
			return nil, fmt.Errorf("stat %s: %w", f.Filename, err)
		}
		if !st.Mode().IsRegular() || st.Size() != f.Length {
			return nil, fmt.Errorf("%s size/type changed: size=%d want=%d", f.Filename, st.Size(), f.Length)
		}
		sum, err := fs.SHA256(path)
		if err != nil {
			return nil, fmt.Errorf("SHA-256 %s: %w", f.Filename, err)
		}
		got := hex.EncodeToString(sum[:])
		idx := -1
		for i, cp := range f.CheckpointSHA256 {
			if got == cp {
				idx = i
				break
			}
		}
		if idx < 0 {
			return nil, fmt.Errorf("%s SHA-256 %s matches neither original nor target nor any recorded intermediate checkpoint (unknown state)", f.Filename, got)
		}
		for pi, p := range f.Patches {
			orig, _ := hex.DecodeString(p.OriginalHex)
			target, _ := hex.DecodeString(p.TargetHex)
			want := orig
			if pi < idx {
				want = target
			}
			raw, err := fs.ReadAt(path, int64(p.FileOffset), len(want))
			if err != nil {
				return nil, fmt.Errorf("read %s at %#x: %w", f.Filename, p.FileOffset, err)
			}
			if !bytes.Equal(raw, want) {
				return nil, fmt.Errorf("%s patch %d bytes at %#x do not match checkpoint %d state", f.Filename, pi, p.FileOffset, idx)
			}
		}
		states[fi] = idx
	}
	return states, nil
}

func verifyStrictJournalTerminalState(dir string, j *strictJournal, wantTarget bool, fs cacheTxFS) error {
	states, err := inspectStrictJournalFiles(dir, j, fs)
	if err != nil {
		return err
	}
	for fi, idx := range states {
		want := 0
		if wantTarget {
			want = len(j.Files[fi].Patches)
		}
		if idx != want {
			return fmt.Errorf("%s is at checkpoint %d, want %d", j.Files[fi].Filename, idx, want)
		}
	}
	return nil
}

// restoreStrictJournalToOriginal restores all files that are not already at checkpoint 0
// in reverse file order and reverse patch order. Reverse patch order guarantees that after
// every completed write the file still equals one of the recorded checkpoints, so a crash
// during rollback/recovery remains recoverable. Each restored file is fsynced, read back,
// and its full-file SHA-256 is checked against the original journal hash.
func restoreStrictJournalToOriginal(dir string, j *strictJournal, states []int, fs cacheTxFS) []string {
	var problems []string
	for fi := len(j.Files) - 1; fi >= 0; fi-- {
		f := j.Files[fi]
		idx := states[fi]
		if idx <= 0 {
			continue
		}
		path := filepath.Join(dir, f.Filename)
		failed := false
		for pi := idx - 1; pi >= 0; pi-- {
			p := f.Patches[pi]
			orig, _ := hex.DecodeString(p.OriginalHex)
			if err := fs.WriteAt(path, int64(p.FileOffset), orig); err != nil {
				problems = append(problems, fmt.Sprintf("%s: restore offset %#x: %v", f.Filename, p.FileOffset, err))
				failed = true
				break
			}
		}
		if failed {
			continue
		}
		if err := fs.SyncFile(path); err != nil {
			problems = append(problems, fmt.Sprintf("%s: sync restored file: %v", f.Filename, err))
			continue
		}
		bad := false
		for _, p := range f.Patches {
			orig, _ := hex.DecodeString(p.OriginalHex)
			raw, err := fs.ReadAt(path, int64(p.FileOffset), len(orig))
			if err != nil {
				problems = append(problems, fmt.Sprintf("%s: verify restore at %#x: %v", f.Filename, p.FileOffset, err))
				bad = true
				break
			}
			if !bytes.Equal(raw, orig) {
				problems = append(problems, fmt.Sprintf("%s: verify restore at %#x: bytes do not match original", f.Filename, p.FileOffset))
				bad = true
				break
			}
		}
		if bad {
			continue
		}
		sum, err := fs.SHA256(path)
		if err != nil {
			problems = append(problems, fmt.Sprintf("%s: SHA-256 after rollback: %v", f.Filename, err))
		} else if hex.EncodeToString(sum[:]) != f.OriginalSHA256 {
			problems = append(problems, fmt.Sprintf("%s: SHA-256 after rollback %s != original %s", f.Filename, hex.EncodeToString(sum[:]), f.OriginalSHA256))
		}
	}
	return problems
}

func cleanupStrictJournal(dir, transactionID string, fs cacheTxFS) error {
	final := filepath.Join(dir, strictJournalFileName)
	if err := fs.Remove(final); err != nil && !os.IsNotExist(err) {
		return fmt.Errorf("remove transaction journal: %w", err)
	}
	if transactionID != "" && !strings.ContainsAny(transactionID, `/\`) {
		if err := fs.Remove(filepath.Join(dir, strictJournalTempPrefix+transactionID)); err != nil && !os.IsNotExist(err) {
			return fmt.Errorf("remove temporary transaction journal: %w", err)
		}
	}
	if err := fs.SyncDir(dir); err != nil {
		return fmt.Errorf("fsync cache directory after journal removal: %w", err)
	}
	if _, err := fs.Stat(final); err == nil {
		return fmt.Errorf("transaction journal still exists after cleanup")
	} else if !os.IsNotExist(err) {
		return fmt.Errorf("stat transaction journal after cleanup: %w", err)
	}
	return nil
}

func markStrictRecoveryRequired(dir string, j *strictJournal, fs cacheTxFS, cause error) error {
	if j.Phase != strictPhaseRecoveryRequired {
		j.Phase = strictPhaseRecoveryRequired
		if err := persistStrictJournal(dir, j, fs); err != nil {
			return fmt.Errorf("CRITICAL: %v; also failed to persist RECOVERY_REQUIRED journal: %w", cause, err)
		}
	}
	return fmt.Errorf("CRITICAL: strict cache transaction %s requires manual recovery (RECOVERY_REQUIRED): %v", j.TransactionID, cause)
}

func validateStrictJournalAgainstCache(dir string, j *strictJournal, fs cacheTxFS) error {
	top, err := parseStrictTopology(dir, j.MainCacheUUID, fs)
	if err != nil {
		return fmt.Errorf("cache topology/main UUID validation: %w", err)
	}
	for _, f := range j.Files {
		idx, ok := top.ByName[f.Filename]
		if !ok {
			return fmt.Errorf("journal target %s is not listed in the main subcache array", f.Filename)
		}
		entry := top.Entries[idx]
		if canonicalCacheUUID(entry.UUID) != canonicalCacheUUID(f.SubcacheUUID) {
			return fmt.Errorf("journal target %s UUID %s does not match main subcache array UUID %s", f.Filename, f.SubcacheUUID, entry.UUID)
		}
		if top.Sizes[f.Filename] != f.Length {
			return fmt.Errorf("journal target %s length %d does not match cache file size %d", f.Filename, f.Length, top.Sizes[f.Filename])
		}
		maps := top.Mappings[f.Filename]
		for pi, p := range f.Patches {
			orig, _ := hex.DecodeString(p.OriginalHex)
			wordBytes := uint64(len(orig))
			var targetMap *mapping
			for mi := range maps {
				m := &maps[mi]
				if p.VA >= m.addr && p.VA < m.addr+m.size {
					targetMap = m
					break
				}
			}
			if targetMap == nil {
				return fmt.Errorf("journal %s patch %d VA %#x is not in any parsed mapping", f.Filename, pi, p.VA)
			}
			if p.MapAddr != targetMap.addr || p.MapSize != targetMap.size {
				return fmt.Errorf("journal %s patch %d mapping [%#x,+%#x) does not match parsed mapping [%#x,+%#x)", f.Filename, pi, p.MapAddr, p.MapSize, targetMap.addr, targetMap.size)
			}
			if targetMap.initp&4 == 0 {
				return fmt.Errorf("journal %s patch %d mapping is not executable", f.Filename, pi)
			}
			if p.VA < targetMap.addr || wordBytes > targetMap.size || p.VA-targetMap.addr > targetMap.size-wordBytes {
				return fmt.Errorf("journal %s patch %d range exceeds parsed mapping", f.Filename, pi)
			}
			off := targetMap.foff + (p.VA - targetMap.addr)
			if off != p.FileOffset {
				return fmt.Errorf("journal %s patch %d fileOffset %#x does not match parsed mapping conversion %#x", f.Filename, pi, p.FileOffset, off)
			}
			if off > uint64(f.Length) || wordBytes > uint64(f.Length)-off {
				return fmt.Errorf("journal %s patch %d range exceeds file length", f.Filename, pi)
			}
		}
	}
	return nil
}

// recoverStrictSubcacheTransaction is called before cache processing. It validates the
// journal checksum and full cache topology, then handles each phase:
//
//	PREPARED     -> verify all files original, restore modes, clear journal
//	APPLYING     -> persist ROLLING_BACK, restore all files to original, persist ROLLED_BACK, clear
//	COMMITTED    -> verify all files target, restore modes, clear journal
//	ROLLING_BACK -> continue restoring all files to original, persist ROLLED_BACK, clear
//	ROLLED_BACK  -> verify all files original, restore modes, clear journal
//	RECOVERY_REQUIRED -> refuse all cache operations; manual intervention required
//
// Corrupt/checksum-mismatched journals and cache files matching no recorded checkpoint are
// never guessed at or overwritten: they transition to RECOVERY_REQUIRED (when the journal
// is valid) and return a CRITICAL error. The function is idempotent.
func recoverStrictSubcacheTransaction(dir string, fs cacheTxFS) error {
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
	raw, err := fs.ReadFile(journalPath)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("CRITICAL: read strict transaction journal: %w", err)
	}
	j, err := parseStrictJournal(raw)
	if err != nil {
		return fmt.Errorf("CRITICAL: strict transaction journal integrity failure; refusing recovery and manual intervention required: %w", err)
	}
	if j.Phase == strictPhaseRecoveryRequired {
		return fmt.Errorf("CRITICAL: strict cache transaction %s requires manual recovery (RECOVERY_REQUIRED); refusing all cache operations", j.TransactionID)
	}
	if err := validateStrictJournalAgainstCache(dir, j, fs); err != nil {
		return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("recovery cache validation failed: %w", err))
	}
	states, err := inspectStrictJournalFiles(dir, j, fs)
	if err != nil {
		return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("recovery file state validation failed: %w", err))
	}
	allState := func(want int) bool {
		for fi, idx := range states {
			if idx != want && !(want < 0 && idx == len(j.Files[fi].Patches)) {
				return false
			}
		}
		return true
	}
	switch j.Phase {
	case strictPhasePrepared:
		if !allState(0) {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("PREPARED journal but cache files are not in original state"))
		}
		if problems := restoreStrictJournalModes(dir, j, fs); len(problems) > 0 {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("restore modes: %s", strings.Join(problems, "; ")))
		}
		if err := cleanupStrictJournal(dir, j.TransactionID, fs); err != nil {
			return fmt.Errorf("CRITICAL: PREPARED transaction verified original but clearing journal failed: %w", err)
		}
		return nil
	case strictPhaseApplying, strictPhaseRollingBack:
		if j.Phase == strictPhaseApplying {
			j.Phase = strictPhaseRollingBack
			if err := persistStrictJournal(dir, j, fs); err != nil {
				return fmt.Errorf("CRITICAL: persist ROLLING_BACK before recovery failed: %w", err)
			}
		}
		if problems := restoreStrictJournalToOriginal(dir, j, states, fs); len(problems) > 0 {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("CRITICAL severe recovery rollback failure: %s", strings.Join(problems, "; ")))
		}
		if problems := restoreStrictJournalModes(dir, j, fs); len(problems) > 0 {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("CRITICAL severe recovery failure restoring modes: %s", strings.Join(problems, "; ")))
		}
		if err := verifyStrictJournalTerminalState(dir, j, false, fs); err != nil {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("CRITICAL severe recovery verification failure: %w", err))
		}
		j.Phase = strictPhaseRolledBack
		if err := persistStrictJournal(dir, j, fs); err != nil {
			return fmt.Errorf("CRITICAL: rollback restored and verified all files, but persisting ROLLED_BACK failed: %w", err)
		}
		if err := cleanupStrictJournal(dir, j.TransactionID, fs); err != nil {
			return fmt.Errorf("CRITICAL: ROLLED_BACK persisted but clearing journal failed: %w", err)
		}
		return nil
	case strictPhaseCommitted:
		if !allState(-1) {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("COMMITTED journal but cache files are not all in target state"))
		}
		if problems := restoreStrictJournalModes(dir, j, fs); len(problems) > 0 {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("restore modes: %s", strings.Join(problems, "; ")))
		}
		if err := cleanupStrictJournal(dir, j.TransactionID, fs); err != nil {
			return fmt.Errorf("CRITICAL: COMMITTED transaction verified target but clearing journal failed: %w", err)
		}
		return nil
	case strictPhaseRolledBack:
		if !allState(0) {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("ROLLED_BACK journal but cache files are not all in original state"))
		}
		if problems := restoreStrictJournalModes(dir, j, fs); len(problems) > 0 {
			return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("restore modes: %s", strings.Join(problems, "; ")))
		}
		if err := cleanupStrictJournal(dir, j.TransactionID, fs); err != nil {
			return fmt.Errorf("CRITICAL: ROLLED_BACK transaction verified original but clearing journal failed: %w", err)
		}
		return nil
	}
	return fmt.Errorf("CRITICAL: invalid transaction journal phase %q", j.Phase)
}

// handleStrictCommitFailure persists ROLLING_BACK, restores every modified target file to
// its original bytes with read-back and full-file SHA-256 verification, persists
// ROLLED_BACK, and clears the journal. If any step fails it persists RECOVERY_REQUIRED and
// reports a CRITICAL severe failure.
func handleStrictCommitFailure(dir string, j *strictJournal, fs cacheTxFS, commitErr error) error {
	states, err := inspectStrictJournalFiles(dir, j, fs)
	if err != nil {
		return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("%v; rollback state inspection failed: %w", commitErr, err))
	}
	j.Phase = strictPhaseRollingBack
	if err := persistStrictJournal(dir, j, fs); err != nil {
		return fmt.Errorf("%v; CRITICAL: persist ROLLING_BACK failed, journal left for recovery: %w", commitErr, err)
	}
	if problems := restoreStrictJournalToOriginal(dir, j, states, fs); len(problems) > 0 {
		return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("%v; CRITICAL severe rollback failure: %s", commitErr, strings.Join(problems, "; ")))
	}
	if problems := restoreStrictJournalModes(dir, j, fs); len(problems) > 0 {
		return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("%v; CRITICAL severe rollback failure restoring modes: %s", commitErr, strings.Join(problems, "; ")))
	}
	if err := verifyStrictJournalTerminalState(dir, j, false, fs); err != nil {
		return markStrictRecoveryRequired(dir, j, fs, fmt.Errorf("%v; CRITICAL severe rollback verification failure: %w", commitErr, err))
	}
	j.Phase = strictPhaseRolledBack
	if err := persistStrictJournal(dir, j, fs); err != nil {
		return fmt.Errorf("%v; rollback restored all modified files and SHA-256 verified, but persisting ROLLED_BACK failed: %w", commitErr, err)
	}
	if err := cleanupStrictJournal(dir, j.TransactionID, fs); err != nil {
		return fmt.Errorf("%v; rollback restored all modified files and SHA-256 verified, but clearing journal failed: %w", commitErr, err)
	}
	return fmt.Errorf("%w; rollback restored all modified files and SHA-256 verified", commitErr)
}
