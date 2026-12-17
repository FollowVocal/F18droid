// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"github.com/blacktop/go-plist"
)

func TestEnsureOwnJobs(t *testing.T) {
	root := t.TempDir()
	xpc := filepath.Join(root, "System/Library/xpc")
	if err := os.MkdirAll(xpc, 0o755); err != nil {
		t.Fatal(err)
	}
	cache := filepath.Join(xpc, "launchd.plist")
	firmware := map[string]any{"Label": "com.apple.lsd", "Program": "/usr/libexec/lsd"}
	if err := writePlist(cache, map[string]any{"LaunchDaemons": map[string]any{
		"/System/Library/LaunchDaemons/com.apple.lsd.plist": firmware}}); err != nil {
		t.Fatal(err)
	}
	if err := ensureOwnJobs(root); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(cache)
	if err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	if _, err := plist.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	lds := doc["LaunchDaemons"].(map[string]any)
	if !reflect.DeepEqual(lds[installerJobKey], installerJob()) {
		t.Errorf("installer job = %#v", lds[installerJobKey])
	}
	if !reflect.DeepEqual(lds["/System/Library/LaunchDaemons/com.apple.lsd.plist"], firmware) {
		t.Errorf("firmware job changed: %#v", lds["/System/Library/LaunchDaemons/com.apple.lsd.plist"])
	}

	// Once there, the cache is left as it is.
	st, _ := os.Stat(cache)
	if err := os.Chtimes(cache, st.ModTime().Add(-3600e9), st.ModTime().Add(-3600e9)); err != nil {
		t.Fatal(err)
	}
	before, _ := os.Stat(cache)
	if err := ensureOwnJobs(root); err != nil {
		t.Fatal(err)
	}
	after, _ := os.Stat(cache)
	if !after.ModTime().Equal(before.ModTime()) {
		t.Error("the cache was written again")
	}
}

func TestEnsureOwnJobsNoCache(t *testing.T) {
	if err := ensureOwnJobs(t.TempDir()); err != nil {
		t.Fatal(err)
	}
}

