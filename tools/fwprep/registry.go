// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"encoding/binary"
	"flag"
	"fmt"
	"hash/fnv"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/blacktop/lzfse-cgo"
)

// The IOKit registry ikernel serves (System/Library/Caches/idroid/registry.bin): the
// device's own DeviceTree, as iBoot hands it to XNU with placeholders filled in, in the
// IODeviceTree plane, and the IOService plane's services the system looks up (AMFI,
// IOResources, power, storage, input, the display). ikernel reads it (kernel/iokit.cpp).
//
// Output: OSSerializeBinary of a node tree; each node is a dictionary
//   {"name", "class", "chain" (classes, most derived first), "id",
//    "planes" (1 IOService, 2 IODeviceTree), "props", "children"}

// ---- values: what OSSerializeBinary has, in an order that is kept ----

type kv struct {
	k string
	v value
}

type value interface{}

type (
	vStr   string
	vData  []byte
	vNum   uint64 // 64-bit
	vU32   uint64 // 32-bit
	vBool  bool
	vArray []value
	vDict  []kv
)

func (d vDict) get(k string) (value, int) {
	for i, e := range d {
		if e.k == k {
			return e.v, i
		}
	}
	return nil, -1
}

// set replaces a key where it is (as a Python dict does) or appends it.
func (d *vDict) set(k string, v value) {
	if _, i := d.get(k); i >= 0 {
		(*d)[i].v = v
		return
	}
	*d = append(*d, kv{k, v})
}

func (d *vDict) del(k string) {
	if _, i := d.get(k); i >= 0 {
		*d = append((*d)[:i], (*d)[i+1:]...)
	}
}

// ---- the DeviceTree (flattened, as in XNU's pexpert/DeviceTree) ----

type dtProp struct {
	name        string
	value       []byte
	placeholder bool
}

type dtNode struct {
	props    []dtProp
	children []*dtNode
}

func (n *dtNode) prop(name string) ([]byte, bool) {
	for _, p := range n.props {
		if p.name == name {
			return p.value, true
		}
	}
	return nil, false
}

func parseDT(b []byte) (*dtNode, error) {
	var node func(off int) (*dtNode, int, error)
	node = func(off int) (*dtNode, int, error) {
		if off+8 > len(b) {
			return nil, 0, fmt.Errorf("short device tree")
		}
		nprops, nchildren := int(le.Uint32(b[off:])), int(le.Uint32(b[off+4:]))
		off += 8
		n := &dtNode{}
		for i := 0; i < nprops; i++ {
			if off+36 > len(b) {
				return nil, 0, fmt.Errorf("short device tree")
			}
			name := string(bytes.SplitN(b[off:off+32], []byte{0}, 2)[0])
			length := le.Uint32(b[off+32:])
			placeholder := length&0x80000000 != 0
			length &= 0x7FFFFFFF
			if off+36+int(length) > len(b) {
				return nil, 0, fmt.Errorf("short device tree")
			}
			n.props = append(n.props, dtProp{name, b[off+36 : off+36+int(length)], placeholder})
			off += 36 + int((length+3)&^3)
		}
		for i := 0; i < nchildren; i++ {
			c, next, err := node(off)
			if err != nil {
				return nil, 0, err
			}
			n.children = append(n.children, c)
			off = next
		}
		return n, off, nil
	}
	n, _, err := node(0)
	return n, err
}

// im4pPayload is the payload of an IM4P (DER), LZFSE-decompressed where it is compressed.
func im4pPayload(b []byte) ([]byte, error) {
	// SEQUENCE { IA5String "IM4P", IA5String type, IA5String description, OCTET STRING
	// payload, [SEQUENCE { INTEGER algorithm, INTEGER size }] }
	header := func(p int) (tag byte, start, end int, err error) {
		if p+2 > len(b) {
			return 0, 0, 0, fmt.Errorf("short IM4P")
		}
		tag = b[p]
		l := int(b[p+1])
		start = p + 2
		if l&0x80 != 0 {
			n := l & 0x7F
			if n > 4 || start+n > len(b) {
				return 0, 0, 0, fmt.Errorf("bad IM4P length")
			}
			l = 0
			for i := 0; i < n; i++ {
				l = l<<8 | int(b[start+i])
			}
			start += n
		}
		if start+l > len(b) {
			return 0, 0, 0, fmt.Errorf("short IM4P")
		}
		return tag, start, start + l, nil
	}
	tag, p, end, err := header(0)
	if err != nil || tag != 0x30 {
		return nil, fmt.Errorf("not an IM4P")
	}
	var fields [][]byte
	var tags []byte
	for p < end {
		t, s, e, err := header(p)
		if err != nil {
			return nil, err
		}
		fields, tags = append(fields, b[s:e]), append(tags, t)
		p = e
	}
	if len(fields) < 4 || string(fields[0]) != "IM4P" || tags[3] != 0x04 {
		return nil, fmt.Errorf("not an IM4P")
	}
	payload := fields[3]
	if bytes.HasPrefix(payload, []byte("bvx")) {
		out := lzfse.DecodeBuffer(payload)
		if len(out) == 0 {
			return nil, fmt.Errorf("cannot decompress the IM4P payload")
		}
		return out, nil
	}
	return payload, nil
}

// ---- the registry ----

type regNode struct {
	name, class string
	chain       []string
	planes      uint64
	props       vDict
	id          uint64
	children    []*regNode
}

// Values iBoot would fill in from syscfg; anything else left as a placeholder is dropped.
// All profile-owned fields come from DeviceModelProfile so D27 and D93 cannot leak fills
// into each other. Random per-install fields are overwritten by applyIdentityFills.
func buildFills(p DeviceModelProfile) map[string][]byte {
	mac := p.Registry.MACSeed
	return map[string][]byte{
		"serial-number":           append([]byte(p.Registry.Serial), 0),
		"mlb-serial-number":       append([]byte(p.Registry.MLB), 0),
		"region-info":             append([]byte(p.RegionInfo), 0),
		"model-number":            append([]byte(p.ModelNumber), 0),
		"regulatory-model-number": append([]byte(p.RegulatoryModel), 0),
		"config-number":           make([]byte, 16),
		"unique-chip-id":          u64(p.Registry.ECID),
		"chip-id":                 u32(p.ChipID),
		"board-id":                u32(p.BoardID),
		"mac-address-wifi0":       {mac[0], mac[1], mac[2], 0x00, 0x00, 0x01},
		"mac-address-bluetooth0":  {mac[0], mac[1], mac[2], 0x00, 0x00, 0x02},
		"mac-address-ethernet0":   {mac[0], mac[1], mac[2], 0x00, 0x00, 0x03},
		"local-mac-address":       {mac[0], mac[1], mac[2], 0x00, 0x00, 0x01},
	}
}

