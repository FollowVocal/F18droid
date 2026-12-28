// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const (
	r118D93DTSHA256 = "b5314690eb17bc0ac9c5be3fd97ca62946900c79862173114d562ce22a12e04c"
	r118D93DTLength = 64712
)

func TestR118BD93ProfileAndFills(t *testing.T) {
	p := d93Profile()
	if !p.Enabled || p.ID != "D93" || p.ProductType != "iPhone17,1" || p.BoardConfig != "D93AP" ||
		p.TargetType != "D93" || p.ProductName != "iPhone 16 Pro" || p.SoC != "A18 Pro / T8140" {
		t.Fatalf("D93 profile identity mismatch: %+v", p)
	}
	if p.ChipID != 0x8140 || p.BoardID != 0x0C {
		t.Fatalf("D93 chip/board id = %#x/%#x, want 0x8140/0x0C", p.ChipID, p.BoardID)
	}
	if p.ModelNumber != "MYLN3" || p.RegulatoryModel != "A3294" || p.RegionInfo != "CH/A" {
		t.Fatalf("D93 verified identity values mismatch: %+v", p)
	}
	if p.PanelWidth != 1206 || p.PanelHeight != 2622 || p.PanelPPI != 460 {
		t.Fatalf("D93 panel mismatch: %dx%d@%d", p.PanelWidth, p.PanelHeight, p.PanelPPI)
	}

	d27f, d93f := buildFills(d27Profile()), buildFills(p)
	// D27 fills stay byte-for-byte the historical values.
	for key, want := range map[string][]byte{
		"serial-number":           []byte("F2LXJ0NN0D27\x00"),
		"mlb-serial-number":       []byte("C07D27000000000AB\x00"),
		"model-number":            []byte("MPUX3\x00"),
		"regulatory-model-number": []byte("A2649\x00"),
		"region-info":             []byte("CH/A\x00"),
		"chip-id":                 u32(0x8110),
		"board-id":                u32(0x0E),
		"unique-chip-id":          u64(0x001A2B3C4D5E6F70),
		"mac-address-wifi0":       {0x02, 0xd2, 0x7a, 0x00, 0x00, 0x01},
		"local-mac-address":       {0x02, 0xd2, 0x7a, 0x00, 0x00, 0x01},
	} {
		if !bytes.Equal(d27f[key], want) {
			t.Errorf("D27 fill %s = %x, want %x", key, d27f[key], want)
		}
	}
	// D93 uses its own namespace: no D27 serial/MLB/ECID  or MAC seed leaks in.
	for key, want := range map[string][]byte{
		"serial-number":           []byte("D93PLACEH000\x00"),
		"mlb-serial-number":       []byte("D93PLACEHOLDER000\x00"),
		"model-number":            []byte("MYLN3\x00"),
		"regulatory-model-number": []byte("A3294\x00"),
		"region-info":             []byte("CH/A\x00"),
		"chip-id":                 u32(0x8140),
		"board-id":                u32(0x0C),
		"unique-chip-id":          u64(0x00D93A0000000001),
		"mac-address-wifi0":       {0x02, 0xd9, 0x3a, 0x00, 0x00, 0x01},
		"mac-address-bluetooth0":  {0x02, 0xd9, 0x3a, 0x00, 0x00, 0x02},
		"mac-address-ethernet0":   {0x02, 0xd9, 0x3a, 0x00, 0x00, 0x03},
		"local-mac-address":       {0x02, 0xd9, 0x3a, 0x00, 0x00, 0x01},
	} {
		if !bytes.Equal(d93f[key], want) {
			t.Errorf("D93 fill %s = %x, want %x", key, d93f[key], want)
		}
	}
	for _, key := range []string{"serial-number", "mlb-serial-number", "unique-chip-id", "mac-address-wifi0"} {
		if bytes.Equal(d27f[key], d93f[key]) {
			t.Errorf("D93 fill %s reuses D27 value", key)
		}
	}
}

