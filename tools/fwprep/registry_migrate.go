// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"fmt"
	"os"
	"path/filepath"
)

// Reads the subset of OSSerializeBinary emitted by ser.value. Keeping the ordered
// values and number widths preserves the original device-tree entries on rewrite.
type registryReader struct {
	data []byte
}

func (r *registryReader) take(n int) ([]byte, error) {
	if n > len(r.data) {
		return nil, fmt.Errorf("truncated registry")
	}
	b := r.data[:n]
	r.data = r.data[n:]
	return b, nil
}

func (r *registryReader) value(depth int) (value, error) {
	if depth > 128 {
		return nil, fmt.Errorf("registry is nested too deeply")
	}
	b, err := r.take(4)
	if err != nil {
		return nil, err
	}
	tag := le.Uint32(b) &^ sEnd
	kind, n := tag&0x7f000000, int(tag&0x00ffffff)
	switch kind {
	case sString, sSymbol, sData:
		b, err = r.take((n + 3) &^ 3)
		if err != nil {
			return nil, err
		}
		if kind == sData {
			return vData(b[:n]), nil
		}
		if kind == sSymbol {
			if n == 0 || b[n-1] != 0 {
				return nil, fmt.Errorf("invalid registry symbol")
			}
			n--
		}
		return vStr(b[:n]), nil
	case sNumber:
		b, err = r.take(8)
		if err != nil {
			return nil, err
		}
		switch n {
		case 32:
			return vU32(le.Uint64(b)), nil
		case 64:
			return vNum(le.Uint64(b)), nil
		}
	case sBool:
		if n <= 1 {
			return vBool(n == 1), nil
		}
	case sDict, sArray:
		count := n
		if kind == sDict {
			count *= 2
		}
		if count > len(r.data)/4 {
			return nil, fmt.Errorf("truncated registry collection")
		}
		items := make(vArray, count)
		for i := range items {
			if items[i], err = r.value(depth + 1); err != nil {
				return nil, err
			}
		}
		if kind == sArray {
			return items, nil
		}
		dict := make(vDict, n)
		for i := range dict {
			key, ok := items[2*i].(vStr)
			if !ok {
				return nil, fmt.Errorf("invalid registry dictionary key")
			}
			dict[i] = kv{string(key), items[2*i+1]}
		}
		return dict, nil
	}
	return nil, fmt.Errorf("unsupported registry tag %#x", tag)
}

func registryNodes(v value) (vDict, vArray, bool) {
	node, ok := v.(vDict)
	if !ok {
		return nil, nil, false
	}
	children, _ := node.get("children")
	nodes, ok := children.(vArray)
	return node, nodes, ok
}

func maxRegistryID(v value) uint64 {
	node, children, _ := registryNodes(v)
	id, _ := node.get("id")
	maxID, _ := id.(vNum)
	for _, child := range children {
		maxID = max(maxID, vNum(maxRegistryID(child)))
	}
	return uint64(maxID)
}

// setRootIOKitBuildVersion sets the root node's IOKitBuildVersion in a decoded registry,
// preserving every other property.
func setRootIOKitBuildVersion(v value, version string) {
	root, _, ok := registryNodes(v)
	if !ok {
		return
	}
	props, i := root.get("props")
	if pd, ok := props.(vDict); ok {
		pd.set("IOKitBuildVersion", vStr(version))
		root.set("props", pd)
		return
	}
	if i >= 0 {
		root.set("props", vDict{{"IOKitBuildVersion", vStr(version)}})
	}
}

// migrateRegistryVersion updates the OS version metadata of a version 7 registry in place
// when its retained DeviceTree is gone: IOKitBuildVersion (the upstream default for a
// default/legacy root, the verified Darwin release for a target) and the identity's OS
// version fields (or removes the identity for the default/legacy state). Every other registry
// entry is kept. Unknown/invalid states return rv.err before touching any file, and a failed
// commit restores the previous files so a retry is safe. Without a retained tree the root
// model cannot be re-read; this port supports iPhone14,7 only, so the phone defaults apply.
func migrateRegistryVersion(root, dir string, rv rootVersion) error {
	if rv.err != nil {
		return rv.err
	}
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

// Legacy local IPSW installs only have the generated registry. Replace or add the
// battery service and add the motion sensors' and the ringer's services under AppleARMPE
// while preserving every other registry entry. The OS version metadata is updated to the
// resolved firmware state as well (unknown/invalid states fail before any write; a failed
// commit restores the previous files).
func migrateRegistry(root, dir string, rv rootVersion) error {
	if rv.err != nil {
		return rv.err
	}
	snaps, err := snapshotVersionFiles(dir)
	if err != nil {
		return err
	}
	fail := func(err error) error { snaps.restore(); return err }
	path := filepath.Join(dir, registryFile)
	v, err := readRegistry(path)
	if err != nil {
		return fail(err)
	}
	_, children, _ := registryNodes(v)
	for _, child := range children {
		platform, services, ok := registryNodes(child)
		class, _ := platform.get("class")
		if !ok || class != vStr("AppleARMPE") {
			continue
		}
		next := &ids{maxRegistryID(v) + 1}
		battery, names := false, map[value]bool{}
		for i, service := range services {
			node, _, _ := registryNodes(service)
			class, _ := node.get("class")
			name, _ := node.get("name")
			names[name] = true
			if class == vStr("AppleSmartBattery") {
				entryID, _ := node.get("id")
				id, ok := entryID.(vNum)
				if !ok {
					return fail(fmt.Errorf("invalid battery registry ID"))
				}
				services[i] = nodeValue(batteryService(&ids{uint64(id)}))
				battery = true
			}
		}
		if !battery {
			services = append(services, nodeValue(batteryService(next)))
		}
		for _, n := range append(motionServices(&ids{}), ringerService(&ids{})) {
			if !names[vStr(n.name)] {
				n.id = next.take()
				services = append(services, nodeValue(n))
			}
		}
		// The children key already exists on the parsed node.
		platform.set("children", services)
		singleFramebufferLayer(v)
		setRootIOKitBuildVersion(v, iokitBuildVersionForState(rv))
		if err := applyIdentityForMigration(dir, rv); err != nil {
			return fail(err)
		}
		if err := writeVersionFile(path, serializeRegistry(v)); err != nil {
			return fail(err)
		}
		if err := writeVersionFile(filepath.Join(dir, registryStamp), []byte(registryVersion)); err != nil {
			return fail(err)
		}
		return nil
	}
	return fail(fmt.Errorf("registry has no AppleARMPE node"))
}

// singleFramebufferLayer gives every framebuffer service in the registry the one full-frame
// layer buildRegistry gives it (framebufferLayers).
func singleFramebufferLayer(v value) {
	node, children, ok := registryNodes(v)
	if !ok {
		return
	}
	if class, _ := node.get("class"); class == vStr("IOMobileFramebufferShim") {
		if props, i := node.get("props"); i >= 0 {
			if d, ok := props.(vDict); ok {
				d.set("IOMFBNumLayers", framebufferLayers())
				node[i].v = d
			}
		}
	}
	for _, child := range children {
		singleFramebufferLayer(child)
	}
}

func readRegistry(path string) (value, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	if len(b) < 4 || le.Uint32(b) != 0xd3 {
		return nil, fmt.Errorf("invalid registry signature")
	}
	r := registryReader{data: b[4:]}
	v, err := r.value(0)
	if err != nil {
		return nil, err
	}
	_, _, ok := registryNodes(v)
	if !ok || len(r.data) != 0 {
		return nil, fmt.Errorf("invalid registry root")
	}
	return v, nil
}
