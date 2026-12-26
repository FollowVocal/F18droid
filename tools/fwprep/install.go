// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"

	apfs "github.com/blacktop/go-apfs"
	"github.com/blacktop/go-apfs/types"
	"github.com/blacktop/go-plist"
)

// The IPSW and the members of it the app downloads, with their sizes unpacked: as in
// Device.java for the supported iPhone 14 (D27) and iPhone 16 Pro (D93) targets.
const (
	deviceTreeDir = "Firmware/all_flash/" // in the IPSW; the download keeps the base name
)

// A device's firmware: its IPSW and the members of it install reads.
type firmwareSet struct {
	ipswSize       int64
	systemImage    string
	systemSize     uint64
	cryptexImage   string // "" when the firmware has none
	cryptexSize    uint64
	exclaveOSImage string // D93 only: ExclaveOS cryptex, "" when the firmware has none
	exclaveOSSize  uint64
	deviceTree     string
	deviceTreeSize uint64
}

const phoneDevice = "iPhone14,7"

// Supported firmwares: iPhone 14 (D27) and iPhone 16 Pro (D93), both iOS 18.6.2
// (22G100). Members and unpacked sizes come from each device's own BuildManifest;
// Device.java lists the same IPSW members with their archive sizes.
var firmwares = map[string]firmwareSet{
	"iPhone14,7-ios18": {9178153651, "043-19442-102.dmg.aea", 6979321856, "043-19195-102.dmg.aea", 1677721600, "", 0, "DeviceTree.d27ap.im4p", 50862},
	"iPhone17,1-ios18": {9850511772, "043-19259-102.dmg.aea", 7180648448, "043-19349-102.dmg.aea", 1677721600, d93ExclaveOSImage, d93ExclaveOSArchiveLen, "DeviceTree.d93ap.im4p", 64712},
}

// members are what install reads of the firmware's IPSW, the device tree first; the
// large AEA images are read in place, so they must be stored, not compressed.
func (f firmwareSet) members() []ipswMember {
	m := []ipswMember{{deviceTreeDir + f.deviceTree, f.deviceTreeSize, false}}
	if f.cryptexImage != "" {
		m = append(m, ipswMember{f.cryptexImage, f.cryptexSize, true})
	}
	m = append(m, ipswMember{f.systemImage, f.systemSize, true})
	if f.exclaveOSImage != "" {
		m = append(m, ipswMember{f.exclaveOSImage, f.exclaveOSSize, true})
	}
	return m
}

const iosCacheDir = "System/Library/Caches/com.apple.dyld"

// Only filter the volume that holds the cache. On the phone, writing the symbols
// just to remove them in prepareCache would cost another 1.25 GB.
func installEntries(system bool, cacheDir string) entryFilter {
	return func(dir string, entries []apfs.Entry) []apfs.Entry {
		if system && dir == "" {
			// The APFS driver's placeholder does not belong in the root.
			return slices.DeleteFunc(entries, func(e apfs.Entry) bool { return e.Name == ".file" })
		}
		if cacheDir == "" || dir != cacheDir {
			return entries
		}
		entries = slices.DeleteFunc(entries, func(e apfs.Entry) bool {
			return e.Type == uint16(types.DT_REG) && discardCacheFile(e.Name)
		})
		// The largest subcache sorts last by name. Start it alongside the others.
		for i, e := range entries {
			if strings.HasSuffix(e.Name, ".dyldlinkedit") {
				entries[0], entries[i] = entries[i], entries[0]
				break
			}
		}
		return entries
	}
}

// Rebase and rewrite each subcache while its pages are still hot. Waiting for the
// entire volume to be written can cost a second read of several GB on a phone.
func installOptions(dest string, system bool, cacheDir string) extractOptions {
	return installOptionsWithPrep(dest, system, cacheDir, false)
}

func installOptionsWithPrep(dest string, system bool, cacheDir string, skipCachePrep bool) extractOptions {
	opts := extractOptions{filter: installEntries(system, cacheDir)}
	if cacheDir != "" && !skipCachePrep {
		prefix := filepath.Join(dest, cacheDir) + "/"
		host := HostOptions()
		opts.afterWrite = func(path string) error {
			if name, ok := strings.CutPrefix(path, prefix); ok && cacheFileName.MatchString(name) {
				return prepareCacheFile(path, host, false)
			}
			return nil
		}
	}
	return opts
}