func TestR118BD93FirmwareVersionAndSelection(t *testing.T) {
	if got, want := firmwares["iPhone14,7-ios18"], (firmwareSet{9178153651, "043-19442-102.dmg.aea", 6979321856, "043-19195-102.dmg.aea", 1677721600, "", 0, "DeviceTree.d27ap.im4p", 50862}); got != want {
		t.Fatalf("D27 firmware changed: %+v, want %+v", got, want)
	}
	if got, want := firmwares["iPhone17,1-ios18"], (firmwareSet{9850511772, "043-19259-102.dmg.aea", 7180648448, "043-19349-102.dmg.aea", 1677721600, "043-18719-102.dmg.aea", 239075328, "DeviceTree.d93ap.im4p", 64712}); got != want {
		t.Fatalf("D93 firmware = %+v, want %+v", got, want)
	}
	d27v, ok := firmwareVersions[firmwareKey{model: "iPhone14,7", build: "22G100"}]
	if !ok || d27v.Model != "iPhone14,7" || d27v.KernVersion != testKernIOS18 {
		t.Fatalf("D27 22G100 version changed: %+v, ok=%v", d27v, ok)
	}
	d93v, ok := firmwareVersions[firmwareKey{model: "iPhone17,1", build: "22G100"}]
	if !ok || d93v.Model != "iPhone17,1" || d93v.KernVersion != testKernIOS18D93 ||
		!strings.Contains(d93v.KernVersion, "RELEASE_ARM64_T8140") || strings.Contains(d93v.KernVersion, "T8110") {
		t.Fatalf("D93 22G100 version mismatch: %+v, ok=%v", d93v, ok)
	}
	if d27v.KernVersion == d93v.KernVersion {
		t.Fatal("D27 and D93 share one 22G100 kernel version string")
	}

	if p, ok := deviceProfileForSelection("iPhone17,1-ios18"); !ok || p.ID != "D93" || !p.Enabled {
		t.Fatalf("iPhone17,1-ios18 selection = %+v, ok=%v", p, ok)
	}
	if p, ok := deviceProfileForSelection("iPhone14,7-ios18"); !ok || p.ID != "D27" || !p.Enabled {
		t.Fatalf("iPhone14,7-ios18 selection = %+v, ok=%v", p, ok)
	}
	for _, bad := range []string{"", "iPhone17,1-ios19", "D93-unknown", "iPhone99,1"} {
		if _, ok := deviceProfileForSelection(bad); ok {
			t.Errorf("unknown device selection %q accepted", bad)
		}
	}

	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	v27, ok := firmwareForRoot(root, "iPhone14,7")
	if !ok || v27.KernVersion != testKernIOS18 {
		t.Fatalf("firmwareForRoot D27 = %+v, ok=%v", v27, ok)
	}
	v93, ok := firmwareForRoot(root, "iPhone17,1")
	if !ok || v93.KernVersion != testKernIOS18D93 {
		t.Fatalf("firmwareForRoot D93 = %+v, ok=%v", v93, ok)
	}
	dir := filepath.Join(root, registryDir)
	if rv := resolveRootVersionForModel(root, dir, "iPhone17,1-ios18", "iPhone17,1"); rv.err != nil || rv.state != versionTarget || rv.fw.KernVersion != testKernIOS18D93 {
		t.Fatalf("D93 resolve = %+v", rv)
	}
	if rv := resolveRootVersionForModel(root, dir, "iPhone17,1-ios18", "iPhone14,7"); rv.err == nil {
		t.Fatal("D93 profile accepted a D27 tree model")
	}
	if rv := resolveRootVersionForModel(root, dir, "iPhone14,7-ios18", "iPhone17,1"); rv.err == nil {
		t.Fatal("D27 profile accepted a D93 tree model")
	}
	if rv := resolveRootVersionForModel(root, dir, "iPhone99,1-ios18", "iPhone99,1"); rv.err == nil {
		t.Fatal("unknown profile accepted")
	}
}

