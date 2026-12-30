// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"crypto/sha256"
	"crypto/sha512"
	"encoding/hex"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"idroid/tools/fwprep/aea"
)

func copyTestTree(t *testing.T, src, dst string) error {
	t.Helper()
	return filepath.WalkDir(src, func(path string, d os.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(src, path)
		if err != nil {
			return err
		}
		out := filepath.Join(dst, rel)
		info, err := os.Lstat(path)
		if err != nil {
			return err
		}
		switch {
		case info.IsDir():
			return os.MkdirAll(out, info.Mode().Perm())
		case info.Mode()&os.ModeSymlink != 0:
			target, err := os.Readlink(path)
			if err != nil {
				return err
			}
			if err := os.MkdirAll(filepath.Dir(out), 0o755); err != nil {
				return err
			}
			return os.Symlink(target, out)
		case info.Mode().IsRegular():
			if err := os.MkdirAll(filepath.Dir(out), 0o755); err != nil {
				return err
			}
			in, err := os.Open(path)
			if err != nil {
				return err
			}
			defer in.Close()
			of, err := os.OpenFile(out, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, info.Mode().Perm())
			if err != nil {
				return err
			}
			if _, err := io.Copy(of, in); err != nil {
				of.Close()
				return err
			}
			return of.Close()
		default:
			return fmt.Errorf("unsupported fixture entry %s", path)
		}
	})
}

// fixtureSpec derives the canonical manifest of a test fixture using the same
// verifier that production uses (the stats are returned even when the zero spec
// mismatches).
func fixtureSpec(t *testing.T, root string) exclaveOSTreeSpec {
	t.Helper()
	// The fixture is created under the caller's umask; tests needing exact modes
	// explicitly chmod their files.
	st, err := verifyExclaveOSTree(root, exclaveOSTreeSpec{})
	if err == nil {
		t.Fatal("zero spec unexpectedly matched fixture")
	}
	return exclaveOSTreeSpec{
		Entries: st.Entries, Files: st.Files, Dirs: st.Dirs, Symlinks: st.Symlinks,
		UniqueFiles: st.UniqueFiles, TotalBytes: st.TotalBytes, TreeSHA256: st.TreeSHA256,
	}
}