func profileForTree(dt *dtNode) DeviceModelProfile {
	if m, ok := dt.prop("model"); ok {
		if p, ok := deviceProfileForModel(cstr(m)); ok {
			return p
		}
	}
	return d27Profile()
}

// Properties XNU adds to device tree nodes at boot.
var added = map[string][]kv{
	"sep": {{"sepfw-loaded", vData(u32(1))}},
	"chosen": {
		// iBoot writes the panel's UI scale here (3: @3x, 390 x 844 points on this panel);
		// MobileGestalt's main-screen-scale and with it every UIKit size come from it.
		{"display-scale", vData(u32(3))},
		// The fuse state iBoot reports. The template has zeros; this is a production-fused
		// device that has been demoted (certificate production/secure, effective AP
		// production status 0). It is the closest real state to this environment, where
		// nothing enforces the secure boot chain, and it is the one in which the firmware
		// itself skips activation (mobileactivationd "hactivates"): there is no SEP identity
		// or baseband to activate, and without it SpringBoard treats the device as bricked
		// and stays in Setup.
		{"certificate-production-status", vData(u32(1))},
		{"certificate-security-mode", vData(u32(1))},
		{"effective-production-status-ap", vData(u32(0))},
		{"effective-production-status-sep", vData(u32(1))},
		{"effective-security-mode-ap", vData(u32(1))},
		{"effective-security-mode-sep", vData(u32(1))},
	},
}

// Nodes left out: hardware whose absence the system handles (xART: no gigalocker, no SEP
// object storage).
var removed = map[string]bool{"xART": true}

func u32(v uint32) []byte { return binary.LittleEndian.AppendUint32(nil, v) }
func u64(v uint64) []byte { return binary.LittleEndian.AppendUint64(nil, v) }

func cstr(b []byte) string { return string(bytes.SplitN(b, []byte{0}, 2)[0]) }

var base = []string{"IOService", "IORegistryEntry", "OSObject"}

func cat(a []string, b ...string) []string { return append(append([]string{}, b...), a...) }

type ids struct{ next uint64 }

func (i *ids) take() uint64 { i.next++; return i.next - 1 }

func dtToNodes(n *dtNode, id *ids, deviceFills map[string][]byte) *regNode {
	var props vDict
	for _, p := range n.props {
		if p.placeholder {
			if f, ok := deviceFills[p.name]; ok {
				props.set(p.name, vData(f))
			}
			continue
		}
		props.set(p.name, vData(p.value))
	}
	name := "device-tree"
	if v, ok := n.prop("name"); ok && cstr(v) != "" {
		name = cstr(v)
	}
	for _, e := range added[name] {
		props.set(e.k, e.v)
	}
	r := &regNode{name: name, class: "IOService", chain: []string{"IOService", "IORegistryEntry", "OSObject"},
		planes: 2, props: props, id: id.take()}
	for _, c := range n.children {
		v, _ := c.prop("name")
		if removed[cstr(v)] {
			continue
		}
		r.children = append(r.children, dtToNodes(c, id, deviceFills))
	}
	return r
}

func service(name, cls string, chain []string, props vDict, id *ids) *regNode {
	p := vDict{{"IOClass", vStr(cls)}, {"IOProviderClass", vStr("IOResources")},
		{"IOMatchCategory", vStr(cls)}, {"IOUserClientClass", vStr(cls + "UserClient")}}
	for _, e := range props {
		p.set(e.k, e.v)
	}
	return &regNode{name: name, class: cls, chain: cat(chain, cls), planes: 1, props: p, id: id.take()}
}

func strs(s ...string) vArray {
	var a vArray
	for _, x := range s {
		a = append(a, vStr(x))
	}
	return a
}

// volumeUUID stands for a volume's UUID: made from the BSD name and the profile's prefix,
// the same every time.
func volumeUUID(bsd, prefix string) string {
	h := fnv.New32a()
	h.Write([]byte(bsd))
	return fmt.Sprintf("%s%08X-0000-4000-8000-000000000001", prefix, h.Sum32()%0xFFFFFFFF)
}

func cameraServicesForBoard(id *ids, board string) []*regNode {
	// 22G100 CMCapture probes only AppleH16/H13/H10/H9/H6CamIn via IOServiceMatching
	// (_sCameraDriverInfo). Publish the one matching this board's ISP driver: D27/A15 uses
	// AppleH13CamIn + H13ISP.mediacapture, D93/H16 uses AppleH16CamIn + H16ISP.mediacapture.
	// The legacy iDroidCamera remains for compatibility with existing consumers and boot paths.
	driver := "AppleH13CamIn"
	if board == "D93" {
		driver = "AppleH16CamIn"
	}
	return []*regNode{
		service("iDroidPreviewScaler", "AppleM2ScalerCSCDriver", base, vDict{
			{"IOSurfaceAcceleratorCapabilitiesDict", vDict{
				{"IOSurfaceAcceleratorFilterHorizontalTapsCount", vNum(2)},
				{"IOSurfaceAcceleratorFilterVerticalTapsCount", vNum(2)},
				{"IOSurfaceAcceleratorFilterHorizontalPhasesCount", vNum(256)},
				{"IOSurfaceAcceleratorFilterVerticalPhasesCount", vNum(256)},
				{"IOSurfaceAcceleratorFilterCoefficientsPrePointBits", vNum(2)},
				{"IOSurfaceAcceleratorFilterCoefficientsPostPointBits", vNum(8)},
				{"IOSurfaceAcceleratorCapabilitiesSymmetricScaling", vBool(false)},
				{"IOSurfaceAcceleratorCapabilitiesMaxHUpscale", vNum(4)},
				{"IOSurfaceAcceleratorCapabilitiesMaxVUpscale", vNum(4)},
				{"IOSurfaceAcceleratorCapabilitiesMaxHDownscale", vNum(4)},
				{"IOSurfaceAcceleratorCapabilitiesMaxVDownscale", vNum(4)},
				{"IOSurfaceAcceleratorCapabilitiesMinSourceWidth", vNum(2)},
				{"IOSurfaceAcceleratorCapabilitiesMinSourceHeight", vNum(2)},
				{"IOSurfaceAcceleratorCapabilitiesMinDestWidth", vNum(2)},
				{"IOSurfaceAcceleratorCapabilitiesMinDestHeight", vNum(2)},
			}},
		}, id),
		service("iDroidCamera", "AppleCamera", base, vDict{{"FirmwareLoaded", vBool(true)}}, id),
		service(driver, driver, base, vDict{{"FirmwareLoaded", vBool(true)}}, id),
	}
}

