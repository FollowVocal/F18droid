// SPDX-License-Identifier: GPL-3.0-or-later

//go:build darwin || linux || android

package main

import (
	"bytes"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"golang.org/x/sys/unix"
)

type fileMeta struct {
	mode   os.FileMode
	uid    int
	gid    int
	atime  time.Time
	mtime  time.Time
	xattrs map[string][]byte
}

func captureFileMeta(path string, info os.FileInfo) (fileMeta, error) {
	uid, gid := fileOwner(info)
	atime, mtime := fileTimes(info)
	xattrs, err := readXattrs(path)
	if err != nil {
		return fileMeta{}, fmt.Errorf("read extended attributes: %w", err)
	}
	return fileMeta{mode: info.Mode(), uid: uid, gid: gid, atime: atime, mtime: mtime, xattrs: xattrs}, nil
}

func applyFileMeta(path string, meta fileMeta) error {
	// chown first: chmod after a chown so setuid/setgid bits are not cleared by the kernel.
	if os.Geteuid() != meta.uid || os.Getegid() != meta.gid {
		if err := os.Chown(path, meta.uid, meta.gid); err != nil {
			return fmt.Errorf("chown %d:%d: %w", meta.uid, meta.gid, err)
		}
	}
	if err := os.Chmod(path, meta.mode); err != nil {
		return fmt.Errorf("chmod %v: %w", meta.mode, err)
	}
	if err := copyXattrs(path, meta.xattrs); err != nil {
		return fmt.Errorf("copy extended attributes: %w", err)
	}
	// Rename changes ctime and inode; atime/mtime (and ACLs stored as xattrs) are preserved.
	if err := os.Chtimes(path, meta.atime, meta.mtime); err != nil {
		return fmt.Errorf("restore timestamps: %w", err)
	}
	return nil
}

func writeFileAtomicPreserve(path string, data []byte, mode os.FileMode) error {
	info, err := os.Lstat(path)
	mustExist := err == nil
	if err != nil && !os.IsNotExist(err) {
		return err
	}
	var meta fileMeta
	if mustExist {
		if !info.Mode().IsRegular() {
			return fmt.Errorf("%s: expected a regular file", path)
		}
		meta, err = captureFileMeta(path, info)
		if err != nil {
			return err
		}
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), filepath.Base(path)+".tmp-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	_, writeErr := tmp.Write(data)
	var syncErr error
	if writeErr == nil {
		syncErr = tmp.Sync()
	}
	closeErr := tmp.Close()
	if writeErr != nil {
		return writeErr
	}
	if syncErr != nil {
		return syncErr
	}
	if closeErr != nil {
		return closeErr
	}
	if mustExist {
		if err := applyFileMeta(tmp.Name(), meta); err != nil {
			return err
		}
	} else if err := os.Chmod(tmp.Name(), mode); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), path)
}

func readXattrs(path string) (map[string][]byte, error) {
	sz, err := unix.Listxattr(path, nil)
	if err != nil {
		if errors.Is(err, unix.ENOTSUP) || errors.Is(err, unix.ENODATA) {
			return nil, nil
		}
		return nil, err
	}
	if sz <= 0 {
		return nil, nil
	}
	buf := make([]byte, sz)
	sz, err = unix.Listxattr(path, buf)
	if err != nil {
		return nil, err
	}
	out := make(map[string][]byte)
	for _, name := range bytes.Split(buf[:sz], []byte{0}) {
		if len(name) == 0 {
			continue
		}
		value, found, err := readOneXattr(path, string(name))
		if err != nil {
			return nil, fmt.Errorf("%s: %w", name, err)
		}
		if found {
			out[string(name)] = value
		}
	}
	return out, nil
}

func readOneXattr(path, name string) ([]byte, bool, error) {
	for attempt := 0; attempt < 4; attempt++ {
		sz, err := unix.Getxattr(path, name, nil)
		if err != nil {
			if isNoAttr(err) || errors.Is(err, unix.ENOTSUP) {
				return nil, false, nil
			}
			return nil, false, err
		}
		if sz == 0 {
			return []byte{}, true, nil
		}
		buf := make([]byte, sz)
		n, err := unix.Getxattr(path, name, buf)
		if err != nil {
			if errors.Is(err, unix.ERANGE) {
				continue
			}
			if isNoAttr(err) {
				return nil, false, nil
			}
			return nil, false, err
		}
		return buf[:n], true, nil
	}
	return nil, false, unix.ERANGE
}

func copyXattrs(path string, want map[string][]byte) error {
	for name, value := range want {
		have, found, err := readOneXattr(path, name)
		if err != nil {
			return fmt.Errorf("read %s: %w", name, err)
		}
		if found && bytes.Equal(have, value) {
			continue
		}
		if err := unix.Setxattr(path, name, value, 0); err != nil {
			return fmt.Errorf("set %s: %w", name, err)
		}
	}
	return nil
}
