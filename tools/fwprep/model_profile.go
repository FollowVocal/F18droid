// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"syscall"
)

// RegistryNamespace is the profile-owned namespace for registry fill defaults and
// structural UUID/MAC values. Serial/MLB defaults are synthetic placeholders used only
// when no per-installation identity is supplied; they are never Apple factory data and
// real roots always overlay the random per-install identity.
type RegistryNamespace struct {
	Serial       string
	MLB          string
	PlatformUUID string
	UUIDPrefix   string // volume UUID prefix and container UUID prefix
	ECID         uint64
	MACSeed      [3]byte
}

// DeviceModelProfile describes a hardware identity profile independently of the random
// per-installation identity (serial/UUID/ECID/MLB/MAC). R118-B enables D27 and D93.
type DeviceModelProfile struct {
	ID                string // stable internal key, e.g. "D27"
	ProductName       string // marketing name shown in Settings
	ProductType       string // DeviceTree model / hw.product
	BoardConfig       string // DeviceTree board / hw.model
	TargetType        string // hw.targettype / identity target_type
	SoC               string
	ChipID            uint32 // SoC chip-id (0x8110 D27, 0x8140 D93); NOT the random ECID
	BoardID           uint32 // SoC board-id (0x0E D27, 0x0C D93)
	ModelName         string
	ModelNumber       string // regional part number body, "" when unverified
	ModelNumberSource string
	RegulatoryModel   string // regulatory model, "" when unverified
	RegionInfo        string
	IMEIStatus        string
	PanelWidth        uint32
	PanelHeight       uint32
	PanelPPI          uint32
	Registry          RegistryNamespace
	Enabled           bool
}

var d27DeviceProfile = DeviceModelProfile{
	ID:                "D27",
	ProductName:       "iPhone 14",
	ProductType:       "iPhone14,7",
	BoardConfig:       "D27AP",
	TargetType:        "D27",
	SoC:               "A15 / T8110",
	ChipID:            0x8110,
	BoardID:           0x0E,
	ModelName:         "iPhone 14",
	ModelNumber:       "MPUX3",
	ModelNumberSource: "tiann/iDroid edd386c3405703e831058254b095f45d197e5b71 tools/fwprep/registry.go stock D27 fill; region CH/A. Regional/color/storage part numbers vary; not asserted as globally unique.",
	RegulatoryModel:   "A2649",
	RegionInfo:        "CH/A",
	IMEIStatus:        "unavailable: no baseband/IMEI hardware in this Guest",
	PanelWidth:        1170,
	PanelHeight:       2532,
	PanelPPI:          460,
	Registry: RegistryNamespace{
		Serial:       "F2LXJ0NN0D27",
		MLB:          "C07D27000000000AB",
		PlatformUUID: "6B0E3C9A-1D27-4F2A-9C11-D27A00000001",
		UUIDPrefix:   "D27A",
		ECID:         0x001A2B3C4D5E6F70,
		MACSeed:      [3]byte{0x02, 0xd2, 0x7a},
	},
	Enabled: true,
}

var d93DeviceProfile = DeviceModelProfile{
	ID:              "D93",
	ProductName:     "iPhone 16 Pro",
	ProductType:     "iPhone17,1",
	BoardConfig:     "D93AP",
	TargetType:      "D93",
	SoC:             "A18 Pro / T8140",
	ChipID:          0x8140,
	BoardID:         0x0C,
	ModelName:       "iPhone 16 Pro",
	ModelNumber:       "MYLN3",
	ModelNumberSource: "Apple regulatory model A3294 (China/HK/Macau iPhone 16 Pro); retail listing ehsy.com/product-NZX542 and JD A3294 SKUs: iPhone 16 Pro 128GB Black Titanium CN part number MYLN3CH/A; regional/color/storage part numbers vary.",
	RegulatoryModel:   "A3294",
	RegionInfo:        "CH/A",
	IMEIStatus:      "unavailable: no baseband/IMEI hardware in this Guest",
	PanelWidth:      1206,
	PanelHeight:     2622,
	PanelPPI:        460,
	Registry: RegistryNamespace{
		Serial:       "D93PLACEH000",
		MLB:          "D93PLACEHOLDER000",
		PlatformUUID: "D93A0000-0000-4000-8000-000000000001",
		UUIDPrefix:   "D93A",
		ECID:         0x00D93A0000000001,
		MACSeed:      [3]byte{0x02, 0xd9, 0x3a},
	},
	Enabled: true,
}