// cameraServices keeps the D27 list for existing callers and tests.
func cameraServices(id *ids) []*regNode {
	return cameraServicesForBoard(id, "D27")
}

func buildRegistry(dt *dtNode, camera bool) *regNode {
	return buildRegistryWithVersionAndIdentity(dt, camera, defaultIOKitBuildVersion, nil)
}

// buildRegistryWithVersion is buildRegistry with the target firmware's IOKitBuildVersion.
// A root-aware caller (writeRegistry) passes the firmware's verified version and the
// per-installation device identity; tests of the registry shape use the registry defaults.
func buildRegistryWithVersion(dt *dtNode, camera bool, ioKitBuildVersion string) *regNode {
	return buildRegistryWithVersionAndIdentity(dt, camera, ioKitBuildVersion, nil)
}

func buildRegistryWithVersionAndIdentity(dt *dtNode, camera bool, ioKitBuildVersion string, devID *deviceIdentity) *regNode {
	return buildRegistryForProfile(dt, camera, ioKitBuildVersion, devID, profileForTree(dt))
}

func buildRegistryForProfile(dt *dtNode, camera bool, ioKitBuildVersion string, devID *deviceIdentity, p DeviceModelProfile) *regNode {
	id := &ids{0x100000100}
	profileFills := buildFills(p)
	deviceFills := profileFills
	if devID != nil {
		deviceFills = applyIdentityFills(profileFills, devID)
	}
	tree := dtToNodes(dt, id, deviceFills)
	// D93's Apple DeviceTree leaves chosen/chip-id, board-id and unique-chip-id as
	// non-placeholder zeros (unlike the placeholder props filled above). Fill them from
	// the D93 profile + per-install identity. D27 keeps its historical output untouched.
	if p.ID != d27DeviceProfile.ID {
		var applyChosen func(*regNode)
		applyChosen = func(n *regNode) {
			if n.name == "chosen" {
				for _, k := range []string{"unique-chip-id", "chip-id", "board-id"} {
					if f, ok := deviceFills[k]; ok {
						n.props.set(k, vData(f))
					}
				}
			}
			for _, c := range n.children {
				applyChosen(c)
			}
		}
		applyChosen(tree)
	}
	// Only services the kernel implements (or that are harmless when present) are published:
	// a published service sends its clients down the hardware path.
	services := []*regNode{
		service("IOResources", "IOResources", base, vDict{{"IOKit", vBool(true)}, {"IOBSD", vBool(true)},
			{"IOConsoleUsers", vBool(true)}}, id),
		service("AppleMobileFileIntegrity", "AppleMobileFileIntegrity", base, nil, id),
		service("IOPMrootDomain", "IOPMrootDomain", base,
			vDict{{"SleepSupported", vBool(false)}, {"System Capabilities", vNum(0x1f)}}, id),
		service("IOCoreSurfaceRoot", "IOSurfaceRoot", base, nil, id), // IOSurface matches it by this name
		service("AppleSEPManager", "AppleSEPManager", base, nil, id),
		service("AppleKeyStore", "AppleKeyStore", base, nil, id),
	}
	// Camera services are board-specific: D27 keeps the verified H13 provider; D93 uses
	// its own AppleH16CamIn driver entry and H16ISP provider prepared by fwprep camera.
	if camera && (p.ID == d27DeviceProfile.ID || p.ID == d93DeviceProfile.ID) {
		services = append(services, cameraServicesForBoard(id, p.ID)...)
	}
	services = append(services,
		service("IOKitDiagnostics", "IOKitDiagnostics", base, nil, id),
		service("IOUserServer", "IOUserServer", base, nil, id),
	)
	// Storage: the NVMe-backed APFS container and its volumes, as the boot sees them.
	media := []string{"IOMedia", "IOStorage", "IOService", "IORegistryEntry", "OSObject"}
	const apfsContent = "41504653-0000-11AA-AA11-00306543ECAC"
	roleValues := map[string]uint64{"System": 0x1, "User": 0x2, "Recovery": 0x4, "VM": 0x8, "Preboot": 0x10,
		"Installer": 0x20, "Data": 0x40, "Baseband": 0x80, "Update": 0xC0, "xART": 0x100, "Hardware": 0x140}
	volume := func(bsd, role, name string, writable, sealed bool, snapshot string) *regNode {
		parts := strings.Split(bsd, "s")
		minor, _ := strconv.Atoi(parts[len(parts)-1])
		sealedStr := "No"
		if sealed {
			sealedStr = "Yes"
		}
		props := vDict{{"BSD Name", vStr(bsd)}, {"RoleValue", vNum(roleValues[role])}, {"BSD Major", vNum(1)},
			{"BSD Minor", vNum(uint64(minor + 3))}, {"Role", strs(role)}, {"FullName", vStr(name)},
			{"UUID", vStr(volumeUUID(bsd, p.Registry.UUIDPrefix))}, {"Content", vStr(apfsContent)}, {"Writable", vBool(writable)},
			{"Sealed", vStr(sealedStr)}, {"Whole", vBool(false)}, {"Leaf", vBool(true)}, {"Removable", vBool(false)},
			{"Ejectable", vBool(false)}, {"Encrypted", vBool(!sealed)}, {"Size", vNum(4 << 30)},
			{"Preferred Block Size", vNum(4096)}, {"Open", vBool(true)}, {"Status", vStr("Online")}}
		var kids []*regNode
		if snapshot != "" {
			kids = append(kids, &regNode{name: snapshot, class: "AppleAPFSSnapshot", chain: cat(media, "AppleAPFSSnapshot"),
				planes: 1, id: id.take(), props: vDict{{"BSD Name", vStr(bsd + "s1")}, {"Role", strs(role)},
					{"Content", vStr(apfsContent)}, {"Writable", vBool(false)}}})
		}
		return &regNode{name: name, class: "AppleAPFSVolume", chain: cat(media, "AppleAPFSVolume"), planes: 1,
			id: id.take(), props: props, children: kids}
	}
	container := &regNode{name: "AppleAPFSContainer", class: "AppleAPFSContainer",
		chain:  []string{"AppleAPFSContainer", "IOStorage", "IOService", "IORegistryEntry", "OSObject"},
		planes: 1, id: id.take(),
		props: vDict{{"BSD Name", vStr("disk0s1")}, {"Content", vStr("EF57347C-0000-11AA-AA11-00306543ECAC")},
			{"UUID", vStr(p.Registry.UUIDPrefix + "0000-0000-4000-8000-0000000000C0")}}}
	container.children = []*regNode{
		volume("disk0s1s1", "System", "System", false, true, "com.apple.os.update-0000000000000000"),
		volume("disk0s1s2", "Data", "Data", true, false, ""),
		volume("disk0s1s3", "Preboot", "Preboot", true, false, ""),
		volume("disk0s1s4", "VM", "VM", true, false, ""),
		volume("disk0s1s5", "Update", "Update", true, false, ""),
		volume("disk0s1s6", "xART", "xART", true, false, ""),
		volume("disk0s1s7", "Hardware", "Hardware", true, false, ""),
	}
	physical := &regNode{name: "APPLE SSD", class: "IOMedia", chain: media, planes: 1, id: id.take(),
		props: vDict{{"BSD Name", vStr("disk0")}, {"Whole", vBool(true)}, {"Size", vNum(128 << 30)},
			{"BSD Major", vNum(1)}, {"BSD Minor", vNum(0)}, {"Preferred Block Size", vNum(4096)},
			{"Content", vStr("GUID_partition_scheme")}}}
	physical.children = []*regNode{{name: "Container", class: "IOMedia", chain: media, planes: 1, id: id.take(),
		props: vDict{{"BSD Name", vStr("disk0s1")}, {"Content", vStr(strings.Replace(apfsContent, "41504653", "7C3457EF", 1))},
			{"BSD Major", vNum(1)}, {"BSD Minor", vNum(1)}, {"Preferred Block Size", vNum(4096)},
			{"Whole", vBool(false)}, {"Size", vNum(128 << 30)}},
		children: []*regNode{container}}}
	services = append(services, physical)

	// Input. Touch: the panel's sensor as a generic HID digitizer (an IOHIDEventService the
	// HID event system in backboardd opens through IOHIDEventServicePlugin). On the phone
	// the sensor is AppleMultitouchSPI, whose frames a user-space plug-in turns into events
	// with firmware and calibration that are not here; a touch screen that reports
	// finished digitizer events is what the host's touches amount to. Buttons: the side
	// and volume buttons, keys of the consumer page.
	services = append(services, hidService(id, "touchscreen", "Touchscreen", 0x0D, 0x04, vDict{{"DisplayIntegrated", vBool(true)}}))
	services = append(services, hidService(id, "buttons", "Buttons", 0x0C, 0x01, nil))
	services = append(services, motionServices(id)...)
	services = append(services, ringerService(id))

	services = append(services, batteryService(id))

	var find func(n *regNode, name string) *regNode
	find = func(n *regNode, name string) *regNode {
		if n.name == name {
			return n
		}
		for _, c := range n.children {
			if r := find(c, name); r != nil {
				return r
			}
		}
		return nil
	}
	// One Data volume holds everything here: without the separate User volume (and the
	// sessions restore binds to it) the tree must not announce the split layout, or
	// usermanagerd refuses to boot with no user sessions.
	if fs := find(tree, "filesystems"); fs != nil {
		fs.props.del("e-apfs")
	}
	var drop func(n *regNode, name string)
	drop = func(n *regNode, name string) {
		kept := n.children[:0]
		for _, c := range n.children {
			if c.name != name {
				kept = append(kept, c)
			}
		}
		n.children = kept
		for _, c := range n.children {
			drop(c, name)
		}
	}
	// No Wi-Fi chip is emulated: with the tree's wlan node launchd loads wifid, which then
	// never gets as far as serving its clients, and they wait for it forever. Without the
	// node the job is not loaded and lookups of its services fail at once.
	drop(tree, "wlan")
	// No modem either: without the baseband node launchd loads CommCenter's non-cellular
	// job and the telephony stack answers as on a Wi-Fi-only device, instead of waiting
	// for a baseband that never boots.
	drop(tree, "baseband")
	// Display: the framebuffer service sits on the DeviceTree's display pipe (disp0), where
	// IOMobileFramebuffer.framework looks for device_type and the panel properties.
	// A second display pipe (dispext0, the external-display subsystem of iPhone 16 Pro)
	// carries a framebuffer service of its own, as on the phone: the framework counts the
	// pipes by device_type ("display-subsystem" and "ext-display-subsystem") and waits for
	// as many framebuffer services as pipes. The external head is a separate display with
	// its own geometry; it is not a copy of the built-in panel (IOMFBDisplayExternal=true).
	if disp0 := find(tree, "disp0"); disp0 != nil {
		disp0.children = append(disp0.children, framebufferShim("disp0", false, id))
	}
	if dispext0 := find(tree, "dispext0"); dispext0 != nil {
		dispext0.children = append(dispext0.children, framebufferShim("dispext0", true, id))
	}
	if node := find(tree, "backlight"); node != nil && lcd(dt) {
		node.children = append(node.children, backlightService(node, id))
	}
	// The platform expert is named after the board and carries the device tree root's model
	// and compatible; a tree without them is taken for the phone's.
	model := append([]byte(p.ProductType), 0)
	compatible := append([]byte(p.BoardConfig+"\x00"+p.ProductType+"\x00AppleARM"), 0)
	board := p.BoardConfig
	if m, ok := dt.prop("model"); ok && len(m) > 1 {
		model = m
	}
	if c, ok := dt.prop("compatible"); ok && len(c) > 1 {
		compatible, board = c, cstr(c)
	}
	platformSerial, platformUUID := p.Registry.Serial, p.Registry.PlatformUUID
	if devID != nil {
		platformSerial, platformUUID = devID.Serial, devID.UUID
	}
	platform := &regNode{name: board, class: "AppleARMPE",
		chain: []string{"AppleARMPE", "IOPlatformExpert", "IOService", "IORegistryEntry", "OSObject"}, planes: 1, id: id.take(),
		props: vDict{{"IOPlatformSerialNumber", vStr(platformSerial)},
			{"IOPlatformUUID", vStr(platformUUID)},
			{"model", vData(model)}, {"compatible", vData(compatible)},
			{"IOPolledInterface", vStr("")}},
		children: services}
	return &regNode{name: "Root", class: "IORegistryEntry", chain: []string{"IORegistryEntry", "OSObject"}, planes: 3,
		id: 0x100000100 - 1, props: vDict{{"IOKitBuildVersion", vStr(ioKitBuildVersion)},
			{"OSKernelCPUType", vU32(0x0100000C)}, {"OSKernelCPUSubtype", vU32(2)},
			{"IORegistryPlanes", vDict{{"IOService", vStr("IOService")}, {"IODeviceTree", vStr("IODeviceTree")}}}},
		children: []*regNode{platform, tree}}
}

