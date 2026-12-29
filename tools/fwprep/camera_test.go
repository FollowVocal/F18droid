// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"testing"

	"github.com/blacktop/go-plist"
)

func TestCameraInstallAndUpgrade(t *testing.T) {
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	profilePath := filepath.Join(root, cameraProfile)
	if err := os.MkdirAll(filepath.Dir(profilePath), 0755); err != nil {
		t.Fatal(err)
	}
	var devices []any
	for _, name := range []string{"Back Camera", "Front Camera"} {
		devices = append(devices, map[string]any{"uniqueName": name, "MultiStream": map[string]any{"AVCaptureSessionPresets": map[string]any{"Common": map[string]any{}, "Photo": map[string]any{}, "Video": map[string]any{}}}})
	}
	devices = append(devices, map[string]any{"uniqueName": "Microphone"})
	if err := writePlist(profilePath, map[string]any{
		"AVCaptureDevices": devices,
		"AVCaptureDeviceCommonSettings": map[string]any{
			"initialMemoryPoolSizeDistributionsMB": map[string]any{"Default": 100, "RealTime": 200, "WriteCombine": 50},
			"BackgroundBlurSupported":              true,
			"SemanticRenderingVersion":             3,
			"softISPSupported":                     true,
		},
	}); err != nil {
		t.Fatal(err)
	}
	tree := filepath.Join(t.TempDir(), "DeviceTree")
	if err := os.WriteFile(tree, tinyTree(), 0644); err != nil {
		t.Fatal(err)
	}
	if err := installRegistry(root, tree); err != nil {
		t.Fatal(err)
	}
	// Older local IPSW installs retain only the generated registry.
	if err := os.Remove(filepath.Join(root, registryDir, registryTree)); err != nil {
		t.Fatal(err)
	}
	module := filepath.Join(t.TempDir(), "provider")
	caps := filepath.Join(t.TempDir(), "caps.json")
	run := func(payload, inventory string) {
		t.Helper()
		if err := os.WriteFile(module, []byte(payload), 0644); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(caps, []byte(inventory), 0644); err != nil {
			t.Fatal(err)
		}
		if err := cameraCmd([]string{root, module, caps}); err != nil {
			t.Fatal(err)
		}
	}
	read := func(path string) []byte {
		t.Helper()
		b, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		return b
	}
	original := read(profilePath)
	rear := `{"Back Camera":{"width":4096,"height":3072}}`
	both := `{"Back Camera":{"width":4096,"height":3072},"Front Camera":{"width":3264,"height":2448}}`
	run("first", rear)
	registry := filepath.Join(root, registryDir, registryFile)
	first := read(registry)
	run("first", rear)
	if !bytes.Equal(first, read(registry)) {
		t.Fatal("second boot changed service IDs or duplicated services")
	}
	pref := filepath.Join(root, "private/var/mobile/Library/Preferences/com.apple.camera.plist")
	var defaults struct {
		CAMUserPreferenceCaptureEncodingBehavior                           int
		CAMUserPreferenceDidPerformSpatialOverCaptureHighEfficiencyUpgrade bool
	}
	if _, err := plist.Unmarshal(read(pref), &defaults); err != nil || defaults.CAMUserPreferenceCaptureEncodingBehavior != 1 || !defaults.CAMUserPreferenceDidPerformSpatialOverCaptureHighEfficiencyUpgrade {
		t.Fatalf("first-launch encoding preferences = %+v, error %v", defaults, err)
	}
	if err := writePlist(pref, map[string]any{"CAMUserPreferenceCaptureEncodingBehavior": 2, "other": true}); err != nil {
		t.Fatal(err)
	}
	run("updated", both)
	normalized := map[string]any{}
	if _, err := plist.Unmarshal(read(pref), &normalized); err != nil {
		t.Fatal(err)
	}
	if v := normalized["CAMUserPreferenceCaptureEncodingBehavior"]; v != uint64(1) && v != int64(1) {
		t.Fatalf("upgrade encoding behavior = %v (%T), want 1", v, v)
	}
	if normalized["other"] != true {
		t.Fatalf("unrelated preference lost: %v", normalized["other"])
	}
	if !bytes.Equal(original, read(profilePath+".idroid-original")) {
		t.Fatal("upgrade replaced source profile")
	}
	if string(read(filepath.Join(root, "System/Library/MediaCapture/H13ISP.mediacapture"))) != "updated" {
		t.Fatal("provider was not upgraded")
	}
	preloadPath := filepath.Join(root, "usr/libexec/idroid-h13isp.dylib")
	if string(read(preloadPath)) != "updated" {
		t.Fatal("preload copy was not deployed from the same provider bytes")
	}
	if info, err := os.Stat(preloadPath); err != nil || info.Mode().Perm() != 0644 {
		t.Fatalf("preload copy mode = %v, err %v", info, err)
	}
	if info, err := os.Stat(filepath.Join(root, "System/Library/MediaCapture/H13ISP.mediacapture")); err != nil || info.Mode().Perm() != 0644 {
		t.Fatalf("provider mode = %v, err %v", info, err)
	}
	var got map[string]any
	if _, err := plist.Unmarshal(read(profilePath), &got); err != nil {
		t.Fatal(err)
	}
	if len(got["AVCaptureDevices"].([]any)) != 2 {
		t.Fatal("upgrade lost the front camera")
	}
	withoutMic := read(profilePath)
	if err := cameraCmd([]string{root, module, caps, "-microphone"}); err != nil {
		t.Fatal(err)
	}
	var enabled struct{ AVCaptureDevices []map[string]any }
	if _, err := plist.Unmarshal(read(profilePath), &enabled); err != nil {
		t.Fatal(err)
	}
	if len(enabled.AVCaptureDevices) != 3 || enabled.AVCaptureDevices[2]["uniqueName"] != "Microphone" {
		t.Fatalf("missing microphone on upgrade: %v", enabled.AVCaptureDevices)
	}
	run("updated", both)
	if !bytes.Equal(withoutMic, read(profilePath)) {
		t.Fatal("disabling microphone did not restore the camera-only profile")
	}
	common := got["AVCaptureDeviceCommonSettings"].(map[string]any)
	pools := common["initialMemoryPoolSizeDistributionsMB"].(map[string]any)
	if pools["RealTime"] != uint64(24) || common["BackgroundBlurSupported"] != false || common["SemanticRenderingVersion"] != uint64(0) {
		t.Fatalf("common camera settings not trimmed: %#v", common)
	}
	for _, class := range []string{"AppleCamera", "AppleH13CamIn", "AppleM2ScalerCSCDriver"} {
		if !bytes.Contains(first, []byte(class)) {
			t.Fatalf("missing registry class %s", class)
		}
	}
	for _, want := range []string{"AppleH13CamInUserClient", "iDroidCamera", "AppleCamera"} {
		if !bytes.Contains(first, []byte(want)) {
			t.Fatalf("missing registry entry %s", want)
		}
	}
	regValue, err := readRegistry(registry)
	if err != nil {
		t.Fatalf("decode registry: %v", err)
	}
	findNode := func(name string) vDict {
		var walk func(value) vDict
		walk = func(v value) vDict {
			d, ok := v.(vDict)
			if !ok {
				return nil
			}
			if n, _ := d.get("name"); n == vStr(name) {
				return d
			}
			children, _ := d.get("children")
			if arr, ok := children.(vArray); ok {
				for _, child := range arr {
					if r := walk(child); r != nil {
						return r
					}
				}
			}
			return nil
		}
		return walk(regValue)
	}
	for _, name := range []string{"iDroidCamera", "AppleH13CamIn"} {
		node := findNode(name)
		if node == nil {
			t.Fatalf("registry missing published service %s", name)
		}
		wantCls := map[string]string{"iDroidCamera": "AppleCamera", "AppleH13CamIn": "AppleH13CamIn"}[name]
		if cls, _ := node.get("class"); cls != vStr(wantCls) {
			t.Fatalf("%s class = %v, want %s", name, cls, wantCls)
		}
		props, _ := node.get("props")
		pd, ok := props.(vDict)
		if !ok {
			t.Fatalf("%s has no properties", name)
		}
		for key, want := range map[string]value{
			"IOClass":           vStr(wantCls),
			"IOProviderClass":   vStr("IOResources"),
			"IOUserClientClass": vStr(wantCls + "UserClient"),
			"FirmwareLoaded":    vBool(true),
		} {
			if got, _ := pd.get(key); got != want {
				t.Fatalf("%s property %s = %#v, want %#v", name, key, got, want)
			}
		}
	}
}

