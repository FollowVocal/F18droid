#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""R117.1.4H static isolation / Wi-Fi freeze / GPU preservation checks."""
import hashlib
import pathlib
import subprocess
import sys

REPO = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else ".")
BASE_COMMIT = "31e3f611a2294d470a602204e664b8361801879c"

# Hashes captured from the clean R117.1.4G baseline worktree before H edits.
BASELINE = {
    "kernel/wifi.cpp": "6b053bf8fb19c778d0afc2e17677b3eed92cc1702aa4667406503ddf2548e889",
    "kernel/wifi.h": "e41467aeb6ae99ce8ff0a178de215bd025df8220a6d4183a6e57bcd4c61f36ca",
    "app/src/dev/idroid/panel/WifiLink.java": "af397c2bd6cfda0bd83cc24516d5fcfa7121528443d6b81b8bd33f28b1ca239a",
    "app/src/dev/idroid/panel/BluetoothBuildProfileRules.java": "a06d3083599e8157475aa15b6a6b1b75e08a1d6a44ac748507416227cfdb3927",
}
FORBIDDEN_DIFF = {
    "kernel/wifi.cpp", "kernel/wifi.h",
    "app/src/dev/idroid/panel/WifiLink.java",
    "app/src/dev/idroid/panel/WifiLinkProtocol.java",
    "app/src/dev/idroid/panel/BluetoothBuildProfileRules.java",
}

def sha(rel):
    p = REPO / rel
    return hashlib.sha256(p.read_bytes()).hexdigest() if p.is_file() else "MISSING"

def emit(name, ok, detail, level="STATIC_VERIFIED"):
    print(f"TEST {name} {'PASS' if ok else 'FAIL'} {level} {detail}")
    return ok

def main():
    failures = 0
    hashes = {rel: sha(rel) for rel in BASELINE}
    unchanged = all(hashes[rel] == BASELINE[rel] for rel in BASELINE)
    failures += not emit("BluetoothWifiIsolationTest", unchanged,
                         "kernel/wifi.cpp/.h + WifiLink.java + BluetoothBuildProfileRules baseline SHA-256 unchanged")

    h4_sources = [REPO / "experimental/kernel/h4_transport.hpp",
                  REPO / "experimental/kernel/h4_transport.cpp"]
    bad_terms = []
    for p in h4_sources:
        if not p.is_file():
            bad_terms.append(f"missing:{p.name}")
            continue
        text = p.read_text(encoding="utf-8", errors="replace").lower()
        for term in ("wifi", "wlan", "wifilink", "bsd_net"):
            if term in text:
                bad_terms.append(f"{p.name}:{term}")
    failures += not emit("BluetoothWifiIsolationTest.source_boundary", not bad_terms,
                         "H4 transport has no Wi-Fi/Wlan/WifiLink references"
                         if not bad_terms else "found " + ",".join(bad_terms))

    # Git diff against the R117.1.4G baseline must not touch frozen Wi-Fi/GPU files.
    diff = subprocess.run(["git", "-C", str(REPO), "diff", "--name-only", BASE_COMMIT],
                          capture_output=True, text=True)
    changed = [x for x in diff.stdout.splitlines() if x.strip()]
    forbidden_changed = [x for x in changed if x in FORBIDDEN_DIFF]
    ok_diff = diff.returncode == 0 and not forbidden_changed
    failures += not emit("BluetoothWifiRegressionTest", ok_diff,
                         ("offline guard: frozen Wi-Fi files unchanged vs " + BASE_COMMIT[:12])
                         if ok_diff else f"diff error or forbidden changes: {forbidden_changed}")

    # Verify production/4G GPU preservation hooks still exist in source.
    kernel_java = (REPO / "app/src/dev/idroid/panel/Kernel.java").read_text(encoding="utf-8", errors="replace")
    exp_args = (REPO / "experimental/kernel/experimental_arguments.cpp").read_text(encoding="utf-8", errors="replace")
    bluetooth_cpp = (REPO / "kernel/bluetooth.cpp").read_text(encoding="utf-8", errors="replace")
    gpu_ok = ("EXPERIMENTAL_GPU_SYSTEM_ENV" in kernel_java and
              "approved_gpu_system_env" in exp_args and
              "Nothing is sent to the physical controller" in bluetooth_cpp)
    failures += not emit("R11714H_wifi_gpu_baseline_guard", gpu_ok,
                         "4G GPU whitelist hooks and 24B156 virtual-only note preserved")

    print(f"SUMMARY static_r11714h failures={failures}")
    return 0 if failures == 0 else 1

if __name__ == "__main__":
    sys.exit(main())