// framebufferLayers is what the framebuffer service says of its planes: one, which takes the
// whole frame. The kernel shows one surface a swap (kernel/iokit.cpp, SwapEnd) and has no
// second plane to put a layer on. Without it Core Animation gives a Metal layer that fills
// much of the screen (MapKit's map) a plane of its own, layer 1 of the swap, under the rest
// of the screen in layer 2, and the map, shown alone and stretched, covered the whole screen.
func framebufferLayers() value {
	return vDict{{"MaxNumLayers", vU32(1)}, {"FullFrameRequired", vBool(true)}}
}

// framebufferShim is the framebuffer service of one display pipe: disp0's drives the
// built-in panel; dispext0's is the external display head (IOMobileFramebuffer.framework
// reads IOMFBDisplayExternal to tell the two apart, and names the second "external-N").
// Each is a child of its pipe's DeviceTree node so that the framework's walk of the pipes
// (device_type: display-subsystem / ext-display-subsystem) and its lookup of the
// framebuffer service under each pipe find it.
func framebufferShim(name string, external bool, id *ids) *regNode {
	return &regNode{name: name, class: "IOMobileFramebufferShim",
		chain: append([]string{"IOMobileFramebufferShim", "IOMobileFramebuffer"}, base...), planes: 1, id: id.take(),
		props: vDict{{"IOClass", vStr("IOMobileFramebufferShim")}, {"IOProviderClass", vStr("AppleARMIODevice")},
			{"IOUserClientClass", vStr("IOMobileFramebufferUserClient")}, {"IOMFBDisplayExternal", vBool(external)},
			{"IOMFBNumLayers", framebufferLayers()}}}
}