func TestCameraUltraWide(t *testing.T) {
	presets := func() map[string]any {
		return map[string]any{"AVCaptureSessionPresets": map[string]any{"Common": map[string]any{}, "Photo": map[string]any{}}}
	}
	profile := func(names ...string) []byte {
		var devices []any
		for _, name := range names {
			devices = append(devices, map[string]any{"uniqueName": name, "MultiStream": presets()})
		}
		b, err := plist.Marshal(map[string]any{"AVCaptureDevices": devices}, plist.BinaryFormat)
		if err != nil {
			t.Fatal(err)
		}
		return b
	}
	lens := cameraLens{Width: 4080, Height: 3060}
	three := map[string]cameraLens{"Back Camera": lens, "Front Camera": lens, ultraWideCamera: lens}
	out, err := configureCameraProfile(profile("Back Camera", "Back Dual Wide Camera", "Back Ultra Wide Camera", "Front Camera"), three, false)
	if err != nil {
		t.Fatal(err)
	}
	var got struct{ AVCaptureDevices []map[string]any }
	if _, err := plist.Unmarshal(out, &got); err != nil {
		t.Fatal(err)
	}
	streams := map[string]uint64{}
	for _, d := range got.AVCaptureDevices {
		streams[d["uniqueName"].(string)] = d["iDroidStream"].(uint64)
	}
	if len(streams) != 3 || streams["Back Camera"] != 5 || streams["Back Ultra Wide Camera"] != 6 || streams["Front Camera"] != 7 {
		t.Fatalf("streams = %v", streams)
	}
	// A profile without an ultra wide device keeps the other two.
	if out, err = configureCameraProfile(profile("Back Camera", "Front Camera"), three, false); err != nil {
		t.Fatal(err)
	}
	var two struct{ AVCaptureDevices []map[string]any }
	if _, err := plist.Unmarshal(out, &two); err != nil || len(two.AVCaptureDevices) != 2 {
		t.Fatalf("without the device: %d devices, error %v", len(two.AVCaptureDevices), err)
	}
	for name, want := range map[string]string{"Back SuperWide Camera": ultraWideCamera, "Back Dual Wide Camera": "", "Back Triple Camera": "", "Front Camera": "Front Camera"} {
		if got := profileLensName(name); got != want {
			t.Errorf("profileLensName(%q) = %q, want %q", name, got, want)
		}
	}
}

