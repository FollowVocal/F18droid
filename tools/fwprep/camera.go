// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/blacktop/go-plist"
)

type cameraLens struct {
	Width, Height                       int
	PixelSize, FocalLength, LensFNumber *float64
	HasAutoFocus                        *bool
}

// The phone's capture profile. D27 (iPhone 14) and D93 (iPhone 16 Pro) ship different
// board profiles; the root contains exactly one of them. The guest provider reads the same
// path at runtime, and the D93 H16 ISP driver loads H16ISP.mediacapture instead of H13's.
const (
	cameraProfileD27 = "System/Library/PrivateFrameworks/CMCapture.framework/D27/AVCaptureSession.plist"
	cameraProfileD93 = "System/Library/PrivateFrameworks/CMCapture.framework/D93/AVCaptureSession.plist"
	// cameraProfile is kept as the D27 path for the existing tests and callers.
	cameraProfile = cameraProfileD27
)

// cameraProfileForRoot chooses the capture profile by the board directory present in the
// installed root. D27 roots keep the historical profile and provider path unchanged.
func cameraProfileForRoot(root string) (rel, board string) {
	if _, err := os.Stat(filepath.Join(root, cameraProfileD93)); err == nil {
		return cameraProfileD93, "D93"
	}
	return cameraProfileD27, "D27"
}

// CMCapture derives its built-in source list from cameraProfile once and caches the result in
// this volatile preference. The cache is keyed by build/model, not by the profile, so a new
// profile (e.g. adding the Microphone device) is ignored until this entry is dropped.
const cameraCaptureVolatilePrefs = "private/var/mobile/Library/Preferences/com.apple.cameracapture.volatile.plist"
const cameraSourceInfoKey = "CaptureSourceInfo"

// The lens names the app's inventory uses, and what the guest provider makes of each: the stream
// byte its open of the kernel's device sends the app (iDroidStream) and the Fig port type its
// stream answers (iDroidPortType). "Back Ultra Wide Camera" is the back camera at its widest zoom
// ratio (the app's CameraLink.widestZoom); its D27 device is the profile's ultra wide one.
const ultraWideCamera = "Back Ultra Wide Camera"

var cameraLensKinds = map[string]struct {
	stream int
	port   string
}{
	"Back Camera":   {5, "PortTypeBack"},
	ultraWideCamera: {6, "PortTypeBackSuperWide"},
	"Front Camera":  {7, "PortTypeFront"},
}

// profileLensName is the inventory's name of the D27 profile device `unique`, or "" for none: the
// wide lenses by their own names, and the ultra wide one by any name that says so.
func profileLensName(unique string) string {
	switch unique {
	case "Back Camera", "Front Camera", ultraWideCamera:
		return unique
	}
	folded := strings.ToLower(strings.ReplaceAll(unique, " ", ""))
	if strings.HasPrefix(folded, "back") && (strings.Contains(folded, "ultrawide") || strings.Contains(folded, "superwide")) &&
		!strings.Contains(folded, "dual") && !strings.Contains(folded, "triple") {
		return ultraWideCamera
	}
	return ""
}

