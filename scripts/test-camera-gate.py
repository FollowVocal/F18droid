#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""R117-CAMERA-04 automated gate tests A-G (offline only; no adb/device access)."""

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile

OLD_BASELINE_KERNEL_SHA256 = "744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b"


def fail(msg):
    print("test-camera-gate: ERROR: " + msg, file=sys.stderr)
    raise SystemExit(1)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd, log_path=None, cwd=None, expect_fail=False):
    proc = subprocess.run(cmd, cwd=cwd, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if log_path:
        with open(log_path, "a", encoding="utf-8") as f:
            f.write("$ " + " ".join(cmd) + "\n" + (proc.stdout or "") + "\n")
    if not expect_fail and proc.returncode != 0:
        fail("%s failed (exit %d):\n%s" % (cmd[0], proc.returncode, (proc.stdout or "")[-4000:]))
    if expect_fail and proc.returncode == 0:
        fail("command unexpectedly succeeded: " + " ".join(cmd))
    return proc


def compile_helper(repo, generated_java, out_classes, javac):
    host = os.path.join(repo, "experimental", "host", "java")
    tracked_abh = os.path.abspath(os.path.join(
        host, "dev", "idroid", "panel", "ApprovedBuildHashes.java"))
    sources = []
    for dirpath, _, files in os.walk(host):
        for name in files:
            if not name.endswith(".java"):
                continue
            p = os.path.abspath(os.path.join(dirpath, name))
            if p == tracked_abh:
                continue
            sources.append(p)
    sources.append(os.path.join(repo, "app", "src", "dev", "idroid", "panel", "BluetoothBuildProfileRules.java"))
    sources.append(os.path.join(repo, "experimental", "tests", "R117Camera04GateTests.java"))
    sources.append(os.path.abspath(generated_java))
    os.makedirs(out_classes, exist_ok=True)
    run([javac, "--release", "8", "-Xlint:-options", "-d", out_classes] + sorted(sources))
    return out_classes


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", required=True)
    ap.add_argument("--kernel", required=True)
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--apk", required=True)
    ap.add_argument("--old-apk", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--work-root", default=None)
    args = ap.parse_args()

    repo = os.path.abspath(args.repo)
    kernel = os.path.abspath(args.kernel)
    manifest = os.path.abspath(args.manifest)
    apk = os.path.abspath(args.apk)
    old_apk = os.path.abspath(args.old_apk)
    out = os.path.abspath(args.out_dir)
    os.makedirs(out, exist_ok=True)
    work = os.path.abspath(args.work_root) if args.work_root else tempfile.mkdtemp(prefix="r117-camera-04-gate-tests-")
    os.makedirs(work, exist_ok=True)
    log = os.path.join(out, "R117-CAMERA-04-gate-tests.log")
    open(log, "w").close()
    results = []

    def report(name, ok, detail=""):
        line = "TEST %s %s %s" % (name, "PASS" if ok else "FAIL", detail)
        print(line)
        with open(log, "a", encoding="utf-8") as f:
            f.write(line + "\n")
        results.append((name, ok))

    javac = shutil.which("javac") or "javac"
    java = shutil.which("java") or "java"
    real_sha = sha256_file(kernel)
    print("INFO new kernel sha256=" + real_sha)

    # Extract historical R0200 kernel from its original APK (read-only).
    old_kernel = os.path.join(work, "old-r0200-libikernel.so")
    with zipfile.ZipFile(old_apk, "r") as zf:
        old_bytes = zf.read("lib/arm64-v8a/libikernel.so")
        old_dex = zf.read("classes.dex")
    open(old_kernel, "wb").write(old_bytes)
    old_sha = hashlib.sha256(old_bytes).hexdigest()
    print("INFO old R0200 kernel sha256=" + old_sha)
    report("GateF_R0200KernelHashUnchanged", old_sha == OLD_BASELINE_KERNEL_SHA256, old_sha)
    report("GateF_R0200WhitelistPreservedInDex", old_sha.encode("ascii") in old_dex,
           "classes.dex contains " + old_sha[:16] + "...")

    # Prepare mismatch fixture (same ELF header, changed payload).
    mismatch_kernel = os.path.join(work, "mismatch-libikernel.so")
    with open(kernel, "rb") as src, open(mismatch_kernel, "wb") as dst:
        dst.write(src.read() + b"\x00")
    missing_kernel = os.path.join(work, "missing-libikernel.so")
    if os.path.exists(missing_kernel):
        os.unlink(missing_kernel)

    # Generate whitelist from the actual rebuilt kernel and compile production gate classes.
    gen_main = os.path.join(work, "main", "ApprovedBuildHashes.java")
    run([sys.executable, os.path.join(repo, "scripts", "generate-approved-build-hashes.py"),
         "--repo", repo, "--kernel", kernel, "--manifest", manifest, "--output", gen_main],
        log_path=log)
    classes_main = compile_helper(repo, gen_main, os.path.join(work, "classes-main"), javac)
    gate_out = run([java, "-cp", classes_main, "dev.idroid.panel.R117Camera04GateTests",
                    kernel, mismatch_kernel, missing_kernel, old_kernel, old_sha,
                    os.path.join(work, "gate-main")], log_path=log)

    # Test D: build input changes -> whitelist regenerated automatically.
    d_dir = os.path.join(work, "test-d")
    os.makedirs(d_dir, exist_ok=True)
    variant_kernel = os.path.join(d_dir, "variant-libikernel.so")
    with open(kernel, "rb") as src, open(variant_kernel, "wb") as dst:
        dst.write(src.read() + b"\x01")
    variant_sha = sha256_file(variant_kernel)
    man = json.load(open(manifest, "r", encoding="utf-8"))
    man["kernel_sha256"] = variant_sha
    man["installed_kernel_sha256"] = variant_sha
    man["kernel_size"] = os.path.getsize(variant_kernel)
    variant_manifest = os.path.join(d_dir, "variant-manifest.json")
    json.dump(man, open(variant_manifest, "w", encoding="utf-8"), indent=2, sort_keys=True)
    gen_d = os.path.join(d_dir, "ApprovedBuildHashes.java")
    run([sys.executable, os.path.join(repo, "scripts", "generate-approved-build-hashes.py"),
         "--repo", repo, "--kernel", variant_kernel, "--manifest", variant_manifest,
         "--output", gen_d], log_path=log)
    gen_d_text = open(gen_d, "r", encoding="utf-8").read()
    report("GateD_RegeneratedWhitelistChanged",
           variant_sha in gen_d_text and (real_sha not in gen_d_text) and variant_sha != real_sha,
           "new=" + variant_sha[:16] + "... old=" + real_sha[:16] + "...")
    classes_d = compile_helper(repo, gen_d, os.path.join(d_dir, "classes"), javac)
    # In variant build: GateA must accept variant, GateB must reject previous real kernel.
    run([java, "-cp", classes_d, "dev.idroid.panel.R117Camera04GateTests",
         variant_kernel, kernel, missing_kernel, old_kernel, old_sha, os.path.join(d_dir, "gate")],
        log_path=log)
    report("GateD_RegeneratedWhitelistAcceptsNewRejectsOld", True, "variant gate checks passed")

    # Test E: stale generated source / classes.dex must never be reused.
    stale = os.path.join(work, "test-e-stale")
    os.makedirs(os.path.join(stale, "generated", "dev", "idroid", "panel"), exist_ok=True)
    os.makedirs(os.path.join(stale, "dex"), exist_ok=True)
    stale_java = os.path.join(stale, "generated", "dev", "idroid", "panel", "ApprovedBuildHashes.java")
    open(stale_java, "w", encoding="utf-8").write('static final String PRODUCTION_KERNEL_SHA256 = "%s";' % old_sha)
    open(os.path.join(stale, "dex", "classes.dex"), "wb").write(b"stale-dex-" + old_sha.encode("ascii"))
    stale_proc = run([sys.executable, os.path.join(repo, "scripts", "build-camera-apk.py"),
                      "--repo", repo, "--work", stale, "--kernel", kernel,
                      "--kernel-manifest", manifest, "--prepare-only"],
                     log_path=log, expect_fail=True)
    stale_msg = (stale_proc.stdout or "")
    report("GateE_StaleCacheRefused", "non-empty work directory" in stale_msg,
           "builder refused pre-populated stale work dir")
    fresh = os.path.join(work, "test-e-fresh")
    run([sys.executable, os.path.join(repo, "scripts", "build-camera-apk.py"),
         "--repo", repo, "--work", fresh, "--kernel", kernel,
         "--kernel-manifest", manifest, "--prepare-only"], log_path=log)
    fresh_java = open(os.path.join(fresh, "generated", "dev", "idroid", "panel", "ApprovedBuildHashes.java"),
                      "r", encoding="utf-8").read()
    fresh_dex = open(os.path.join(fresh, "dex", "classes.dex"), "rb").read()
    report("GateE_FreshBuildUsesCurrentWhitelistOnly",
           real_sha in fresh_java and old_sha not in fresh_java
           and real_sha.encode("ascii") in fresh_dex and old_sha.encode("ascii") not in fresh_dex,
           "generated/classes.dex contain current hash, not stale R0200 hash")

    # Test F: final APK payload and compiled whitelist.
    verifier = os.path.join(repo, "scripts", "verify-camera-apk-whitelist.py")
    run([sys.executable, verifier, "--apk", apk, "--expected-kernel-sha256", real_sha,
         "--forbidden-sha256", old_sha], log_path=log)
    report("GateF_FinalApkKernelMatchesCompiledWhitelist", True, "verify-camera-apk-whitelist passed")
    neg = run([sys.executable, verifier, "--apk", apk, "--expected-kernel-sha256", old_sha],
              log_path=log, expect_fail=True)
    report("GateF_FinalApkRejectsWrongExpectedKernel", True,
           "wrong expected hash rejected: " + (neg.stdout or "").strip().splitlines()[-1][:160])

    all_ok = all(ok for _, ok in results) and gate_out.returncode == 0
    print("R117-CAMERA-04-GATE-TESTS: " + ("ALL PASS" if all_ok else "FAILED"))
    if not all_ok:
        raise SystemExit(1)


if __name__ == "__main__":
    main()