func TestCameraPhotoZoomCapabilityOnlyOnPreparedBackStream(t *testing.T) {
	makeDevice := func(name string) map[string]any {
		return map[string]any{"uniqueName": name, "iDroidCamera2ZoomMax": 99.0, "iDroidCamera2LogicalZoomMin": 0.1, "iDroidCamera2OpticalTelephoto": true,
			"MultiStream": map[string]any{"AVCaptureSessionPresets": map[string]any{"Photo": map[string]any{}}}}
	}
	source, err := plist.Marshal(map[string]any{"AVCaptureDevices": []any{
		makeDevice("Back Camera"), makeDevice("Front Camera"), makeDevice(ultraWideCamera),
	}}, plist.BinaryFormat)
	if err != nil {
		t.Fatal(err)
	}
	for _, max := range []float64{0, 4, 20} {
		lens := cameraLens{Width: 1920, Height: 1440, Camera2ZoomMax: max, Camera2LogicalZoomMin: 0.6, Camera2OpticalTelephoto: true}
		out, err := configureCameraProfile(source, map[string]cameraLens{
			"Back Camera": lens, "Front Camera": lens, ultraWideCamera: lens,
		}, false)
		if err != nil {
			t.Fatal(err)
		}
		var got struct{ AVCaptureDevices []map[string]any }
		if _, err := plist.Unmarshal(out, &got); err != nil {
			t.Fatal(err)
		}
		for _, device := range got.AVCaptureDevices {
			value, present := device["iDroidCamera2ZoomMax"]
			want := max >= 5 && device["uniqueName"] == "Back Camera"
			isBack := device["uniqueName"] == "Back Camera"
			_, wide := device["iDroidCamera2LogicalZoomMin"]
			_, tele := device["iDroidCamera2OpticalTelephoto"]
			if wide != isBack || (wide && device["iDroidCamera2LogicalZoomMin"] != 0.6) || tele != want {
				t.Fatalf("max=%g device=%v has invalid lens capabilities", max, device)
			}
			if present != want || want && value != max {
				t.Fatalf("max=%g device=%v has stale or invalid photo cap %v", max, device["uniqueName"], value)
			}
		}
	}
}