func cameraCmd(args []string) error {
	withMic := len(args) == 4 && args[3] == "-microphone"
	if len(args) != 3 && !withMic {
		return fmt.Errorf("camera needs ROOT PROVIDER CAPABILITIES.json [-microphone]")
	}
	var lenses map[string]cameraLens
	inventory, err := os.ReadFile(args[2])
	if err != nil {
		return err
	}
	if err := json.Unmarshal(inventory, &lenses); err != nil {
		return err
	}
	for name, lens := range lenses {
		if _, known := cameraLensKinds[name]; !known || lens.Width <= 0 || lens.Height <= 0 ||
			lens.Width > 4096 || lens.Height > 4096 || lens.Width*lens.Height > 4096*3072 || (lens.Width|lens.Height)&1 != 0 {
			return fmt.Errorf("unsupported camera %q geometry %dx%d", name, lens.Width, lens.Height)
		}
	}
	root := args[0]
	relProfile, board := cameraProfileForRoot(root)
	path := filepath.Join(root, relProfile)
	original := path + ".idroid-original"
	source, err := os.ReadFile(original)
	if os.IsNotExist(err) {
		source, err = os.ReadFile(path)
		if err == nil {
			err = writeFileAtomic(original, source)
		}
	}
	if err != nil {
		return err
	}
	profile, err := configureCameraProfile(source, lenses, withMic)
	if err != nil {
		return err
	}
	module, err := os.ReadFile(args[1])
	if err != nil {
		return err
	}
	if len(module) == 0 {
		return fmt.Errorf("empty camera provider")
	}
	providerName := "H13ISP.mediacapture"
	if board == "D93" {
		// CMCapture on D93 probes AppleH16CamIn and asks its H16 driver for this bundle.
		providerName = "H16ISP.mediacapture"
	}
	target := filepath.Join(root, "System/Library/MediaCapture", providerName)
	preload := filepath.Join(root, "usr/libexec/idroid-h13isp.dylib")
	for _, dest := range []string{target, preload} {
		if err = os.MkdirAll(filepath.Dir(dest), 0755); err != nil {
			return err
		}
		if err = writeCameraFile(dest, module); err != nil {
			return err
		}
		// The provider is loaded by dyld before cameracaptured's main(): keep both
		// the cache-shadowed compatibility path and the preload copy world-readable.
		if err = os.Chmod(dest, 0644); err != nil {
			return err
		}
	}
	if err = writeCameraFile(path, profile); err != nil {
		return err
	}
	// The profile may have gained or lost the Microphone entry since the guest last built
	// its source list. Drop only the derived source cache; CMCapture rebuilds it from the
	// profile and repopulates this volatile domain on the next client copy.
	if err = invalidateCameraSourceInfoCache(root); err != nil {
		return err
	}
	if err = cameraEncodingForBoard(root, board); err != nil {
		return err
	}
	return publishCameraServices(filepath.Join(root, registryDir, registryFile), board)
}