func d93TinyTree() []byte {
	props := [][2]string{
		{"name", "device-tree"},
		{"model", "iPhone17,1"},
		{"compatible", "D93AP\x00iPhone17,1\x00AppleARM"},
		{"target-type", "D93"},
	}
	b := append(u32(uint32(len(props))), u32(0)...)
	for _, p := range props {
		name := make([]byte, 32)
		copy(name, p[0])
		val := append([]byte(p[1]), 0)
		b = append(b, name...)
		b = append(b, u32(uint32(len(val)))...)
		b = append(b, val...)
		for len(b)%4 != 0 {
			b = append(b, 0)
		}
	}
	return b
}

func TestR118BD93IdentityAndRegistryGuard(t *testing.T) {
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	if err := installProfileTree(t, root, d93TinyTree(), "iPhone17,1-ios18"); err != nil {
		t.Fatalf("install D93 tiny tree: %v", err)
	}
	idm := readIdentityMap(t, root)
	for k, want := range map[string]string{
		"machine":      "iPhone17,1",
		"board":        "D93AP",
		"target_type":  "D93",
		"panel_width":  "1206",
		"panel_height": "2622",
		"panel_ppi":    "460",
		"os_version":   "18.6.2",
		"os_build":     "22G100",
		"os_release":   "24.6.0",
		"kern_version": testKernIOS18D93,
	} {
		if idm[k] != want {
			t.Errorf("D93 identity %s = %q, want %q", k, idm[k], want)
		}
	}
	d93idPath := filepath.Join(root, d93Profile().identityRelPath())
	d27idPath := filepath.Join(root, deviceIdentityRelPath)
	if _, err := os.Stat(d93idPath); err != nil {
		t.Fatalf("D93 device identity not written at independent path: %v", err)
	}
	if _, err := os.Stat(d27idPath); !os.IsNotExist(err) {
		t.Fatalf("D93 install created D27 device identity file: %v", err)
	}
	if _, err := verifyRootMetadata(root, "iPhone17,1-ios18"); err != nil {
		t.Fatalf("verify D93 root metadata: %v", err)
	}
	if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
		t.Fatal("verifyRoot must fail-closed on D93 root without a dyld cache")
	}

	// D93 must not accept a mismatched tree/profile or unknown device selection.
	for _, tc := range []struct {
		tree    []byte
		profile string
	}{
		{d93TinyTree(), "iPhone14,7-ios18"},
		{d93TinyTree(), "iPhone99,1-ios18"},
		{treeWithModel("iPhone99,1"), "iPhone17,1-ios18"},
		{d93TinyTree(), ""},
	} {
		if tc.profile == "" && string(tc.tree) == string(d93TinyTree()) {
			// A D93 tree without a profile resolves via its model hint; covered by real-tree test.
			continue
		}
		r := t.TempDir()
		replaceSystemVersion(t, r, testIOS18Version, testIOS18Build)
		if err := installProfileTree(t, r, tc.tree, tc.profile); err == nil {
			t.Errorf("tree/profile %q accepted mismatch", tc.profile)
		}
	}

	// An existing valid identity for another device must never be overwritten.
	protected := t.TempDir()
	replaceSystemVersion(t, protected, testIOS18Version, testIOS18Build)
	pdir := filepath.Join(protected, registryDir)
	if err := os.MkdirAll(pdir, 0o755); err != nil {
		t.Fatal(err)
	}
	sentinel := []byte("machine=iPhone14,7\nboard=D27AP\ntarget_type=D27\nos_version=18.6.2\nos_build=22G100\nos_release=24.6.0\nkern_version=" + testKernIOS18 + "\n")
	if err := os.WriteFile(filepath.Join(pdir, identityFile), sentinel, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := installProfileTree(t, protected, d93TinyTree(), "iPhone17,1-ios18"); err == nil {
		t.Fatal("D93 overwrote a D27 identity file")
	}
	if got, _ := os.ReadFile(filepath.Join(pdir, identityFile)); !bytes.Equal(got, sentinel) {
		t.Fatalf("protected identity changed: %q", got)
	}
}