// install makes a root ikernel boots out of the downloaded members, in `root`, which must
// not exist yet or be what an interrupted install left (it is started over).
func install(args []string) error {
	fl := flag.NewFlagSet("install", flag.ExitOnError)
	firmware := fl.String("firmware", "", "directory of the downloaded members")
	root := fl.String("root", "", "the root to make")
	ikernel := fl.String("ikernel", "", "ikernel, which runs the firmware's newfs_apfs for the disk")
	local := fl.Bool("local-ipsw", false, "read a seekable IPSW on stdin or a passed descriptor")
	socket := fl.String("local-ipsw-socket", "", "private Unix socket for IPSW descriptor")
	keep := fl.Bool("keep", false, "keep the images afterwards")
	resume := fl.Bool("resume", false, "reuse an already extracted root (skip System/Cryptex unpack)")
	device := fl.String("device", "iPhone14,7-ios18", "the device the firmware is for (iPhone14,7-ios18 or iPhone17,1-ios18)")
	fl.Parse(args)
	if *firmware == "" || *root == "" || *ikernel == "" {
		usage()
	}
	profile, knownProfile := deviceProfileForSelection(*device)
	if !knownProfile || !profile.Enabled {
		return fmt.Errorf("unknown or disabled device profile %q", *device)
	}
	fw, ok := firmwares[*device]
	if !ok {
		return fmt.Errorf("no firmware known for %s", *device)
	}
	img := func(name string) string { return filepath.Join(*firmware, name) }
	open := func(name string) (*image, error) { return openImage(img(name)) }
	if *local {
		if err := os.MkdirAll(*firmware, 0700); err != nil {
			return err
		}
		source := os.Stdin
		if *socket != "" {
			var err error
			source, err = receiveFirmwareFD(*socket)
			if err != nil {
				return err
			}
			defer source.Close()
		}
		archive, err := openLocalIPSW(source, fw)
		if err != nil {
			return err
		}
		tree, err := archive.tree()
		if err != nil {
			return err
		}
		// Keep the tiny device tree separate; large AEA members are never copied.
		if err := os.WriteFile(img(fw.deviceTree)+".local", tree, 0600); err != nil {
			return err
		}
		defer os.Remove(img(fw.deviceTree) + ".local")
		open = func(name string) (*image, error) {
			if !archive.isStored(name) {
				tmp := img(name) + ".local"
				if err := archive.extractFile(name, tmp); err != nil {
					return nil, err
				}
				im, err := openImage(tmp)
				os.Remove(tmp)
				return im, err
			}
			r, size, err := archive.section(name)
			if err != nil {
				return nil, err
			}
			return openImageSource(img(name), r, size)
		}
	}
	if *resume && *local {
		return fmt.Errorf("-resume cannot be combined with -local-ipsw")
	}
	if !*resume {
		if err := os.RemoveAll(*root); err != nil {
			return err
		}
	}

	// CI and the app's fwprep.log both capture stderr. Keep the progress
	// protocol on stdout independent of the timings.
	var current string
	var started time.Time
	step := func(name string) {
		if current != "" {
			fmt.Fprintf(os.Stderr, "fwprep: %s took %s\n", current, time.Since(started).Round(time.Millisecond))
		}
		current, started = name, time.Now()
		fmt.Println("step", name)
	}

	systemCache := ""
	if fw.cryptexImage == "" {
		systemCache = iosCacheDir
	}
	cacheDir := filepath.Join(*root, systemCache)
	// D93 uses the explicit Verified No-Patch class; a fresh extraction must not run the
	// legacy generic cache preparation on its files. D27 keeps the existing hook.
	skipCachePrep := profile.ProductType == d93Profile().ProductType
	if *resume {
		// Resume validates the retained System and Cryptex trees instead of unpacking
		// them again. Nothing is removed or rewritten in this path before the cache check.
		if st, err := os.Stat(filepath.Join(*root, "System")); err != nil || !st.IsDir() {
			return fmt.Errorf("resume root: System volume is missing or incomplete: %v", err)
		}
		if fw.cryptexImage != "" {
			cryptexRoot := filepath.Join(*root, "private/preboot/Cryptexes/OS")
			if st, err := os.Stat(cryptexRoot); err != nil || !st.IsDir() {
				return fmt.Errorf("resume root: OS cryptex is missing or incomplete: %v", err)
			}
			cacheDir = filepath.Join(cryptexRoot, iosCacheDir)
		}
		if _, err := os.Stat(filepath.Join(cacheDir, strictMainCacheName)); err != nil {
			return fmt.Errorf("resume root: shared cache is missing: %w", err)
		}
		fmt.Println("step resume")
		// Restore or verify the D93 ExclaveOS cryptex in place. Existing verified
		// assets are never rewritten; a missing tree is extracted to a sibling
		// staging directory and renamed in only after full verification.
		if fw.exclaveOSImage != "" {
			if _, _, err := ensureD93ExclaveOS(*root, open); err != nil {
				return fmt.Errorf("resume root: ExclaveOS: %w", err)
			}
		}
	} else {
		// The System volume, with what restore leaves of the Data volume under private/var.
		step("system")
		im, err := open(fw.systemImage)
		if err != nil {
			return err
		}
		err = extract(im, "", *root, installOptionsWithPrep(*root, true, systemCache, skipCachePrep), progressBytes)
		im.Close()
		if err != nil {
			return fmt.Errorf("system volume: %w", err)
		}

		// The OS cryptex, where the System volume's System/Cryptexes/OS points, and the shared
		// cache in it; without one the cache is on the System volume.
		if fw.cryptexImage != "" {
			step("cryptex")
			im, err = open(fw.cryptexImage)
			if err != nil {
				return err
			}
			cryptexRoot := filepath.Join(*root, "private/preboot/Cryptexes/OS")
			err = extract(im, "", cryptexRoot, installOptionsWithPrep(cryptexRoot, false, iosCacheDir, skipCachePrep), progressBytes)
			im.Close()
			if err != nil {
				return fmt.Errorf("OS cryptex: %w", err)
			}
			cacheDir = filepath.Join(cryptexRoot, iosCacheDir)
		}
		// D93's System/Cryptexes/ExclaveOS points here. Extract the factory
		// ExclaveOS cryptex too; R118-D2-FIX-01 omitted it, leaving backboardd
		// without SILManagerComponent.framework/secureindicatorassets.
		if fw.exclaveOSImage != "" {
			if _, _, err := ensureD93ExclaveOS(*root, open); err != nil {
				return fmt.Errorf("ExclaveOS: %w", err)
			}
		}
	}

	step("cache")
	exp, hasExp := expectedForProfile(*device)
	if !hasExp {
		return fmt.Errorf("no firmware version expectation for %s", *device)
	}
	installCtx := noPatchInstallContext{
		ProductType: profile.ProductType, BoardConfig: profile.BoardConfig, TargetType: profile.TargetType,
		ProductVersion: exp.version, Build: exp.build, ChipID: profile.ChipID, BoardID: profile.BoardID,
		IPSWSize: fw.ipswSize, FreshExtract: !*resume,
	}
	if err := patchCacheWithContext(cacheDir, &installCtx); err != nil {
		return fmt.Errorf("shared cache: %w", err)
	}

	step("registry")
	treePath := img(fw.deviceTree)
	if *local {
		treePath += ".local"
	}
	if err := installRegistryFor(*root, treePath, *device); err != nil {
		return fmt.Errorf("registry: %w", err)
	}

	step("data")
	if err := prepareData(*root, *ikernel, false); err != nil {
		return fmt.Errorf("data volume: %w", err)
	}

	// What scripts/demo.sh marks a root it installed with.
	for _, f := range []string{".system-volume", "private/var/.data-volume"} {
		if err := os.WriteFile(filepath.Join(*root, f), nil, 0o644); err != nil {
			return err
		}
	}
	if !*keep && !*local {
		for _, name := range []string{fw.systemImage, fw.cryptexImage, fw.exclaveOSImage} {
			if name == "" {
				continue
			}
			os.Remove(img(name))
			os.Remove(img(name) + ".key")
		}
	}
	step("done")
	return nil
}

func progressBytes(files, bytes int64) { fmt.Printf("progress %d %d\n", bytes, files) }

func writePlist(path string, v any) error {
	b, err := plist.Marshal(v, plist.BinaryFormat)
	if err != nil {
		return err
	}
	return os.WriteFile(path, b, 0o644)
}

func lastLines(b []byte, n int) string {
	lines := bytes.Split(bytes.TrimSpace(b), []byte("\n"))
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return string(bytes.Join(lines, []byte("\n")))
}