// powerd matches this IOPMPowerSource. The kernel overlays one host reading per
// request. Capacities are in mAh, except CurrentCapacity and MaxCapacity (percent).
// lcd says whether the tree's panel is lit from behind, not one whose pixels light
// themselves (the phone's): its backlight node has the table of the backlight's current,
// which only such a panel has.
func lcd(dt *dtNode) bool {
	for _, c := range dt.children {
		if n, _ := c.prop("name"); cstr(n) == "backlight" {
			_, ok := c.prop("milliAmps2DACTablePart1")
			return ok
		}
	}
	return false
}

// The backlight's driver, which an LCD has (AppleARMBacklight), the child of the tree's
// backlight node as the framebuffer is of disp0. BrightnessControl and CoreBrightness, in
// backboardd, make the display's brightness modules only with it, and libEDR's server with
// them, which Core Animation asks at every change of the display's state and waits for
// where nobody serves it; SpringBoard's watchdog on the backlight ends it meanwhile. The
// driver says the range of its brightness and its panel's calibration, which a real one
// reads from the panel; here it is the product's own range, which the tree has (16.16
// fixed-point nits). The brightness set goes nowhere: the host's screen has its own.
func backlightService(node *regNode, id *ids) *regNode {
	fixed := func(name string) uint64 {
		if v, _ := node.props.get(name); v != nil {
			if d, ok := v.(vData); ok && len(d) == 4 {
				return uint64(binary.LittleEndian.Uint32(d))
			}
		}
		return 0
	}
	most, mid, least := fixed("LmaxProduct"), fixed("LmidProduct"), fixed("LminProduct")
	level := func(min, max, v uint64) vDict {
		return vDict{{"min", vNum(min)}, {"max", vNum(max)}, {"value", vNum(v)}}
	}
	milli := func(f uint64) uint64 { return f * 1000 >> 16 }
	return service("AppleARMBacklight", "AppleARMBacklight", base, vDict{
		{"IOProviderClass", vStr("AppleARMIODevice")}, {"backlight-control", vBool(true)},
		{"IODisplayParameters", vDict{{"brightness", level(0, 0x10000, 0x8000)},
			{"BrightnessMilliNits", level(milli(least), milli(most), milli(mid))},
			{"BrightnessMicroAmps", level(0, milli(fixed("calibratedMaxCurrent")), milli(fixed("calibratedMidCurrent")))}}},
		{"backlight-calibration-parameters", vDict{{"lMaxProduct", vNum(most)}, {"lMidProduct", vNum(mid)},
			{"lMinProduct", vNum(least)}, {"lMaxPanel", vNum(most)}, {"lMidPanel", vNum(mid)},
			{"lMinPanel", vNum(least)}, {"milliAmps2NitsScaleFactor", vNum(1 << 16)}}}}, id)
}

func batteryService(id *ids) *regNode {
	return service("AppleSmartBattery", "AppleSmartBattery", cat(base, "IOPMPowerSource"),
		vDict{{"IOUserClientClass", vStr("AppleSmartBatteryManagerUserClient")},
			{"BatteryInstalled", vBool(false)}, {"ExternalConnected", vBool(false)},
			{"AppleRawExternalConnected", vBool(false)}, {"ExternalChargeCapable", vBool(false)},
			{"IsCharging", vBool(false)}, {"FullyCharged", vBool(false)}, {"AtCriticalLevel", vBool(false)},
			{"CurrentCapacity", vNum(0)}, {"MaxCapacity", vNum(100)},
			{"AppleRawCurrentCapacity", vNum(0)}, {"AppleRawMaxCapacity", vNum(3279)},
			{"NominalChargeCapacity", vNum(3279)}, {"DesignCapacity", vNum(3279)},
			{"Voltage", vNum(0)}, {"Amperage", vNum(0)}, {"InstantAmperage", vNum(0)},
			{"Temperature", vNum(0)}, {"CycleCount", vNum(0)},
			{"BatteryData", vDict{{"DesignCapacity", vNum(3279)}, {"NominalChargeCapacity", vNum(3279)},
				{"FullAvailableCapacity", vNum(3279)}, {"AppleRawMaxCapacity", vNum(3279)},
				{"AppleRawCurrentCapacity", vNum(0)}, {"StateOfCharge", vNum(0)},
				{"Voltage", vNum(0)}, {"CycleCount", vNum(0)}}},
			// Stable synthetic serial: Android's gauge does not report a battery serial.
			{"Serial", vStr("IDROIDBATTERY001")}}, id)
}

// ---- OSSerializeBinary ----

const (
	sDict, sArray, sNumber, sSymbol, sString, sData, sBool = 0x01000000, 0x02000000, 0x04000000, 0x08000000, 0x09000000, 0x0A000000, 0x0B000000
	sEnd                                                   = 0x80000000
)

type ser struct{ out []byte }

