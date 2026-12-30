// SPDX-License-Identifier: GPL-3.0-or-later

//go:build linux || android

package main

import (
	"errors"
	"os"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

func fileOwner(info os.FileInfo) (int, int) {
	st := info.Sys().(*syscall.Stat_t)
	return int(st.Uid), int(st.Gid)
}

func fileTimes(info os.FileInfo) (time.Time, time.Time) {
	st := info.Sys().(*syscall.Stat_t)
	return time.Unix(st.Atim.Sec, st.Atim.Nsec),
		time.Unix(st.Mtim.Sec, st.Mtim.Nsec)
}

func isNoAttr(err error) bool {
	return errors.Is(err, unix.ENODATA)
}
