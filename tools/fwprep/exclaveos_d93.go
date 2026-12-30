// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"crypto/sha256"
	"encoding/hex"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"syscall"
)

// D93 iOS 18.6.2 (22G100) ExclaveOS cryptex. The System volume's
// System/Cryptexes/ExclaveOS is a symlink to private/preboot/Cryptexes/ExclaveOS.
// R118-D2-FIX-01 only extracted the OS cryptex, leaving backboardd without
// SILManagerComponent.framework/secureindicatorassets. The image is a stored
// member of the official iPhone17,1 22G100 IPSW (BuildManifest key Ap,ExclaveOS).
const (
	d93ExclaveOSImage      = "043-18719-102.dmg.aea"
	d93ExclaveOSArchiveLen = 239075328 // ZIP member size in the 22G100 IPSW
	d93ExclaveOSPath       = "private/preboot/Cryptexes/ExclaveOS"
	d93ExclaveOSSymlink    = "System/Cryptexes/ExclaveOS"
	d93ExclaveOSLinkTarget = "../../private/preboot/Cryptexes/ExclaveOS"
	d93ExclaveOSFramework  = "System/ExclaveKit/System/Library/Frameworks/SILManagerComponent.framework"
)

// exclaveOSTreeSpec pins the complete decrypted ExclaveOS volume. The tree digest
// is SHA-256 over sorted lines:
//
//	TYPE \0 /PATH \0 oMODE \0 SIZE \0 PAYLOAD \n
//
// where TYPE is f/d/l, SIZE is the file's logical length (0 for directories),
// PAYLOAD is the file's SHA-256, a symlink's target, or empty for directories.
// Hard-linked names are separate entries and are hashed at every name, matching
// a plain directory walk of the extracted volume.
type exclaveOSTreeSpec struct {
	Entries     int
	Files       int
	Dirs        int
	Symlinks    int
	UniqueFiles int
	TotalBytes  int64
	TreeSHA256  string
}

type exclaveOSStats struct {
	Entries     int
	Files       int
	Dirs        int
	Symlinks    int
	UniqueFiles int
	TotalBytes  int64
	TreeSHA256  string
}

var d93ExclaveOSTreeSpec = exclaveOSTreeSpec{
	Entries:     1797,
	Files:       1386,
	Dirs:        411,
	Symlinks:    0,
	UniqueFiles: 813,
	TotalBytes:  584216253,
	TreeSHA256:  "db821c8b755e6c6207e8aebb21ebc772a40eaea2158df0250a3369bedce64f1e",
}

type exclaveOSTreeRow struct {
	path    string
	line    string
	typ     string
	mode    string
	size    int64
	payload string
}

