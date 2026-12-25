// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

// The device ikernel answers as (kernel/identity.h), where the root's firmware is not the
// phone's: the device tree's model, board and target type, and the system version of the
// root. A phone's root has no such file for the known upstream iOS 27.2.1 default, and
// ikernel answers as it always has; a phone root with a verified different firmware (iOS
// 18.6.2 / 22G100) gets a file with only the OS version fields, so the device identity
// fields keep their defaults and existing ones are preserved.
const identityFile = "identity"

const phoneModel = "iPhone14,7"

func identityPath(dir string) string { return filepath.Join(dir, identityFile) }

func splitIdentityLines(b []byte) []string {
	var out []string
	for _, line := range strings.Split(strings.TrimRight(string(b), "\n"), "\n") {
		if line != "" {
			out = append(out, line)
		}
	}
	return out
}

func cutIdentityLine(line string) (string, string, bool) {
	k, v, ok := strings.Cut(line, "=")
	return k, v, ok
}

// readIdentityLines parses an existing identity file; a missing file returns os.ErrNotExist.
func readIdentityLines(dir string) (map[string]string, error) {
	b, err := os.ReadFile(identityPath(dir))
	if err != nil {
		return nil, err
	}
	m := map[string]string{}
	for _, line := range splitIdentityLines(b) {
		if k, v, ok := cutIdentityLine(line); ok {
			m[k] = v
		}
	}
	return m, nil
}

// writeIdentity applies the resolved firmware-version state to the identity beside the
// registry: a verified target writes only the OS version fields (merging with any existing
// device identity/panel lines); a known upstream default or a legacy tree-less root removes
// the file so the upstream defaults apply; unknown/invalid states must not reach here and
// never delete an existing file.
func writeIdentity(root, dir string, dt *dtNode, rv rootVersion) error {
	m, _ := dt.prop("model")
	model := cstr(m)
	if model != "" {
		p, known := deviceProfileForModel(model)
		if !known {
			return writeNonPhoneIdentity(root, dir, dt)
		}
		if !p.Enabled {
			return fmt.Errorf("device profile %s is disabled", p.ID)
		}
		switch rv.state {
		case versionTarget:
			if rv.fw.Model != "" && rv.fw.Model != p.ProductType {
				return fmt.Errorf("identity model %s does not match target firmware model %s", p.ProductType, rv.fw.Model)
			}
			return writePhoneIdentity(dir, p, rv)
		default:
			if rv.err != nil {
				return rv.err
			}
			return fmt.Errorf("refusing to rewrite identity: firmware version state %d unresolved", rv.state)
		}
	}
	// A legacy tree with no model property keeps the D27 phone default path.
	if rv.state == versionTarget {
		return writeVersionIdentity(dir, rv)
	}
	if rv.err != nil {
		return rv.err
	}
	return fmt.Errorf("refusing to rewrite identity: firmware version state %d unresolved", rv.state)
}

// writeVersionIdentity writes a verified target's identity. D27 keeps its upstream
// version-only merge (device/panel lines already present are preserved); D93 writes the
// explicit D93 device and panel identity fields because ikernel's defaults are D27.
func writeVersionIdentity(dir string, rv rootVersion) error {
	if rv.state != versionTarget {
		return fmt.Errorf("writeVersionIdentity: firmware version state %d is not a verified target", rv.state)
	}
	model := rv.fw.Model
	if model == "" {
		model = phoneModel
	}
	p, ok := deviceProfileForModel(model)
	if !ok {
		return fmt.Errorf("writeVersionIdentity: unknown target model %q", model)
	}
	if !p.Enabled {
		return fmt.Errorf("writeVersionIdentity: device profile %s is disabled", p.ID)
	}
	return writePhoneIdentity(dir, p, rv)
}

func phoneIdentityLines(p DeviceModelProfile, fw firmwareVersion) []string {
	lines := []string{
		"machine=" + p.ProductType,
		"board=" + p.BoardConfig,
		"target_type=" + p.TargetType,
	}
	if p.ID != d27DeviceProfile.ID {
		lines = append(lines,
			fmt.Sprintf("panel_width=%d", p.PanelWidth),
			fmt.Sprintf("panel_height=%d", p.PanelHeight),
			fmt.Sprintf("panel_ppi=%d", p.PanelPPI),
		)
	}
	return append(lines, versionIdentityLines(fw)...)
}