func d27Profile() DeviceModelProfile { return d27DeviceProfile }
func d93Profile() DeviceModelProfile { return d93DeviceProfile }

func deviceProfileForModel(model string) (DeviceModelProfile, bool) {
	switch model {
	case d27DeviceProfile.ProductType:
		return d27DeviceProfile, true
	case d93DeviceProfile.ProductType:
		return d93DeviceProfile, true
	default:
		return DeviceModelProfile{}, false
	}
}

func deviceProfileForSelection(selection string) (DeviceModelProfile, bool) {
	switch selection {
	case "iPhone14,7-ios18", "iPhone14,7":
		return d27DeviceProfile, true
	case "iPhone17,1", "iPhone17,1-ios18":
		return d93DeviceProfile, true
	default:
		return DeviceModelProfile{}, false
	}
}

func (p DeviceModelProfile) ModelNumberDisplay() string {
	if p.ModelNumber == "" {
		return ""
	}
	if p.RegionInfo == "" {
		return p.ModelNumber
	}
	return p.ModelNumber + p.RegionInfo
}

// identityRelPath keeps upstream's canonical path for D27. Future profiles get their own
// path suffix so switching models can never inherit another profile's persisted serial,
// UUID, or ECID.
func (p DeviceModelProfile) identityRelPath() string {
	if p.ID == d27DeviceProfile.ID {
		return deviceIdentityRelPath
	}
	return "private/var/db/idroid/device-identity-" + strings.ReplaceAll(p.ProductType, ",", "_")
}

func (p DeviceModelProfile) identityLockRelPath() string {
	rel := p.identityRelPath()
	return filepath.Join(filepath.Dir(rel), "."+filepath.Base(rel)+".lock")
}

// DeviceIdentityProvider is the R118-facing seam: callers ask a profile-scoped provider
// for its persisted identity instead of reaching into the D27 path directly.
type DeviceIdentityProvider interface {
	Profile() DeviceModelProfile
	Identity(root string) (*deviceIdentity, error)
}

type profileIdentityProvider struct {
	root    string
	profile DeviceModelProfile
}

func newDeviceIdentityProvider(root string, p DeviceModelProfile) DeviceIdentityProvider {
	return &profileIdentityProvider{root: root, profile: p}
}

func (p *profileIdentityProvider) Profile() DeviceModelProfile { return p.profile }
func (p *profileIdentityProvider) Identity(root string) (*deviceIdentity, error) {
	if root == "" {
		root = p.root
	}
	return ensureDeviceIdentityForProfile(root, p.profile)
}

// ensureDeviceIdentityForProfile creates/loads the profile-scoped identity. D27 delegates
// to the upstream canonical implementation; other profiles use their own namespaced file.
func ensureDeviceIdentityForProfile(root string, p DeviceModelProfile) (*deviceIdentity, error) {
	if p.ID == d27DeviceProfile.ID {
		return ensureDeviceIdentity(root)
	}
	rel := p.identityRelPath()
	load := func() (*deviceIdentity, error) {
		raw, err := os.ReadFile(filepath.Join(root, rel))
		if err != nil {
			if os.IsNotExist(err) {
				return nil, nil
			}
			return nil, err
		}
		return parseDeviceIdentity(raw)
	}
	if id, err := load(); err == nil && id != nil {
		return id, nil
	} else if err != nil && !errors.Is(err, errMalformedDeviceIdentity) {
		return nil, err
	}
	dst := filepath.Join(root, rel)
	if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
		return nil, err
	}
	lockPath := filepath.Join(root, p.identityLockRelPath())
	lockFile, err := os.OpenFile(lockPath, os.O_CREATE|os.O_RDWR, 0o644)
	if err != nil {
		return nil, err
	}
	defer lockFile.Close()
	if err := flockExclusive(int(lockFile.Fd())); err != nil {
		return nil, err
	}
	defer syscall.Flock(int(lockFile.Fd()), syscall.LOCK_UN)
	if id, err := load(); err == nil && id != nil {
		return id, nil
	} else if err != nil && !errors.Is(err, errMalformedDeviceIdentity) {
		return nil, err
	}
	id, err := generateDeviceIdentity()
	if err != nil {
		return nil, err
	}
	if err := writeFileAtomic(dst, id.marshal()); err != nil {
		return nil, err
	}
	return id, nil
}
