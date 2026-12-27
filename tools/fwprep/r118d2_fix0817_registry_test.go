// SPDX-License-Identifier: GPL-3.0-or-later

package main

import "testing"

// R118-D2-FIX-08.17 P0-B: the external display pipe (dispext0) carries a framebuffer service
// of its own, as the phone's IOMobileFramebuffer.framework expects: it counts the pipes by
// device_type and waits for one framebuffer service per pipe. The external head is marked
// IOMFBDisplayExternal=true under dispext0, and it is not the built-in panel. A tree without
// dispext0 (iPhone 14,7) is unchanged: one framebuffer service, under disp0.

type fix0817Shim struct {
	node   *regNode
	parent *regNode
	path   string
}

func fix0817Shims(n, parent *regNode, path string) []fix0817Shim {
	here := path + "/" + n.name
	var out []fix0817Shim
	if n.class == "IOMobileFramebufferShim" {
		out = append(out, fix0817Shim{n, parent, here})
	}
	for _, c := range n.children {
		out = append(out, fix0817Shims(c, n, here)...)
	}
	return out
}

func TestFix0817ExternalFramebufferShim(t *testing.T) {
	tree := func(extra string) *dtNode {
		children := []*dtNode{{props: []dtProp{{name: "name", value: []byte("disp0\x00")},
			{name: "compatible", value: []byte("disp0,t8140\x00")},
			{name: "device_type", value: []byte("display-subsystem\x00")}}}}
		if extra != "" {
			children = append(children, &dtNode{props: []dtProp{{name: "name", value: []byte(extra + "\x00")},
				{name: "compatible", value: []byte(extra + ",t8140\x00")},
				{name: "device_type", value: []byte("ext-display-subsystem\x00")}}})
		}
		return &dtNode{props: []dtProp{{name: "name", value: []byte("device-tree\x00")}}, children: children}
	}

	// D93-like: disp0 and dispext0. Two framebuffer services, each under its own pipe.
	reg := buildRegistry(tree("dispext0"), false)
	shims := fix0817Shims(reg, nil, "")
	if len(shims) != 2 {
		t.Fatalf("D93-like registry has %d framebuffer services, want 2 (one per display pipe)", len(shims))
	}
	byParent := map[string]bool{}
	for _, s := range shims {
		if s.parent == nil {
			t.Fatalf("shim %s has no parent", s.path)
		}
		byParent[s.parent.name] = true
		ext, i := s.node.props.get("IOMFBDisplayExternal")
		if i < 0 {
			t.Fatalf("shim %s: IOMFBDisplayExternal missing", s.path)
		}
		wantExt := s.parent.name == "dispext0"
		if got, ok := ext.(vBool); !ok || bool(got) != wantExt {
			t.Fatalf("shim %s: IOMFBDisplayExternal = %v, want %v", s.path, ext, wantExt)
		}
		if c, i := s.node.props.get("IOClass"); i < 0 || c != vStr("IOMobileFramebufferShim") {
			t.Fatalf("shim %s: IOClass = %v", s.path, c)
		}
		if c, i := s.node.props.get("IOUserClientClass"); i < 0 || c != vStr("IOMobileFramebufferUserClient") {
			t.Fatalf("shim %s: IOUserClientClass = %v", s.path, c)
		}
		if l, i := s.node.props.get("IOMFBNumLayers"); i < 0 || l == nil {
			t.Fatalf("shim %s: IOMFBNumLayers missing", s.path)
		}
		// The class chain must conform to IOMobileFramebuffer for the framework's matching.
		conforms := false
		for _, c := range s.node.chain {
			if c == "IOMobileFramebuffer" {
				conforms = true
			}
		}
		if !conforms {
			t.Fatalf("shim %s: chain %v does not conform to IOMobileFramebuffer", s.path, s.node.chain)
		}
		// The parent pipe keeps its DeviceTree properties (device_type is what the framework
		// counts the pipes by).
		if _, i := s.parent.props.get("device_type"); i < 0 {
			t.Fatalf("pipe %s lost its device_type after the shim was added", s.parent.name)
		}
	}
	if !byParent["disp0"] || !byParent["dispext0"] {
		t.Fatalf("framebuffer services not under both pipes: %v", byParent)
	}
	// Distinct registry ids: two separate services, not the same object twice.
	if shims[0].node.id == shims[1].node.id {
		t.Fatal("the two framebuffer services share a registry id")
	}

	// D27-like: disp0 only. Unchanged: one framebuffer service, the built-in panel's.
	reg27 := buildRegistry(tree(""), false)
	shims27 := fix0817Shims(reg27, nil, "")
	if len(shims27) != 1 {
		t.Fatalf("D27-like registry has %d framebuffer services, want 1", len(shims27))
	}
	if shims27[0].parent == nil || shims27[0].parent.name != "disp0" {
		t.Fatalf("D27-like framebuffer is not under disp0")
	}
	if ext, i := shims27[0].node.props.get("IOMFBDisplayExternal"); i < 0 || ext != vBool(false) {
		t.Fatalf("D27-like framebuffer IOMFBDisplayExternal = %v, want false", ext)
	}
}