func configureCameraProfile(source []byte, lenses map[string]cameraLens, withMic bool) ([]byte, error) {
	var profile map[string]any
	if _, err := plist.Unmarshal(source, &profile); err != nil {
		return nil, err
	}
	devices, _ := profile["AVCaptureDevices"].([]any)
	var active []any
	var microphone map[string]any
	seen := map[string]bool{}
	// The back camera's preset names, which the ultra wide device takes where it has none.
	backPresets := map[string]any{}
	// D93's original profile advertises logical zoom through the "Back Dual Wide Camera"
	// virtual device (its synchronizedStreamsClientBaseZoomFactorsByPortType gives the 2x
	// wide/superwide ratio). Keep that device as the single back camera and let CameraZoom
	// forward its native 0.5x request to Android's logical CONTROL_ZOOM_RATIO.
	useVirtualBack := false
	for _, entry := range devices {
		device, _ := entry.(map[string]any)
		if unique, _ := device["uniqueName"].(string); unique == "Back Dual Wide Camera" &&
			device["synchronizedStreamsClientBaseZoomFactorsByPortType"] != nil {
			useVirtualBack = true
		}
		if unique, _ := device["uniqueName"].(string); unique == "Back Camera" {
			multi, _ := device["MultiStream"].(map[string]any)
			backPresets, _ = multi["AVCaptureSessionPresets"].(map[string]any)
		}
	}
	for _, entry := range devices {
		device, _ := entry.(map[string]any)
		unique, _ := device["uniqueName"].(string)
		if unique == "Microphone" {
			microphone = device
			continue
		}
		if useVirtualBack && unique == "Back Camera" {
			continue
		}
		name := profileLensName(unique)
		if useVirtualBack && unique == "Back Dual Wide Camera" {
			name = "Back Camera"
			// The virtual device is now the top-level back camera, not a constituent.
			delete(device, "baseCaptureDeviceUniqueName")
		}
		lens, ok := lenses[name]
		if !ok || seen[name] {
			continue
		}
		seen[name] = true
		multi, _ := device["MultiStream"].(map[string]any)
		// Preserve the firmware's Smart Style capability on the synthesized still format.
		// D93's original Common format advertises SmartStyleRenderingSupported; D27's does not,
		// so D27 stays on the legacy graph.
		origFormats, _ := multi["AVCaptureDeviceFormats"].(map[string]any)
		origCommon, _ := origFormats["Common"].(map[string]any)
		smartStyleSupported := false
		if v, ok := origCommon["SmartStyleRenderingSupported"].(bool); ok && v {
			smartStyleSupported = true
		}
		presets, _ := multi["AVCaptureSessionPresets"].(map[string]any)
		if len(presets) == 0 && (name == ultraWideCamera || (useVirtualBack && unique == "Back Dual Wide Camera")) {
			// D27's ultra wide device has no presets of its own (an S24 Ultra's firmware), and
			// D93's virtual Back Dual Wide entry only lists multi-stream formats: both take the
			// back camera's preset names, each set to this lens's own format below.
			presets = map[string]any{}
			for p := range backPresets {
				presets[p] = map[string]any{}
			}
		}
		if len(presets) == 0 {
			if name == ultraWideCamera { // optional: only this lens is left out
				fmt.Fprintf(os.Stderr, "camera: %s has no D27 session presets; left out\n", name)
				delete(seen, name)
				continue
			}
			return nil, fmt.Errorf("%s has no D27 session presets", name)
		}
		format := fmt.Sprintf("%dx%d", lens.Width, lens.Height)
		video := format
		formats := map[string]any{"Common": map[string]any{}, format: map[string]any{
			"Width": lens.Width, "Height": lens.Height, "CaptureStreamFormat": format, "MaxFrameRateOverride": 30}}
		if lens.Width >= 1280 && lens.Height >= 720 {
			video = "720p30"
			formats[video] = map[string]any{"Width": 1280, "Height": 720, "CaptureStreamFormat": format, "MaxFrameRateOverride": 30}
		}
		for p := range presets {
			if p == "Common" {
				continue
			}
			f := video
			if strings.Contains(p, "Photo") {
				f = format
			} else {
				// Keep the physical stream across resolution changes, but give
				// each explicit preset its own output geometry (#2658, #3452).
				for _, size := range [][2]int{{640, 480}, {1920, 1080}, {3840, 2160}} {
					w, h := size[0], size[1]
					key := fmt.Sprintf("%dx%d", w, h)
					if strings.HasSuffix(p, key) && lens.Width >= w && lens.Height >= h {
						f = key
						formats[f] = map[string]any{"Width": w, "Height": h, "CaptureStreamFormat": format, "MaxFrameRateOverride": 30}
						break
					}
				}
			}
			presets[p] = map[string]any{"DeviceFormat": f, "MinFrameRate": 15, "MaxFrameRate": 30}
		}
		// ARKit world tracking selects a 4:3 MultiCam-capable back-camera format
		// (1920x1440 or 1440x1080 at 30 fps) from AVCaptureDeviceFormats.
		if name == "Back Camera" {
			for _, size := range [][2]int{{1920, 1440}, {1440, 1080}} {
				w, h := size[0], size[1]
				if lens.Width < w || lens.Height < h {
					continue
				}
				key := fmt.Sprintf("%dx%d", w, h)
				if existing, ok := formats[key].(map[string]any); ok {
					existing["MultiCamSupported"] = true
				} else {
					formats[key] = map[string]any{
						"Width":                w,
						"Height":               h,
						"CaptureStreamFormat":  format,
						"MaxFrameRateOverride": 30,
						"MultiCamSupported":    true,
					}
				}
			}
		}
		if smartStyleSupported {
			if common, ok := formats["Common"].(map[string]any); ok {
				common["SmartStyleRenderingSupported"] = true
			}
			if f, ok := formats[format].(map[string]any); ok {
				f["SmartStyleRenderingSupported"] = true
				// CMCapture selects the still capture graph from CaptureStreamFormat; "Photo"
				// matches the firmware's original still format.
				f["CaptureStreamFormat"] = "Photo"
			}
		}
		if _, ok := device["visionDataDeliverySupported"]; ok {
			device["visionDataDeliverySupported"] = false
		}
		device["stillImageNoiseReductionAndFusionScheme"] = 0
		device["MultiStream"] = map[string]any{"AVCaptureSessionPresets": presets, "AVCaptureDeviceFormats": formats,
			"FigCaptureStreamFormats": map[string]any{format: map[string]any{"SensorWidth": lens.Width, "SensorHeight": lens.Height, "MaxFrameRate": 30}}}
		if lens.HasAutoFocus != nil {
			device["hasAutoFocus"] = *lens.HasAutoFocus
			if !*lens.HasAutoFocus {
				device["smoothAutoFocusSupported"] = false
			}
		}
		props := map[string]any{}
		for key, value := range map[string]*float64{"PixelSize": lens.PixelSize, "FocalLength": lens.FocalLength, "LensFNumber": lens.LensFNumber} {
			if value != nil {
				props[key] = *value
			}
		}
		device["iDroidLensProperties"] = props
		kind := cameraLensKinds[name]
		device["iDroidStream"] = kind.stream
		device["iDroidPortType"] = kind.port
		active = append(active, device)
	}
	// The ultra wide lens is optional: a profile without its device keeps the other two.
	want := len(lenses)
	if _, wide := lenses[ultraWideCamera]; wide && !seen[ultraWideCamera] {
		fmt.Fprintf(os.Stderr, "camera: the D27 profile has no ultra wide device; %s left out\n", ultraWideCamera)
		want--
	}
	if len(active) == 0 || len(active) != want {
		return nil, fmt.Errorf("no matching D27 profile for the available lenses")
	}
	// Camera needs the firmware audio presets to create its AVCaptureDeviceInput.
	// With no HAL input, advertising it stalls video capture at audio session startup.
	if withMic && microphone != nil {
		// D93's firmware Microphone entry opts into decoupled IO and the iPhone 16
		// cinematic/wind audio graphs. The guest HAL (DigitalMic) is a plain 2-channel
		// PCM input, and with those options the movie file sink's audio input never
		// receives its stop marker, leaving recordings unfinalized (no moov). Use the
		// simpler coupled microphone path that D27 already records audio through.
		// D27's profile lacks these D93-only keys, so its configuration is unchanged.
		if _, ok := microphone["cinematicAudioCaptureSupported"]; ok {
			delete(microphone, "cinematicAudioCaptureSupported")
			delete(microphone, "windNoiseRemovalSupported")
			microphone["prefersDecoupledIO"] = false
		}
		active = append(active, microphone)
	}
	profile["AVCaptureDevices"] = active
	// Trim the firmware's large initial camera memory pools and turn off Apple-ISP/Neural
	// effects (Portrait blur/lighting, SemanticRendering, SoftISP, SmartCamera) that the
	// Camera2 NV12 passthrough never uses, so cameracaptured fits alongside iOS on 8 GB
	// phones without pinning hundreds of megabytes or prewarming unused compute shaders.
	if common, ok := profile["AVCaptureDeviceCommonSettings"].(map[string]any); ok {
		if _, ok := common["initialMemoryPoolSizeDistributionsMB"].(map[string]any); ok {
			common["initialMemoryPoolSizeDistributionsMB"] = map[string]any{
				"Default": 8, "RealTime": 24, "WriteCombine": 4,
			}
		}
		for _, k := range []string{
			"BackgroundBlurSupported", "BackgroundReplacementSupported",
			"ReactionEffectsSupported", "StudioLightingSupported",
			"smartCameraSupported", "softISPSupported",
			"livePhotoVitalityScoringSupported", "objectDetectionSupported",
			"faceTrackingSupported", "visionDataDeliverySupported",
		} {
			if _, ok := common[k]; ok {
				common[k] = false
			}
		}
		if _, ok := common["SemanticRenderingVersion"]; ok {
			common["SemanticRenderingVersion"] = 0
		}
	}
	return plist.Marshal(profile, plist.BinaryFormat)
}

