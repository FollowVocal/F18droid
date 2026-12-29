#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Unified Preview APK build for F18droid R118.2.

This replaces the historical R118.1.1 assembler that started from an old experiment APK,
hard-coded personal paths, and pinned several native libraries to old bytes.  The build now:

  * reuses the repository's official scripts/build-apk.sh for Java, Manifest, resources,
    libikernel, libidroidpanel, libidroidrelay and libfwprep (all built from this source);
  * rebuilds the GPU host, runtime and shader helper from the vendored sources;
  * builds the Vulkan shim, libadrenotools hooks and Mesa Turnip from the pinned sources in
    work/src when present (otherwise reuses an existing build/gpu/driver with a recorded hash);
  * stages only unchanged third-party/guest components from a verified component cache whose
    size and SHA-256 are checked against manifests/r118.2-prebuilt-components.json;
  * signs with the Preview keystore supplied by environment/CLI and verifies package identity,
    version, certificate, alignment, resources/shortcuts, DEX markers and bundled Turnip;
  * writes a component provenance + SHA-256 audit JSON for the resulting APK.

No personal absolute path or historical experiment directory is referenced here.
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import shutil
import subprocess
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
PKG = "org.f18droid.panel.preview"
EXPECTED_CERT_SHA256 = "f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f"
DEFAULT_MANIFEST = REPO / "manifests" / "r118.2-prebuilt-components.json"