func (s *ser) word(w uint32) { s.out = le.AppendUint32(s.out, w) }
func hidService(id *ids, name, product string, page, usage uint64, extra vDict) *regNode {
	props := vDict{{"IOClass", vStr("IOHIDEventDriver")}, {"IOProviderClass", vStr("IOHIDInterface")},
		{"IOUserClientClass", vStr("IOHIDEventServiceUserClient")},
		{"HIDServiceSupport", vBool(true)}, {"Built-In", vBool(true)},
		{"Transport", vStr("SPI")}, {"Product", vStr(product)}, {"Manufacturer", vStr("Apple Inc.")},
		{"VendorID", vNum(0x05AC)}, {"ProductID", vNum(0)}, {"LocationID", vNum(0)},
		{"PrimaryUsagePage", vNum(page)}, {"PrimaryUsage", vNum(usage)},
		{"DeviceUsagePairs", vArray{vDict{{"DeviceUsagePage", vNum(page)}, {"DeviceUsage", vNum(usage)}}}},
		{"ReportInterval", vNum(8333)}}
	for _, e := range extra {
		props.set(e.k, e.v)
	}
	return &regNode{name: name, class: "IOHIDEventDriver", chain: cat(base, "IOHIDEventDriver", "IOHIDEventService"),
		planes: 1, id: id.take(), props: props}
}

// Motion: the AOP's sensors with the usage pairs the DeviceTree gives them (device-usage-page,
// device-usage of aop/iop-aop-nub/accel, gyro, compass), and what the AOP works out from them
// itself, as locationd looks it up: device motion on Apple's motion page (whose latest sample
// locationd reads through IOHIDLib's FastPath) and the sensor page's device orientation. All
// fed by the host's sensors.
func motionServices(id *ids) []*regNode {
	return []*regNode{hidService(id, "accel", "Accelerometer", 0xFF00, 0x03, nil),
		hidService(id, "gyro", "Gyro", 0xFF00, 0x09, nil),
		hidService(id, "compass", "Compass", 0xFF00, 0x0A, nil),
		hidService(id, "devicemotion", "Device Motion", 0xFF0C, 0x05, vDict{
			{"IOCFPlugInTypes", vDict{{"0B842ADD-C395-4352-95F6-6585EB515623", vStr("IOHIDFamily.kext/PlugIns/IOHIDLib.plugin")}}}}),
		hidService(id, "orientation", "Device Orientation", 0x20, 0x8A, nil)}
}

// The ring/silent switch: a telephony device whose Ringer key (0x2E) is down at ring. At start
// backboardd asks the built-in telephony device for the key, and without one it takes the
// switch for at silent: the ringer's HUD showed silent mode, on every boot. The kernel
// answers with the host's ringer mode.
func ringerService(id *ids) *regNode {
	return hidService(id, "ringer", "Ringer", 0x0B, 0x01, nil)
}

func (s *ser) bytes(b []byte) {
	s.out = append(s.out, b...)
	for len(s.out)%4 != 0 {
		s.out = append(s.out, 0)
	}
}

func (s *ser) value(v value, last bool) {
	e := uint32(0)
	if last {
		e = sEnd
	}
	switch x := v.(type) {
	case vStr: // OSString: length without the NUL
		s.word(sString | e | uint32(len(x)))
		s.bytes([]byte(x))
	case vData:
		s.word(sData | e | uint32(len(x)))
		s.bytes(x)
	case vNum:
		s.word(sNumber | e | 64)
		s.out = le.AppendUint64(s.out, uint64(x))
	case vU32:
		s.word(sNumber | e | 32)
		s.out = le.AppendUint64(s.out, uint64(x))
	case vBool:
		b := uint32(0)
		if x {
			b = 1
		}
		s.word(sBool | e | b)
	case vDict:
		s.word(sDict | e | uint32(len(x)))
		for i, item := range x {
			kb := append([]byte(item.k), 0)
			s.word(sSymbol | uint32(len(kb)))
			s.bytes(kb)
			s.value(item.v, i == len(x)-1)
		}
	case vArray:
		s.word(sArray | e | uint32(len(x)))
		for i, item := range x {
			s.value(item, i == len(x)-1)
		}
	default:
		panic(fmt.Sprintf("registry: no serialization for %T", v))
	}
}

func nodeValue(n *regNode) value {
	var children vArray
	for _, c := range n.children {
		children = append(children, nodeValue(c))
	}
	if children == nil {
		children = vArray{}
	}
	return vDict{{"name", vStr(n.name)}, {"class", vStr(n.class)}, {"chain", strs(n.chain...)},
		{"id", vNum(n.id)}, {"planes", vNum(n.planes)}, {"props", n.props}, {"children", children}}
}

func serializeRegistry(root value) []byte {
	s := &ser{out: []byte{0xd3, 0, 0, 0}}
	s.value(root, true)
	return s.out
}

func readDeviceTree(path string) (*dtNode, []byte, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, nil, err
	}
	b := raw
	if len(b) > 0 && b[0] == 0x30 {
		if b, err = im4pPayload(b); err != nil {
			return nil, nil, err
		}
	}
	dt, err := parseDT(b)
	return dt, raw, err
}

// makeRegistry turns the device's DeviceTree (an IM4P, or its payload) into registry.bin.
func makeRegistry(devicetree, out string, camera bool) error {
	dt, _, err := readDeviceTree(devicetree)
	if err != nil {
		return err
	}
	reg := buildRegistry(dt, camera)
	return os.WriteFile(out, serializeRegistry(nodeValue(reg)), 0o644)
}

// Bump whenever what buildRegistry makes changes: a root made before is made again at its
// next boot (refreshRegistry). 8: the root's IOKitBuildVersion follows the verified
// firmware version (and a phone root's identity carries its OS version metadata).
// 10 (FIX-08.17): D93 gets a second IOMobileFramebufferShim under its dispext0 node
// (IOMFBDisplayExternal=true); D27 has no dispext0 node, so its registry is unchanged
// (the stamp still moves to 10 and the same registry is rebuilt once).
// 11 (R118.3.2): D93 roots made before 1336 got an empty model-number/region-info/
// regulatory-model-number registry; rebuilding fills them from the D93 profile.
const registryVersion = "11\n"

// Where a root keeps its registry, the stamp of the version that made it, and the device
// tree it was made from.
const (
	registryDir   = "System/Library/Caches/idroid"
	registryFile  = "registry.bin"
	registryStamp = "registry.version"
	registryTree  = "DeviceTree"
)

// fileSnapshot is one version-bearing file before a commit, so a failed multi-file update
// can restore the previous consistent state before returning the error.
type fileSnapshot struct {
	path   string
	data   []byte
	exists bool
}

func snapshotFile(path string) (fileSnapshot, error) {
	b, err := os.ReadFile(path)
	if err == nil {
		return fileSnapshot{path: path, data: b, exists: true}, nil
	}
	if os.IsNotExist(err) {
		return fileSnapshot{path: path}, nil
	}
	return fileSnapshot{}, err
}

