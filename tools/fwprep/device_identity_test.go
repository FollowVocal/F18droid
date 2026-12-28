// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func identityTestRoot(t *testing.T) string {
	t.Helper()
	root := t.TempDir()
	if err := os.MkdirAll(filepath.Join(root, "private/var"), 0o755); err != nil {
		t.Fatal(err)
	}
	return root
}

func identityTestTree() *dtNode {
	return &dtNode{
		props: []dtProp{
			{name: "name", value: []byte("device-tree\x00")},
			{name: "model", value: []byte("iPhone14,7\x00")},
			{name: "compatible", value: []byte("D27AP\x00iPhone14,7\x00")},
			{name: "serial-number", placeholder: true},
			{name: "mlb-serial-number", placeholder: true},
			{name: "model-number", placeholder: true},
			{name: "region-info", placeholder: true},
			{name: "chip-id", placeholder: true},
			{name: "board-id", placeholder: true},
		},
		children: []*dtNode{
			{props: []dtProp{{name: "name", value: []byte("chosen\x00")}, {name: "unique-chip-id", placeholder: true}}},
			{props: []dtProp{{name: "name", value: []byte("product\x00")},
				{name: "mac-address-wifi0", placeholder: true},
				{name: "mac-address-bluetooth0", placeholder: true},
				{name: "mac-address-ethernet0", placeholder: true},
				{name: "local-mac-address", placeholder: true}}},
		},
	}
}

func findRegNode(n *regNode, name string) *regNode {
	if n.name == name {
		return n
	}
	for _, c := range n.children {
		if f := findRegNode(c, name); f != nil {
			return f
		}
	}
	return nil
}

func findRegClass(n *regNode, class string) *regNode {
	if n.class == class {
		return n
	}
	for _, c := range n.children {
		if f := findRegClass(c, class); f != nil {
			return f
		}
	}
	return nil
}

func propsBytes(t *testing.T, n *regNode, key string) []byte {
	t.Helper()
	if n == nil {
		t.Fatalf("nil node looking for %s", key)
	}
	v, i := n.props.get(key)
	if i < 0 {
		t.Fatalf("node %s lacks property %s", n.name, key)
	}
	switch x := v.(type) {
	case vData:
		return []byte(x)
	case vStr:
		return []byte(x)
	case vU32:
		return []byte{byte(x), byte(x >> 8), byte(x >> 16), byte(x >> 24)}
	case vNum:
		return []byte{byte(x), byte(x >> 8), byte(x >> 16), byte(x >> 24), byte(x >> 32), byte(x >> 40), byte(x >> 48), byte(x >> 56)}
	default:
		t.Fatalf("property %s has unexpected type %T", key, v)
		return nil
	}
}

