#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""R117.1.4I static isolation / Wi-Fi freeze / H4-preservation checks."""
import hashlib
import pathlib
import subprocess
import sys

REPO = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else ".")
H_COMMIT = "3a742d02"
BASE_COMMIT = "31e3f611a2294d470a602204e664b8361801879c"

BASELINE = {
    "kernel/wifi.cpp": "6b053bf8fb19c778d0afc2e17677b3eed92cc1702aa4667406503ddf2548e889",
    "kernel/wifi.h": "e41467aeb6ae99ce8ff0a178de215bd025df8220a6d4183a6e57bcd4c61f36ca",
    "app/src/dev/idroid/panel/WifiLink.java": "af397c2bd6cfda0bd83cc24516d5fcfa7121528443d6b81b8bd33f28b1ca239a",
    "app/src/dev/idroid/panel/BluetoothBuildProfileRules.java": "a06d3083599e8157475aa15b6a6b1b75e08a1d6a44ac748507416227cfdb3927",
}
ALLOWED_NEW_PREFIXES = (
    "experimental/bridge/",
    "experimental/tests/r11714i_tests.cpp",
    "experimental/tests/r11714i_static_tests.py",
)


def sha(rel):
    p = REPO / rel
    return hashlib.sha256(p.read_bytes()).hexdigest() if p.is_file() else "MISSING"


def emit(name, ok, detail, level="STATIC_VERIFIED"):
    print(f"TEST {name} {'PASS' if ok else 'FAIL'} {level} {detail}")
    return ok


def git(args):
    return subprocess.run(["git", "-C", str(REPO)] + args,
                          capture_output=True, text=True)


def main():
    failures = 0

    hashes = {rel: sha(rel) for rel in BASELINE}
    unchanged = all(hashes[rel] == BASELINE[rel] for rel in BASELINE)
    failures += not emit(
        "R11714I_WiFiFreeze", unchanged,
        "kernel/wifi.cpp/.h + WifiLink.java + BluetoothBuildProfileRules baseline SHA-256 unchanged")

    h4_diff = git(["diff", "--name-only", H_COMMIT, "--",
                   "experimental/kernel/h4_transport.hpp",
                   "experimental/kernel/h4_transport.cpp"])
    h4_ok = h4_diff.returncode == 0 and not h4_diff.stdout.strip()
    failures += not emit(
        "R11714I_H4ModelUnchanged", h4_ok,
        "experimental/kernel/h4_transport.{hpp,cpp} identical to R117.1.4H " + H_COMMIT)

    changed = git(["diff", "--name-only", H_COMMIT]).stdout.splitlines()
    untracked = git(["ls-files", "--others", "--exclude-standard"]).stdout.splitlines()
    all_changed = [x for x in changed + untracked if x.strip()]
    unexpected = []
    for path in all_changed:
        if path == "experimental/tests/r11714i_static_tests.py":
            continue
        if not any(path == p or (p.endswith("/") and path.startswith(p))
                   for p in ALLOWED_NEW_PREFIXES):
            unexpected.append(path)
    failures += not emit(
        "R11714I_ChangeBoundary", not unexpected,
        "only experimental/bridge + r11714i tests changed"
        if not unexpected else "unexpected changes: " + ",".join(unexpected))

    bridge_files = [REPO / "experimental/bridge/virtual_hci_bridge.hpp",
                    REPO / "experimental/bridge/virtual_hci_bridge.cpp"]
    forbidden = ["/dev/", "::open(", "stpbt", "ttys", "iblutoothhci", "bluetoothhci",
                 "binder", "aidl", "hidl", "wifi", "wlan", "wifilink", "ioctl",
                 "bluetooth_manager", "socketpair("]
    bad = []
    for p in bridge_files:
        if not p.is_file():
            bad.append(f"missing:{p.name}")
            continue
        text = p.read_text(encoding="utf-8", errors="replace").lower()
        for term in forbidden:
            if term in text:
                bad.append(f"{p.name}:{term}")
    # socketpair belongs to tests only; bridge code adopts already-open fds.
    failures += not emit(
        "R11714I_BridgeSourceBoundary", not bad,
        "bridge code has no device-node, HAL/Binder, Wi-Fi, or socketpair references"
        if not bad else "found " + ",".join(bad))

    header = bridge_files[0].read_text(encoding="utf-8", errors="replace")
    mock_ok = ("class MockHciBackend" in header and
               "bool isMock() const override { return true; }" in header and
               "MOCK_VERIFIED" in (REPO / "experimental/tests/r11714i_tests.cpp").read_text(encoding="utf-8", errors="replace"))
    failures += not emit(
        "R11714I_MockBackendMarked", mock_ok,
        "MockHciBackend::isMock()==true and offline suite emits MOCK_VERIFIED")

    gate_file = (REPO / "experimental/host/java/dev/idroid/panel/ApprovedBuildHashes.java").read_text(
        encoding="utf-8", errors="replace")
    gate_ok = ("OWNER_KEY_CONFIGURED = false" in gate_file and
               'AUTHORIZATION_PUBLIC_KEY_HEX = ""' in gate_file and
               "PRODUCTION_H4_GATE = false" in gate_file and
               "EXPERIMENTAL_H4_DEFAULT = false" in gate_file)
    failures += not emit(
        "R11714I_OwnerGateClosed", gate_ok,
        "OWNER_KEY_CONFIGURED=false, AUTHORIZATION_PUBLIC_KEY_HEX empty, PRODUCTION_H4_GATE=false, EXPERIMENTAL_H4_DEFAULT=false")

    kernel_java = (REPO / "app/src/dev/idroid/panel/Kernel.java").read_text(encoding="utf-8", errors="replace")
    exp_args = (REPO / "experimental/kernel/experimental_arguments.cpp").read_text(encoding="utf-8", errors="replace")
    bluetooth_cpp = (REPO / "kernel/bluetooth.cpp").read_text(encoding="utf-8", errors="replace")
    gpu_ok = ("EXPERIMENTAL_GPU_SYSTEM_ENV" in kernel_java and
              "approved_gpu_system_env" in exp_args and
              "Nothing is sent to the physical controller" in bluetooth_cpp)
    failures += not emit(
        "R11714I_GPUAndFailClosedGuard", gpu_ok,
        "4G GPU whitelist hooks and physical-controller fail-closed note preserved")

    grep = git(["grep", "-n", "virtual_hci_bridge"])
    refs = [line for line in grep.stdout.splitlines()
            if "experimental/bridge/" not in line and
               "experimental/tests/r11714i_" not in line]
    failures += not emit(
        "R11714I_NotLinkedIntoKernelOrApp", not refs,
        "virtual_hci_bridge is not referenced by kernel/app build files"
        if not refs else "unexpected references: " + " | ".join(refs[:5]))

    print(f"SUMMARY static_r11714i failures={failures}")
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())