def log(msg: str) -> None:
    print(f"[build-preview] {msg}", flush=True)


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd: list, *, env: dict | None = None, cwd: Path = REPO, log_path: Path | None = None) -> str:
    if log_path:
        log_path.parent.mkdir(parents=True, exist_ok=True)
    p = subprocess.run([str(c) for c in cmd], cwd=str(cwd), env=env, text=True,
                       stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if log_path:
        log_path.write_text("$ " + " ".join(str(c) for c in cmd) + "\n" + (p.stdout or ""), encoding="utf-8")
    if p.returncode != 0:
        tail = "\n".join((p.stdout or "").splitlines()[-40:])
        raise SystemExit(f"command failed (rc={p.returncode}): {' '.join(str(c) for c in cmd)}\n{tail}")
    return p.stdout or ""


def discover_sdk(args) -> Path:
    candidates = []
    if args.sdk:
        candidates.append(args.sdk)
    for env_name in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        if os.environ.get(env_name):
            candidates.append(os.environ[env_name])
    candidates += [Path.home() / "Library/Android/sdk", Path.home() / "Android/Sdk"]
    for c in candidates:
        p = Path(c).expanduser()
        if (p / "build-tools").is_dir() and (p / "platforms").is_dir():
            return p.resolve()
    raise SystemExit("Android SDK with build-tools/platforms not found; pass --sdk or set ANDROID_HOME")


def discover_ndk(args, sdk: Path) -> Path:
    candidates = []
    if args.ndk:
        candidates.append(args.ndk)
    for env_name in ("ANDROID_NDK_HOME", "ANDROID_NDK"):
        if os.environ.get(env_name):
            candidates.append(os.environ[env_name])
    if (sdk / "ndk").is_dir():
        versions = sorted((sdk / "ndk").iterdir(), key=lambda p: p.name)
        candidates += list(reversed(versions))
    for c in candidates:
        p = Path(c).expanduser()
        if (p / "build/cmake/android.toolchain.cmake").is_file():
            return p.resolve()
    raise SystemExit("Android NDK not found; pass --ndk or set ANDROID_NDK_HOME")


def discover_build_tools(sdk: Path) -> Path:
    def key(p: Path):
        return [int(x) if x.isdigit() else x for x in re.split(r"[._-]", p.name)]
    versions = sorted((sdk / "build-tools").iterdir(), key=key)
    for p in reversed(versions):
        if (p / "aapt2").is_file() and (p / "d8").is_file() and (p / "apksigner").is_file():
            return p
    raise SystemExit(f"no usable build-tools in {sdk}")


def resolve_keystore(args):
    ks = args.keystore or os.environ.get("F18_PREVIEW_KEYSTORE")
    if not ks:
        raise SystemExit("Preview keystore missing: pass --keystore or set F18_PREVIEW_KEYSTORE")
    ks = Path(ks).expanduser().resolve()
    if not ks.is_file():
        raise SystemExit(f"Preview keystore not found: {ks}")
    alias = args.ks_alias or os.environ.get("F18_PREVIEW_KS_ALIAS") or "preview-test"
    store_pass = os.environ.get("F18_PREVIEW_KS_PASS")
    key_pass = os.environ.get("F18_PREVIEW_KEY_PASS")
    if not store_pass:
        try:
            store_pass = subprocess.check_output(
                ["security", "find-generic-password", "-s", "f18droid-preview-test", "-w"],
                text=True, stderr=subprocess.DEVNULL).strip()
        except Exception:
            raise SystemExit("Preview keystore password missing: set F18_PREVIEW_KS_PASS")
    key_pass = key_pass or store_pass
    return ks, alias, store_pass, key_pass


def stage_prebuilt(components_dir: Path, manifest_path: Path, logs_dir: Path) -> list:
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest.get("schema") != "f18droid-prebuilt-components-v1":
        raise SystemExit(f"unsupported prebuilt manifest schema: {manifest.get('schema')}")
    staged = []
    for comp in manifest["components"]:
        stage_path = comp["stage_path"]
        src = components_dir / stage_path
        if not src.is_file():
            raise SystemExit(
                f"prebuilt component missing in cache: {src}\n"
                "prepare the cache with scripts/prepare-prebuilt-components.py --from-apk <verified-baseline.apk> "
                "--out <cache-dir> [--stage]")
        digest = sha256_file(src)
        if src.stat().st_size != comp["size"] or digest != comp["sha256"]:
            raise SystemExit(f"prebuilt component hash/size mismatch: {stage_path} got {digest} {src.stat().st_size}")
        dst = REPO / stage_path
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
        os.chmod(dst, int(comp["mode"], 8))
        staged.append({"id": comp["id"], "apk_path": comp["apk_path"], "stage_path": stage_path,
                       "sha256": digest, "size": comp["size"], "origin": comp["origin"],
                       "group": comp["group"], "note": comp.get("note", "")})
    (logs_dir / "prebuilt-staging.json").write_text(
        json.dumps({"manifest": str(manifest_path), "manifest_sha256": sha256_file(manifest_path),
                    "components": staged}, indent=2) + "\n", encoding="utf-8")
    log(f"verified and staged {len(staged)} prebuilt components from {components_dir}")
    return staged



def ensure_guest_camera(env: dict, logs_dir: Path) -> None:
    """Rebuild the guest camera provider, preload and zoom hook from current source."""
    log("building guest camera provider from current source")
    run(["sh", "scripts/build-camera.sh"], env=env, log_path=logs_dir / "build-camera.log")
    run(["sh", "scripts/build-photoimportd.sh"], env=env, log_path=logs_dir / "build-photoimportd.log")
    for rel in ("build/camera/H13ISP.mediacapture", "build/camera/idroid-h13isp.dylib",
                "build/camera/idroid-camera-zoom.dylib", "build/camera/idroid-status-bar.dylib",
                "build/camera/idroid-keyboard-layout.dylib"):
        if not (REPO / rel).is_file():
            raise SystemExit(f"build-camera.sh did not produce {rel}")


def has_ref(repo: Path, ref: str) -> bool:
    return subprocess.run(["git", "-C", str(repo), "rev-parse", "--verify", ref],
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0


def ensure_gpu_driver(args, env: dict, logs_dir: Path) -> dict:
    """Build shim + Turnip from pinned work/src when available; otherwise reuse build/gpu/driver."""
    src = Path(args.gpu_src).resolve()
    driver_dir = REPO / "build/gpu/driver"
    mesa = src / "mesa"
    adreno = src / "libadrenotools"
    can_build = (mesa / ".git").exists() and (adreno / ".git").exists()
    need_turnip = driver_dir / "libvulkan_freedreno.so"
    need_shim = driver_dir / "libidroid_vulkan.so"
    built = False
    if args.skip_gpu_build:
        log("--skip-gpu-build: reusing build/gpu/driver")
    elif can_build:
        log("building Vulkan shim, libadrenotools hooks and Turnip from pinned work/src")
        run(["sh", "scripts/build-gpu.sh", "driver"], env=env, log_path=logs_dir / "build-gpu-driver.log")
        built = True
    elif need_turnip.is_file() and need_shim.is_file():
        log("pinned GPU sources absent; reusing existing build/gpu/driver (hashes recorded in audit)")
    else:
        raise SystemExit(
            "Turnip/Vulkan driver not built and pinned sources absent.\n"
            f"  expected sources: {mesa} (pin fe24cbae…), {adreno} (pin 8fae8ce2…)\n"
            "  fetch them with scripts/gpu-sources.sh mesa (and clone libadrenotools at its pin), "
            "or pass --skip-gpu-build with a verified build/gpu/driver present")
    for required in (need_turnip, need_shim, driver_dir / "LICENSES.txt"):
        if not required.is_file() or required.stat().st_size == 0:
            raise SystemExit(f"required GPU driver artifact missing: {required}")
    info = {"built_from_source_this_run": built, "driver_dir": str(driver_dir.relative_to(REPO)), "files": {}}
    for f in sorted(driver_dir.glob("*.so")):
        info["files"][f.name] = {"sha256": sha256_file(f), "size": f.stat().st_size}
    info["licenses_sha256"] = sha256_file(driver_dir / "LICENSES.txt")
    if (mesa / "VERSION").is_file():
        info["mesa_version"] = (mesa / "VERSION").read_text(encoding="utf-8").strip()
        try:
            info["mesa_build_commit"] = subprocess.check_output(
                ["git", "-C", str(mesa), "rev-parse", "HEAD"], text=True).strip()
            if has_ref(mesa, "refs/idroid/base"):
                info["mesa_base_commit"] = subprocess.check_output(
                    ["git", "-C", str(mesa), "rev-parse", "refs/idroid/base"], text=True).strip()
            else:
                info["mesa_pinned_commit"] = "fe24cbaefe403aad62f8f4705612a68cbf68cc9a"
        except Exception as e:  # noqa: BLE001
            info["mesa_git_note"] = str(e)
    try:
        info["adrenotools_commit"] = subprocess.check_output(
            ["git", "-C", str(adreno), "rev-parse", "HEAD"], text=True).strip()
    except Exception:  # noqa: BLE001
        pass
    info["turnip_advertises_maintenance8"] = b"VK_KHR_maintenance8" in need_turnip.read_bytes()
    info["extension_policy"] = (
        "Turnip is built with -Dandroid-strict=false so Mesa reports its real implemented KHR extensions "
        "instead of Android SDK filtering them; no extension or feature is fabricated by Java/host code.")
    return info


def verify_apk(out: Path, *, bt: Path, code: int, vn: str, logs_dir: Path,
               expected_kernel_sha: str) -> dict:
    certs = run([bt / "apksigner", "verify", "--verbose", "--print-certs", out],
                log_path=logs_dir / "apksigner-verify.log")
    if EXPECTED_CERT_SHA256 not in certs:
        raise SystemExit("APK signer certificate SHA-256 does not match the Preview certificate")
    align = run([bt / "zipalign", "-c", "-P", "16", "4", out], log_path=logs_dir / "zipalign-check.log")
    badging = run([bt / "aapt", "dump", "badging", out], log_path=logs_dir / "aapt-badging.log")  # aapt dump badging
    first = badging.splitlines()[0] if badging.splitlines() else ""
    if f"package: name='{PKG}' versionCode='{code}'" not in badging or f"versionName='{vn}'" not in badging:
        raise SystemExit(f"badging mismatch: {first}")
    m = re.search(r"versionName='([^']*)'", badging)
    assert m and m.group(1) == vn, badging[:400]
    short_xml = run([bt / "aapt2", "dump", "xmltree", "--file", "res/xml/shortcuts.xml", out],
                    log_path=logs_dir / "shortcuts-xml.log")
    short_xml2 = run([bt / "aapt2", "dump", "xmltree", "--file", "res/xml/shortcuts_classic.xml", out],
                     log_path=logs_dir / "shortcuts-classic-xml.log")
    if f'targetPackage(0x01010021)="{PKG}"' not in short_xml or f'targetPackage(0x01010021)="{PKG}"' not in short_xml2:
        raise SystemExit("shortcuts.xml targetPackage is not the Preview package")

    with zipfile.ZipFile(out) as z:
        names = set(z.namelist())
        required = {
            "AndroidManifest.xml", "classes.dex", "resources.arsc",
            "lib/arm64-v8a/libikernel.so", "lib/arm64-v8a/libidroidpanel.so",
            "lib/arm64-v8a/libidroidrelay.so", "lib/arm64-v8a/libfwprep.so",
            "lib/arm64-v8a/libgpuhost.so", "lib/arm64-v8a/libreims_vgpu.so",
            "lib/arm64-v8a/libreims_vgpu_compile.so", "lib/arm64-v8a/libidroid_vulkan.so",
            "lib/arm64-v8a/libvulkan_freedreno.so",
            "lib/arm64-v8a/libhook_impl.so", "lib/arm64-v8a/libmain_hook.so",
            "lib/arm64-v8a/libgsl_alloc_hook.so", "lib/arm64-v8a/libfile_redirect_hook.so",
            "assets/NOTICES.txt", "assets/LICENSE",
            "assets/gpu/reims-graphics.bundle/reims-graphics",
            "assets/gpu/reims-graphics.bundle/Info.plist",
            "assets/camera/H13ISP.mediacapture",
            "assets/airplay/H264H7.videoencoder",
            "assets/audio/iDroidAudio.driver/iDroidAudio",
            "assets/daemons/idroid-installd", "assets/daemons/idroid-dns",
            "assets/daemons/idroid-photoimportd",
            "assets/daemons/idroid-camera-zoom.dylib", "assets/daemons/idroid-h13isp.dylib",
            "assets/daemons/idroid-status-bar.dylib", "assets/daemons/idroid-keyboard-layout.dylib",
            "assets/daemons/idroid-heif-shim.dylib",
            "assets/share/Payload/Install.app/Install",
        }
        missing = sorted(required - names)
        if missing:
            raise SystemExit(f"APK missing required entries: {missing}")
        dex = z.read("classes.dex")
        if expected_kernel_sha.encode() not in dex:
            raise SystemExit("classes.dex does not contain the generated production kernel SHA-256")
        for marker in (b"gpu_driver_mode", b"libvulkan_freedreno.so"):
            if marker not in dex:
                raise SystemExit(f"classes.dex missing expected R118.2 marker: {marker!r}")
        notices = z.read("assets/NOTICES.txt")
        for marker in (b"Turnip, libvulkan_freedreno.so", b"Mesa 27"):
            if marker not in notices:
                raise SystemExit(f"assets/NOTICES.txt missing expected license marker: {marker!r}")
        entries = {}
        for n in sorted(names):
            if n.startswith("META-INF/") or n.endswith("/"):
                continue
            data = z.read(n)
            entries[n] = {"sha256": sha256_bytes(data), "size": len(data)}
    resources = run([bt / "aapt2", "dump", "resources", out], log_path=logs_dir / "aapt2-resources.log")
    for key in ("settings_gpu_driver", "settings_gpu_driver_turnip", "settings_gpu_driver_system"):
        if key not in resources:
            raise SystemExit(f"resources do not expose expected R118.2 string: {key}")
    return {
        "certificate_sha256_expected": EXPECTED_CERT_SHA256,
        "v1_verified": "Verified using v1 scheme (JAR signing): true" in certs,
        "v2_verified": "Verified using v2 scheme (APK Signature Scheme v2): true" in certs,
        "v3_verified": "Verified using v3 scheme (APK Signature Scheme v3): true" in certs,
        "zipalign_check": "OK (exit 0, -P 16 4)",
        "badging_package_line": first,
        "shortcuts_target_package": PKG,
        "apk_entries": entries,
    }


def classify_origin(path: str, prebuilt_by_apk: dict) -> str:
    if path in {"lib/arm64-v8a/libgpuhost.so", "lib/arm64-v8a/libreims_vgpu.so",
                "lib/arm64-v8a/libreims_vgpu_compile.so"}:
        return "built-from-vendored-gpu-sources"
    if path in prebuilt_by_apk:
        return "prebuilt-verified:" + prebuilt_by_apk[path]["id"]
    if path.startswith("lib/arm64-v8a/"):
        name = Path(path).name
        if name in ("libikernel.so", "libidroidpanel.so", "libidroidrelay.so", "libfwprep.so"):
            return "rebuilt-current-source"
        if name in ("libidroid_vulkan.so", "libvulkan_freedreno.so", "libhook_impl.so",
                    "libmain_hook.so", "libgsl_alloc_hook.so", "libfile_redirect_hook.so"):
            return "rebuilt-gpu-driver-current-source"
        return "prebuilt-verified"
    if path in ("AndroidManifest.xml", "classes.dex", "resources.arsc") or path.startswith("res/"):
        return "rebuilt-java-manifest-resources"
    if path == "assets/NOTICES.txt":
        return "generated-go-and-gpu-licenses"
    if path == "assets/LICENSE":
        return "repo-license"
    if path in ("assets/camera/H13ISP.mediacapture", "assets/daemons/idroid-h13isp.dylib",
                "assets/daemons/idroid-camera-zoom.dylib", "assets/daemons/idroid-status-bar.dylib",
                "assets/daemons/idroid-keyboard-layout.dylib", "assets/daemons/idroid-heif-shim.dylib",
                "assets/airplay/H264H7.videoencoder"):
        return "rebuilt-camera-current-source"
    return "unknown"


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--code", required=True, type=int)
    ap.add_argument("--vn", required=True)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--tag", default=None)
    ap.add_argument("--sdk", default=None)
    ap.add_argument("--ndk", default=None)
    ap.add_argument("--keystore", default=None)
    ap.add_argument("--ks-alias", default=None)
    ap.add_argument("--components", type=Path, default=os.environ.get("F18_PREBUILT_DIR"))
    ap.add_argument("--manifest", type=Path, default=DEFAULT_MANIFEST)
    ap.add_argument("--gpu-src", default=str(REPO / "work/src"))
    ap.add_argument("--skip-gpu-build", action="store_true")
    ap.add_argument("--skip-kernel-build", action="store_true")
    ap.add_argument("--compare-apk", type=Path, default=None)
    ap.add_argument("--audit", type=Path, default=None)
    args = ap.parse_args()

    if not args.components:
        raise SystemExit("missing --components or F18_PREBUILT_DIR")
    args.components = args.components.expanduser().resolve()
    args.out = args.out.expanduser().resolve()
    args.out.parent.mkdir(parents=True, exist_ok=True)
    sdk = discover_sdk(args)
    ndk = discover_ndk(args, sdk)
    bt = discover_build_tools(sdk)
    ks, alias, store_pass, key_pass = resolve_keystore(args)
    key_sha_before = sha256_file(ks)

    status = run(["git", "-C", str(REPO), "status", "--porcelain"]).strip()
    if status:
        raise SystemExit("source tree is dirty; commit changes before building a Preview APK:\n" + status)
    head = run(["git", "-C", str(REPO), "rev-parse", "HEAD"]).strip()
    branch = run(["git", "-C", str(REPO), "rev-parse", "--abbrev-ref", "HEAD"]).strip()

    tag = args.tag or f"apk-{args.code}"
    work = REPO / "build/preview-apk" / tag
    if work.exists():
        shutil.rmtree(work)
    logs_dir = work / "logs"
    logs_dir.mkdir(parents=True, exist_ok=True)

    env = dict(os.environ)
    env["ANDROID_HOME"] = str(sdk)
    env["ANDROID_SDK_ROOT"] = str(sdk)
    env["ANDROID_NDK"] = str(ndk)
    env["ANDROID_NDK_HOME"] = str(ndk)
    env["IDROID_GPU_SRC"] = str(Path(args.gpu_src).resolve())
    env["APPLICATION_ID"] = PKG
    env["APP_NAME"] = "F18droid"
    env["APP_ICON"] = "@mipmap/ic_launcher_anime"
    env["PROJECT_NAME"] = "F18droid"
    env["VERSION_CODE"] = str(args.code)
    env["VERSION_NAME"] = args.vn
    env["APK_NAME"] = f"F18droid-{args.code}.apk"
    env["SIGNING_STORE"] = str(ks)
    env["SIGNING_ALIAS"] = alias
    env["SIGNING_STORE_PASS"] = store_pass
    env["SIGNING_KEY_PASS"] = key_pass
    if not shutil.which("go", path=env.get("PATH")):
        raise SystemExit("go not found on PATH (needed to rebuild libfwprep.so from tools/fwprep)")
    cmake_bin = shutil.which("cmake", path=env.get("PATH"))
    if not cmake_bin:
        sdk_cmake = sdk / "cmake"
        if sdk_cmake.is_dir():
            cand = sorted(sdk_cmake.iterdir())[-1] / "bin/cmake"
            if cand.is_file():
                env["PATH"] = str(cand.parent) + os.pathsep + env.get("PATH", "")
                cmake_bin = str(cand)
        if not cmake_bin:
            raise SystemExit("cmake not found on PATH or in Android SDK (needed to rebuild libikernel.so)")

    log(f"source {head[:12]} branch {branch}; SDK {sdk}; NDK {ndk}")
    prebuilt_manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    prebuilt = stage_prebuilt(args.components, args.manifest, logs_dir)
    ensure_guest_camera(env, logs_dir)

    gpu_info = ensure_gpu_driver(args, env, logs_dir)
    # The host libraries must include the translator in this checkout. In particular,
    # the older prebuilt runtime refuses Spotlight's nearest pixel sampler without Maintenance8.
    gpu_host_env = {**env, "IDROID_GPU_SRC": str(REPO / "third_party")}
    run(["bash", "scripts/build-gpu.sh", "lib", "host"], env=gpu_host_env,
        log_path=logs_dir / "build-gpu-host.log")

    if args.skip_kernel_build:
        log("--skip-kernel-build: reusing build/android/ikernel (manifest still verified below)")
    else:
        log("building libikernel from current source")
        run(["sh", "scripts/build.sh"], env=env, log_path=logs_dir / "build-kernel.log")

    log("building Java/Manifest/resources/native libs/libfwprep via scripts/build-apk.sh")
    run(["sh", "scripts/build-apk.sh"], env=env, log_path=logs_dir / "build-apk.log")

    built_apk = REPO / "build/apk" / env["APK_NAME"]
    if not built_apk.is_file():
        raise SystemExit(f"build-apk.sh did not produce {built_apk}")
    shutil.copy2(built_apk, args.out)
    idsig = Path(str(built_apk) + ".idsig")
    if idsig.exists():
        idsig.unlink()

    kernel_manifest_path = REPO / "build/kernel-android/kernel-build-config.json"
    km = json.loads(kernel_manifest_path.read_text(encoding="utf-8"))
    if km.get("source_commit") != head or km.get("source_tree_clean") is not True:
        raise SystemExit("kernel manifest is not from the current clean HEAD")
    kernel_sha = km["kernel_sha256"]
    checks = verify_apk(args.out, bt=bt, code=args.code, vn=args.vn, logs_dir=logs_dir,
                        expected_kernel_sha=kernel_sha)

    prebuilt_by_apk = {c["apk_path"]: c for c in prebuilt_manifest["components"]}
    entries = checks.pop("apk_entries")
    with zipfile.ZipFile(args.out) as z:
        for apk_path, comp in prebuilt_by_apk.items():
            if apk_path.startswith("lib/"):
                continue  # official build strips host libs again; final hash recorded, origin kept
            if apk_path in z.namelist():
                got = sha256_bytes(z.read(apk_path))
                if got != comp["sha256"]:
                    raise SystemExit(f"prebuilt entry changed during packaging: {apk_path}")
    for n, info in entries.items():
        info["origin"] = classify_origin(n, prebuilt_by_apk)

    comparison = None
    if args.compare_apk:
        with zipfile.ZipFile(args.compare_apk) as old, zipfile.ZipFile(args.out) as new:
            old_names = {n for n in old.namelist() if not n.startswith("META-INF/") and not n.endswith("/")}
            new_names = {n for n in new.namelist() if not n.startswith("META-INF/") and not n.endswith("/")}
            changed = sorted(n for n in old_names & new_names if old.read(n) != new.read(n))
            comparison = {
                "base_apk": str(args.compare_apk),
                "base_sha256": sha256_file(args.compare_apk),
                "added": sorted(new_names - old_names),
                "removed": sorted(old_names - new_names),
                "changed": changed,
            }

    if sha256_file(ks) != key_sha_before:
        raise SystemExit("keystore modified during build")
    if not checks["v2_verified"]:
        raise SystemExit("APK v2 signature not verified")

    audit_path = args.audit.expanduser().resolve() if args.audit else args.out.with_name(f"apk-{args.code}-audit.json")
    audit_path.parent.mkdir(parents=True, exist_ok=True)
    audit = {
        "schema": "f18droid-preview-apk-audit-v2",
        "generated_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "source": {"repo": str(REPO), "branch": branch, "commit": head, "clean": True},
        "output_apk": str(args.out),
        "output_sha256": sha256_file(args.out),
        "output_size": args.out.stat().st_size,
        "package_name": PKG,
        "versionCode": args.code,
        "versionName": args.vn,
        "certificate_sha256_expected": EXPECTED_CERT_SHA256,
        "signature": checks,
        "kernel": {
            "manifest_path": str(kernel_manifest_path.relative_to(REPO)),
            "manifest_sha256": sha256_file(kernel_manifest_path),
            "source_commit": km.get("source_commit"),
            "source_tree_clean": km.get("source_tree_clean"),
            "kernel_sha256": kernel_sha,
            "kernel_size": km.get("kernel_size"),
        },
        "prebuilt_manifest": {
            "path": str(args.manifest.resolve()),
            "sha256": sha256_file(args.manifest),
            "source_apk": prebuilt_manifest["source_apk"],
            "components": prebuilt,
        },
        "upstream_pins": prebuilt_manifest.get("upstream_pins"),
        "gpu_driver": gpu_info,
        "keystore_sha256": key_sha_before,
        "keystore_unchanged": True,
        "entry_count": len(entries),
        "entries": entries,
        "comparison": comparison,
        "rebuilt_from_source": {
            "libikernel.so": "scripts/build.sh (current clean HEAD)",
            "libidroidpanel.so": "scripts/build-apk.sh (app/jni/display.c, app/jni/video.c)",
            "libidroidrelay.so": "scripts/build-apk.sh (tools/display-relay.c)",
            "libfwprep.so": "scripts/build-fwprep.sh android (tools/fwprep, Go)",
            "classes.dex": "scripts/build-apk.sh (javac + d8; includes generated ApprovedBuildHashes)",
            "resources/manifest": "scripts/build-apk.sh (aapt2 compile/link, current app/res)",
            "libidroid_vulkan.so + hook libs + libvulkan_freedreno.so":
                "scripts/build-gpu.sh driver from pinned work/src" if gpu_info["built_from_source_this_run"]
                else "existing build/gpu/driver, hashes recorded",
            "assets/NOTICES.txt": "generated from Go module licenses + build/gpu/driver/LICENSES.txt",
        },
    }
    audit_path.write_text(json.dumps(audit, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    log(f"built {args.out} sha256={audit['output_sha256']} size={audit['output_size']}")
    log(f"audit written to {audit_path}")
    print(json.dumps({"package": PKG, "versionCode": args.code, "versionName": args.vn,
                      "sha256": audit["output_sha256"], "size": audit["output_size"],
                      "audit": str(audit_path)}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())