// TestR1175IdentityMatrix runs the 16 required R117.5 test names. These Go checks are
// HOST MOCK PASS; C++ identityaudit supplies the in-process IOKit/sysctl host audit and
// the DEV-A runtime pass remains gated on separate authorization.
func TestR1175IdentityMatrix(t *testing.T) {
	t.Run("DeviceIdentityProfileTest", func(t *testing.T) {
		p := d27Profile()
		if p.ProductType != "iPhone14,7" || p.BoardConfig != "D27AP" || p.SoC != "A15 / T8110" ||
			p.ChipID != 0x8110 || p.ModelName != "iPhone 14" || !p.Enabled {
			t.Fatalf("D27 profile mismatch: %+v", p)
		}
		d93 := d93Profile()
		if d93.ProductType != "iPhone17,1" || d93.BoardConfig != "D93AP" || d93.SoC != "A18 Pro / T8140" ||
			d93.ProductName != "iPhone 16 Pro" || d93.TargetType != "D93" {
			t.Fatalf("D93 profile mismatch: %+v", d93)
		}
		if !d93.Enabled || d93.ChipID != 0x8140 || d93.BoardID != 0x0C {
			t.Fatalf("D93 must be enabled with verified chip/board ids: %+v", d93)
		}
		if d93.ModelNumberDisplay() != "MYLN3CH/A" || d93.RegulatoryModel != "A3294" || d93.RegionInfo != "CH/A" {
			t.Fatalf("D93 verified model/regulatory/region mismatch: %+v", d93)
		}
		if p.identityRelPath() == d93.identityRelPath() {
			t.Fatal("D27 and D93 identity paths must not be shared")
		}
	})
	t.Run("D27ProductTypeTest", func(t *testing.T) {
		if p, ok := deviceProfileForModel("iPhone14,7"); !ok || p.ID != "D27" {
			t.Fatal("iPhone14,7 must select D27")
		}
		if p, ok := deviceProfileForModel("iPhone17,1"); !ok || p.ID != "D93" {
			t.Fatal("iPhone17,1 must resolve to reserved D93 profile")
		}
	})
	t.Run("D27BoardConfigTest", func(t *testing.T) {
		if d27Profile().BoardConfig != "D27AP" || string(buildFills(d27Profile())["board-id"]) != string(u32(0x0E)) {
			t.Fatal("D27 board config mismatch")
		}
	})
	t.Run("ModelNameTest", func(t *testing.T) {
		if d27Profile().ProductName != "iPhone 14" || d27Profile().ModelName != "iPhone 14" {
			t.Fatal("Model Name must be iPhone 14")
		}
	})
	t.Run("ModelNumberSourceTest", func(t *testing.T) {
		p := d27Profile()
		if p.ModelNumberDisplay() != "MPUX3CH/A" || p.RegulatoryModel != "A2649" {
			t.Fatalf("D27 model number = %q regulatory=%q", p.ModelNumberDisplay(), p.RegulatoryModel)
		}
		if !strings.Contains(p.ModelNumberSource, "edd386c3") || !strings.Contains(p.ModelNumberSource, "vary") {
			t.Fatalf("provenance must name upstream commit and regional variation: %q", p.ModelNumberSource)
		}
	})
	t.Run("SerialGenerationTest", func(t *testing.T) {
		for i := 0; i < 100; i++ {
			id, err := generateDeviceIdentity()
			if err != nil {
				t.Fatal(err)
			}
			if len(id.Serial) != 12 || !strings.ContainsRune("CDFGHJKMNP", rune(id.Serial[0])) {
				t.Fatalf("bad serial %q", id.Serial)
			}
		}
	})
	t.Run("SerialUniquenessTest", func(t *testing.T) {
		seen := map[string]bool{}
		for i := 0; i < 1000; i++ {
			id, err := generateDeviceIdentity()
			if err != nil {
				t.Fatal(err)
			}
			if seen[id.Serial] {
				t.Fatalf("duplicate serial %q", id.Serial)
			}
			seen[id.Serial] = true
		}
	})
	t.Run("SerialPersistenceTest", func(t *testing.T) {
		root := identityTestRoot(t)
		a, err := ensureDeviceIdentity(root)
		if err != nil {
			t.Fatal(err)
		}
		b, err := ensureDeviceIdentity(root)
		if err != nil || b.Serial != a.Serial {
			t.Fatalf("serial changed on reload: %v %v", a, b)
		}
	})
	t.Run("UUIDPersistenceTest", func(t *testing.T) {
		root := identityTestRoot(t)
		a, _ := ensureDeviceIdentity(root)
		b, _ := ensureDeviceIdentity(root)
		if b.UUID != a.UUID || len(a.UUID) != 36 || a.UUID[14] != '4' {
			t.Fatalf("UUID persistence/version failure: %q %q", a.UUID, b.UUID)
		}
	})
	t.Run("ChipIdConsistencyTest", func(t *testing.T) {
		if d27Profile().ChipID != 0x8110 {
			t.Fatal("D27 Chip ID must be 0x8110")
		}
		root := identityTestRoot(t)
		id, _ := ensureDeviceIdentity(root)
		if id.ECID == 0 || id.ECID == uint64(d27Profile().ChipID) {
			t.Fatal("ECID must be non-zero and distinct from SoC chip-id")
		}
	})
	t.Run("IdentityRestartTest", func(t *testing.T) {
		root := identityTestRoot(t)
		a, _ := ensureDeviceIdentity(root)
		deviceIdentityForTestReset()
		b, err := ensureDeviceIdentity(root)
		if err != nil || *b != *a {
			t.Fatalf("identity changed across reload: %+v vs %+v", a, b)
		}
	})
	t.Run("IdentityUpgradePersistenceTest", func(t *testing.T) {
		root := identityTestRoot(t)
		a, _ := ensureDeviceIdentity(root)
		// In-place APK upgrade preserves Guest Data (private/var); identity file survives.
		raw, err := os.ReadFile(filepath.Join(root, deviceIdentityRelPath))
		if err != nil {
			t.Fatal(err)
		}
		root2 := identityTestRoot(t)
		dst := filepath.Join(root2, deviceIdentityRelPath)
		if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(dst, raw, 0o644); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(root2, "private/var/new-apk-marker"), []byte("upgrade"), 0o644); err != nil {
			t.Fatal(err)
		}
		deviceIdentityForTestReset()
		b, err := ensureDeviceIdentity(root2)
		if err != nil || b.Serial != a.Serial || b.UUID != a.UUID || b.ECID != a.ECID {
			t.Fatalf("identity changed after simulated upgrade: %+v vs %+v", a, b)
		}
	})
	t.Run("AboutPageIdentityTest", func(t *testing.T) {
		p := d27Profile()
		if p.ProductName != "iPhone 14" || p.ModelNumberDisplay() != "MPUX3CH/A" {
			t.Fatalf("About identity mismatch: %+v", p)
		}
		root := identityTestRoot(t)
		id, _ := ensureDeviceIdentity(root)
		if len(id.Serial) != 12 {
			t.Fatal("About serial not generated")
		}
	})
	t.Run("MobileGestaltIdentityAudit", func(t *testing.T) {
		root := identityTestRoot(t)
		id, err := ensureDeviceIdentity(root)
		if err != nil {
			t.Fatal(err)
		}
		reg := buildRegistryWithVersionAndIdentity(identityTestTree(), false, defaultIOKitBuildVersion, id)
		chosen := findRegNode(reg, "chosen")
		ecid := propsBytes(t, chosen, "unique-chip-id")
		if !bytes.Equal(ecid, u64(id.ECID)) {
			t.Fatalf("chosen unique-chip-id = %x, want %x", ecid, u64(id.ECID))
		}
		dt := findRegNode(reg, "device-tree")
		if got := propsBytes(t, dt, "serial-number"); string(got) != id.Serial+"\x00" {
			t.Fatalf("serial-number = %q", got)
		}
		if got := propsBytes(t, dt, "model-number"); string(got) != "MPUX3\x00" {
			t.Fatalf("model-number = %q", got)
		}
		if got := propsBytes(t, dt, "region-info"); string(got) != "CH/A\x00" {
			t.Fatalf("region-info = %q", got)
		}
		if got := propsBytes(t, dt, "chip-id"); !bytes.Equal(got, u32(0x8110)) {
			t.Fatalf("chip-id = %x", got)
		}
		platform := findRegClass(reg, "AppleARMPE")
		if got := propsBytes(t, platform, "IOPlatformSerialNumber"); string(got) != id.Serial {
			t.Fatalf("IOPlatformSerialNumber = %q", got)
		}
		if got := propsBytes(t, platform, "IOPlatformUUID"); string(got) != id.UUID {
			t.Fatalf("IOPlatformUUID = %q", got)
		}
	})
	t.Run("IOKitIdentityAudit", func(t *testing.T) {
		root := identityTestRoot(t)
		id, _ := ensureDeviceIdentity(root)
		reg := buildRegistryWithVersionAndIdentity(identityTestTree(), false, defaultIOKitBuildVersion, id)
		platform := findRegClass(reg, "AppleARMPE")
		if platform == nil {
			t.Fatal("platform AppleARMPE node missing")
		}
		// Runtime class promotion to IOPlatformExpertDevice is exercised by
		// tests/host/identityaudit.cpp; here verify fwprep seeded the same serial/UUID.
		if string(propsBytes(t, platform, "IOPlatformSerialNumber")) != id.Serial ||
			string(propsBytes(t, platform, "IOPlatformUUID")) != id.UUID {
			t.Fatal("registry platform identity differs from DeviceIdentity")
		}
	})
	t.Run("SysctlIdentityAudit", func(t *testing.T) {
		// Static audit only (Guest runtime is DEV-A gated): sysctl source must read the
		// shared identity rather than a hard-coded UUID/model.
		raw, err := os.ReadFile("../../kernel/bsd_sysctl.cpp")
		if err != nil {
			t.Fatal(err)
		}
		s := string(raw)
		if !strings.Contains(s, `"kern.uuid", {0}, [] { return str(device_identity::uuid_str()); }`) {
			t.Fatal("kern.uuid is not wired to DeviceIdentity")
		}
		if strings.Contains(s, "2E2AB47B-9C29-3D5B-9F11-2F6E6C2C1A27") {
			t.Fatal("hard-coded kern.uuid still present")
		}
		if !strings.Contains(s, "identity::get().machine") || !strings.Contains(s, "identity::get().board") {
			t.Fatal("hw.machine/hw.model not wired to identity")
		}
	})
}

// deviceIdentityForTestReset clears the Go-side parse cache (pure Go implementation has no
// global state); kept as a seam so tests read as restart scenarios.
func deviceIdentityForTestReset() {}