// restore puts the file back as it was, using writeFileAtomic (not versionWriteFile, so a
// test's injected write fault cannot disable recovery).
func (s fileSnapshot) restore() {
	if s.exists {
		_ = writeFileAtomic(s.path, s.data)
		return
	}
	_ = os.Remove(s.path)
}

type versionSnapshots struct{ identity, registry, stamp fileSnapshot }

func snapshotVersionFiles(dir string) (versionSnapshots, error) {
	var s versionSnapshots
	var err error
	if s.identity, err = snapshotFile(identityPath(dir)); err != nil {
		return s, err
	}
	if s.registry, err = snapshotFile(filepath.Join(dir, registryFile)); err != nil {
		return s, err
	}
	if s.stamp, err = snapshotFile(filepath.Join(dir, registryStamp)); err != nil {
		return s, err
	}
	return s, nil
}

func (s versionSnapshots) restore() {
	s.identity.restore()
	s.registry.restore()
	s.stamp.restore()
}

// versionMetadataMatches reports whether the root's existing registry and identity already
// carry the version metadata rv calls for. It catches a commit cut short after the stamp
// became current (e.g. an externally damaged file) and drives repair without rebuilding.
// The detailed parser/validator is verifyVersionMetadata (verify.go), shared with the boot
// guard's `fwprep verify` command.
func versionMetadataMatches(dir string, rv rootVersion) bool {
	return verifyVersionMetadata(dir, rv) == nil
}

// commitVersionMetadata updates an existing registry's root IOKitBuildVersion and the
// identity's version fields (or removes the identity for the default/legacy state) without
// rebuilding the registry. It is used for tree-less migration and consistency repair, and
// restores the previous files on any failure so a retry starts from a consistent state.
func commitVersionMetadata(dir string, rv rootVersion) error {
	snaps, err := snapshotVersionFiles(dir)
	if err != nil {
		return err
	}
	fail := func(err error) error { snaps.restore(); return err }
	v, err := readRegistry(filepath.Join(dir, registryFile))
	if err != nil {
		return fail(err)
	}
	setRootIOKitBuildVersion(v, iokitBuildVersionForState(rv))
	if err := applyIdentityForMigration(dir, rv); err != nil {
		return fail(err)
	}
	if err := writeVersionFile(filepath.Join(dir, registryFile), serializeRegistry(v)); err != nil {
		return fail(err)
	}
	if err := writeVersionFile(filepath.Join(dir, registryStamp), []byte(registryVersion)); err != nil {
		return fail(err)
	}
	return nil
}

// refreshRegistry makes the root's registry again when an older fwprep made it, or when
// registry.bin is missing or corrupt (e.g. zero-filled after a host crash while its tiny
// stamp survived): from the kept device tree, from a downloaded tree, or by updating existing
// metadata in place. Without an explicit device profile, unknown/invalid version materials
// keep existing metadata: a stale stamp is an error (retry when the materials are repaired),
// while an already-current registry is left alone.
func refreshRegistry(root, tree string) (bool, error) {
	return refreshRegistryFor(root, tree, "")
}

// refreshRegistryFor is refreshRegistry with the explicitly selected device profile ("" if
// unknown). With a profile, abnormal version materials always return an error, even when the
// registry's stamp is current.
func refreshRegistryFor(root, tree, profile string) (bool, error) {
	dir := filepath.Join(root, registryDir)
	stamp, stampErr := os.ReadFile(filepath.Join(dir, registryStamp))
	if stampErr != nil && !os.IsNotExist(stampErr) {
		return false, stampErr
	}
	_, regErr := readRegistry(filepath.Join(dir, registryFile))
	regOK := regErr == nil
	dt, _, keptErr := readDeviceTree(filepath.Join(dir, registryTree))
	modelHint := ""
	if keptErr == nil {
		if m, ok := dt.prop("model"); ok {
			modelHint = cstr(m)
		}
	}
	rv := resolveRootVersionForModel(root, dir, profile, modelHint)
	if rv.err != nil && profile != "" {
		return false, rv.err
	}
	current := regOK && stampErr == nil && string(stamp) == registryVersion
	if keptErr == nil {
		if current {
			if rv.err != nil {
				fmt.Fprintln(os.Stderr, "fwprep: keeping existing version metadata:", rv.err)
				return false, nil // unknown/invalid materials: preserve existing metadata
			}
			if versionMetadataMatches(dir, rv) {
				return false, nil
			}
			return true, commitVersionMetadata(dir, rv)
		}
		if rv.err != nil {
			return false, rv.err // stale stamp, cannot resolve version: leave existing files, retry later
		}
		return true, writeRegistry(root, dir, dt, nil, profile)
	}
	if current {
		if rv.err != nil {
			fmt.Fprintln(os.Stderr, "fwprep: keeping existing version metadata:", rv.err)
			return false, nil
		}
		if versionMetadataMatches(dir, rv) {
			return false, nil
		}
		return true, commitVersionMetadata(dir, rv)
	}
	if tree != "" {
		if rv.err != nil {
			return false, rv.err
		}
		return true, installRegistryFor(root, tree, profile)
	}
	if !os.IsNotExist(keptErr) {
		return false, fmt.Errorf("read retained device tree: %w", keptErr)
	}
	if !regOK {
		return false, fmt.Errorf("registry.bin is missing or invalid (%w) and no device tree is available", regErr)
	}
	if rv.err != nil {
		return false, rv.err
	}
	switch string(stamp) {
	case "7\n":
		// Version 7 roots without their retained tree only need the version metadata
		// updated in place; everything else the registry holds is kept.
		return true, migrateRegistryVersion(root, dir, rv)
	case "", "1\n", "2\n", "3\n", "4\n", "5\n", "6\n":
		return true, migrateRegistry(root, dir, rv)
	default:
		return false, fmt.Errorf("cannot migrate registry version %q without its device tree", stamp)
	}
}

// installRegistry makes the root's registry from the device tree, and keeps the tree and
// the version beside it. It is the profile-less wrapper used by tests and host tools.
func installRegistry(root, tree string) error { return installRegistryFor(root, tree, "") }