// D27 on an S24 Ultra: the ultra wide device takes the back camera's session preset names.
func TestCameraUltraWideWithoutPresets(t *testing.T) {
	device := func(name string, presets bool) map[string]any {
		multi := map[string]any{}
		if presets {
			multi["AVCaptureSessionPresets"] = map[string]any{"Common": map[string]any{}, "Photo": map[string]any{}, "High": map[string]any{}}
		}
		return map[string]any{"uniqueName": name, "MultiStream": multi}
	}
	lens := cameraLens{Width: 4080, Height: 3060}
	three := map[string]cameraLens{"Back Camera": lens, "Front Camera": lens, ultraWideCamera: lens}
	build := func(devices ...any) []map[string]any {
		b, err := plist.Marshal(map[string]any{"AVCaptureDevices": devices}, plist.BinaryFormat)
		if err != nil {
			t.Fatal(err)
		}
		out, err := configureCameraProfile(b, three, false)
		if err != nil {
			t.Fatal(err)
		}
		var got struct{ AVCaptureDevices []map[string]any }
		if _, err := plist.Unmarshal(out, &got); err != nil {
			t.Fatal(err)
		}
		return got.AVCaptureDevices
	}
	got := build(device("Back Camera", true), device("Back Ultra Wide Camera", false), device("Front Camera", true))
	if len(got) != 3 {
		t.Fatalf("%d devices, want 3", len(got))
	}
	for _, d := range got {
		if d["uniqueName"] != "Back Ultra Wide Camera" {
			continue
		}
		presets := d["MultiStream"].(map[string]any)["AVCaptureSessionPresets"].(map[string]any)
		if _, ok := presets["Photo"]; !ok || len(presets) != 3 {
			t.Fatalf("ultra wide presets = %v", presets)
		}
	}
}

func TestCameraResolutionPresets(t *testing.T) {
	for _, lens := range []cameraLens{{Width: 4096, Height: 3072}, {Width: 2304, Height: 1728}, {Width: 640, Height: 480}, {Width: 320, Height: 240}} {
		presets := map[string]any{"AVCaptureSessionPreset640x480": map[string]any{}, "High": map[string]any{}, "Photo": map[string]any{}}
		for _, size := range []string{"1280x720", "1920x1080", "3840x2160"} {
			presets["AVCaptureSessionPreset"+size] = map[string]any{}
		}
		source, err := plist.Marshal(map[string]any{"AVCaptureDevices": []any{map[string]any{
			"uniqueName": "Front Camera", "MultiStream": map[string]any{"AVCaptureSessionPresets": presets},
		}}}, plist.BinaryFormat)
		if err != nil {
			t.Fatal(err)
		}
		out, err := configureCameraProfile(source, map[string]cameraLens{"Front Camera": lens}, false)
		if err != nil {
			t.Fatal(err)
		}
		var result struct {
			AVCaptureDevices []struct {
				MultiStream struct {
					AVCaptureSessionPresets map[string]struct{ DeviceFormat string }
					AVCaptureDeviceFormats  map[string]struct {
						Width, Height       int
						CaptureStreamFormat string
					}
				}
			}
		}
		if _, err := plist.Unmarshal(out, &result); err != nil {
			t.Fatal(err)
		}
		m := result.AVCaptureDevices[0].MultiStream
		sensor := fmt.Sprintf("%dx%d", lens.Width, lens.Height)
		for _, width := range []int{1280, 1920, 3840} {
			key := fmt.Sprintf("AVCaptureSessionPreset%dx%d", width, width*9/16)
			got := m.AVCaptureDeviceFormats[m.AVCaptureSessionPresets[key].DeviceFormat]
			want := m.AVCaptureDeviceFormats[m.AVCaptureSessionPresets["High"].DeviceFormat]
			if lens.Width >= width && lens.Height >= width*9/16 {
				want.Width, want.Height = width, width*9/16
			}
			if got != want || got.CaptureStreamFormat != sensor {
				t.Fatalf("%s %s = %+v, want %+v", sensor, key, got, want)
			}
		}
		vga := m.AVCaptureDeviceFormats[m.AVCaptureSessionPresets["AVCaptureSessionPreset640x480"].DeviceFormat]
		if vga.Width != min(lens.Width, 640) || vga.Height != min(lens.Height, 480) || vga.CaptureStreamFormat != sensor {
			t.Fatalf("%s VGA format = %+v", sensor, vga)
		}
		if m.AVCaptureSessionPresets["Photo"].DeviceFormat != sensor || (lens.Width >= 1280 && m.AVCaptureSessionPresets["High"].DeviceFormat != "720p30") {
			t.Fatalf("other presets changed: %+v", m.AVCaptureSessionPresets)
		}
	}
}

