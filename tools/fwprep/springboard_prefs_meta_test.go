package main

import (
	"bytes"
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"

	"github.com/blacktop/go-plist"
	"golang.org/x/sys/unix"
)

func testXattrName() string {
	if runtime.GOOS == "linux" {
		return "user.idroid.r1186.test"
	}
	return "com.idroid.r1186.test"
}

func TestSpringBoardPrefsPreservesMetadata(t *testing.T) {
	root := t.TempDir()
	path := filepath.Join(root, springBoardPrefsPath)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	original, err := plist.Marshal(map[string]any{"SBDontLockEver": false, "Keep": "yes"}, plist.XMLFormat)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, original, 0o600); err != nil {
		t.Fatal(err)
	}
	name, value := testXattrName(), []byte("keep-me")
	if err := unix.Setxattr(path, name, value, 0); err != nil {
		t.Fatalf("set test xattr: %v", err)
	}
	atime := time.Unix(1700000000, 123456000)
	mtime := time.Unix(1700000123, 654321000)
	if err := os.Chtimes(path, atime, mtime); err != nil {
		t.Fatal(err)
	}
	before, err := os.Lstat(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := syncSpringBoardPrefs(root, "yes", false, false, writeFileAtomicPreserve); err != nil {
		t.Fatal(err)
	}
	after, err := os.Lstat(path)
	if err != nil {
		t.Fatal(err)
	}
	if os.SameFile(before, after) {
		t.Fatal("file was not atomically replaced")
	}
	if after.Mode() != before.Mode() {
		t.Fatalf("mode changed: %v -> %v", before.Mode(), after.Mode())
	}
	bu, bg := fileOwner(before)
	au, ag := fileOwner(after)
	if au != bu || ag != bg {
		t.Fatalf("owner changed: %d:%d -> %d:%d", bu, bg, au, ag)
	}
	bat, bmt := fileTimes(before)
	aAt, aMt := fileTimes(after)
	if !aMt.Equal(bmt) || !aAt.Equal(bat) {
		t.Fatalf("timestamps changed: atime %v -> %v, mtime %v -> %v", bat, aAt, bmt, aMt)
	}
	got, found, err := readOneXattr(path, name)
	if err != nil || !found || !bytes.Equal(got, value) {
		t.Fatalf("xattr not preserved: found=%v got=%q err=%v", found, got, err)
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	if _, err := plist.Unmarshal(raw, &doc); err != nil || doc["Keep"] != "yes" ||
		doc[islandFillKey] != true || doc["SBDontLockEver"] != false {
		t.Fatalf("unexpected updated plist: %#v err=%v", doc, err)
	}
}

func TestAtomicPreserveWriteFailureKeepsOriginal(t *testing.T) {
	if os.Geteuid() == 0 {
		t.Skip("root can write a read-only directory")
	}
	dir := t.TempDir()
	path := filepath.Join(dir, "plist")
	original := []byte("original")
	if err := os.WriteFile(path, original, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Chmod(dir, 0o555); err != nil {
		t.Fatal(err)
	}
	defer os.Chmod(dir, 0o755)
	if err := writeFileAtomicPreserve(path, []byte("replacement"), 0o644); err == nil {
		t.Fatal("write into read-only directory unexpectedly succeeded")
	}
	if err := os.Chmod(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(path)
	if err != nil || !bytes.Equal(raw, original) {
		t.Fatalf("original changed after failed write: %q err=%v", raw, err)
	}
}
