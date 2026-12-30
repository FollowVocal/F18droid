package main

import (
	"bytes"
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/blacktop/go-plist"
)

func TestSpringBoardManagedPrefs(t *testing.T) {
	for _, format := range []int{plist.XMLFormat, plist.BinaryFormat} {
		name := "xml"
		if format == plist.BinaryFormat {
			name = "binary"
		}
		t.Run(name, func(t *testing.T) {
			root := t.TempDir()
			path := filepath.Join(root, springBoardPrefsPath)
			original, err := plist.Marshal(map[string]any{"SBDontLockEver": false, "Other": []string{"keep"}}, format)
			if err != nil {
				t.Fatal(err)
			}
			if err := os.MkdirAll(filepath.Dir(path), 0755); err != nil {
				t.Fatal(err)
			}
			if err := os.WriteFile(path, original, 0600); err != nil {
				t.Fatal(err)
			}
			before, err := os.Stat(path)
			if err != nil {
				t.Fatal(err)
			}
			fail := errors.New("simulated write failure")
			if err := syncSpringBoardPrefs(root, "yes", false, false, func(string, []byte, os.FileMode) error {
				return fail
			}); !errors.Is(err, fail) {
				t.Fatalf("expected writer failure, got %v", err)
			}
			raw, err := os.ReadFile(path)
			if err != nil || !bytes.Equal(raw, original) {
				t.Fatalf("original changed on failure, err=%v", err)
			}
			if err := syncSpringBoardPrefs(root, "yes", false, false, writeFileAtomicMode); err != nil {
				t.Fatal(err)
			}
			after, err := os.Stat(path)
			if err != nil || os.SameFile(before, after) || after.Mode().Perm() != 0600 {
				t.Fatalf("not an atomic replacement preserving mode, err=%v", err)
			}
			verify := func(wantFill bool) {
				t.Helper()
				raw, err := os.ReadFile(path)
				if err != nil {
					t.Fatal(err)
				}
				var doc map[string]any
				got, err := plist.Unmarshal(raw, &doc)
				if err != nil || got != format || doc["SBDontLockEver"] != false || doc["Other"] == nil {
					t.Fatalf("lost existing settings: %#v format=%d, err=%v", doc, got, err)
				}
				value, present := doc[islandFillKey]
				if present != wantFill || (wantFill && value != true) {
					t.Fatalf("incorrect fill: %#v", doc)
				}
			}
			verify(true)
			noWrite := func(string, []byte, os.FileMode) error { t.Fatal("unexpected write"); return nil }
			if err := syncSpringBoardPrefs(root, "yes", false, false, noWrite); err != nil {
				t.Fatal(err)
			}
			if err := syncSpringBoardPrefs(root, "keep", false, false, noWrite); err != nil {
				t.Fatal(err)
			}
			if err := syncSpringBoardPrefs(root, "no", false, false, writeFileAtomicMode); err != nil {
				t.Fatal(err)
			}
			verify(false)
		})
	}
	t.Run("missing", func(t *testing.T) {
		root := t.TempDir()
		path := filepath.Join(root, springBoardPrefsPath)
		if err := syncSpringBoardPrefs(root, "no", false, false, writeFileAtomicMode); err != nil {
			t.Fatal(err)
		}
		if _, err := os.Stat(path); !os.IsNotExist(err) {
			t.Fatalf("disable created a plist: %v", err)
		}
		if err := syncSpringBoardPrefs(root, "yes", false, false, writeFileAtomicMode); err != nil {
			t.Fatal(err)
		}
		raw, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		var doc map[string]any
		if _, err := plist.Unmarshal(raw, &doc); err != nil || len(doc) != 1 || doc[islandFillKey] != true {
			t.Fatalf("expected fill only, got %#v err=%v", doc, err)
		}
	})
	t.Run("corrupt", func(t *testing.T) {
		root := t.TempDir()
		path := filepath.Join(root, springBoardPrefsPath)
		if err := os.MkdirAll(filepath.Dir(path), 0755); err != nil {
			t.Fatal(err)
		}
		bad := []byte("not a plist")
		if err := os.WriteFile(path, bad, 0600); err != nil {
			t.Fatal(err)
		}
		if err := syncSpringBoardPrefs(root, "yes", false, false, writeFileAtomicMode); err == nil {
			t.Fatal("corrupt data accepted")
		}
		raw, err := os.ReadFile(path)
		if err != nil || !bytes.Equal(raw, bad) {
			t.Fatalf("corrupt file changed, err=%v", err)
		}
	})
}