func TestCameraKeepsMicrophonePresets(t *testing.T) {
	mic := map[string]any{
		"uniqueName":                 "Microphone",
		"AVCaptureSessionPresetHigh": map[string]any{"TestAudioSetting": true},
	}
	source, err := plist.Marshal(map[string]any{"AVCaptureDevices": []any{
		mic,
		map[string]any{"uniqueName": "Back Dual Wide Camera"},
		map[string]any{"uniqueName": "Back Camera", "MultiStream": map[string]any{
			"AVCaptureSessionPresets": map[string]any{"Video": map[string]any{}},
		}},
	}}, plist.BinaryFormat)
	if err != nil {
		t.Fatal(err)
	}
	lenses := map[string]cameraLens{"Front Camera": {Width: 1280, Height: 720}}
	if _, err := configureCameraProfile(source, lenses, true); err == nil {
		t.Fatal("microphone satisfied a missing lens")
	}
	lenses = map[string]cameraLens{"Back Camera": {Width: 1280, Height: 720}}
	for _, withMic := range []bool{false, true} {
		out, err := configureCameraProfile(source, lenses, withMic)
		if err != nil {
			t.Fatal(err)
		}
		var got struct{ AVCaptureDevices []map[string]any }
		if _, err := plist.Unmarshal(out, &got); err != nil {
			t.Fatal(err)
		}
		devices := got.AVCaptureDevices
		if len(devices) == 0 || devices[0]["uniqueName"] != "Back Camera" {
			t.Fatalf("missing back camera: %v", devices)
		}
		if withMic {
			if len(devices) != 2 || !reflect.DeepEqual(devices[1], mic) {
				t.Fatalf("expected the original microphone, got %v", devices)
			}
		} else if len(devices) != 1 {
			t.Fatalf("unexpected devices without input: %v", devices)
		}
	}
}

func TestCameraBackARKitFormats(t *testing.T) {
	makeProfile := func(backExtra map[string]any, common map[string]any) []byte {
		back := map[string]any{
			"uniqueName": "Back Camera",
			"MultiStream": map[string]any{
				"AVCaptureSessionPresets": map[string]any{
					"Common": map[string]any{},
					"Photo":  map[string]any{},
					"High":   map[string]any{},
				},
			},
		}
		for k, v := range backExtra {
			back[k] = v
		}
		front := map[string]any{
			"uniqueName": "Front Camera",
			"MultiStream": map[string]any{
				"AVCaptureSessionPresets": map[string]any{
					"Common": map[string]any{},
					"Photo":  map[string]any{},
					"High":   map[string]any{},
				},
			},
		}
		doc := map[string]any{"AVCaptureDevices": []any{back, front}}
		if common != nil {
			doc["AVCaptureDeviceCommonSettings"] = common
		}
		b, err := plist.Marshal(doc, plist.BinaryFormat)
		if err != nil {
			t.Fatal(err)
		}
		return b
	}
	decode := func(b []byte) (map[string]map[string]any, map[string]any) {
		var got map[string]any
		if _, err := plist.Unmarshal(b, &got); err != nil {
			t.Fatal(err)
		}
		byName := map[string]map[string]any{}
		for _, entry := range got["AVCaptureDevices"].([]any) {
			d := entry.(map[string]any)
			byName[d["uniqueName"].(string)] = d
		}
		common, _ := got["AVCaptureDeviceCommonSettings"].(map[string]any)
		return byName, common
	}
	checkARKitFmt := func(t *testing.T, formats map[string]any, key string, wantW, wantH uint64, wantStream string) {
		t.Helper()
		f, ok := formats[key].(map[string]any)
		if !ok {
			t.Fatalf("missing format %s in %v", key, formats)
		}
		if f["Width"] != wantW || f["Height"] != wantH || f["CaptureStreamFormat"] != wantStream ||
			f["MaxFrameRateOverride"] != uint64(30) || f["MultiCamSupported"] != true {
			t.Fatalf("format %s = %#v, want %dx%d@30 stream=%s MultiCamSupported=true", key, f, wantW, wantH, wantStream)
		}
	}

	// Case 1: Back 4096x3072 with visionDataDeliverySupported=true, Front 3264x2448, common visionDataDeliverySupported=true.
	out, err := configureCameraProfile(
		makeProfile(map[string]any{"visionDataDeliverySupported": true}, map[string]any{"visionDataDeliverySupported": true}),
		map[string]cameraLens{"Back Camera": {Width: 4096, Height: 3072}, "Front Camera": {Width: 3264, Height: 2448}},
		false,
	)
	if err != nil {
		t.Fatal(err)
	}
	devs, common := decode(out)
	if devs["Back Camera"]["visionDataDeliverySupported"] != false {
		t.Fatalf("Back visionDataDeliverySupported = %#v, want false", devs["Back Camera"]["visionDataDeliverySupported"])
	}
	if common["visionDataDeliverySupported"] != false {
		t.Fatalf("common visionDataDeliverySupported = %#v, want false", common["visionDataDeliverySupported"])
	}
	backFmts := devs["Back Camera"]["MultiStream"].(map[string]any)["AVCaptureDeviceFormats"].(map[string]any)
	checkARKitFmt(t, backFmts, "1920x1440", 1920, 1440, "4096x3072")
	checkARKitFmt(t, backFmts, "1440x1080", 1440, 1080, "4096x3072")
	frontFmts := devs["Front Camera"]["MultiStream"].(map[string]any)["AVCaptureDeviceFormats"].(map[string]any)
	for _, k := range []string{"1920x1440", "1440x1080"} {
		if _, exists := frontFmts[k]; exists {
			t.Fatalf("Front Camera unexpectedly got ARKit format %s: %#v", k, frontFmts[k])
		}
	}

	// Case 2: Back 1920x1440 preserves existing native entry and marks MultiCamSupported=true.
	out, err = configureCameraProfile(
		makeProfile(nil, nil),
		map[string]cameraLens{"Back Camera": {Width: 1920, Height: 1440}},
		false,
	)
	if err != nil {
		t.Fatal(err)
	}
	devs, _ = decode(out)
	backFmts = devs["Back Camera"]["MultiStream"].(map[string]any)["AVCaptureDeviceFormats"].(map[string]any)
	checkARKitFmt(t, backFmts, "1920x1440", 1920, 1440, "1920x1440")
	checkARKitFmt(t, backFmts, "1440x1080", 1440, 1080, "1920x1440")

	// Case 3: Back 1600x1200 adds only 1440x1080.
	out, err = configureCameraProfile(
		makeProfile(nil, nil),
		map[string]cameraLens{"Back Camera": {Width: 1600, Height: 1200}},
		false,
	)
	if err != nil {
		t.Fatal(err)
	}
	devs, _ = decode(out)
	backFmts = devs["Back Camera"]["MultiStream"].(map[string]any)["AVCaptureDeviceFormats"].(map[string]any)
	checkARKitFmt(t, backFmts, "1440x1080", 1440, 1080, "1600x1200")
	if _, exists := backFmts["1920x1440"]; exists {
		t.Fatalf("1600x1200 unexpectedly got 1920x1440: %#v", backFmts["1920x1440"])
	}

	// Case 4: Back 640x480 adds neither.
	out, err = configureCameraProfile(
		makeProfile(nil, nil),
		map[string]cameraLens{"Back Camera": {Width: 640, Height: 480}},
		false,
	)
	if err != nil {
		t.Fatal(err)
	}
	devs, _ = decode(out)
	backFmts = devs["Back Camera"]["MultiStream"].(map[string]any)["AVCaptureDeviceFormats"].(map[string]any)
	for _, k := range []string{"1920x1440", "1440x1080"} {
		if _, exists := backFmts[k]; exists {
			t.Fatalf("640x480 unexpectedly got %s: %#v", k, backFmts[k])
		}
	}
}