func TestDNSJob(t *testing.T) {
	root := t.TempDir()
	cache := filepath.Join(root, "System/Library/xpc/launchd.plist")
	daemon := filepath.Join(root, "usr/libexec/idroid-dns")
	for _, file := range []string{cache, daemon} {
		if err := os.MkdirAll(filepath.Dir(file), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	const service = "com.apple.dnssd.service"
	const control = "com.apple.mDNSResponder.control"
	mdns := map[string]any{"MachServices": map[string]any{service: true, control: true}}
	if err := writePlist(cache, map[string]any{"LaunchDaemons": map[string]any{mdnsJobKey: mdns}}); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(daemon, nil, 0o755); err != nil {
		t.Fatal(err)
	}
	for _, installed := range []bool{true, true, false} {
		if !installed {
			if err := os.Remove(daemon); err != nil {
				t.Fatal(err)
			}
		}
		if err := ensureOwnJobs(root); err != nil {
			t.Fatal(err)
		}
		raw, err := os.ReadFile(cache)
		if err != nil {
			t.Fatal(err)
		}
		var doc map[string]any
		if _, err := plist.Unmarshal(raw, &doc); err != nil {
			t.Fatal(err)
		}
		jobs := doc["LaunchDaemons"].(map[string]any)
		services := jobs[mdnsJobKey].(map[string]any)["MachServices"].(map[string]any)
		job, ok := jobs[dnsJobKey].(map[string]any)
		if ok != installed || services[control] != true || (services[service] == true) == installed {
			t.Fatalf("installed=%t: DNS job %#v, mDNS services %#v", installed, job, services)
		}
		if installed && job["MachServices"].(map[string]any)[service] != true {
			t.Fatal("bridge did not claim DNS-SD")
		}
		if installed && (job["RunAtLoad"] != true || job["KeepAlive"] != true) {
			t.Fatalf("bridge does not start with the system: %#v", job)
		}
	}
}

// `fwprep job` restores previously pruned jobs and extensions without a firmware install.
// v7 predates eager chronod, v10 still disabled photoanalysisd, v11 siriactionsd and linkd,
// v12 intelligentroutingd and generativeexperiencesd, v13 kept the iPad's fairplayd.A2, v14
// the App Store's daemons, and v15 duetexpertd and mobileassetd.
func TestJobRepruneOldRoot(t *testing.T) {
	for _, stamp := range []string{"p1-2-v3\n", "p1-2-v7\n", "p1-2-v10\n", "p1-2-v11\n", "p1-2-v12\n", "p1-2-v13\n", "p1-2-v14\n", "p1-2-v15\n", "p1-2-v16\n", ""} {
		name := strings.TrimSpace(stamp)
		if name == "" {
			name = "unstamped"
		}
		t.Run(name, func(t *testing.T) { repruneOldRoot(t, stamp) })
	}
}

// pruneLaunchdCache alone, as a failure after it would leave the cache: iDroid's jobs are in it.
func TestPruneKeepsOwnJobs(t *testing.T) {
	root := t.TempDir()
	xpc := filepath.Join(root, "System/Library/xpc")
	if err := os.MkdirAll(xpc, 0o755); err != nil {
		t.Fatal(err)
	}
	cache := filepath.Join(xpc, "launchd.plist")
	if err := writePlist(cache, map[string]any{"LaunchDaemons": map[string]any{}}); err != nil {
		t.Fatal(err)
	}
	if err := pruneLaunchdCache(root); err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	raw, _ := os.ReadFile(cache)
	if _, err := plist.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	if doc["LaunchDaemons"].(map[string]any)[installerJobKey] == nil {
		t.Error("installer job missing after prune")
	}
}

func repruneOldRoot(t *testing.T, stamp string) {
	root := t.TempDir()
	xpc := filepath.Join(root, "System/Library/xpc")
	db := filepath.Join(root, "private/var/db/com.apple.xpc.launchd")
	for _, d := range []string{xpc, db} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	const chronodKey = "/System/Library/LaunchDaemons/com.apple.chronod.plist"
	onDemand := []string{
		"com.apple.photoanalysisd", "com.apple.siriactionsd", "com.apple.linkd",
		"com.apple.intelligentroutingd", "com.apple.generativeexperiencesd",
		"com.apple.amsaccountsd", "com.apple.appstored", "com.apple.itunesstored",
		"com.apple.jetpackassetd", "com.apple.duetexpertd", "com.apple.mobileassetd",
		"com.apple.dmd",
	}
	jobKey := func(label string) string { return "/System/Library/LaunchDaemons/" + label + ".plist" }
	original := map[string]any{
		chronodKey: map[string]any{
			"Label": "com.apple.chronod", "RunAtLoad": true,
			"MachServices": map[string]any{"com.apple.chronoservices": true}},
	}
	overrides := map[string]any{"com.apple.chronod": true, "com.example.kept": true}
	for _, label := range onDemand {
		original[jobKey(label)] = map[string]any{
			"Label": label, "MachServices": map[string]any{label + ".example": true},
			"RunAtLoad": true, "KeepAlive": true, "LaunchEvents": map[string]any{}}
		overrides[label] = true
	}
	const fairplay = "com.apple.fairplayd.A2"
	original[jobKey(fairplay)] = map[string]any{
		"Label": fairplay, "MachServices": map[string]any{"com.apple.fairplayd.versioned": true}}
	const poster = "/System/Library/ExtensionKit/Extensions/CollectionsPoster.appex"
	cache := filepath.Join(xpc, "launchd.plist")
	if err := writePlist(cache+".orig", map[string]any{
		"LaunchDaemons": original,
		"AppExtensions": map[string]any{poster: map[string]any{}},
	}); err != nil {
		t.Fatal(err)
	}
	// As the older prune left it.
	if err := writePlist(cache, map[string]any{"LaunchDaemons": map[string]any{}, "AppExtensions": map[string]any{}}); err != nil {
		t.Fatal(err)
	}
	if stamp != "" {
		if err := os.WriteFile(filepath.Join(xpc, ".launchd.pruned"), []byte(stamp), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	if err := writePlist(filepath.Join(db, "disabled.plist"), overrides); err != nil {
		t.Fatal(err)
	}
	if err := jobCmd([]string{"-root", root}); err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	raw, _ := os.ReadFile(cache)
	if _, err := plist.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	jobs := doc["LaunchDaemons"].(map[string]any)
	job, ok := jobs[chronodKey].(map[string]any)
	if !ok || job["RunAtLoad"] != true || job["MachServices"] == nil {
		t.Errorf("chronod job = %#v, want its RunAtLoad kept and its Mach service", job)
	}
	for _, label := range onDemand {
		want := map[string]any{"Label": label, "MachServices": map[string]any{label + ".example": true}}
		if got := jobs[jobKey(label)]; !reflect.DeepEqual(got, want) {
			t.Errorf("%s job = %#v, want its Mach services only on demand", label, got)
		}
	}
	if jobs[installerJobKey] == nil {
		t.Error("installer job missing")
	}
	if jobs[jobKey(fairplay)] != nil {
		t.Error("fairplayd.A2 still holds its Mach services")
	}
	if _, ok := doc["AppExtensions"].(map[string]any)[poster]; !ok {
		t.Error("poster extension still pruned")
	}
	var disabled map[string]any
	raw, _ = os.ReadFile(filepath.Join(db, "disabled.plist"))
	if _, err := plist.Unmarshal(raw, &disabled); err != nil {
		t.Fatal(err)
	}
	if _, ok := disabled["com.apple.chronod"]; ok {
		t.Error("chronod still in disabled.plist")
	}
	for _, label := range onDemand {
		if _, ok := disabled[label]; ok {
			t.Errorf("%s still in disabled.plist", label)
		}
	}
	if disabled[fairplay] != true {
		t.Error("fairplayd.A2 not in disabled.plist")
	}
	if disabled["com.example.kept"] != true {
		t.Error("unrelated disabled override was lost")
	}
	if b, _ := os.ReadFile(filepath.Join(xpc, ".launchd.pruned")); string(b) != launchdPruneVersion {
		t.Errorf("stamp = %q", b)
	}
}

func TestPruneLaunchdCacheRebuildsZeroedOrMissing(t *testing.T) {
	root := t.TempDir()
	xpc := filepath.Join(root, "System/Library/xpc")
	if err := os.MkdirAll(xpc, 0o755); err != nil {
		t.Fatal(err)
	}
	cache := filepath.Join(xpc, "launchd.plist")
	orig := map[string]any{
		"LaunchDaemons": map[string]any{
			"/System/Library/LaunchDaemons/com.apple.chronod.plist": map[string]any{
				"Label":        "com.apple.chronod",
				"RunAtLoad":    true,
				"MachServices": map[string]any{"com.apple.chronod": true},
			},
		},
		"AppExtensions": map[string]any{},
	}
	if err := writePlist(cache, orig); err != nil {
		t.Fatal(err)
	}
	if err := pruneLaunchdCache(root); err != nil {
		t.Fatalf("initial prune: %v", err)
	}

	// Zero-filled launchd.plist with matching .launchd.pruned stamp must rebuild from .orig.
	if err := os.WriteFile(cache, make([]byte, 8192), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := pruneLaunchdCache(root); err != nil {
		t.Fatalf("rebuild zeroed launchd.plist: %v", err)
	}
	if !validBinaryPlist(cache) {
		t.Fatal("rebuilt launchd.plist is not a valid binary plist")
	}

	// Missing launchd.plist with intact .orig and matching stamp must also rebuild.
	if err := os.Remove(cache); err != nil {
		t.Fatal(err)
	}
	if err := pruneLaunchdCache(root); err != nil {
		t.Fatalf("rebuild missing launchd.plist: %v", err)
	}
	if !validBinaryPlist(cache) {
		t.Fatal("rebuilt missing launchd.plist is not a valid binary plist")
	}
}

// disableDaemons writes via temp+rename, so a failing update leaves existing overrides intact.
func TestDisableDaemonsPreservesExistingOnFailure(t *testing.T) {
	if os.Geteuid() == 0 {
		t.Skip("root ignores directory write permissions")
	}
	db := filepath.Join(t.TempDir(), "com.apple.xpc.launchd")
	if err := os.MkdirAll(db, 0o755); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(db, "disabled.plist")
	if err := writePlist(path, map[string]any{
		"com.apple.chronod": true,
		"com.example.kept":  true,
	}); err != nil {
		t.Fatal(err)
	}
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Chmod(db, 0o555); err != nil {
		t.Fatal(err)
	}
	defer os.Chmod(db, 0o755)

	if err := disableDaemons(db); err == nil {
		t.Fatal("expected error writing into read-only directory")
	}
	after, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if string(after) != string(before) {
		t.Errorf("disabled.plist was modified on failed write")
	}
	if _, err := os.Stat(filepath.Join(db, "disabled.migrated")); !os.IsNotExist(err) {
		t.Errorf("disabled.migrated created despite failed write: %v", err)
	}
}

// A root gets its cache's patches of this version once, where its cache is (the OS cryptex or
// the System volume); a root that has no cache yet is left alone.
func TestCachePatchesAreRefreshedOnce(t *testing.T) {
	mk := func(cacheDir string) string {
		root := t.TempDir()
		if cacheDir != "" {
			dir := filepath.Join(root, cacheDir)
			if err := os.MkdirAll(dir, 0o755); err != nil {
				t.Fatal(err)
			}
			// Not a cache's header: patchCache leaves such a file alone.
			if err := os.WriteFile(filepath.Join(dir, "dyld_shared_cache_arm64e"), make([]byte, 4096), 0o644); err != nil {
				t.Fatal(err)
			}
		}
		return root
	}
	stamp := func(root string) string {
		b, _ := os.ReadFile(filepath.Join(root, "System/Library/Caches/idroid/cache-patches.version"))
		return string(b)
	}
	for _, c := range []struct {
		dir  string
		want string
	}{
		{"", ""},
		{"private/preboot/Cryptexes/OS/System/Library/Caches/com.apple.dyld", phoneCachePatchVersion},
		{"System/Library/Caches/com.apple.dyld", phoneCachePatchVersion},
	} {
		root := mk(c.dir)
		for i := 0; i < 2; i++ {
			if err := refreshCachePatches(root); err != nil {
				t.Fatalf("cache at %q: %v", c.dir, err)
			}
		}
		if got := stamp(root); got != c.want {
			t.Errorf("cache at %q: stamp %q, want %q", c.dir, got, c.want)
		}
	}
}

// locationd, back on for the phone's motion sensors, stays on.
func TestLocationdStaysEnabled(t *testing.T) {
	db := filepath.Join(t.TempDir(), "com.apple.xpc.launchd")
	if err := disableDaemons(db); err != nil {
		t.Fatal(err)
	}
	var disabled map[string]any
	raw, err := os.ReadFile(filepath.Join(db, "disabled.plist"))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := plist.Unmarshal(raw, &disabled); err != nil {
		t.Fatal(err)
	}
	if _, off := disabled["com.apple.locationd"]; off {
		t.Error("locationd disabled")
	}
}

// sharingd is not disabled: it serves the share sheet's activity list, and an old root that
// has it disabled gets it back.
func TestSharingdServesTheShareSheet(t *testing.T) {
	for _, l := range launchdDisabledLabels {
		if l == "com.apple.sharingd" {
			t.Fatal("sharingd is in launchdDisabledLabels")
		}
	}
	db := filepath.Join(t.TempDir(), "com.apple.xpc.launchd")
	if err := os.MkdirAll(db, 0o755); err != nil {
		t.Fatal(err)
	}
	old, err := plist.MarshalIndent(map[string]any{"com.apple.sharingd": true}, plist.XMLFormat, "\t")
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(db, "disabled.plist"), old, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := disableDaemons(db); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(filepath.Join(db, "disabled.plist"))
	if err != nil {
		t.Fatal(err)
	}
	var disabled map[string]any
	if _, err := plist.Unmarshal(raw, &disabled); err != nil {
		t.Fatal(err)
	}
	if _, off := disabled["com.apple.sharingd"]; off {
		t.Error("sharingd still disabled on a root that had it so")
	}
}

// siriactionsd and linkd are not disabled: a Control widget's action is made a
// CHSIntentReference through them, and an old root that has them disabled gets them back.
func TestControlWidgetIntentDaemons(t *testing.T) {
	labels := []string{"com.apple.siriactionsd", "com.apple.linkd"}
	for _, l := range launchdDisabledLabels {
		for _, want := range labels {
			if l == want {
				t.Fatalf("%s is in launchdDisabledLabels", want)
			}
		}
	}
	db := filepath.Join(t.TempDir(), "com.apple.xpc.launchd")
	if err := os.MkdirAll(db, 0o755); err != nil {
		t.Fatal(err)
	}
	old, err := plist.MarshalIndent(map[string]any{labels[0]: true, labels[1]: true}, plist.XMLFormat, "\t")
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(db, "disabled.plist"), old, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := disableDaemons(db); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(filepath.Join(db, "disabled.plist"))
	if err != nil {
		t.Fatal(err)
	}
	var disabled map[string]any
	if _, err := plist.Unmarshal(raw, &disabled); err != nil {
		t.Fatal(err)
	}
	for _, l := range labels {
		if _, off := disabled[l]; off {
			t.Errorf("%s still disabled on a root that had it so", l)
		}
	}
}