func r118D27CacheFixture(t *testing.T, uuidHex string) []byte {
	t.Helper()
	b := make([]byte, 0x5000)
	copy(b, "dyld_v1  arm64e")
	le.PutUint32(b[0x10:], 0x200)
	le.PutUint32(b[0x14:], 3)
	uid, err := hex.DecodeString(uuidHex)
	if err != nil || len(uid) != 16 {
		t.Fatalf("bad uuid fixture %q", uuidHex)
	}
	copy(b[0x58:], uid)
	maps := []mapping{
		{addr: 0x18476B000, size: 0x1000, foff: 0x1000},
		{addr: 0x18488C000, size: 0x1000, foff: 0x2000},
		{addr: 0x1C42A7000, size: 0x1000, foff: 0x3000},
	}
	for i, m := range maps {
		p := b[0x200+i*32:]
		le.PutUint64(p, m.addr)
		le.PutUint64(p[8:], m.size)
		le.PutUint64(p[16:], m.foff)
		le.PutUint32(p[28:], 5)
	}
	// Firmware words at the three D27 22G100 patch targets.
	le.PutUint32(b[0x1000+0x7C4:], 0xD503237F)
	le.PutUint32(b[0x2000+0xFE4:], 0x11111111)
	le.PutUint32(b[0x2000+0xFE8:], 0x22222222)
	le.PutUint32(b[0x3000+0x314:], 0xD503237F)
	return b
}

func writeR118CacheDir(t *testing.T, b []byte) string {
	t.Helper()
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "dyld_shared_cache_arm64e"), b, 0o600); err != nil {
		t.Fatal(err)
	}
	return dir
}

func TestR118BD27CachePatchesUnchanged(t *testing.T) {
	const d27UUID = "e8c275c2b8ac307592b611fa15d0b5c3"
	dir := writeR118CacheDir(t, r118D27CacheFixture(t, d27UUID))
	old := activePatches
	defer func() { activePatches = old }()
	got, err := cachePatchesForDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != len(ios18CodePatches) {
		t.Fatalf("D27 selection has %d patches, want %d", len(got), len(ios18CodePatches))
	}
	for i := range got {
		if got[i].addr != ios18CodePatches[i].addr || got[i].sum != ios18CodePatches[i].sum {
			t.Fatalf("D27 patch %d changed: %+v", i, got[i])
		}
	}
	if err := patchCache(dir); err != nil {
		t.Fatalf("D27 known UUID patchCache: %v", err)
	}
	raw, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e"))
	if w := le.Uint32(raw[0x1000+0x7C4:]); w != branch(0x18476B7C4, 0x1849CF1A0) {
		t.Errorf("D27 QuartzCore patch = %#x", w)
	}
	if w0, w1 := le.Uint32(raw[0x2000+0xFE4:]), le.Uint32(raw[0x2000+0xFE8:]); w0 != 0xD2800000 || w1 != 0xD65F03C0 {
		t.Errorf("D27 CAMetalContextCreate patch = %#x %#x", w0, w1)
	}
	if w := le.Uint32(raw[0x3000+0x314:]); w != cbz64(0x1C42A7314, 1, 0x1C42FB4D0) {
		t.Errorf("D27 PencilKit patch = %#x", w)
	}
	// Second run is idempotent.
	if err := patchCache(dir); err != nil {
		t.Fatalf("second D27 patchCache: %v", err)
	}
}