// R117-CAMERA-10.9: D27 profile output-capability invariants. The 22G100 D27
// profile carries graph formats in MultiStream; CMCapture derives
// VideoOutputsEnabled/Handlers/Configurations from these formats at runtime.
// This test locks D27 hardware identity and output geometry without importing
// any D93/H16 (iPhone 16 Pro) values.
func TestD27CameraProfileOutputCapabilities(t *testing.T) {
	source := map[string]any{
		"AVCaptureDevices": []any{
			map[string]any{
				"uniqueName": "Back Camera",
				"MultiStream": map[string]any{
					"AVCaptureSessionPresets": map[string]any{
						"Common": map[string]any{},
						"Photo":  map[string]any{},
						"High":   map[string]any{},
						"Video":  map[string]any{},
					},
				},
			},
			map[string]any{
				"uniqueName": "Front Camera",
				"MultiStream": map[string]any{
					"AVCaptureSessionPresets": map[string]any{
						"Common": map[string]any{},
						"Photo":  map[string]any{},
						"High":   map[string]any{},
					},
				},
			},
		},
	}
	src, err := plist.Marshal(source, plist.BinaryFormat)
	if err != nil {
		t.Fatal(err)
	}
	out, err := configureCameraProfile(src, map[string]cameraLens{
		"Back Camera":  {Width: 4096, Height: 3072},
		"Front Camera": {Width: 3264, Height: 2448},
	}, false)
	if err != nil {
		t.Fatal(err)
	}
	var got struct {
		AVCaptureDevices []map[string]any
	}
	if _, err := plist.Unmarshal(out, &got); err != nil {
		t.Fatal(err)
	}
	if len(got.AVCaptureDevices) != 2 {
		t.Fatalf("devices=%d, want 2", len(got.AVCaptureDevices))
	}
	for _, d := range got.AVCaptureDevices {
		name := d["uniqueName"].(string)
		// D27 identity must remain iPhone14,7 profiles only; never D93/H16.
		for _, forbidden := range []string{"D93", "iPhone16", "H16"} {
			if name == forbidden {
				t.Fatalf("unexpected non-D27 device %s", name)
			}
		}
		kind := d["iDroidStream"].(uint64)
		port := d["iDroidPortType"].(string)
		if name == "Back Camera" && (kind != 5 || port != "PortTypeBack") {
			t.Fatalf("back D27 stream=%d port=%s", kind, port)
		}
		if name == "Front Camera" && (kind != 7 || port != "PortTypeFront") {
			t.Fatalf("front D27 stream=%d port=%s", kind, port)
		}
		multi := d["MultiStream"].(map[string]any)
		formats := multi["AVCaptureDeviceFormats"].(map[string]any)
		streams := multi["FigCaptureStreamFormats"].(map[string]any)
		for key, raw := range streams {
			sf, ok := raw.(map[string]any)
			if !ok {
				t.Fatalf("%s FigCaptureStreamFormats[%s] not a dict", name, key)
			}
			w, h := sf["SensorWidth"].(uint64), sf["SensorHeight"].(uint64)
			if w == 0 || h == 0 || w%2 != 0 || h%2 != 0 {
				t.Fatalf("%s sensor=%dx%d invalid", name, w, h)
			}
			// Every device format must use a stream declared in FigCaptureStreamFormats.
			for fkey, fraw := range formats {
				if fkey == "Common" {
					continue
				}
				f := fraw.(map[string]any)
				if f["CaptureStreamFormat"] != key {
					t.Fatalf("%s format %s points at stream %v, want %v", name, fkey,
						f["CaptureStreamFormat"], key)
				}
				fw, fh := f["Width"].(uint64), f["Height"].(uint64)
				if fw == 0 || fh == 0 || fw%2 != 0 || fh%2 != 0 || fw > w || fh > h {
					t.Fatalf("%s format %s=%dx%d exceeds sensor %dx%d or is not even",
						name, fkey, fw, fh, w, h)
				}
			}
		}
		presets := multi["AVCaptureSessionPresets"].(map[string]any)
		for pname, praw := range presets {
			if pname == "Common" {
				continue
			}
			p := praw.(map[string]any)
			deviceFormat := p["DeviceFormat"].(string)
			if _, ok := formats[deviceFormat]; !ok {
				t.Fatalf("%s preset %s references missing DeviceFormat %s", name, pname, deviceFormat)
			}
			minF, maxF := p["MinFrameRate"].(uint64), p["MaxFrameRate"].(uint64)
			if minF == 0 || maxF < minF || maxF > 30 {
				t.Fatalf("%s preset %s frame rates %d..%d invalid", name, pname, minF, maxF)
			}
		}
		// CMCapture reads supported output pixel formats through provider
		// SupportedFormatsArray (NV12=0x34323076); the profile must not pin a
		// conflicting pixel format or output dictionary.
		for _, forbidden := range []string{"VideoOutputsEnabled", "VideoOutputHandlers", "VideoOutputConfigurations"} {
			if _, ok := d[forbidden]; ok {
				t.Fatalf("%s profile unexpectedly contains runtime property %s", name, forbidden)
			}
		}
	}
}