func writeCameraFile(path string, data []byte) error {
	old, err := os.ReadFile(path)
	if err == nil && bytes.Equal(old, data) {
		return nil
	}
	if err != nil && !os.IsNotExist(err) {
		return err
	}
	return writeFileAtomic(path, data)
}

// invalidateCameraSourceInfoCache removes CMCapture's cached CaptureSourceInfo from the guest's
// volatile preferences. CMCapture's cs_getBackingsForBuiltInCameras reuses this cache whenever
// it exists, checking only build/model; without this, a profile that now advertises Microphone
// is still served the older video-only source list and mask=2 returns no audio source.
// Only this derived entry is touched; other volatile preferences are preserved.
func invalidateCameraSourceInfoCache(root string) error {
	path := filepath.Join(root, cameraCaptureVolatilePrefs)
	raw, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return err
	}
	prefs := map[string]any{}
	if _, err = plist.Unmarshal(raw, &prefs); err != nil {
		// A malformed volatile cache is worthless; let CMCapture recreate the whole domain.
		return os.Remove(path)
	}
	if _, ok := prefs[cameraSourceInfoKey]; !ok {
		return nil
	}
	delete(prefs, cameraSourceInfoKey)
	out, err := plist.Marshal(prefs, plist.BinaryFormat)
	if err != nil {
		return err
	}
	if err = os.MkdirAll(filepath.Dir(path), 0755); err != nil {
		return err
	}
	return writeFileAtomic(path, out)
}

