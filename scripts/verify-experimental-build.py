#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""R117.1.4A Host Build Closure & Artifact Verification.

Verifies the real 1214 Experimental Host APK and 1215 Stable Rollback APK,
writes final manifests binding the real Experimental Kernel and 1214 APK
SHA-256 values, checks protected production artifacts, and emits test results.
Never installs, deploys, calls adb, or modifies protected files.
"""
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, ".."))
WORKSPACE = os.path.abspath(os.path.join(ROOT, "..", "..", "..", ".."))
OUT = os.path.join(ROOT, "build", "experimental", "r117.1.4A")
KERNEL = os.path.join(OUT, "kernel", "ikernel-22g100-exp")
HOST_APK = os.path.join(OUT, "host", "F18droid-R117.1.4A-exp1214.apk")
ROLLBACK_APK = os.path.join(OUT, "rollback", "F18droid-stable-rollback1215.apk")
ORIG_1213_APK = os.path.join(WORKSPACE, "ios18-audit", "r117.1.2.4", "F18droid-v0.1.117.5-preview.apk")
RB_WORKTREE = os.path.join(WORKSPACE, "ios18-audit", "r117.1.4A", "work", "r117.1.4a-rollback1215")

SDK = os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Library/Android/sdk")
BT_ROOT = os.path.join(SDK, "build-tools")
BT = os.path.join(BT_ROOT, sorted(os.listdir(BT_ROOT), key=lambda s: [int(x) if x.isdigit() else x for x in re.split(r"[.-]", s)])[-1])
AAPT2 = os.path.join(BT, "aapt2")
APKSIGNER = os.path.join(BT, "apksigner")

KERNEL_SHA = "7b7dd23601cd61de9341b00deceed679cfaa667f9d3712e7a522618978d3cb97"
PROD_KERNEL_SHA = "744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b"
CERT_SHA = "f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f"
APK_1213_SHA = "bcd963927fdaba8563da8e2dc6141df33c56fbb162fccfaee6b6262f3ac7503e"

PROTECTED = {
    "ios18-audit/r117.1.2.4/F18droid-v0.1.117.5-preview.apk": APK_1213_SHA,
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

OLD_REQUIRED = [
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
NEW_14A_REQUIRED = [
    "Stable1215BuildTest", "Stable1215SignatureTest",
    "Stable1215ProductionIsolationTest", "Experimental1214ManifestBindingTest",
    "Experimental1214NoProductionGateTest", "Rollback1215VersionOrderingTest",
]


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd, cwd=None):
    p = subprocess.run(cmd, cwd=cwd, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    return p.returncode, (p.stdout or "") + (p.stderr or "")


def badging(path):
    rc, out = run([AAPT2, "dump", "badging", path])
    return out if rc == 0 else ""


def info_badging(text):
    m = re.search(r"package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", text)
    t = re.search(r"targetSdkVersion:'([^']+)'", text)
    c = re.search(r"compileSdkVersion='([^']+)'", text)
    return {
        "package": m.group(1) if m else None,
        "version_code": int(m.group(2)) if m else None,
        "version_name": m.group(3) if m else None,
        "target_sdk": int(t.group(1)) if t else None,
        "compile_sdk": int(c.group(1)) if c else None,
    }


def signer_info(path):
    rc, out = run([APKSIGNER, "verify", "--print-certs", "-v", path])
    cert = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})", out)
    v2 = "Verified using v2 scheme (APK Signature Scheme v2): true" in out
    v3 = "Verified using v3 scheme (APK Signature Scheme v3): true" in out
    return rc == 0, (cert.group(1) if cert else None), v2, v3, out


def permissions(path):
    rc, out = run([AAPT2, "dump", "permissions", path])
    return out if rc == 0 else ""


def resources(path):
    rc, out = run([AAPT2, "dump", "resources", path])
    return out if rc == 0 else ""


def zip_entries(path):
    with zipfile.ZipFile(path) as z:
        return {i.filename: sha256_bytes(z.read(i.filename)) for i in z.infolist()}


def zip_member_sha(path, member):
    try:
        with zipfile.ZipFile(path) as z:
            return sha256_bytes(z.read(member))
    except KeyError:
        return None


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
    return manifest


def main():
    for d in ("kernel", "host", "rollback", "manifest", "sha256", "logs", "tests"):
        os.makedirs(os.path.join(OUT, d), exist_ok=True)
    results = []

    def add(name, ok, detail, blocked=False):
        results.append({"name": name, "status": "PASS" if ok else ("BLOCKED" if blocked else "FAIL"),
                        "detail": detail})

    # Kernel.
    kernel_sha = sha256_file(KERNEL) if os.path.isfile(KERNEL) else ""
    kernel_ok = bool(kernel_sha) and kernel_sha == KERNEL_SHA and os.path.getsize(KERNEL) > 4096
    add("ExperimentalKernelBuildTest", kernel_ok, "sha256=" + (kernel_sha or "MISSING") + " expected=" + KERNEL_SHA)

    # 1214 Host APK.
    host_ok = os.path.isfile(HOST_APK)
    host_sha = sha256_file(HOST_APK) if host_ok else ""
    host_badging = badging(HOST_APK) if host_ok else ""
    hi = info_badging(host_badging)
    exp_classes = ["ExperimentalEd25519", "ExperimentalStrictJson", "ExperimentalToken",
                   "ExperimentalBuildProfile", "AuthorizationStore", "ExperimentalBluetoothGate",
                   "ExperimentGenerationStore", "ExperimentLogManager",
                   "TransportShutdownController", "ExperimentSessionManager"]
    dex_bytes = b""
    if host_ok:
        with zipfile.ZipFile(HOST_APK) as z:
            dex_bytes = z.read("classes.dex")
    missing_classes = [c for c in exp_classes if ("Ldev/idroid/panel/%s;" % c).encode() not in dex_bytes]
    add("ExperimentalHostBuildTest", host_ok and not missing_classes,
        "apk_present=%s sha256=%s missing_exp_classes=%s" % (host_ok, host_sha or "MISSING", missing_classes))

    identity_ok = (host_ok and hi["package"] == "org.f18droid.panel.preview" and
                   hi["version_code"] == 1214 and hi["version_name"] == "r117.1.4-exp22g100" and
                   hi["target_sdk"] == 33)
    add("ExperimentalPackageIdentityTest", identity_ok,
        "package=%s versionCode=%s versionName=%s targetSdk=%s compileSdk=%s" %
        (hi["package"], hi["version_code"], hi["version_name"], hi["target_sdk"], hi["compile_sdk"]))

    host_sig_ok, host_cert, host_v2, host_v3, _ = signer_info(HOST_APK) if host_ok else (False, None, False, False, "")
    add("ExperimentalSigningCertificateTest", host_sig_ok and host_cert == CERT_SHA and host_v2 and host_v3,
        "verifies=%s cert=%s v2=%s v3=%s" % (host_sig_ok, host_cert, host_v2, host_v3))

    add("ExperimentalVersionCodeTest", host_ok and hi["version_code"] == 1214,
        "versionCode=%s owner_approved=1214" % hi["version_code"])

    # Final manifests binding real kernel + real 1214 APK.
    manifest = write_manifests(kernel_sha, host_sha) if (kernel_ok and host_ok) else None
    if manifest:
        km = open(os.path.join(OUT, "manifest", "kernel-manifest-exp.json"), encoding="utf-8").read()
        hm = open(os.path.join(OUT, "manifest", "host-manifest-exp.json"), encoding="utf-8").read()
        try:
            kp, hp = json.loads(km), json.loads(hm)
            keys = ["experimental", "target_machine", "target_os_build", "target_darwin",
                    "kernel_sha256", "host_sha256", "production_h4_gate",
                    "experimental_h4_default", "token_required"]
            binding_ok = (km == hm and list(kp.keys()) == keys and list(hp.keys()) == keys and
                          kp["experimental"] is True and kp["target_machine"] == "iPhone14,7" and
                          kp["target_os_build"] == "22G100" and kp["target_darwin"] == "24.6.0" and
                          kp["kernel_sha256"] == KERNEL_SHA and kp["host_sha256"] == host_sha and
                          kp["production_h4_gate"] is False and kp["experimental_h4_default"] is False and
                          kp["token_required"] is True)
            detail = "kernel_sha256=%s host_sha256=%s manifests_equal=%s" % (kp["kernel_sha256"], kp["host_sha256"], km == hm)
        except Exception as exc:
            binding_ok, detail = False, "manifest parse error: %s" % exc
    else:
        binding_ok, detail = False, "missing kernel or Host APK; manifest not generated"
    add("ExperimentalManifestBindingTest", binding_ok, detail)
    add("Experimental1214ManifestBindingTest", binding_ok, detail)

    # 1214 production gate isolation.
    host_log = os.path.join(OUT, "tests", "host-tests.log")
    host_log_text = open(host_log, encoding="utf-8").read() if os.path.isfile(host_log) else ""
    prod_gate_log_ok = "TEST ProductionHostGateStillClosedTest PASS" in host_log_text
    prod_kernel_in_apk = zip_member_sha(HOST_APK, "lib/arm64-v8a/libikernel.so") if host_ok else None
    perms1213 = permissions(ORIG_1213_APK) if os.path.isfile(ORIG_1213_APK) else ""
    perms1214 = permissions(HOST_APK) if host_ok else ""
    gate_ok = (prod_gate_log_ok and prod_kernel_in_apk == PROD_KERNEL_SHA and
               prod_kernel_in_apk != KERNEL_SHA and perms1213 == perms1214 and
               os.path.isfile(os.path.join(ORIG_1213_APK)))
    add("Experimental1214NoProductionGateTest", gate_ok,
        "host_gate_test_pass=%s apk_libikernel=%s prod_kernel=%s perms_equal_1213=%s" %
        (prod_gate_log_ok, prod_kernel_in_apk, PROD_KERNEL_SHA, perms1213 == perms1214))

    # 1215 stable rollback.
    rb_ok = os.path.isfile(ROLLBACK_APK)
    rb_sha = sha256_file(ROLLBACK_APK) if rb_ok else ""
    rb_badging = badging(ROLLBACK_APK) if rb_ok else ""
    ri = info_badging(rb_badging)
    add("Stable1215BuildTest", rb_ok and ri["package"] == "org.f18droid.panel.preview" and
        ri["version_code"] == 1215 and ri["version_name"] == "0.1.117.5-rollback1215-internal" and
        ri["target_sdk"] == 33,
        "apk_present=%s sha256=%s package=%s versionCode=%s versionName=%s targetSdk=%s" %
        (rb_ok, rb_sha or "MISSING", ri["package"], ri["version_code"], ri["version_name"], ri["target_sdk"]))

    rb_sig_ok, rb_cert, rb_v2, rb_v3, _ = signer_info(ROLLBACK_APK) if rb_ok else (False, None, False, False, "")
    add("Stable1215SignatureTest", rb_sig_ok and rb_cert == CERT_SHA and rb_v2 and rb_v3,
        "verifies=%s cert=%s v2=%s v3=%s" % (rb_sig_ok, rb_cert, rb_v2, rb_v3))

    ia = info_badging(badging(ORIG_1213_APK)) if os.path.isfile(ORIG_1213_APK) else {}
    order_ok = (rb_ok and host_ok and ia.get("version_code") == 1213 and hi["version_code"] == 1214 and
                ri["version_code"] == 1215 and 1213 < 1214 < 1215 and
                ia.get("package") == hi["package"] == ri["package"] and
                host_cert == rb_cert == CERT_SHA and
                "exp22g100" not in (ri["version_name"] or "") and
                "rollback" in (ri["version_name"] or "") and rb_sha != host_sha)
    add("Rollback1215VersionOrderingTest", order_ok,
        "codes=1213<1214<1215 same_package=%s same_cert=%s rb_versionName=%s" %
        (ia.get("package") == ri["package"], host_cert == rb_cert, ri["version_name"]))

    if rb_ok and os.path.isfile(ORIG_1213_APK):
        ea, eb = zip_entries(ORIG_1213_APK), zip_entries(ROLLBACK_APK)
        allowed_changed = {"AndroidManifest.xml", "META-INF/MANIFEST.MF", "META-INF/PREVIEW-.RSA", "META-INF/PREVIEW-.SF"}
        changed = sorted(k for k in set(ea) & set(eb) if ea[k] != eb[k])
        added = sorted(set(eb) - set(ea))
        removed = sorted(set(ea) - set(eb))
        same_res = resources(ORIG_1213_APK) == resources(ROLLBACK_APK) and resources(ROLLBACK_APK) != ""
        same_perm = perms1213 == permissions(ROLLBACK_APK) and perms1213 != ""
        rb_dex = b""
        with zipfile.ZipFile(ROLLBACK_APK) as z:
            rb_dex = z.read("classes.dex")
        rb_no_exp = all(("Ldev/idroid/panel/%s;" % c).encode() not in rb_dex for c in exp_classes)
        rb_dex_same = ea.get("classes.dex") == eb.get("classes.dex")
        rb_clean_rc, rb_status = run(["git", "-C", RB_WORKTREE, "status", "--porcelain"])
        rb_head_rc, rb_head = run(["git", "-C", RB_WORKTREE, "rev-parse", "HEAD"])
        rb_clean = rb_status.strip() == "" and rb_head.strip() == "e3fe461146a06b16c68a52f51654e45ab5b3fc69"
        rb_preview_same = sha256_file(os.path.join(RB_WORKTREE, "app", "preview.properties")) == PROTECTED["app/preview.properties"]
        iso_ok = (not added and not removed and set(changed).issubset(allowed_changed) and same_res and
                  same_perm and rb_no_exp and rb_dex_same and rb_clean and rb_preview_same)
        iso_detail = ("entries_same=%s changed=%s added=%s removed=%s resources_equal=%s permissions_equal=%s "
                      "dex_equal_1213=%s no_experimental_classes=%s worktree_clean_1213_commit=%s preview_properties_unchanged=%s" %
                      (len(ea) == len(eb), changed, added, removed, same_res, same_perm, rb_dex_same,
                       rb_no_exp, rb_clean, rb_preview_same))
    else:
        iso_ok, iso_detail = False, "missing 1213 or 1215 APK"
    add("Stable1215ProductionIsolationTest", iso_ok, iso_detail)

    # Production verifier must reject the 1214 experimental manifest.
    if manifest:
        rc, out = run([sys.executable, os.path.join(ROOT, "scripts", "verify-kernel-build.py"),
                       "--manifest", os.path.join(OUT, "manifest", "kernel-manifest-exp.json"),
                       "--source", ROOT], cwd=ROOT)
        prod_test_ok = rc != 0 and "experimental kernel manifest rejected" in out
        prod_detail = "rc=%d stderr=%s" % (rc, out.strip()[:180])
    else:
        prod_test_ok, prod_detail = False, "manifest missing"
    add("ProductionBuildRejectsExperimentalManifestTest", prod_test_ok, prod_detail)

    # Protected hashes and output isolation.
    mismatches, checked = [], 0
    for rel, expected in sorted(PROTECTED.items()):
        base = WORKSPACE if rel.startswith("ios18-audit/") else ROOT
        p = os.path.join(base, rel)
        if not os.path.isfile(p):
            mismatches.append(rel + ":missing")
            continue
        checked += 1
        if sha256_file(p) != expected:
            mismatches.append(rel + ":mismatch")
    prod_dirs = [os.path.join(ROOT, "build", "kernel-android"),
                 os.path.join(ROOT, "build", "android", "ikernel"),
                 os.path.join(ROOT, "build", "apk")]
    leaked = []
    for d in prod_dirs:
        if os.path.exists(d):
            for dp, _, fn in os.walk(d):
                for name in fn:
                    if any(t in name for t in ("22g100-exp", "r117.1.4A", "exp1214", "rollback1215")):
                        leaked.append(os.path.join(dp, name))
    prod_isolated = os.path.isdir(os.path.join(ROOT, "build", "experimental", "r117.1.4A"))
    iso_ok = checked == len(PROTECTED) and not mismatches and not leaked and prod_isolated
    add("ExperimentalOutputPathIsolationTest", iso_ok,
        "protected_checked=%d/%d mismatches=%s leaks=%s output_isolated=%s" %
        (checked, len(PROTECTED), mismatches, leaked, prod_isolated))

    # No DEV deployment references in scripts.
    script_lines = []
    for rel in ("scripts/build-kernel-experimental.sh", "scripts/build-host-experimental.sh",
                "scripts/run-experimental-tests.sh"):
        p = os.path.join(ROOT, rel)
        if os.path.isfile(p):
            for line in open(p, encoding="utf-8"):
                if not line.lstrip().startswith("#"):
                    script_lines.append(line)
    txt = "".join(script_lines)
    found = [x for x in ["adb install", "adb push", "adb shell", "adb reboot", "DEV-A", "DEV-B"] if x in txt]
    add("ExperimentalNoDevBDeploymentTest", not found, "forbidden_refs=" + str(found))

    summary = {
        "git_commit": run(["git", "-C", ROOT, "rev-parse", "HEAD"])[1].strip(),
        "git_branch": run(["git", "-C", ROOT, "rev-parse", "--abbrev-ref", "HEAD"])[1].strip(),
        "rollback1215_git_commit": "e3fe461146a06b16c68a52f51654e45ab5b3fc69",
        "kernel_sha256": kernel_sha,
        "host_1214_apk_sha256": host_sha,
        "rollback_1215_apk_sha256": rb_sha,
        "original_1213_apk_sha256": sha256_file(ORIG_1213_APK) if os.path.isfile(ORIG_1213_APK) else "",
        "preview_cert_sha256": CERT_SHA,
        "manifest_1214": manifest,
        "results": results,
    }
    with open(os.path.join(OUT, "manifest", "build-verification.json"), "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=2)
        f.write("\n")
    with open(os.path.join(OUT, "tests", "verify-results.txt"), "w", encoding="utf-8") as f:
        for r in results:
            f.write("TEST %s %s %s\n" % (r["name"], r["status"], r["detail"]))
        f.write("VERIFY total=%d pass=%d fail=%d blocked=%d\n" % (
            len(results), sum(1 for r in results if r["status"] == "PASS"),
            sum(1 for r in results if r["status"] == "FAIL"),
            sum(1 for r in results if r["status"] == "BLOCKED")))

    files = [KERNEL, HOST_APK, ROLLBACK_APK,
             os.path.join(OUT, "manifest", "kernel-manifest-exp.json"),
             os.path.join(OUT, "manifest", "host-manifest-exp.json"),
             os.path.join(OUT, "manifest", "build-verification.json")]
    with open(os.path.join(OUT, "sha256", "SHA256SUMS"), "w", encoding="utf-8") as f:
        for p in files:
            if os.path.isfile(p):
                f.write("%s  %s\n" % (sha256_file(p), os.path.relpath(p, ROOT)))
    print("verify-experimental-build: kernel=%s host_1214=%s rollback_1215=%s" %
          (kernel_sha, host_sha, rb_sha))
    for r in results:
        print("TEST %s %s %s" % (r["name"], r["status"], r["detail"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