// CMCapture vends its cached CaptureSourceInfo to FigCaptureSource backings without checking
// the camera profile. cameraCmd must drop that derived cache so adding Microphone is visible
// to the next copy of sources (mask=2), while preserving unrelated volatile preferences.
func TestCameraProfileInvalidatesCaptureSourceInfoCache(t *testing.T) {
	root := t.TempDir()
	replaceSystemVersion(t, root, testIOS18Version, testIOS18Build)
	profilePath := filepath.Join(root, cameraProfile)
	if err := os.MkdirAll(filepath.Dir(profilePath), 0755); err != nil {
		t.Fatal(err)
	}
	if err := writePlist(profilePath, map[string]any{
		"AVCaptureDevices": []any{
			map[string]any{"uniqueName": "Back Camera", "MultiStream": map[string]any{"AVCaptureSessionPresets": map[string]any{
				"Common": map[string]any{}, "Photo": map[string]any{}, "Video": map[string]any{}}}},
			map[string]any{"uniqueName": "Microphone", "mediaType": "soun", "prefersDecoupledIO": true},
		},
	}); err != nil {
		t.Fatal(err)
	}
	tree := filepath.Join(t.TempDir(), "DeviceTree")
	if err := os.WriteFile(tree, tinyTree(), 0644); err != nil {
		t.Fatal(err)
	}
	if err := installRegistry(root, tree); err != nil {
		t.Fatal(err)
	}
	prefsPath := filepath.Join(root, cameraCaptureVolatilePrefs)
	if err := os.MkdirAll(filepath.Dir(prefsPath), 0755); err != nil {
		t.Fatal(err)
	}
	if err := writePlist(prefsPath, map[string]any{
		cameraSourceInfoKey:                map[string]any{"Version": 205, "Sources": []any{map[string]any{"MediaType": "vide"}}},
		"VolatileDomainMigrationCompleted": true,
		"ContinuityCaptureInUse":           false,
	}); err != nil {
		t.Fatal(err)
	}
	module := filepath.Join(t.TempDir(), "provider")
	if err := os.WriteFile(module, []byte("provider"), 0644); err != nil {
		t.Fatal(err)
	}
	caps := filepath.Join(t.TempDir(), "caps.json")
	if err := os.WriteFile(caps, []byte(`{"Back Camera":{"width":4096,"height":3072}}`), 0644); err != nil {
		t.Fatal(err)
	}
	if err := cameraCmd([]string{root, module, caps, "-microphone"}); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(prefsPath)
	if err != nil {
		t.Fatal(err)
	}
	var left map[string]any
	if _, err := plist.Unmarshal(raw, &left); err != nil {
		t.Fatalf("volatile preferences after invalidation: %v", err)
	}
	if _, ok := left[cameraSourceInfoKey]; ok {
		t.Fatal("cameraCmd left a stale CaptureSourceInfo cache")
	}
	if left["VolatileDomainMigrationCompleted"] != true || left["ContinuityCaptureInUse"] != false {
		t.Fatalf("cameraCmd disturbed unrelated volatile preferences: %#v", left)
	}
	// The profile still carries the microphone device after invalidation.
	var enabled struct{ AVCaptureDevices []map[string]any }
	if _, err := plist.Unmarshal(mustRead(t, profilePath), &enabled); err != nil {
		t.Fatal(err)
	}
	if len(enabled.AVCaptureDevices) != 2 || enabled.AVCaptureDevices[1]["uniqueName"] != "Microphone" ||
		enabled.AVCaptureDevices[1]["mediaType"] != "soun" {
		t.Fatalf("microphone missing from profile: %v", enabled.AVCaptureDevices)
	}
}