// The software capture path can only encode JPEG. Normalize the capture encoding
// preference every prep, not just when absent: if the guest user (or a previous
// experiment) selects High Efficiency (0), CameraUI asks CMCapture for a HEIF still
// and the capture stalls after the scaler with no file delivered to Photos.
// cameraEncodingForBoard picks the still encoding policy. D93 gains a host-side HEIF
// pipeline (Android c2.mtk.heif.encoder + the guest idroid-photoimportd Photos importer);
// once that importer is installed, respect the user's Camera format preference and
// default a fresh install to High Efficiency (0). D27 and roots without the importer keep
// the legacy forced-JPEG policy because they have no HEIF backend.
func cameraEncodingForBoard(root, board string) error {
	if board == "D93" {
		if _, err := os.Stat(filepath.Join(root, "usr/libexec/idroid-photoimportd")); err == nil {
			path := filepath.Join(root, "private/var/mobile/Library/Preferences/com.apple.camera.plist")
			prefs := map[string]any{}
			raw, err := os.ReadFile(path)
			if err == nil {
				if _, err = plist.Unmarshal(raw, &prefs); err != nil {
					return err
				}
			} else if !os.IsNotExist(err) {
				return err
			}
			if _, ok := prefs["CAMUserPreferenceCaptureEncodingBehavior"]; !ok {
				prefs["CAMUserPreferenceCaptureEncodingBehavior"] = 0
			}
			delete(prefs, "CAMUserPreferenceCaptureEncodingBehaviorSource")
			out, err := plist.Marshal(prefs, plist.BinaryFormat)
			if err != nil {
				return err
			}
			if err = os.MkdirAll(filepath.Dir(path), 0755); err != nil {
				return err
			}
			return writeFileAtomic(path, out)
		}
	}
	return defaultCameraEncoding(root)
}

func defaultCameraEncoding(root string) error {
	path := filepath.Join(root, "private/var/mobile/Library/Preferences/com.apple.camera.plist")
	prefs := map[string]any{}
	raw, err := os.ReadFile(path)
	if err == nil {
		if _, err = plist.Unmarshal(raw, &prefs); err != nil {
			return err
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	prefs["CAMUserPreferenceCaptureEncodingBehavior"] = 1
	delete(prefs, "CAMUserPreferenceCaptureEncodingBehaviorSource")
	// CameraUI otherwise migrates Most Compatible back to High Efficiency
	// on first launch, requesting a file type the software encoder lacks.
	prefs["CAMUserPreferenceDidPerformSpatialOverCaptureHighEfficiencyUpgrade"] = true
	out, err := plist.Marshal(prefs, plist.BinaryFormat)
	if err != nil {
		return err
	}
	if err = os.MkdirAll(filepath.Dir(path), 0755); err != nil {
		return err
	}
	return writeFileAtomic(path, out)
}

func publishCameraServices(path string, boards ...string) error {
	tree, err := readRegistry(path)
	if err != nil {
		return err
	}
	_, children, _ := registryNodes(tree)
	for _, child := range children {
		platform, services, _ := registryNodes(child)
		class, _ := platform.get("class")
		if class != vStr("AppleARMPE") {
			continue
		}
		ids := &ids{maxRegistryID(tree) + 1}
		board := "D27"
		if len(boards) != 0 && boards[0] != "" {
			board = boards[0]
		}
		for _, s := range cameraServicesForBoard(ids, board) {
			idx := -1
			for i, entry := range services {
				node, _, _ := registryNodes(entry)
				cls, _ := node.get("class")
				if cls == vStr(s.class) {
					id, _ := node.get("id")
					v, ok := id.(vNum)
					if !ok {
						return fmt.Errorf("invalid %s service ID", s.class)
					}
					s.id = uint64(v)
					idx = i
					break
				}
			}
			if idx < 0 {
				services = append(services, nodeValue(s))
			} else {
				services[idx] = nodeValue(s)
			}
		}
		platform.set("children", services)
		return writeCameraFile(path, serializeRegistry(tree))
	}
	return fmt.Errorf("camera registry has no AppleARMPE")
}