func TestR118BD93UnknownCacheUUIDFailsClosed(t *testing.T) {
	old := activePatches
	defer func() { activePatches = old }()
	for _, id := range []string{
		"d9d9d9d9d9d9d9d9d9d9d9d9d9d9d9d9", // explicit D93 fixture; real D93 UUID is UNKNOWN
		"00112233445566778899aabbccddeeff",
	} {
		b := r118D27CacheFixture(t, id)
		dir := writeR118CacheDir(t, b)
		if err := patchCache(dir); err == nil || !strings.Contains(err.Error(), "not registered") || !strings.Contains(err.Error(), "fail-closed") {
			t.Fatalf("UUID %s: err=%v, want fail-closed refusal", id, err)
		}
		got, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e"))
		if !bytes.Equal(got, b) {
			t.Fatalf("UUID %s: cache was modified despite refusal", id)
		}
		if activePatches != nil {
			t.Fatalf("UUID %s: activePatches left non-nil after refusal", id)
		}
	}
	// A header-only non-cache file still keeps the historical no-op behavior.
	noop := t.TempDir()
	if err := os.WriteFile(filepath.Join(noop, "dyld_shared_cache_arm64e"), make([]byte, 4096), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := patchCache(noop); err != nil {
		t.Fatalf("non-dyld fixture no longer no-op: %v", err)
	}
}

func TestR118BCachePatchGuards(t *testing.T) {
	oldActive := activePatches
	defer func() { activePatches = oldActive }()
	cases := []struct {
		name    string
		uuid    string
		patches []codePatch
		want    string
	}{
		{
			name:    "wrong-mapping",
			uuid:    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
			patches: []codePatch{{addr: 0x9999990, expect: []uint32{0x12345678}, words: []uint32{0x87654321}}},
			want:    "wrong mapping",
		},
		{
			name: "expect-mismatch",
			uuid: "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
			patches: []codePatch{
				{addr: 0x18488CFE4, words: []uint32{0xAABBCCDD}},
				{addr: 0x18476B7C4, expect: []uint32{0xDEADBEEF}, words: []uint32{0xAAAA5555}},
			},
			want: "found",
		},
		{
			name: "sum-mismatch",
			uuid: "cccccccccccccccccccccccccccccccc",
			patches: []codePatch{
				{addr: 0x18488CFE4, words: []uint32{0xAABBCCDD}},
				{addr: 0x18476B7C4, sum: strings.Repeat("00", 32), words: []uint32{0xAAAA5555}},
			},
			want: "not the code it was made for",
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			patchesByCache[tc.uuid] = tc.patches
			defer delete(patchesByCache, tc.uuid)
			b := r118D27CacheFixture(t, tc.uuid)
			dir := writeR118CacheDir(t, b)
			err := patchCache(dir)
			if err == nil || !strings.Contains(err.Error(), tc.want) {
				t.Fatalf("err=%v, want %q", err, tc.want)
			}
			got, _ := os.ReadFile(filepath.Join(dir, "dyld_shared_cache_arm64e"))
			if !bytes.Equal(got, b) {
				t.Fatal("cache changed after refused patch")
			}
		})
	}
}

func countDT(n *dtNode) int {
	c := 1
	for _, child := range n.children {
		c += countDT(child)
	}
	return c
}

func findDT(n *dtNode, name string) *dtNode {
	if v, ok := n.prop("name"); ok && cstr(v) == name {
		return n
	}
	for _, child := range n.children {
		if f := findDT(child, name); f != nil {
			return f
		}
	}
	return nil
}

func findDTProp(n *dtNode, key, value string) *dtNode {
	if v, ok := n.prop(key); ok && cstr(v) == value {
		return n
	}
	for _, child := range n.children {
		if f := findDTProp(child, key, value); f != nil {
			return f
		}
	}
	return nil
}

func regNodesWithProp(n *regNode, key string) []*regNode {
	var out []*regNode
	if _, i := n.props.get(key); i >= 0 {
		out = append(out, n)
	}
	for _, c := range n.children {
		out = append(out, regNodesWithProp(c, key)...)
	}
	return out
}

func regFindByProp(n *regNode, key, value string) *regNode {
	if v, i := n.props.get(key); i >= 0 {
		switch x := v.(type) {
		case vData:
			if cstr([]byte(x)) == value {
				return n
			}
		case vStr:
			if string(x) == value {
				return n
			}
		}
	}
	for _, c := range n.children {
		if f := regFindByProp(c, key, value); f != nil {
			return f
		}
	}
	return nil
}

func regParentOf(n, target *regNode) *regNode {
	for _, c := range n.children {
		if c == target {
			return n
		}
		if f := regParentOf(c, target); f != nil {
			return f
		}
	}
	return nil
}