// installRegistryFor makes the root's registry for a selected device profile ("" when
// unknown). A selected profile's version materials are enforced: a mismatch or missing
// SystemVersion fails instead of silently producing the iOS 27 defaults.
func installRegistryFor(root, tree, profile string) error {
	dt, raw, err := readDeviceTree(tree)
	if err != nil {
		return err
	}
	dir := filepath.Join(root, registryDir)
	modelHint := ""
	if m, ok := dt.prop("model"); ok {
		modelHint = cstr(m)
	}
	// Resolve before creating anything: abnormal version materials on a selected profile
	// (or an unknown/real-root invalid state) fail without touching the root. Non-phone
	// trees keep the legacy upstream path without phone firmware resolution.
	if _, nonPhone := deviceProfileForModel(modelHint); modelHint == "" || nonPhone {
		if rv := resolveRootVersionForModel(root, dir, profile, modelHint); rv.err != nil {
			return rv.err
		}
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	return writeRegistry(root, dir, dt, raw, profile)
}

// writeRegistry commits the retained tree (when given), the identity, the registry and the
// version stamp for a root, restoring the previous version-bearing files if any write fails
// so a retry is safe. It never deletes or rewrites an existing valid version configuration
// when the root's SystemVersion is unknown/invalid; those states return an error up front.
func writeRegistry(root, dir string, dt *dtNode, keepTree []byte, profile string) error {
	modelProp, _ := dt.prop("model")
	model := cstr(modelProp)
	p := d27Profile()
	if model != "" {
		var known bool
		p, known = deviceProfileForModel(model)
		if !known {
			if profile != "" {
				exp, ok := expectedForProfile(profile)
				if !ok {
					return fmt.Errorf("unknown device profile %q", profile)
				}
				if model != exp.model {
					return fmt.Errorf("device profile %q expects model %s, device tree is %s", profile, exp.model, model)
				}
			}
			// Non-phone roots keep the upstream path.
			return writeNonPhoneRegistry(root, dir, dt, keepTree)
		}
		if !p.Enabled {
			return fmt.Errorf("device profile %s is disabled", p.ID)
		}
		if profile != "" {
			exp, ok := expectedForProfile(profile)
			if !ok {
				return fmt.Errorf("unknown device profile %q", profile)
			}
			if p.ProductType != exp.model {
				return fmt.Errorf("device profile %q expects model %s, device tree is %s", profile, exp.model, p.ProductType)
			}
		}
	} else if profile != "" {
		exp, ok := expectedForProfile(profile)
		if !ok {
			return fmt.Errorf("unknown device profile %q", profile)
		}
		if exp.model != d27DeviceProfile.ProductType {
			return fmt.Errorf("device profile %q expects model %s, device tree has no model", profile, exp.model)
		}
	}
	rv := resolveRootVersionForModel(root, dir, profile, model)
	if rv.err != nil {
		return rv.err
	}
	snaps, err := snapshotVersionFiles(dir)
	if err != nil {
		return err
	}
	fail := func(err error) error { snaps.restore(); return err }
	if keepTree != nil {
		if err := writeFileAtomic(filepath.Join(dir, registryTree), keepTree); err != nil {
			return fail(err)
		}
	}
	if err := writeIdentity(root, dir, dt, rv); err != nil {
		return fail(err)
	}
	// One persisted per-installation identity per profile, created before registry.bin so
	// the IOKit registry and DeviceTree fills carry the same serial/UUID/ECID/MACs ikernel
	// will load, in this profile's independent namespace.
	devID, err := ensureDeviceIdentityForProfile(root, p)
	if err != nil {
		return fail(fmt.Errorf("device identity: %w", err))
	}
	reg := buildRegistryForProfile(dt, false, iokitBuildVersionForState(rv), devID, p)
	if err := writeVersionFile(filepath.Join(dir, registryFile), serializeRegistry(nodeValue(reg))); err != nil {
		return fail(err)
	}
	if err := writeVersionFile(filepath.Join(dir, registryStamp), []byte(registryVersion)); err != nil {
		return fail(err)
	}
	return nil
}

// writeNonPhoneRegistry keeps the upstream non-phone path: old identity fields, default
// IOKitBuildVersion, and the same safe commit/restore around the version-bearing files.
func writeNonPhoneRegistry(root, dir string, dt *dtNode, keepTree []byte) error {
	snaps, err := snapshotVersionFiles(dir)
	if err != nil {
		return err
	}
	fail := func(err error) error { snaps.restore(); return err }
	if keepTree != nil {
		if err := writeFileAtomic(filepath.Join(dir, registryTree), keepTree); err != nil {
			return fail(err)
		}
	}
	if err := writeNonPhoneIdentity(root, dir, dt); err != nil {
		return fail(err)
	}
	reg := buildRegistryWithVersion(dt, false, defaultIOKitBuildVersion)
	if err := writeVersionFile(filepath.Join(dir, registryFile), serializeRegistry(nodeValue(reg))); err != nil {
		return fail(err)
	}
	if err := writeVersionFile(filepath.Join(dir, registryStamp), []byte(registryVersion)); err != nil {
		return fail(err)
	}
	return nil
}

func writeRegistryAndStamp(dir string, v value, stamp string) error {
	if err := writeFileAtomic(filepath.Join(dir, registryFile), serializeRegistry(v)); err != nil {
		return err
	}
	return writeFileAtomic(filepath.Join(dir, registryStamp), []byte(stamp))
}

func writeFileAtomic(path string, data []byte) error {
	return writeFileAtomicMode(path, data, 0o644)
}

func writeFileAtomicMode(path string, data []byte, mode os.FileMode) error {
	tmp, err := os.CreateTemp(filepath.Dir(path), filepath.Base(path)+".tmp-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if err := tmp.Chmod(mode); err != nil {
		tmp.Close()
		return err
	}
	_, writeErr := tmp.Write(data)
	var syncErr error
	if writeErr == nil {
		// Flush data extents before rename so a sudden host crash or kernel panic
		// cannot leave a renamed multi-MB file (launchd.plist, registry.bin) with
		// zero-filled blocks while its small version stamp survives (#1200, #1026).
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
	return os.Rename(tmp.Name(), path)
}

func registryCmd(args []string) error {
	fl := flag.NewFlagSet("registry", flag.ExitOnError)
	root := fl.String("root", "", "the root whose registry to make again if an older fwprep made it")
	device := fl.String("device", "", "the selected device profile (e.g. iPhone14,7-ios18); pins the expected firmware version")
	camera := fl.Bool("camera", false, "include the experimental D27 camera and preview scaler in an output registry")
	fl.Parse(args)
	if *root != "" {
		if *camera || fl.NArg() > 1 {
			usage()
		}
		made, err := refreshRegistryFor(*root, fl.Arg(0), *device)
		if made {
			fmt.Println("registry: made again")
		}
		return err
	}
	if *device != "" || fl.NArg() != 2 {
		usage()
	}
	return makeRegistry(fl.Arg(0), fl.Arg(1), *camera)
}
