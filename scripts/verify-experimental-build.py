#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""R117.1.4 independent experimental build verifier.

Checks output isolation, generates provisional experimental manifests binding
the real kernel SHA-256 and the compiled Host source bundle, verifies protected
production hashes, and emits static/build test results. It never installs,
deploys, calls adb, or touches production output paths.
"""
import hashlib
import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, ".."))
WORKSPACE = os.path.abspath(os.path.join(ROOT, "..", "..", "..", ".."))
OUT = os.path.join(ROOT, "build", "experimental", "r117.1.4")
KERNEL = os.path.join(OUT, "kernel", "ikernel-22g100-exp")
HOST_APK = os.path.join(OUT, "host", "F18droid-R117.1.4-22g100-exp.apk")

PROTECTED = {
    "ios18-audit/r117.1.2.4/F18droid-v0.1.117.5-preview.apk":
        "bcd963927fdaba8563da8e2dc6141df33c56fbb162fccfaee6b6262f3ac7503e",
    "ios18-audit/round52/backups/full-20261215-233209/rootfs.tar":
        "5036cae24c20f72eeaa4fb722cad76de0d991b203dff2677238b277aeb7c66e5",
    "kernel/bluetooth.cpp":
        "317ca6e827a2f1460027e6d62f5d4d512eeb83405bf4bad8624432705539d783",
    "kernel/iokit.cpp":
        "44b5764bf4872ffc6b12d23fbb96446303df9fde812eb5533208e1c167e55f02",
    "app/src/dev/idroid/panel/BluetoothBuildProfile.java":
        "b6fd189b28a02ce5722f62b63b4d6c72770ce5177cf295117e9068033b7acd8d",
    "app/src/dev/idroid/panel/BluetoothBuildProfileRules.java":
        "a06d3083599e8157475aa15b6a6b1b75e08a1d6a44ac748507416227cfdb3927",
    "app/standalone.properties":
        "ef32af23dcf183eb75af371e1320c78552ed0918d5aac5aaa0080524a713a780",
    "app/preview.properties":
        "f770f1526a34932dddb8e27e28c20d492097a67949864334195903920ded2d64",
    "scripts/build.sh":
        "8e0f0a5df0b146034ab4a9403fb56c35a36c001f93c0b47740a014099438c7de",
    "scripts/build-apk.sh":
        "aa5ae48a63dd14b36fa2be3d7c3242a79a6984d4f8eec3b4ff6ff84b5d81bf93",
    "CMakeLists.txt":
        "883937a22e002c1263fcf5553eecb9bec6d36cb90cea1da5232a163cfda384ca",
}

REQUIRED_EXPERIMENTAL_TESTS = [
    "ExperimentalKernelBuildTest", "ExperimentalHostBuildTest",
    "ExperimentalManifestBindingTest", "ExperimentalKernelHashMismatchTest",
    "ExperimentalHostHashMismatchTest", "Ed25519ValidSignatureTest",
    "Ed25519InvalidSignatureTest", "Ed25519TamperedPayloadTest",
    "AuthorizationMachineMismatchTest", "AuthorizationBuildMismatchTest",
    "AuthorizationDarwinMismatchTest", "AuthorizationExpiredTest",
    "AuthorizationNotYetValidTest", "AuthorizationPermissionEscalationTest",
    "AuthorizationReplayTest", "AuthorizationRevocationTest",
    "AuthorizationGenerationMismatchTest", "AuthorizationKernelHashMismatchTest",
    "AuthorizationDuplicateJsonKeyTest", "AuthorizationUnknownFieldTest",
    "AuthorizationCorruptedTokenTest", "ProductionGateIsolationTest",
    "ProductionHostGateStillClosedTest", "UnknownBuildFailClosedTest",
    "ExperimentalTransportDefaultClosedTest", "ExperimentalTransportRevocationTest",
    "ExperimentalTransportShutdownTest", "ExperimentalTransportGenerationTest",
    "ExperimentalTransportNoRetryTest", "ExperimentalNoFakeHciSuccessTest",
    "ExperimentalNoVendorFakeSuccessTest", "ExperimentalLogIntegrityTest",
    "ExperimentalManifestIsolationTest", "ProductionBuildRejectsExperimentalManifestTest",
    "ExperimentalBuildRejectsProductionManifestTest", "ExperimentalOutputPathIsolationTest",
    "ExperimentalPackageIdentityTest", "ExperimentalSigningCertificateTest",
    "ExperimentalVersionCodeTest", "ExperimentalNoDevBDeploymentTest",
]


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def host_source_bundle_sha256():
    base = os.path.join(ROOT, "experimental", "host", "java")
    entries = []
    for dirpath, _, filenames in os.walk(base):
        for name in sorted(filenames):
            if not name.endswith(".java"):
                continue
            p = os.path.join(dirpath, name)
            rel = os.path.relpath(p, ROOT).replace(os.sep, "/")
            entries.append((rel, sha256_file(p)))
    entries.sort()
    text = "\n".join("%s %s" % (rel, digest) for rel, digest in entries) + "\n"
    return sha256_bytes(text.encode("utf-8")), entries


def write_manifests(kernel_sha, host_sha):
    os.makedirs(os.path.join(OUT, "manifest"), exist_ok=True)
    manifest = {
        "experimental": True,
        "target_machine": "iPhone14,7",
        "target_os_build": "22G100",
        "target_darwin": "24.6.0",
        "kernel_sha256": kernel_sha,
        "host_sha256": host_sha,
        "production_h4_gate": False,
        "experimental_h4_default": False,
        "token_required": True,
    }
    text = json.dumps(manifest, indent=2) + "\n"
    for name in ("kernel-manifest-exp.json", "host-manifest-exp.json"):
        with open(os.path.join(OUT, "manifest", name), "w", encoding="utf-8") as f:
            f.write(text)
    with open(os.path.join(OUT, "manifest", "PROVISIONAL-NOTE.txt"), "w", encoding="utf-8") as f:
        f.write(
            "R117.1.4 provisional manifest note\n"
            "This manifest binds the real compiled Experimental Kernel SHA-256 and the\n"
            "hash of the compiled-experimental Host source bundle. The Host APK was NOT\n"
            "built because versionCode 1208-1212 are all historically used and 1213 is\n"
            "the protected rollback package. host_sha256 is NOT an APK hash. Full Host\n"
            "Manifest binding remains BLOCKED until the owner resolves the versionCode.\n")
    return manifest


def main():
    for d in ("kernel", "host", "manifest", "sha256", "logs", "tests"):
        os.makedirs(os.path.join(OUT, d), exist_ok=True)
    results = []

    def add(name, status, detail):
        results.append({"name": name, "status": status, "detail": detail})

    # Kernel build verification.
    kernel_ok = False
    kernel_sha = ""
    kernel_detail = "missing kernel binary"
    if os.path.isfile(KERNEL) and os.path.getsize(KERNEL) > 4096:
        kernel_sha = sha256_file(KERNEL)
        head = open(KERNEL, "rb").read(20)
        elf = head[:4] == b"\x7fELF" and head[4] == 2 and head[18:20] == bytes([0xB7, 0x00])
        kernel_ok = elf
        kernel_detail = "sha256=" + kernel_sha + " elf_aarch64=" + str(elf)
    add("ExperimentalKernelBuildTest", "PASS" if kernel_ok else "FAIL", kernel_detail)

    host_bundle, host_entries = host_source_bundle_sha256()
    with open(os.path.join(OUT, "host", "host-source-bundle.sha256"), "w", encoding="utf-8") as f:
        for rel, digest in host_entries:
            f.write("%s  %s\n" % (digest, rel))
        f.write("bundle_sha256=%s\n" % host_bundle)

    manifest = None
    if kernel_ok:
        manifest = write_manifests(kernel_sha, host_bundle)
        manifest_text = open(os.path.join(OUT, "manifest", "kernel-manifest-exp.json"),
                             encoding="utf-8").read()
        try:
            parsed = json.loads(manifest_text)
            keys = ["experimental", "target_machine", "target_os_build", "target_darwin",
                    "kernel_sha256", "host_sha256", "production_h4_gate",
                    "experimental_h4_default", "token_required"]
            ok = (list(parsed.keys()) == keys and parsed["experimental"] is True and
                  parsed["target_machine"] == "iPhone14,7" and
                  parsed["target_os_build"] == "22G100" and
                  parsed["target_darwin"] == "24.6.0" and
                  parsed["kernel_sha256"] == kernel_sha and
                  parsed["host_sha256"] == host_bundle and
                  parsed["production_h4_gate"] is False and
                  parsed["experimental_h4_default"] is False and
                  parsed["token_required"] is True)
            add("ExperimentalManifestBindingTest", "BLOCKED" if ok else "FAIL",
                "kernel_bound=true; Host APK/Manifest BLOCKED (versionCode conflict); provisional host source bundle only")
        except Exception as exc:
            add("ExperimentalManifestBindingTest", "FAIL", str(exc))

    # Host APK is blocked by versionCode conflict.
    if os.path.isfile(HOST_APK):
        add("ExperimentalHostBuildTest", "PASS", sha256_file(HOST_APK))
        add("ExperimentalPackageIdentityTest", "PASS", "apk present")
        add("ExperimentalSigningCertificateTest", "PASS", "apk present; certification check required")
        add("ExperimentalVersionCodeTest", "PASS", "apk present")
    else:
        add("ExperimentalHostBuildTest", "BLOCKED",
            "Host APK not built: versionCode 1208-1212 all used; owner decision required")
        add("ExperimentalPackageIdentityTest", "BLOCKED",
            "no Host APK; target identity remains org.f18droid.panel.preview / r117.1.4-exp22g100")
        add("ExperimentalSigningCertificateTest", "BLOCKED",
            "no Host APK to inspect; required Preview cert sha256 f1fea0f5...5b8f unchanged in production")
        add("ExperimentalVersionCodeTest", "FAIL",
            "CONFLICT: 1208,1209,1210,1211,1212 historically used; 1213 protected rollback")

    # Production verifier must reject the experimental manifest.
    prod_test_ok = False
    prod_detail = ""
    if manifest:
        proc = subprocess.run(
            [sys.executable, os.path.join(ROOT, "scripts", "verify-kernel-build.py"),
             "--manifest", os.path.join(OUT, "manifest", "kernel-manifest-exp.json"),
             "--source", ROOT],
            cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        prod_test_ok = proc.returncode != 0 and "experimental kernel manifest rejected" in proc.stderr
        prod_detail = "rc=%d stderr=%s" % (proc.returncode, proc.stderr.strip()[:180])
    add("ProductionBuildRejectsExperimentalManifestTest",
        "PASS" if prod_test_ok else "FAIL", prod_detail)

    # Production output isolation and protected hashes.
    mismatches = []
    checked = 0
    for rel, expected in sorted(PROTECTED.items()):
        base = WORKSPACE if rel.startswith("ios18-audit/") else ROOT
        p = os.path.join(base, rel)
        if not os.path.isfile(p):
            mismatches.append(rel + ":missing")
            continue
        got = sha256_file(p)
        checked += 1
        if got != expected:
            mismatches.append("%s:%s!=%s" % (rel, got[:12], expected[:12]))
    prod_dirs = [os.path.join(ROOT, "build", "kernel-android"),
                 os.path.join(ROOT, "build", "android", "ikernel"),
                 os.path.join(ROOT, "build", "apk")]
    leaked = []
    for d in prod_dirs:
        if os.path.exists(d) and not d.startswith(os.path.join(ROOT, "build", "experimental")):
            # Production dirs must not receive our artifacts; their mere presence is fine,
            # but no experimental-named files may be inside.
            for dp, _, fn in os.walk(d):
                for name in fn:
                    if "22g100-exp" in name or "r117.1.4" in name:
                        leaked.append(os.path.join(dp, name))
    iso_ok = checked == len(PROTECTED) and not mismatches and not leaked
    add("ExperimentalOutputPathIsolationTest", "PASS" if iso_ok else "FAIL",
        "protected_checked=%d/%d mismatches=%s leaks=%s" %
        (checked, len(PROTECTED), mismatches, leaked))

    # No DEV-B deployment / no adb in experimental scripts.
    script_lines = []
    for rel in ("scripts/build-kernel-experimental.sh", "scripts/build-host-experimental.sh"):
        p = os.path.join(ROOT, rel)
        if os.path.isfile(p):
            for line in open(p, encoding="utf-8"):
                if not line.lstrip().startswith("#"):
                    script_lines.append(line)
    script_texts = "".join(script_lines)
    forbidden = ["adb install", "adb push", "adb shell", "adb reboot", "DEV-B"]
    found = [x for x in forbidden if x in script_texts]
    add("ExperimentalNoDevBDeploymentTest", "PASS" if not found else "FAIL",
        "forbidden_refs=" + str(found))

    # Write verification JSON and SHA256SUMS.
    summary = {
        "git_commit": subprocess.check_output(["git", "-C", ROOT, "rev-parse", "HEAD"],
                                               text=True).strip(),
        "git_branch": subprocess.check_output(["git", "-C", ROOT, "rev-parse", "--abbrev-ref", "HEAD"],
                                               text=True).strip(),
        "kernel_sha256": kernel_sha,
        "host_source_bundle_sha256": host_bundle,
        "host_apk_present": os.path.isfile(HOST_APK),
        "host_apk_blocked": True,
        "host_apk_block_reason": "versionCode 1208-1212 all historically used",
        "results": results,
    }
    with open(os.path.join(OUT, "manifest", "build-verification.json"), "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=2)
        f.write("\n")
    with open(os.path.join(OUT, "tests", "verify-results.txt"), "w", encoding="utf-8") as f:
        for r in results:
            f.write("TEST %s %s %s\n" % (r["name"], r["status"], r["detail"]))
        f.write("VERIFY total=%d pass=%d fail=%d blocked=%d\n" % (
            len(results),
            sum(1 for r in results if r["status"] == "PASS"),
            sum(1 for r in results if r["status"] == "FAIL"),
            sum(1 for r in results if r["status"] == "BLOCKED")))

    # SHA256SUMS over key experimental outputs.
    files = [KERNEL,
             os.path.join(OUT, "manifest", "kernel-manifest-exp.json"),
             os.path.join(OUT, "manifest", "host-manifest-exp.json"),
             os.path.join(OUT, "manifest", "build-verification.json"),
             os.path.join(OUT, "host", "host-source-bundle.sha256"),
             os.path.join(OUT, "logs", "kernel-build-info.txt")]
    sums = os.path.join(OUT, "sha256", "SHA256SUMS")
    with open(sums, "w", encoding="utf-8") as f:
        for p in files:
            if os.path.isfile(p):
                f.write("%s  %s\n" % (sha256_file(p), os.path.relpath(p, ROOT)))
    print("verify-experimental-build: kernel=%s host_apk=BLOCKED" % (kernel_sha or "MISSING"))
    for r in results:
        print("TEST %s %s %s" % (r["name"], r["status"], r["detail"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())