// The real iPhone 17,1 DeviceTree (R118_D93_DEVICETREE): dispext0 exists with
// device_type ext-display-subsystem, and the registry gives it a framebuffer service beside
// disp0's, while keeping both display pipes the framework counts.
func TestFix0817RealD93ExternalFramebuffer(t *testing.T) {
	path, _ := readR118D93DT(t)
	dt, _, err := readDeviceTree(path)
	if err != nil {
		t.Fatalf("parse D93 DeviceTree: %v", err)
	}
	if findDT(dt, "dispext0") == nil {
		t.Fatal("D93 DeviceTree has no dispext0")
	}
	reg := buildRegistryForProfile(dt, false, defaultIOKitBuildVersion, nil, d93Profile())
	shims := fix0817Shims(reg, nil, "")
	if len(shims) != 2 {
		t.Fatalf("real D93 registry has %d framebuffer services, want 2", len(shims))
	}
	for _, s := range shims {
		wantExt := s.parent != nil && s.parent.name == "dispext0"
		ext, _ := s.node.props.get("IOMFBDisplayExternal")
		if ext != vBool(wantExt) {
			t.Fatalf("real D93 shim %s: IOMFBDisplayExternal = %v, want %v", s.path, ext, wantExt)
		}
		if wantExt {
			dtv, _ := s.parent.props.get("device_type")
			if got := cstrTest(dtv); got != "ext-display-subsystem" {
				t.Fatalf("dispext0 device_type = %q", got)
			}
			if fw, i := s.parent.props.get("framebuffer-width"); i >= 0 {
				if w := dtPropU32(fw); w != 4096 {
					t.Fatalf("dispext0 framebuffer-width = %d, want 4096", w)
				}
			} else {
				t.Fatal("dispext0 framebuffer-width missing")
			}
			if fh, i := s.parent.props.get("framebuffer-height"); i >= 0 {
				if h := dtPropU32(fh); h != 2160 {
					t.Fatalf("dispext0 framebuffer-height = %d, want 2160", h)
				}
			} else {
				t.Fatal("dispext0 framebuffer-height missing")
			}
		}
	}
	// Both device_types the framework counts the pipes by are still there.
	var pipes int
	var count func(n *regNode)
	count = func(n *regNode) {
		if v, i := n.props.get("device_type"); i >= 0 {
			s := cstrTest(v)
			if s == "display-subsystem" || s == "ext-display-subsystem" {
				pipes++
			}
		}
		for _, c := range n.children {
			count(c)
		}
	}
	count(reg)
	if pipes != 2 {
		t.Fatalf("D93 registry has %d display pipes, want 2", pipes)
	}
}

func cstrTest(v value) string {
	switch d := v.(type) {
	case vData:
		s := string(d)
		if len(s) > 0 && s[len(s)-1] == 0 {
			s = s[:len(s)-1]
		}
		return s
	case vStr:
		return string(d)
	}
	return ""
}

func dtPropU32(v value) uint32 {
	switch x := v.(type) {
	case vNum:
		return uint32(x)
	case vData:
		if len(x) >= 4 {
			return uint32(x[0]) | uint32(x[1])<<8 | uint32(x[2])<<16 | uint32(x[3])<<24
		}
	case vU32:
		return uint32(x)
	}
	return 0
}
