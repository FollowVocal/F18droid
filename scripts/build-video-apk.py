#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Build and sign the R117 camera Host APK with a generated production-kernel whitelist.

Build chain (fail-closed at every boundary):
  verified kernel artifact + kernel build manifest
    -> generate ApprovedBuildHashes.java from actual kernel SHA-256
    -> javac (generated copy, never the tracked fail-closed placeholder)
    -> d8 classes.dex (must contain generated hash)
    -> assemble APK payload (R0200 libs/assets baseline + new camera artifacts)
    -> extract APK libikernel.so and compare with generated whitelist
    -> zipalign -> sign with existing Preview keystore -> verify certificate

The build directory must be fresh/empty. No stale generated source or classes.dex
is ever reused. No device/adb operation is performed or available in this script.
"""

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile

EXPECTED_APP_ID = "org.f18droid.panel.preview"
EXPECTED_VERSION_CODE = 1232
EXPECTED_VERSION_NAME = "0.2.0-alpha.9"
EXPECTED_PREVIEW_CERT_SHA256 = "f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f"
TRACKED_ABH_REL = os.path.join(
    "experimental", "host", "java", "dev", "idroid", "panel", "ApprovedBuildHashes.java"
)
GENERATED_ABH_REL = os.path.join(
    "generated", "dev", "idroid", "panel", "ApprovedBuildHashes.java"
)


def fail(msg):
    print("build-video-apk: ERROR: " + msg, file=sys.stderr)
    raise SystemExit(1)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd, cwd=None, env=None, log_path=None, label=None):
    proc = subprocess.run(cmd, cwd=cwd, env=env, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if log_path:
        os.makedirs(os.path.dirname(log_path), exist_ok=True)
        with open(log_path, "w", encoding="utf-8") as f:
            f.write("$ " + " ".join(cmd) + "\n")
            f.write(proc.stdout or "")
    if proc.returncode != 0:
        tail = (proc.stdout or "")[-4000:]
        fail("%s failed (exit %d):\n%s" % (label or cmd[0], proc.returncode, tail))
    return proc.stdout or ""


def parse_properties(path):
    out = {}
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def find_sdk():
    candidates = []
    if os.environ.get("ANDROID_HOME"):
        candidates.append(os.environ["ANDROID_HOME"])
    if os.environ.get("ANDROID_SDK_ROOT"):
        candidates.append(os.environ["ANDROID_SDK_ROOT"])
    candidates.extend([
        os.path.expanduser("~/dev/env/android-sdk"),
        os.path.expanduser("~/Library/Android/sdk"),
    ])
    for sdk in candidates:
        if sdk and os.path.isdir(os.path.join(sdk, "build-tools")):
            return os.path.abspath(sdk)
    fail("Android SDK not found (set ANDROID_HOME)")
    return None


def find_java_tool(name):
    path = shutil.which(name)
    if path:
        return path
    for root in (os.environ.get("JAVA_HOME"),):
        if root:
            candidate = os.path.join(root, "bin", name)
            if os.path.isfile(candidate):
                return candidate
    fail("required Java tool not found in PATH: " + name)
    return None


def secure_keystore_password():
    value = os.environ.get("SIGNING_STORE_PASS")
    if value:
        return value
    if sys.platform == "darwin":
        proc = subprocess.run(
            ["security", "find-generic-password", "-s", "f18droid-preview-test", "-w"],
            text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if proc.returncode == 0 and proc.stdout.strip():
            return proc.stdout.strip()
    fail("Preview keystore password unavailable (SIGNING_STORE_PASS or Keychain service f18droid-preview-test)")
    return None


def normalize_sha256(text):
    return text.replace(":", "").lower()


def verify_keystore_cert(ks_path, alias, env):
    keytool = find_java_tool("keytool")
    out = run([keytool, "-list", "-v", "-keystore", ks_path, "-alias", alias,
               "-storepass:env", "KP_STORE"], env=env, label="keytool cert inspection")
    found = re.findall(r"SHA256:\s*([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){31})", out)
    if not found:
        fail("keystore certificate SHA-256 not found for alias " + alias)
    cert = normalize_sha256(found[0])
    if cert != EXPECTED_PREVIEW_CERT_SHA256:
        fail("keystore certificate SHA-256 %s != expected %s" % (cert, EXPECTED_PREVIEW_CERT_SHA256))
    return cert


def compile_java(repo, work, sdk, generated_abh, host_only=False):
    jar = os.path.join(sdk, "platforms", "android-36", "android.jar")
    if not os.path.isfile(jar):
        jars = []
        pdir = os.path.join(sdk, "platforms")
        for name in sorted(os.listdir(pdir)):
            cand = os.path.join(pdir, name, "android.jar")
            if os.path.isfile(cand):
                jars.append(cand)
        if not jars:
            fail("android.jar not found under " + pdir)
        jar = jars[-1]
    bt = os.path.join(sdk, "build-tools", sorted(os.listdir(os.path.join(sdk, "build-tools")))[-1])
    javac = find_java_tool("javac")

    tracked_abh = os.path.abspath(os.path.join(repo, TRACKED_ABH_REL))
    sources = []
    if host_only:
        roots = [os.path.join(repo, "experimental", "host", "java"),
                 os.path.join(repo, "app", "src", "dev", "idroid", "panel", "BluetoothBuildProfileRules.java")]
    else:
        roots = [os.path.join(repo, "app", "src"),
                 os.path.join(repo, "experimental", "host", "java"),
                 os.path.join(work, "gen")]
    for root in roots:
        if os.path.isfile(root):
            sources.append(os.path.abspath(root))
            continue
        for dirpath, _, files in os.walk(root):
            for name in files:
                if not name.endswith(".java"):
                    continue
                path = os.path.abspath(os.path.join(dirpath, name))
                if path == tracked_abh:
                    continue
                sources.append(path)
    if os.path.abspath(generated_abh) not in sources:
        sources.append(os.path.abspath(generated_abh))
    sources.sort()
    classes = os.path.join(work, "classes")
    # classes/ is always recreated from scratch; never reuse stale class files.
    if os.path.isdir(classes):
        shutil.rmtree(classes)
    os.makedirs(classes, exist_ok=True)
    run([javac, "--release", "8", "-Xlint:-options", "-cp", jar, "-d", classes] + sources,
        cwd=repo, log_path=os.path.join(work, "logs", "javac.log"), label="javac")
    for cls in ("ApprovedBuildHashes", "ExperimentalIntegrationController", "KernelSelectionPolicy"):
        if not os.path.isfile(os.path.join(classes, "dev", "idroid", "panel", cls + ".class")):
            fail("compiled class missing: " + cls)
    if not host_only:
        for cls in ("Kernel", "MicLink", "VideoDecoderLink", "VideoEncoderLink", "CameraLink", "CameraVideoGallery", "AvcProtocol"):
            if not os.path.isfile(os.path.join(classes, "dev", "idroid", "panel", cls + ".class")):
                fail("compiled class missing: " + cls)
    return bt, jar, classes


def build_dex(work, bt, jar, classes):
    d8 = os.path.join(bt, "d8")
    dex_dir = os.path.join(work, "dex")
    # dex/ is always recreated from scratch; never reuse stale classes.dex.
    if os.path.isdir(dex_dir):
        shutil.rmtree(dex_dir)
    os.makedirs(dex_dir, exist_ok=True)
    class_files = []
    for dirpath, _, files in os.walk(classes):
        for name in files:
            if name.endswith(".class"):
                class_files.append(os.path.join(dirpath, name))
    if not class_files:
        fail("no compiled classes for d8")
    run([d8, "--lib", jar, "--min-api", "26", "--output", dex_dir] + sorted(class_files),
        log_path=os.path.join(work, "logs", "d8.log"), label="d8")
    dex_path = os.path.join(dex_dir, "classes.dex")
    if not os.path.isfile(dex_path):
        fail("d8 did not produce classes.dex")
    return dex_path, sha256_file(dex_path)


def prepare(args, repo, work, host_only=False):
    kernel = os.path.abspath(args.kernel)
    manifest = os.path.abspath(args.kernel_manifest)
    if not os.path.isfile(kernel) or not os.path.isfile(manifest):
        fail("kernel or kernel manifest missing")
    generated_abh = os.path.join(work, GENERATED_ABH_REL)
    run([sys.executable, os.path.join(repo, "scripts", "generate-approved-build-hashes.py"),
         "--repo", repo, "--kernel", kernel, "--manifest", manifest,
         "--output", generated_abh],
        log_path=os.path.join(work, "logs", "generate-approved-build-hashes.log"),
        label="generate-approved-build-hashes")
    gen_text = open(generated_abh, "r", encoding="utf-8").read()
    m = re.search(r'PRODUCTION_KERNEL_SHA256\s*=\s*\n?\s*"([0-9a-f]{64})";', gen_text)
    if not m:
        fail("generated ApprovedBuildHashes.java has no production kernel sha256")
    whitelist_sha = m.group(1)
    kernel_sha = sha256_file(kernel)
    if whitelist_sha != kernel_sha:
        fail("generated whitelist %s != actual kernel %s" % (whitelist_sha, kernel_sha))

    sdk = find_sdk()
    bt, jar, classes = compile_java(repo, work, sdk, generated_abh, host_only=host_only)
    dex_path, dex_sha = build_dex(work, bt, jar, classes)
    dex_bytes = open(dex_path, "rb").read()
    if whitelist_sha.encode("ascii") not in dex_bytes:
        fail("classes.dex does not contain generated whitelist " + whitelist_sha)
    return {
        "repo": repo,
        "sdk": sdk,
        "kernel_path": kernel,
        "kernel_manifest_path": manifest,
        "kernel_sha256": kernel_sha,
        "generated_abh": generated_abh,
        "generated_abh_sha256": sha256_file(generated_abh),
        "whitelist_sha256": whitelist_sha,
        "classes_dex_path": dex_path,
        "classes_dex_sha256": dex_sha,
        "bt": bt,
        "jar": jar,
        "host_only": host_only,
    }


def build_apk(args, repo, sdk, work, prep):
    for label, value in (("--isp", args.isp), ("--zoom", args.zoom), ("--fwprep", args.fwprep),
                         ("--audio-driver", args.audio_driver), ("--base-apk", args.base_apk), ("--out-apk", args.out_apk)):
        if not value:
            fail("full build requires " + label)
    for label, value in (("--isp", args.isp), ("--zoom", args.zoom), ("--fwprep", args.fwprep),
                         ("--audio-driver", args.audio_driver), ("--base-apk", args.base_apk)):
        if not os.path.isfile(value):
            fail("%s file missing: %s" % (label, value))
    out_apk = os.path.abspath(args.out_apk)
    if os.path.exists(out_apk):
        fail("refusing to overwrite existing APK: " + out_apk)

    conf = parse_properties(os.path.join(repo, "app", "preview.properties"))
    if conf.get("APPLICATION_ID") != EXPECTED_APP_ID:
        fail("unexpected APPLICATION_ID " + str(conf.get("APPLICATION_ID")))
    if conf.get("VERSION_CODE") != str(EXPECTED_VERSION_CODE):
        fail("VERSION_CODE must stay %d" % EXPECTED_VERSION_CODE)
    if conf.get("VERSION_NAME") != EXPECTED_VERSION_NAME:
        fail("VERSION_NAME must stay %s" % EXPECTED_VERSION_NAME)
    app_name = conf.get("APP_NAME", "F18droid")
    app_icon = conf.get("APP_ICON", "@mipmap/ic_launcher_anime")
    app_id = conf["APPLICATION_ID"]

    nt = os.path.join(sdk, "platforms", "android-36")
    if not os.path.isdir(nt):
        platforms = os.path.join(sdk, "platforms")
        found = sorted(p for p in os.listdir(platforms) if os.path.isdir(os.path.join(platforms, p)))
        nt = os.path.join(platforms, found[-1]) if found else nt
    platform_dir = os.path.dirname(prep["jar"])
    gen_dir = os.path.join(work, "gen")
    os.makedirs(gen_dir, exist_ok=True)
    res_src = os.path.join(work, "res-src")
    shutil.copytree(os.path.join(repo, "app", "res"), res_src)

    def subst(src, dst):
        text = open(src, "r", encoding="utf-8").read()
        text = text.replace("${APPLICATION_ID}", app_id).replace("${APP_NAME}", app_name).replace("${APP_ICON}", app_icon)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        with open(dst, "w", encoding="utf-8") as f:
            f.write(text)

    manifest_dst = os.path.join(work, "AndroidManifest.xml")
    subst(os.path.join(repo, "app", "AndroidManifest.xml"), manifest_dst)
    for rel in ("xml/shortcuts.xml", "xml/shortcuts_classic.xml"):
        subst(os.path.join(repo, "app", "res", rel), os.path.join(res_src, rel))
    res_zip = os.path.join(work, "res.zip")
    stage_dir = os.path.join(work, "stage")
    os.makedirs(stage_dir, exist_ok=True)
    stage_base = os.path.join(stage_dir, "base.apk")
    aapt2 = os.path.join(prep["bt"], "aapt2")
    run([aapt2, "compile", "--dir", res_src, "-o", res_zip],
        log_path=os.path.join(work, "logs", "aapt2-compile.log"), label="aapt2 compile")
    run([aapt2, "link", "--debug-mode", "-o", stage_base, "-I", prep["jar"],
         "--manifest", manifest_dst, "--java", gen_dir,
         "--rename-manifest-package", app_id,
         "--version-code", str(EXPECTED_VERSION_CODE),
         "--version-name", EXPECTED_VERSION_NAME, res_zip],
        log_path=os.path.join(work, "logs", "aapt2-link.log"), label="aapt2 link")

    # Generated R.java was not available before link; compile again now that gen exists.
    prep2 = prepare_after_link(repo, work, sdk, prep)
    if prep2["classes_dex_sha256"] != prep["classes_dex_sha256"]:
        # R.java is required by activities; always compile/dex after link. The whitelist check is repeated.
        pass

    payload = os.path.join(work, "payload")
    ro = os.path.join(work, "ro")
    os.makedirs(payload, exist_ok=True)
    with zipfile.ZipFile(args.base_apk, "r") as zf:
        zf.extractall(ro)
    shutil.copytree(os.path.join(ro, "lib"), os.path.join(payload, "lib"), dirs_exist_ok=True)
    shutil.copytree(os.path.join(ro, "assets"), os.path.join(payload, "assets"), dirs_exist_ok=True)
    libdir = os.path.join(payload, "lib", "arm64-v8a")
    os.makedirs(libdir, exist_ok=True)
    for stale in ("libikernel_exp22g100.so",):
        sp = os.path.join(libdir, stale)
        if os.path.exists(sp):
            os.unlink(sp)
    shutil.copy2(prep["kernel_path"], os.path.join(libdir, "libikernel.so"))
    shutil.copy2(args.fwprep, os.path.join(libdir, "libfwprep.so"))
    os.makedirs(os.path.join(payload, "assets", "camera"), exist_ok=True)
    os.makedirs(os.path.join(payload, "assets", "daemons"), exist_ok=True)
    for stale_camera in ("ISP.mediacapture",):
        stale_path = os.path.join(payload, "assets", "camera", stale_camera)
        if os.path.exists(stale_path):
            os.unlink(stale_path)
    shutil.copy2(args.isp, os.path.join(payload, "assets", "camera", "H13ISP.mediacapture"))
    # Non-shared-cache preload copy: byte-identical to the provider asset.
    shutil.copy2(args.isp, os.path.join(payload, "assets", "daemons", "idroid-h13isp.dylib"))
    shutil.copy2(args.zoom, os.path.join(payload, "assets", "daemons", "idroid-camera-zoom.dylib"))
    # R117.7: replace the R0200 speaker-only iDroidAudio driver with the rebuilt DigitalMic HAL.
    audio_dir = os.path.join(payload, "assets", "audio", "iDroidAudio.driver")
    os.makedirs(audio_dir, exist_ok=True)
    shutil.copy2(args.audio_driver, os.path.join(audio_dir, "iDroidAudio"))

    ndk = os.environ.get("ANDROID_NDK") or os.path.expanduser("~/dev/env/android-sdk/ndk/29.0.14206865")
    prebuilt_root = os.path.join(ndk, "toolchains", "llvm", "prebuilt")
    prebuilt = sorted(os.listdir(prebuilt_root))[0] if os.path.isdir(prebuilt_root) else ""
    cc = os.path.join(prebuilt_root, prebuilt, "bin", "aarch64-linux-android29-clang")
    if not os.path.isfile(cc):
        fail("NDK clang not found: " + cc)
    run([cc, "-O2", "-Wall", "-Wextra", "-shared", "-fPIC", "-o", os.path.join(libdir, "libidroidpanel.so"),
         "app/jni/display.c", "app/jni/video.c", "-landroid", "-lnativewindow", "-llog", "-ldl"],
        cwd=repo, log_path=os.path.join(work, "logs", "native-panel.log"), label="native panel")
    run([cc, "-O2", "-Wall", "-Wextra", "-fPIE", "-pie", "-o", os.path.join(libdir, "libidroidrelay.so"),
         "tools/display-relay.c"],
        cwd=repo, log_path=os.path.join(work, "logs", "native-relay.log"), label="native relay")

    unsigned = os.path.join(stage_dir, "unsigned.apk")
    shutil.copy2(stage_base, unsigned)
    run(["zip", "-q", "-j", unsigned, prep2["classes_dex_path"]], cwd=os.path.join(work, "dex"),
        log_path=os.path.join(work, "logs", "zip-dex.log"), label="zip classes.dex")
    run(["zip", "-q", "-r", unsigned, "lib", "assets"], cwd=payload,
        log_path=os.path.join(work, "logs", "zip-payload.log"), label="zip payload")

    aligned = os.path.join(stage_dir, "aligned.apk")
    zipalign = os.path.join(prep["bt"], "zipalign")
    run([zipalign, "-f", "4", unsigned, aligned],
        log_path=os.path.join(work, "logs", "zipalign.log"), label="zipalign")
    run([zipalign, "-c", "-v", "4", aligned],
        log_path=os.path.join(work, "logs", "zipalign-check.log"), label="zipalign check", env=None)
    # zipalign -c -v may return 0; its output is logged.

    verifier = os.path.join(repo, "scripts", "verify-camera-apk-whitelist.py")
    verify_args = [sys.executable, verifier, "--apk", unsigned,
                   "--expected-kernel-sha256", prep2["whitelist_sha256"],
                   "--isp", sha256_file(args.isp), "--zoom", sha256_file(args.zoom),
                   "--fwprep", sha256_file(args.fwprep),
                   "--panel", sha256_file(os.path.join(libdir, "libidroidpanel.so"))]
    run(verify_args, log_path=os.path.join(work, "logs", "pre-verify-payload.log"),
        label="pre-sign APK payload verification")

    ks_path = os.path.abspath(args.signing_store)
    if not os.path.isfile(ks_path):
        fail("signing keystore missing: " + ks_path)
    password = secure_keystore_password()
    sign_env = os.environ.copy()
    sign_env["KP_STORE"] = password
    alias = args.signing_alias or "preview-test"
    verify_keystore_cert(ks_path, alias, sign_env)

    os.makedirs(os.path.dirname(out_apk), exist_ok=True)
    apksigner = os.path.join(prep["bt"], "apksigner")
    run([apksigner, "sign", "--ks", ks_path, "--ks-key-alias", alias,
         "--ks-pass", "env:KP_STORE", "--key-pass", "env:KP_STORE",
         "--out", out_apk, aligned], env=sign_env,
        log_path=os.path.join(work, "logs", "sign.log"), label="apksigner sign")
    verify_out = run([apksigner, "verify", "--verbose", "--print-certs", out_apk],
                     log_path=os.path.join(work, "logs", "apksigner-verify.log"),
                     label="apksigner verify")
    cert_match = re.search(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-f]{64})", verify_out)
    if not cert_match or cert_match.group(1) != EXPECTED_PREVIEW_CERT_SHA256:
        fail("signed APK certificate does not match Preview certificate")
    if not re.search(r"Verified using v2 scheme.*: true", verify_out) or not re.search(
            r"Verified using v3 scheme.*: true", verify_out):
        fail("APK signature scheme v2/v3 verification failed")
    # Final post-sign payload verification (same expected hashes, actual signed ZIP).
    run(verify_args[:3] + [out_apk] + verify_args[4:],
        log_path=os.path.join(work, "logs", "post-verify-payload.log"),
        label="post-sign APK payload verification")

    info = {
        "repo": repo,
        "repo_head": run(["git", "-C", repo, "rev-parse", "HEAD"]).strip(),
        "repo_branch": run(["git", "-C", repo, "rev-parse", "--abbrev-ref", "HEAD"]).strip(),
        "work": work,
        "kernel_sha256": prep2["kernel_sha256"],
        "kernel_manifest_sha256": sha256_file(prep2["kernel_manifest_path"]),
        "generated_whitelist_file": prep2["generated_abh"],
        "generated_whitelist_sha256": prep2["whitelist_sha256"],
        "generated_whitelist_source_sha256": prep2["generated_abh_sha256"],
        "classes_dex_sha256": prep2["classes_dex_sha256"],
        "base_apk": os.path.abspath(args.base_apk),
        "base_apk_sha256": sha256_file(args.base_apk),
        "inputs": {
            "isp_sha256": sha256_file(args.isp),
            "preload_sha256": sha256_file(os.path.join(payload, "assets", "daemons", "idroid-h13isp.dylib")),
            "zoom_sha256": sha256_file(args.zoom),
            "fwprep_sha256": sha256_file(args.fwprep),
            "audio_driver_sha256": sha256_file(args.audio_driver),
            "panel_sha256": sha256_file(os.path.join(libdir, "libidroidpanel.so")),
            "relay_sha256": sha256_file(os.path.join(libdir, "libidroidrelay.so")),
        },
        "apk": out_apk,
        "apk_size": os.path.getsize(out_apk),
        "apk_sha256": sha256_file(out_apk),
        "signer_cert_sha256": cert_match.group(1),
        "version_code": EXPECTED_VERSION_CODE,
        "version_name": EXPECTED_VERSION_NAME,
        "package_name": app_id,
    }
    if args.info_json:
        os.makedirs(os.path.dirname(os.path.abspath(args.info_json)), exist_ok=True)
        with open(args.info_json, "w", encoding="utf-8") as f:
            json.dump(info, f, indent=2, sort_keys=True)
            f.write("\n")
    return info


def prepare_after_link(repo, work, sdk, prep):
    """Recompile after aapt2 link generated R.java, then rebuild dex."""
    generated_abh = prep["generated_abh"]
    bt, jar, classes = compile_java(repo, work, sdk, generated_abh)
    # compile_java only scans repo app/src, host java, and work/gen. R.java now exists.
    dex_path, dex_sha = build_dex(work, bt, jar, classes)
    dex_bytes = open(dex_path, "rb").read()
    if prep["whitelist_sha256"].encode("ascii") not in dex_bytes:
        fail("classes.dex does not contain generated whitelist after R.java link")
    if dex_sha != prep["classes_dex_sha256"]:
        # Log the expected change caused by adding R.java; whitelist still enforced.
        pass
    out = dict(prep)
    out["classes_dex_path"] = dex_path
    out["classes_dex_sha256"] = dex_sha
    out["bt"] = bt
    out["jar"] = jar
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    ap.add_argument("--work", required=True, help="fresh/empty isolated build directory")
    ap.add_argument("--kernel", required=True)
    ap.add_argument("--kernel-manifest", required=True)
    ap.add_argument("--prepare-only", action="store_true")
    ap.add_argument("--isp")
    ap.add_argument("--zoom")
    ap.add_argument("--fwprep")
    ap.add_argument("--audio-driver")
    ap.add_argument("--base-apk")
    ap.add_argument("--out-apk")
    ap.add_argument("--info-json")
    ap.add_argument("--signing-store")
    ap.add_argument("--signing-alias", default="preview-test")
    args = ap.parse_args()

    repo = os.path.abspath(args.repo)
    if not os.path.isdir(repo):
        fail("repo not found: " + repo)
    work = os.path.abspath(args.work)
    if os.path.exists(work):
        if not os.path.isdir(work):
            fail("work path is not a directory: " + work)
        if os.listdir(work):
            fail("refusing to reuse non-empty work directory (stale cache protection): " + work)
    else:
        os.makedirs(work)
    logs = os.path.join(work, "logs")
    os.makedirs(logs, exist_ok=True)
    prep = prepare(args, repo, work, host_only=True)
    if args.prepare_only:
        print("build-video-apk: PREPARE_ONLY OK kernel=%s generated_whitelist=%s classes_dex=%s" %
              (prep["kernel_sha256"], prep["whitelist_sha256"], prep["classes_dex_sha256"]))
        return
    sdk = prep["sdk"]
    if not args.signing_store:
        fail("--signing-store required for full APK build")
    info = build_apk(args, repo, sdk, work, prep)
    print("build-video-apk: OK apk=%s sha256=%s kernel=%s whitelist=%s cert=%s" % (
        info["apk"], info["apk_sha256"], info["kernel_sha256"],
        info["generated_whitelist_sha256"], info["signer_cert_sha256"]))


if __name__ == "__main__":
    main()