func TestCameraSourceInfoCacheInvalidationEdges(t *testing.T) {
	root := t.TempDir()
	if err := invalidateCameraSourceInfoCache(root); err != nil {
		t.Fatalf("missing cache must be a no-op: %v", err)
	}
	path := filepath.Join(root, cameraCaptureVolatilePrefs)
	if err := os.MkdirAll(filepath.Dir(path), 0755); err != nil {
		t.Fatal(err)
	}
	if err := writePlist(path, map[string]any{"Other": "keep"}); err != nil {
		t.Fatal(err)
	}
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := invalidateCameraSourceInfoCache(root); err != nil {
		t.Fatal(err)
	}
	after, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(before, after) {
		t.Fatal("cache invalidation rewrote preferences that have no CaptureSourceInfo")
	}
	if err := os.WriteFile(path, []byte("not a plist"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := invalidateCameraSourceInfoCache(root); err != nil {
		t.Fatalf("corrupt volatile cache should be removed, got %v", err)
	}
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatalf("corrupt volatile cache still exists: %v", err)
	}
}

func TestDefaultCameraEncodingForcesJPEG(t *testing.T) {
	root := t.TempDir()
	path := filepath.Join(root, "private/var/mobile/Library/Preferences/com.apple.camera.plist")
	if err := os.MkdirAll(filepath.Dir(path), 0755); err != nil {
		t.Fatal(err)
	}
	if err := writePlist(path, map[string]any{
		"CAMUserPreferenceCaptureEncodingBehavior":       0,
		"CAMUserPreferenceCaptureEncodingBehaviorSource": 2,
		"Unrelated": "keep",
	}); err != nil {
		t.Fatal(err)
	}
	if err := defaultCameraEncoding(root); err != nil {
		t.Fatal(err)
	}
	raw := mustRead(t, path)
	prefs := map[string]any{}
	if _, err := plist.Unmarshal(raw, &prefs); err != nil {
		t.Fatal(err)
	}
	if prefs["CAMUserPreferenceCaptureEncodingBehavior"] != uint64(1) && prefs["CAMUserPreferenceCaptureEncodingBehavior"] != int64(1) {
		t.Fatalf("encoding behavior = %v (%T), want 1 (JPEG)", prefs["CAMUserPreferenceCaptureEncodingBehavior"], prefs["CAMUserPreferenceCaptureEncodingBehavior"])
	}
	if _, ok := prefs["CAMUserPreferenceCaptureEncodingBehaviorSource"]; ok {
		t.Fatal("encoding behavior source should be removed")
	}
	if prefs["Unrelated"] != "keep" {
		t.Fatal("unrelated preference was not preserved")
	}
	before := append([]byte(nil), raw...)
	if err := defaultCameraEncoding(root); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(before, mustRead(t, path)) {
		t.Fatal("second normalize changed the plist")
	}
}

func mustRead(t *testing.T, path string) []byte {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return b
}