// checkIdentityOwnership refuses to overwrite an existing valid identity that belongs to
// another device. Missing files are fine; unreadable files are not overwritten.
func checkIdentityOwnership(dir string, p DeviceModelProfile) error {
	cur, err := readIdentityLines(dir)
	if err != nil {
		if os.IsNotExist(err) {
			return nil
		}
		return err
	}
	for k, want := range map[string]string{
		"machine":     p.ProductType,
		"board":       p.BoardConfig,
		"target_type": p.TargetType,
	} {
		if got := cur[k]; got != "" && got != want {
			return fmt.Errorf("refusing to overwrite identity for %s=%s with %s (%s)", k, got, p.ID, want)
		}
	}
	if p.ID == d93DeviceProfile.ID {
		for k, want := range map[string]string{
			"panel_width":  fmt.Sprintf("%d", p.PanelWidth),
			"panel_height": fmt.Sprintf("%d", p.PanelHeight),
			"panel_ppi":    fmt.Sprintf("%d", p.PanelPPI),
		} {
			if got := cur[k]; got != "" && got != want {
				return fmt.Errorf("refusing to overwrite %s identity panel field %s=%s with %s", p.ID, k, got, want)
			}
		}
	}
	return nil
}

func writePhoneIdentity(dir string, p DeviceModelProfile, rv rootVersion) error {
	if rv.state != versionTarget {
		return fmt.Errorf("writePhoneIdentity: firmware version state %d is not a verified target", rv.state)
	}
	if rv.fw.Model != "" && rv.fw.Model != p.ProductType {
		return fmt.Errorf("writePhoneIdentity: target firmware model %s does not match profile %s", rv.fw.Model, p.ProductType)
	}
	if err := checkIdentityOwnership(dir, p); err != nil {
		return err
	}
	version := versionIdentityLines(rv.fw)
	if p.ID != d27DeviceProfile.ID {
		version = phoneIdentityLines(p, rv.fw)
	}
	path := identityPath(dir)
	lines, err := mergeIdentityLines(path, version)
	if err != nil {
		return err
	}
	return writeVersionFile(path, []byte(strings.Join(lines, "\n")+"\n"))
}

// applyIdentityForMigration applies the resolved state when there is no retained DeviceTree
// to re-read the model from. The resolved firmware model selects D27 or D93 identity fields.
func applyIdentityForMigration(dir string, rv rootVersion) error {
	switch rv.state {
	case versionTarget:
		return writeVersionIdentity(dir, rv)
	default:
		if rv.err != nil {
			return rv.err
		}
		return fmt.Errorf("refusing to rewrite identity: firmware version state %d unresolved", rv.state)
	}
}

func versionIdentityLines(v firmwareVersion) []string {
	return []string{
		"os_version=" + v.ProductVersion,
		"os_build=" + v.Build,
		"os_release=" + v.Darwin,
		"kern_version=" + v.KernVersion,
	}
}

// writeNonPhoneIdentity keeps the behavior non-phone roots had: model, board, target type
// from the tree and the root's SystemVersion. This port supports iPhone14,7 only; the path
// is kept for upstream compatibility and is not used for iOS version selection.
func writeNonPhoneIdentity(root, dir string, dt *dtNode) error {
	m, _ := dt.prop("model")
	model := cstr(m)
	c, _ := dt.prop("compatible")
	t, _ := dt.prop("target-type")
	lines := []string{"machine=" + model, "board=" + cstr(c), "target_type=" + cstr(t)}
	if sv, err := readSystemVersion(root); err == nil {
		lines = append(lines, "os_version="+sv.ProductVersion, "os_build="+sv.Build)
	}
	return writeVersionFile(identityPath(dir), []byte(strings.Join(lines, "\n")+"\n"))
}

// mergeIdentityLines keeps an existing identity's non-version lines (device identity and
// panel fields) and replaces its OS version fields with the verified firmware's. A
// malformed line is dropped. With no existing file the result is just the version lines.
func mergeIdentityLines(path string, version []string) ([]string, error) {
	cur, err := os.ReadFile(path)
	if err != nil && !os.IsNotExist(err) {
		return nil, err
	}
	want := map[string]bool{}
	for _, l := range version {
		if k, _, ok := cutIdentityLine(l); ok {
			want[k] = true
		}
	}
	var lines []string
	for _, line := range splitIdentityLines(cur) {
		k, _, ok := cutIdentityLine(line)
		if !ok || k == "" || want[k] {
			continue
		}
		lines = append(lines, line)
	}
	return append(lines, version...), nil
}