func hashFileSHA256(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

// verifyExclaveOSTree checks every entry, mode, size, symlink, file hash and the
// aggregate tree digest of an extracted ExclaveOS volume root.
func verifyExclaveOSTree(root string, spec exclaveOSTreeSpec) (exclaveOSStats, error) {
	var st exclaveOSStats
	fi, err := os.Lstat(root)
	if err != nil {
		return st, fmt.Errorf("ExclaveOS tree root: %w", err)
	}
	if !fi.IsDir() || fi.Mode()&os.ModeSymlink != 0 {
		return st, fmt.Errorf("ExclaveOS tree root %s is not a directory", root)
	}
	var rows []exclaveOSTreeRow
	inodes := map[uint64]struct{}{}
	err = filepath.WalkDir(root, func(path string, d os.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if path == root {
			return nil
		}
		info, err := os.Lstat(path)
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(root, path)
		if err != nil {
			return err
		}
		slash := "/" + filepath.ToSlash(rel)
		mode := info.Mode().Perm()
		row := exclaveOSTreeRow{path: slash, mode: fmt.Sprintf("o%o", mode)}
		switch {
		case info.Mode().IsRegular():
			row.typ = "f"
			row.size = info.Size()
			row.payload, err = hashFileSHA256(path)
			if err != nil {
				return err
			}
			st.Files++
			st.TotalBytes += info.Size()
			if native, ok := info.Sys().(*syscall.Stat_t); ok {
				inodes[native.Ino] = struct{}{}
			}
		case info.IsDir():
			row.typ = "d"
		case info.Mode()&os.ModeSymlink != 0:
			row.typ = "l"
			row.payload, err = os.Readlink(path)
			if err != nil {
				return err
			}
			st.Symlinks++
		default:
			return fmt.Errorf("ExclaveOS tree has unsupported entry %s (%s)", slash, info.Mode().String())
		}
		row.line = fmt.Sprintf("%s\x00%s\x00%s\x00%d\x00%s\n", row.typ, row.path, row.mode, row.size, row.payload)
		rows = append(rows, row)
		return nil
	})
	if err != nil {
		return st, err
	}
	sort.Slice(rows, func(i, j int) bool { return rows[i].path < rows[j].path })
	h := sha256.New()
	for _, row := range rows {
		h.Write([]byte(row.line))
		switch row.typ {
		case "f":
			st.Entries++
		case "d":
			st.Dirs++
			st.Entries++
		case "l":
			st.Entries++
		}
	}
	st.UniqueFiles = len(inodes)
	st.TreeSHA256 = hex.EncodeToString(h.Sum(nil))
	var problems []string
	if st.Entries != spec.Entries {
		problems = append(problems, fmt.Sprintf("entries %d != %d", st.Entries, spec.Entries))
	}
	if st.Files != spec.Files {
		problems = append(problems, fmt.Sprintf("files %d != %d", st.Files, spec.Files))
	}
	if st.Dirs != spec.Dirs {
		problems = append(problems, fmt.Sprintf("dirs %d != %d", st.Dirs, spec.Dirs))
	}
	if st.Symlinks != spec.Symlinks {
		problems = append(problems, fmt.Sprintf("symlinks %d != %d", st.Symlinks, spec.Symlinks))
	}
	// The factory volume uses hard-linked names for 573 of its 1386 files
	// (813 unique inodes). Android may deny hard links to an app; image.go's
	// linkOrCopy then writes a complete independent copy for each name. Both
	// layouts are byte-identical at every path, so accept [UniqueFiles..Files];
	// the digest, sizes, modes and hashes above still gate exact content.
	if st.UniqueFiles < spec.UniqueFiles || st.UniqueFiles > spec.Files {
		problems = append(problems, fmt.Sprintf("unique files %d outside [%d..%d]", st.UniqueFiles, spec.UniqueFiles, spec.Files))
	}
	if st.TotalBytes != spec.TotalBytes {
		problems = append(problems, fmt.Sprintf("total bytes %d != %d", st.TotalBytes, spec.TotalBytes))
	}
	if st.TreeSHA256 != spec.TreeSHA256 {
		problems = append(problems, fmt.Sprintf("tree sha256 %s != %s", st.TreeSHA256, spec.TreeSHA256))
	}
	if len(problems) > 0 {
		return st, fmt.Errorf("D93 ExclaveOS tree verification failed: %v", problems)
	}
	return st, nil
}

// verifyExclaveOSSymlink checks the System volume's ExclaveOS link. The symlink
// is part of the extracted System volume, not something this repair creates.
func verifyExclaveOSSymlink(root string) error {
	link := filepath.Join(root, filepath.FromSlash(d93ExclaveOSSymlink))
	fi, err := os.Lstat(link)
	if err != nil {
		return fmt.Errorf("System volume's %s link: %w", d93ExclaveOSSymlink, err)
	}
	if fi.Mode()&os.ModeSymlink == 0 {
		return fmt.Errorf("System volume's %s is not a symbolic link", d93ExclaveOSSymlink)
	}
	target, err := os.Readlink(link)
	if err != nil {
		return fmt.Errorf("read %s: %w", d93ExclaveOSSymlink, err)
	}
	if filepath.ToSlash(target) != d93ExclaveOSLinkTarget {
		return fmt.Errorf("System volume's %s points to %q, want %q", d93ExclaveOSSymlink, target, d93ExclaveOSLinkTarget)
	}
	return nil
}

// ensureExclaveOSTree restores a missing ExclaveOS tree at target. An existing
// tree is verified against the complete factory manifest and never overwritten:
// if it is invalid, this fails closed so the owner can inspect it. A new tree is
// unpacked into a sibling staging directory, verified in full, then renamed into
// place, so there is never a partially written target.
func ensureExclaveOSTree(target string, spec exclaveOSTreeSpec, openExtractor func() (func(string) error, error)) (bool, exclaveOSStats, error) {
	var zero exclaveOSStats
	if fi, err := os.Lstat(target); err == nil {
		if !fi.IsDir() || fi.Mode()&os.ModeSymlink != 0 {
			return false, zero, fmt.Errorf("existing ExclaveOS path %s is not a directory (not overwriting)", target)
		}
		st, err := verifyExclaveOSTree(target, spec)
		if err != nil {
			return false, zero, fmt.Errorf("existing ExclaveOS tree is not the verified D93 factory tree (not overwriting): %w", err)
		}
		return false, st, nil
	} else if !os.IsNotExist(err) {
		return false, zero, fmt.Errorf("inspect ExclaveOS target: %w", err)
	}
	extractTo, err := openExtractor()
	if err != nil {
		return false, zero, err
	}
	parent := filepath.Dir(target)
	if err := os.MkdirAll(parent, 0o755); err != nil {
		return false, zero, err
	}
	staging := target + ".new"
	if err := os.RemoveAll(staging); err != nil {
		return false, zero, fmt.Errorf("remove stale ExclaveOS staging: %w", err)
	}
	committed := false
	defer func() {
		if !committed {
			os.RemoveAll(staging)
		}
	}()
	if err := extractTo(staging); err != nil {
		return false, zero, fmt.Errorf("extract ExclaveOS: %w", err)
	}
	if _, err := verifyExclaveOSTree(staging, spec); err != nil {
		return false, zero, fmt.Errorf("staged ExclaveOS: %w", err)
	}
	if err := os.Rename(staging, target); err != nil {
		return false, zero, fmt.Errorf("commit ExclaveOS: %w", err)
	}
	committed = true
	st, err := verifyExclaveOSTree(target, spec)
	if err != nil {
		return false, zero, fmt.Errorf("committed ExclaveOS: %w", err)
	}
	return true, st, nil
}

// ensureD93ExclaveOS verifies the System link and either verifies the existing
// factory ExclaveOS tree or restores it from the D93 firmware's AEA image.
func ensureD93ExclaveOS(root string, open func(string) (*image, error)) (bool, exclaveOSStats, error) {
	if err := verifyExclaveOSSymlink(root); err != nil {
		return false, exclaveOSStats{}, err
	}
	target := filepath.Join(root, filepath.FromSlash(d93ExclaveOSPath))
	restored, st, err := ensureExclaveOSTree(target, d93ExclaveOSTreeSpec, func() (func(string) error, error) {
		im, err := open(d93ExclaveOSImage)
		if err != nil {
			return nil, err
		}
		return func(dest string) error {
			defer im.Close()
			return extract(im, "", dest, extractOptions{}, nil)
		}, nil
	})
	if err != nil {
		return restored, st, err
	}
	if restored {
		fmt.Println("EXCLAVEOS_ACTION=RESTORED")
	} else {
		fmt.Println("EXCLAVEOS_ACTION=VERIFIED_EXISTING")
	}
	fmt.Println("D93_EXCLAVEOS_POLICY=VERIFIED_FACTORY_TREE")
	fmt.Printf("EXCLAVEOS_SOURCE=%s\n", d93ExclaveOSImage)
	fmt.Printf("EXCLAVEOS_ENTRIES=%d\n", st.Entries)
	fmt.Printf("EXCLAVEOS_FILES=%d\n", st.Files)
	fmt.Printf("EXCLAVEOS_DIRS=%d\n", st.Dirs)
	fmt.Printf("EXCLAVEOS_UNIQUE_FILES=%d\n", st.UniqueFiles)
	fmt.Printf("EXCLAVEOS_TOTAL_BYTES=%d\n", st.TotalBytes)
	fmt.Printf("EXCLAVEOS_TREE_SHA256=%s\n", st.TreeSHA256)
	fmt.Println("EXCLAVEOS_INTEGRITY=PASS")
	return restored, st, nil
}

// verifyD93ExclaveOS is the boot-guard check: both the System link and the full
// extracted tree must be the verified D93 factory ExclaveOS volume.
func verifyD93ExclaveOSWithSpec(root string, spec exclaveOSTreeSpec) (exclaveOSStats, error) {
	var zero exclaveOSStats
	if err := verifyExclaveOSSymlink(root); err != nil {
		return zero, err
	}
	target := filepath.Join(root, filepath.FromSlash(d93ExclaveOSPath))
	fi, err := os.Lstat(target)
	if err != nil {
		return zero, fmt.Errorf("D93 ExclaveOS tree missing: %w", err)
	}
	if !fi.IsDir() || fi.Mode()&os.ModeSymlink != 0 {
		return zero, fmt.Errorf("D93 ExclaveOS path %s is not a directory", target)
	}
	return verifyExclaveOSTree(target, spec)
}

// verifyD93ExclaveOS is the boot-guard check: both the System link and the full
// extracted tree must be the verified D93 factory ExclaveOS volume.
func verifyD93ExclaveOS(root string) error {
	st, err := verifyD93ExclaveOSWithSpec(root, d93ExclaveOSTreeSpec)
	if err != nil {
		return err
	}
	fmt.Printf("verify: ExclaveOS ok (%d entries, %d bytes, sha256 %s)\n", st.Entries, st.TotalBytes, st.TreeSHA256)
	return nil
}

func openFirmwareImage(firmware string) func(string) (*image, error) {
	return func(name string) (*image, error) {
		return openImage(filepath.Join(firmware, name))
	}
}

func exclaveosCmd(args []string) error {
	fl := flag.NewFlagSet("exclaveos", flag.ExitOnError)
	firmware := fl.String("firmware", "", "directory holding the downloaded D93 ExclaveOS AEA and its .key")
	root := fl.String("root", "", "existing D93 root")
	device := fl.String("device", "iPhone17,1-ios18", "the device the firmware is for (only iPhone17,1-ios18 has ExclaveOS)")
	fl.Parse(args)
	if *root == "" || *firmware == "" || fl.NArg() != 0 {
		usage()
	}
	if *device != "iPhone17,1-ios18" {
		return fmt.Errorf("ExclaveOS repair is only defined for D93 iPhone17,1-ios18, not %q", *device)
	}
	if st, err := os.Stat(*root); err != nil || !st.IsDir() {
		return fmt.Errorf("root %s is not an existing directory", *root)
	}
	if _, _, err := ensureD93ExclaveOS(*root, openFirmwareImage(*firmware)); err != nil {
		return err
	}
	fmt.Println("exclaveos: ok")
	return nil
}