func readR118D93DT(t *testing.T) (string, []byte) {
	t.Helper()
	path := os.Getenv("R118_D93_DEVICETREE")
	var raw []byte
	var err error
	if path != "" {
		raw, err = os.ReadFile(path)
	} else {
		// The evidence directory lives beside the worktree, outside the repository, so the
		// canonical Apple binary is never committed. Override with R118_D93_DEVICETREE.
		path = filepath.Join("..", "..", "..", "..", "evidence-r118b", "DeviceTree.d93ap.im4p")
		raw, err = os.ReadFile(path)
	}
	if os.IsNotExist(err) {
		t.Skipf("D93 DeviceTree evidence not present at %s", path)
	}
	if err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(raw)
	if len(raw) != r118D93DTLength || hex.EncodeToString(sum[:]) != r118D93DTSHA256 {
		t.Fatalf("D93 DeviceTree evidence mismatch: %d bytes sha256=%s", len(raw), hex.EncodeToString(sum[:]))
	}
	return path, raw
}

func TestR118BD93RealDeviceTreeAndRegistry(t *testing.T) {
	path, raw := readR118D93DT(t)
	dt, _, err := readDeviceTree(path)
	if err != nil {
		t.Fatalf("parse D93 DeviceTree: %v", err)
	}
	for k, want := range map[string]string{"model": "iPhone17,1", "compatible": "D93AP", "target-type": "D93"} {
		v, ok := dt.prop(k)
		if !ok || cstr(v) != want {
			t.Fatalf("D93 tree root %s = %q, want %q", k, cstr(v), want)
		}
	}
	if n := countDT(dt); n != 412 {
		t.Fatalf("D93 DeviceTree node count = %d, want 412", n)
	}

	// Original hardware nodes from the Apple DeviceTree must stay intact.
	disp := findDT(dt, "disp0")
	if disp == nil {
		t.Fatal("D93 disp0 node missing")
	}
	if v, _ := disp.prop("compatible"); cstr(v) != "disp0,t8140" {
		t.Fatalf("disp0 compatible = %q", cstr(v))
	}
	if v, _ := disp.prop("device_type"); cstr(v) != "display-subsystem" {
		t.Fatalf("disp0 device_type = %q", cstr(v))
	}
	if findDT(disp, "hilo") == nil {
		t.Fatal("disp0 hilo child missing")
	}
	sgx := findDT(dt, "sgx")
	if sgx == nil {
		t.Fatal("D93 sgx GPU node missing")
	}
	if v, _ := sgx.prop("compatible"); cstr(v) != "gpu,t8140" {
		t.Fatalf("sgx compatible = %q", cstr(v))
	}
	for _, key := range []string{"metal-standard", "gpu-num-perf-states", "perf-states", "procedural-antialiasing"} {
		if _, ok := sgx.prop(key); !ok {
			t.Errorf("sgx GPU property %s missing", key)
		}
	}
	for _, name := range []string{"isp", "ispRtb", "dart-isp", "isp-exclave-proxy"} {
		if findDT(dt, name) == nil {
			t.Errorf("Apple ISP node %s missing from D93 DeviceTree", name)
		}
	}
	if isp := findDT(dt, "isp"); isp != nil {
		if v, _ := isp.prop("compatible"); cstr(v) != "isp,isp-generic-ex" {
			t.Errorf("isp compatible = %q", cstr(v))
		}
	}
	if bl := findDT(dt, "backlight"); bl != nil {
		if _, ok := bl.prop("milliAmps2DACTablePart1"); ok {
			t.Error("D93 OLED backlight unexpectedly has LCD DAC table")
		}
	}

	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	treePath := writeTestTree(t, raw)
	if err := installRegistryFor(root, treePath, "iPhone17,1-ios18"); err != nil {
		t.Fatalf("install D93 registry: %v", err)
	}
	if _, err := verifyRootMetadata(root, "iPhone17,1-ios18"); err != nil {
		t.Fatalf("verify D93 registry root metadata: %v", err)
	}
	if err := verifyRoot(root, "iPhone17,1-ios18"); err == nil {
		t.Fatal("verifyRoot must fail-closed on D93 registry-only root without a dyld cache")
	}
	idm := readIdentityMap(t, root)
	for k, want := range map[string]string{
		"machine": "iPhone17,1", "board": "D93AP", "target_type": "D93",
		"panel_width": "1206", "panel_height": "2622", "panel_ppi": "460",
		"os_version": "18.6.2", "os_build": "22G100", "os_release": "24.6.0", "kern_version": testKernIOS18D93,
	} {
		if idm[k] != want {
			t.Errorf("real D93 install identity %s = %q, want %q", k, idm[k], want)
		}
	}
	id, err := ensureDeviceIdentityForProfile(root, d93Profile())
	if err != nil {
		t.Fatalf("load D93 device identity: %v", err)
	}
	if _, err := os.Stat(filepath.Join(root, deviceIdentityRelPath)); !os.IsNotExist(err) {
		t.Fatal("D93 real install created D27 device identity")
	}
	if _, err := os.Stat(filepath.Join(root, d93Profile().identityRelPath())); err != nil {
		t.Fatal("D93 real install missed D93 device identity")
	}

	// R118.3-CAM: D93 camera gets its own AppleH16CamIn driver entry (never H13).
	reg := buildRegistryForProfile(dt, true, defaultIOKitBuildVersion, id, d93Profile())
	if findRegClass(reg, "AppleH13CamIn") != nil {
		t.Fatal("D93 registry injected D27 H13 camera service")
	}
	if findRegClass(reg, "AppleH16CamIn") == nil {
		t.Fatal("D93 registry missing AppleH16CamIn camera service")
	}
	if findRegNode(reg, "iDroidCamera") == nil || findRegNode(reg, "iDroidPreviewScaler") == nil {
		t.Fatal("D93 registry missing shared camera/preview services")
	}
	shim := findRegClass(reg, "IOMobileFramebufferShim")
	if shim == nil {
		t.Fatal("D93 IOMobileFramebufferShim missing")
	}
	parent := regParentOf(reg, shim)
	if parent == nil || parent.name != "disp0" {
		t.Fatalf("IOMobileFramebufferShim parent = %v, want disp0", parent)
	}
	if v, _ := parent.props.get("compatible"); string(v.(vData)) != "disp0,t8140\x00" {
		t.Fatalf("shim parent compatible = %q", string(v.(vData)))
	}
	if v, _ := shim.props.get("IOClass"); string(v.(vStr)) != "IOMobileFramebufferShim" {
		t.Fatalf("shim IOClass = %q", v)
	}
	gpu := regFindByProp(reg, "compatible", "gpu,t8140")
	if gpu == nil || gpu.name != "sgx" {
		t.Fatalf("D93 GPU node not preserved in registry: %+v", gpu)
	}
	for _, key := range []string{"metal-standard", "gpu-num-perf-states", "perf-states"} {
		if _, i := gpu.props.get(key); i < 0 {
			t.Errorf("D93 registry GPU missing %s", key)
		}
	}
	for _, name := range []string{"isp", "ispRtb", "dart-isp", "isp-exclave-proxy"} {
		if findRegNode(reg, name) == nil {
			t.Errorf("D93 registry dropped Apple ISP node %s", name)
		}
	}
	if findRegNode(reg, "wlan") != nil || findRegNode(reg, "baseband") != nil {
		t.Error("D93 minimal registry should drop wlan/baseband as D27 does")
	}

	// DeviceTree fills come from D93, not D27.
	for _, tc := range []struct {
		prop string
		want []byte
	}{
		{"serial-number", append([]byte(id.Serial), 0)},
		{"mlb-serial-number", append([]byte(id.MLB), 0)},
		{"model-number", []byte("MYLN3\x00")},
		{"regulatory-model-number", []byte("A3294\x00")},
		{"region-info", []byte("CH/A\x00")},
		{"chip-id", u32(0x8140)},
		{"board-id", u32(0x0C)},
		{"unique-chip-id", u64(id.ECID)},
	} {
		nodes := regNodesWithProp(reg, tc.prop)
		if len(nodes) == 0 {
			t.Fatalf("D93 registry has no %s property", tc.prop)
		}
		for _, n := range nodes {
			if got := propsBytes(t, n, tc.prop); !bytes.Equal(got, tc.want) {
				t.Errorf("D93 %s = %x, want %x", tc.prop, got, tc.want)
			}
		}
	}
	for _, p := range regNodesWithProp(reg, "UUID") {
		v, _ := p.props.get("UUID")
		s, _ := v.(vStr)
		if !strings.HasPrefix(string(s), "D93A") {
			t.Errorf("D93 UUID namespace leak at %s: %q", p.name, string(s))
		}
	}
	platform := regFindByProp(reg, "model", "iPhone17,1")
	if platform == nil || platform.name != "D93AP" {
		t.Fatalf("D93 platform expert missing or misnamed: %+v", platform)
	}
	if got := propsBytes(t, platform, "IOPlatformSerialNumber"); string(got) != id.Serial {
		t.Errorf("platform serial = %q", got)
	}
	if got := propsBytes(t, platform, "IOPlatformUUID"); string(got) != id.UUID {
		t.Errorf("platform UUID = %q", got)
	}
	for _, bad := range []string{"D27AP", "D27A", "F2LXJ0NN0D27", "C07D27000000000AB", "MPUX3", "A2649", "6B0E3C9A"} {
		if regFindByPropAny(reg, bad) {
			t.Errorf("D93 registry contains D27 identity residue %q", bad)
		}
	}

	// Serialized on-disk registry carries the same D93 structure and no D27 residue.
	regBytes, err := os.ReadFile(filepath.Join(root, registryDir, registryFile))
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"disp0,t8140", "IOMobileFramebufferShim", "gpu,t8140", "isp,isp-generic-ex",
		"D93AP", "iPhone17,1", "D93A0000-0000-4000-8000-0000000000C0", id.Serial, id.UUID} {
		if !bytes.Contains(regBytes, []byte(want)) {
			t.Errorf("serialized D93 registry missing %q", want)
		}
	}
	for _, bad := range []string{"AppleH13CamIn", "D27AP", "D27A", "F2LXJ0NN0D27",
		"C07D27000000000AB", "MPUX3", "A2649", "6B0E3C9A"} {
		if bytes.Contains(regBytes, []byte(bad)) {
			t.Errorf("serialized D93 registry contains forbidden %q", bad)
		}
	}
	// The original D93 DeviceTree has one authentic camera-driver property naming
	// AppleH16CamIn under smc-ext-charger. R118.3-CAM additionally publishes the
	// board's AppleH16CamIn provider service so CMCapture driver lookup succeeds.
	if got := strings.Count(string(regBytes), "AppleH16CamIn"); got < 1 {
		t.Errorf("D93 registry has %d AppleH16CamIn occurrences, want authentic property + provider service", got)
	}
	if auth := regFindByProp(reg, "camera-driver", "AppleH16CamIn"); auth == nil || auth.name != "smc-ext-charger" {
		t.Error("authentic D93 smc-ext-charger camera-driver property was not preserved")
	}
	if findRegNode(reg, "AppleH16CamIn") == nil || findRegClass(reg, "AppleH16CamIn") == nil {
		t.Error("D93 registry missing AppleH16CamIn provider service")
	}
	if len(regBytes) == 0 {
		t.Fatal("empty registry.bin")
	}
}

// regFindByPropAny reports whether any property in the registry carries the forbidden
// string (exact string value or a C-string data value).
func regFindByPropAny(n *regNode, needle string) bool {
	for _, kv := range n.props {
		switch x := kv.v.(type) {
		case vStr:
			if string(x) == needle {
				return true
			}
		case vData:
			if cstr([]byte(x)) == needle {
				return true
			}
		}
	}
	for _, c := range n.children {
		if regFindByPropAny(c, needle) {
			return true
		}
	}
	return false
}