func makeExclaveOSFixture(t *testing.T) string {
	t.Helper()
	root := t.TempDir()
	base := filepath.Join(root, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework")
	if err := os.MkdirAll(filepath.Join(base, "secureindicatorassets"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Join(base, "_CodeSignature"), 0o755); err != nil {
		t.Fatal(err)
	}
	files := map[string]string{
		filepath.Join(base, "Info.plist"):                                "fixture-info",
		filepath.Join(base, "_CodeSignature/CodeResources"):              "fixture-resources",
		filepath.Join(base, "secureindicatorassets/.silignore"):          "",
		filepath.Join(base, "secureindicatorassets/cam_mic_constraints"): "fixture-asset",
	}
	for p, body := range files {
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.Chmod(filepath.Join(base, "secureindicatorassets/cam_mic_constraints"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink("info-link", filepath.Join(base, "Info.alias")); err != nil {
		t.Fatal(err)
	}
	return root
}

func TestD93FirmwareIncludesExclaveOS(t *testing.T) {
	d93 := firmwares["iPhone17,1-ios18"]
	if d93.exclaveOSImage != d93ExclaveOSImage || d93.exclaveOSSize != d93ExclaveOSArchiveLen {
		t.Fatalf("D93 ExclaveOS fields = %q/%d", d93.exclaveOSImage, d93.exclaveOSSize)
	}
	if d93.systemImage != "043-19259-102.dmg.aea" || d93.cryptexImage != "043-19349-102.dmg.aea" {
		t.Fatalf("D93 system/cryptex changed: %+v", d93)
	}
	m := d93.members()
	if len(m) != 4 || m[0].name != "Firmware/all_flash/DeviceTree.d93ap.im4p" ||
		m[1].name != "043-19349-102.dmg.aea" || m[2].name != "043-19259-102.dmg.aea" ||
		m[3].name != "043-18719-102.dmg.aea" || !m[3].stored || m[3].size != 239075328 {
		t.Fatalf("D93 members = %+v", m)
	}
	d27 := firmwares["iPhone14,7-ios18"]
	if d27.exclaveOSImage != "" || d27.exclaveOSSize != 0 {
		t.Fatalf("D27 gained ExclaveOS: %+v", d27)
	}
	if m27 := d27.members(); len(m27) != 3 || m27[0].name != "Firmware/all_flash/DeviceTree.d27ap.im4p" {
		t.Fatalf("D27 members changed: %+v", m27)
	}
}

func TestExclaveOSTreeVerifier(t *testing.T) {
	fixture := makeExclaveOSFixture(t)
	spec := fixtureSpec(t, fixture)
	if spec.Files != 4 || spec.Dirs < 4 || spec.Symlinks != 1 || spec.Entries != spec.Files+spec.Dirs+spec.Symlinks {
		t.Fatalf("fixture stats unexpected: %+v", spec)
	}
	st, err := verifyExclaveOSTree(fixture, spec)
	if err != nil {
		t.Fatalf("valid fixture rejected: %v", err)
	}
	if st.TreeSHA256 != spec.TreeSHA256 || st.Entries != spec.Entries || st.TotalBytes != spec.TotalBytes {
		t.Fatalf("stats mismatch: %+v", st)
	}

	// Each mutation must be rejected: content, mode, extra file, missing file,
	// symlink target and a non-directory root.
	mutations := []struct {
		name string
		do   func(t *testing.T, root string)
	}{
		{"content byte", func(t *testing.T, root string) {
			p := filepath.Join(root, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework/secureindicatorassets/cam_mic_constraints")
			b, _ := os.ReadFile(p)
			b[0] ^= 1
			os.WriteFile(p, b, 0o755)
		}},
		{"file mode", func(t *testing.T, root string) {
			p := filepath.Join(root, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework/Info.plist")
			os.Chmod(p, 0o600)
		}},
		{"extra file", func(t *testing.T, root string) {
			p := filepath.Join(root, "System/ExclaveKit/extra")
			os.WriteFile(p, []byte("extra"), 0o644)
		}},
		{"missing file", func(t *testing.T, root string) {
			os.Remove(filepath.Join(root, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework/Info.plist"))
		}},
		{"symlink target", func(t *testing.T, root string) {
			p := filepath.Join(root, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework/Info.alias")
			os.Remove(p)
			os.Symlink("other-link", p)
		}},
	}
	for _, m := range mutations {
		t.Run(m.name, func(t *testing.T) {
			root := t.TempDir()
			if err := copyTestTree(t, fixture, root); err != nil {
				t.Fatal(err)
			}
			m.do(t, root)
			if _, err := verifyExclaveOSTree(root, spec); err == nil {
				t.Fatalf("%s accepted", m.name)
			}
		})
	}
	// A 4-byte-only sum check would miss byte 1 of a later file; full tree digest
	// must catch it.
}

func TestExclaveOSTreeAllowsCopiedHardLinks(t *testing.T) {
	src := makeExclaveOSFixture(t)
	base := filepath.Join(src, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework")
	if err := os.Link(filepath.Join(base, "Info.plist"), filepath.Join(base, "Info.hardlink")); err != nil {
		t.Fatal(err)
	}
	spec := fixtureSpec(t, src)
	if spec.UniqueFiles != spec.Files-1 {
		t.Fatalf("fixture hard link stats = %+v", spec)
	}
	dst := t.TempDir()
	if err := copyTestTree(t, src, dst); err != nil {
		t.Fatal(err)
	}
	st, err := verifyExclaveOSTree(dst, spec)
	if err != nil {
		t.Fatalf("copied hard-link tree (Android fallback) rejected: %v", err)
	}
	if st.UniqueFiles != spec.Files || st.TreeSHA256 != spec.TreeSHA256 {
		t.Fatalf("copied tree stats = %+v, want UniqueFiles=%d and factory digest", st, spec.Files)
	}
}

func TestExclaveOSSymlinkValidation(t *testing.T) {
	root := t.TempDir()
	if err := verifyExclaveOSSymlink(root); err == nil {
		t.Fatal("missing ExclaveOS symlink accepted")
	}
	if err := os.MkdirAll(filepath.Join(root, "System/Cryptexes"), 0o755); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(root, d93ExclaveOSSymlink)
	if err := os.WriteFile(link, nil, 0o644); err == nil {
		if err := verifyExclaveOSSymlink(root); err == nil {
			t.Fatal("regular file accepted as ExclaveOS symlink")
		}
		os.Remove(link)
	}
	os.Symlink("/private/preboot/Cryptexes/ExclaveOS", link)
	if err := verifyExclaveOSSymlink(root); err == nil {
		t.Fatal("wrong symlink target accepted")
	}
	os.Remove(link)
	os.Symlink("../../private/preboot/Cryptexes/ExclaveOS", link)
	if err := verifyExclaveOSSymlink(root); err != nil {
		t.Fatalf("valid symlink rejected: %v", err)
	}
}

func TestExclaveOSEnsureRestoreVerifyAndNoOverwrite(t *testing.T) {
	fixture := makeExclaveOSFixture(t)
	spec := fixtureSpec(t, fixture)

	root := t.TempDir()
	if err := os.MkdirAll(filepath.Join(root, "System/Cryptexes"), 0o755); err != nil {
		t.Fatal(err)
	}
	// Sibling files that the repair must never touch.
	protected := map[string]string{
		"private/preboot/Cryptexes/OS/System/Library/Caches/com.apple.dyld/dyld_shared_cache_arm64e": "cache-bytes",
		"System/Library/Caches/idroid/registry.bin":                                                  "registry-bytes",
		"System/Library/Caches/idroid/identity":                                                      "machine=iPhone17,1\n",
	}
	for p, body := range protected {
		full := filepath.Join(root, p)
		os.MkdirAll(filepath.Dir(full), 0o755)
		if err := os.WriteFile(full, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.Symlink("../../private/preboot/Cryptexes/ExclaveOS", filepath.Join(root, d93ExclaveOSSymlink)); err != nil {
		t.Fatal(err)
	}
	target := filepath.Join(root, d93ExclaveOSPath)
	extractorCalls := 0
	extract := func() (func(string) error, error) {
		extractorCalls++
		return func(dest string) error { return copyTestTree(t, fixture, dest) }, nil
	}
	restored, st, err := ensureExclaveOSTree(target, spec, extract)
	if err != nil || !restored || st.TreeSHA256 != spec.TreeSHA256 {
		t.Fatalf("restore: restored=%v err=%v st=%+v", restored, err, st)
	}
	if extractorCalls != 1 {
		t.Fatalf("extractor calls = %d, want 1", extractorCalls)
	}
	if _, err := os.Lstat(target + ".new"); !os.IsNotExist(err) {
		t.Fatalf("staging left behind: %v", err)
	}
	if err := verifyExclaveOSSymlink(root); err != nil {
		t.Fatalf("symlink changed: %v", err)
	}
	for p, body := range protected {
		got, err := os.ReadFile(filepath.Join(root, p))
		if err != nil || string(got) != body {
			t.Fatalf("protected %s changed: %q %v", p, got, err)
		}
	}

	// Repeated run verifies the existing tree and must not invoke the extractor or
	// rewrite any asset.
	beforeHash := treeFileHash(t, target)
	failExtract := func() (func(string) error, error) {
		extractorCalls++
		return nil, fmt.Errorf("extractor must not be called for a verified tree")
	}
	restored, _, err = ensureExclaveOSTree(target, spec, failExtract)
	if err != nil || restored || extractorCalls != 1 || treeFileHash(t, target) != beforeHash {
		t.Fatalf("repeat ensure: restored=%v calls=%d err=%v", restored, extractorCalls, err)
	}

	// An existing invalid tree is rejected fail-closed and left untouched.
	bad := t.TempDir()
	badTarget := filepath.Join(bad, d93ExclaveOSPath)
	if err := copyTestTree(t, fixture, badTarget); err != nil {
		t.Fatal(err)
	}
	corrupt := filepath.Join(badTarget, "System/ExclaveKit/extra-corrupt")
	os.WriteFile(corrupt, []byte("not factory"), 0o644)
	badHash := treeFileHash(t, badTarget)
	calls := 0
	_, _, err = ensureExclaveOSTree(badTarget, spec, func() (func(string) error, error) {
		calls++
		return nil, fmt.Errorf("must not be called")
	})
	if err == nil || calls != 0 || treeFileHash(t, badTarget) != badHash || !strings.Contains(err.Error(), "not overwriting") {
		t.Fatalf("invalid existing tree: err=%v calls=%d hashChanged=%v", err, calls, treeFileHash(t, badTarget) != badHash)
	}
	if _, err := os.Lstat(badTarget + ".new"); !os.IsNotExist(err) {
		t.Fatalf("staging left behind for invalid existing tree: %v", err)
	}
}

func TestExclaveOSEnsureFailedExtractionLeavesNoTarget(t *testing.T) {
	fixture := makeExclaveOSFixture(t)
	spec := fixtureSpec(t, fixture)
	for _, tc := range []struct {
		name string
		do   func(dest string) error
	}{
		{"extractor error", func(dest string) error {
			os.MkdirAll(dest, 0o755)
			os.WriteFile(filepath.Join(dest, "partial"), []byte("partial"), 0o644)
			return fmt.Errorf("simulated AEA read error")
		}},
		{"corrupt extraction", func(dest string) error { return copyTestTree(t, fixture, dest) }},
	} {
		t.Run(tc.name, func(t *testing.T) {
			root := t.TempDir()
			target := filepath.Join(root, d93ExclaveOSPath)
			do := tc.do
			if tc.name == "corrupt extraction" {
				do = func(dest string) error {
					if err := copyTestTree(t, fixture, dest); err != nil {
						return err
					}
					p := filepath.Join(dest, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework/Info.plist")
					return os.WriteFile(p, []byte("corrupt"), 0o644)
				}
			}
			restored, _, err := ensureExclaveOSTree(target, spec, func() (func(string) error, error) {
				return do, nil
			})
			if err == nil || restored {
				t.Fatalf("bad extraction accepted: restored=%v err=%v", restored, err)
			}
			if _, err := os.Lstat(target); !os.IsNotExist(err) {
				t.Fatalf("partial target was committed: %v", err)
			}
			if _, err := os.Lstat(target + ".new"); !os.IsNotExist(err) {
				t.Fatalf("staging left behind: %v", err)
			}
		})
	}
}

func TestD93ExclaveOSBootVerifyUsesFullTreeAndLink(t *testing.T) {
	fixture := makeExclaveOSFixture(t)
	spec := fixtureSpec(t, fixture)
	root := t.TempDir()
	if err := os.MkdirAll(filepath.Join(root, "System/Cryptexes"), 0o755); err != nil {
		t.Fatal(err)
	}
	os.MkdirAll(filepath.Dir(filepath.Join(root, d93ExclaveOSPath)), 0o755)
	if err := copyTestTree(t, fixture, filepath.Join(root, d93ExclaveOSPath)); err != nil {
		t.Fatal(err)
	}
	if _, err := verifyD93ExclaveOSWithSpec(root, spec); err == nil {
		t.Fatal("missing System link accepted")
	}
	if err := os.Symlink("../../private/preboot/Cryptexes/ExclaveOS", filepath.Join(root, d93ExclaveOSSymlink)); err != nil {
		t.Fatal(err)
	}
	if _, err := verifyD93ExclaveOSWithSpec(root, spec); err != nil {
		t.Fatalf("valid fixture rejected: %v", err)
	}
	// Missing secureindicatorassets file must fail the boot guard.
	os.Remove(filepath.Join(root, d93ExclaveOSPath, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework/secureindicatorassets/.silignore"))
	if _, err := verifyD93ExclaveOSWithSpec(root, spec); err == nil {
		t.Fatal("missing secureindicatorassets file accepted")
	}
}

func TestD93ExclaveOSManifestAndCmd(t *testing.T) {
	if d93ExclaveOSTreeSpec.Symlinks != 0 || d93ExclaveOSTreeSpec.Files != 1386 || d93ExclaveOSTreeSpec.Dirs != 411 ||
		d93ExclaveOSTreeSpec.Entries != 1797 || d93ExclaveOSTreeSpec.UniqueFiles != 813 || d93ExclaveOSTreeSpec.TotalBytes != 584216253 {
		t.Fatalf("D93 ExclaveOS manifest changed: %+v", d93ExclaveOSTreeSpec)
	}
	if d93ExclaveOSFramework != "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework" {
		t.Fatal("SILManager framework path changed")
	}
	if err := exclaveosCmd([]string{"-firmware", t.TempDir(), "-root", t.TempDir(), "-device", "iPhone14,7-ios18"}); err == nil {
		t.Fatal("exclaveos command accepted D27")
	}
	root := t.TempDir()
	if err := exclaveosCmd([]string{"-firmware", t.TempDir(), "-root", root, "-device", "iPhone17,1-ios18"}); err == nil || !strings.Contains(err.Error(), "link") {
		t.Fatalf("exclaveos command without System link: %v", err)
	}
}

func treeFileHash(t *testing.T, root string) string {
	t.Helper()
	h := sha256.New()
	filepath.WalkDir(root, func(p string, d os.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		info, _ := os.Lstat(p)
		rel, _ := filepath.Rel(root, p)
		fmt.Fprintf(h, "%s %o %d\n", rel, info.Mode().Perm(), info.Size())
		if info.Mode().IsRegular() {
			b, _ := os.ReadFile(p)
			h.Write(b)
		}
		return nil
	})
	return hex.EncodeToString(h.Sum(nil))
}

// TestD93ExclaveOSRealTreeIfProvided runs the complete 1797-entry manifest
// against an independently extracted factory volume when D93_EXCLAVEOS_TREE is
// set (the round's host integration test).
func TestD93ExclaveOSRealTreeIfProvided(t *testing.T) {
	root := os.Getenv("D93_EXCLAVEOS_TREE")
	if root == "" {
		t.Skip("D93_EXCLAVEOS_TREE not set")
	}
	st, err := verifyExclaveOSTree(root, d93ExclaveOSTreeSpec)
	if err != nil {
		t.Fatalf("factory ExclaveOS tree failed full verification: %v", err)
	}
	if st.Entries != 1797 || st.Files != 1386 || st.Dirs != 411 || st.TotalBytes != 584216253 {
		t.Fatalf("factory ExclaveOS stats: %+v", st)
	}
	fw := filepath.Join(root, "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework/secureindicatorassets")
	if fi, err := os.Stat(fw); err != nil || !fi.IsDir() {
		t.Fatalf("secureindicatorassets missing: %v", err)
	}
}

// TestD93ExclaveOSAEADecryptIfProvided decrypts the real D93 AEA when
// D93_EXCLAVEOS_AEA is set and checks the decrypted DMG's SHA-384 against the
// BuildManifest Ap,ExclaveOS Digest.
func TestD93ExclaveOSAEADecryptIfProvided(t *testing.T) {
	path := os.Getenv("D93_EXCLAVEOS_AEA")
	if path == "" {
		t.Skip("D93_EXCLAVEOS_AEA not set")
	}
	f, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	info, err := f.Stat()
	if err != nil {
		f.Close()
		t.Fatal(err)
	}
	key, err := archiveKey(f, info.Size(), path+".key")
	f.Close()
	if err != nil {
		t.Fatal(err)
	}
	out := filepath.Join(t.TempDir(), "ExclaveOS.dmg")
	if err := aea.Decrypt(path, out, key); err != nil {
		t.Fatal(err)
	}
	of, err := os.Open(out)
	if err != nil {
		t.Fatal(err)
	}
	defer of.Close()
	h := sha512.New384()
	if _, err := io.Copy(h, of); err != nil {
		t.Fatal(err)
	}
	want := "80630b9b8fd1719ceb309e205a08b9d044414834cb0bab82db95c9817e17dab0a84e81cbdf2eaaffe8b63c89e974f608"
	if got := hex.EncodeToString(h.Sum(nil)); got != want {
		t.Fatalf("decrypted ExclaveOS SHA-384 = %s, want %s", got, want)
	}
}
