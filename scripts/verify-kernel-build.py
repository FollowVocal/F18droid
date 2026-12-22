#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Verify the compiled kernel Swap configuration and build provenance.

The build configuration lives in kernel/swap-build-config.cmake.  This script
checks the effective compile flags in build.ninja and the resulting binary
before a build can be packaged, records source/component provenance in a build
manifest, and verifies the installed kernel and packaged APK against it.
"""

import argparse
import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile


DIAG_STRINGS = (
    b"DIAG swap_present",
    b"DIAG swap_end",
    b"DIAG swap_take",
    b"DIAG swap_waits_done",
)
PACE_SYMBOL = "g_swaps_unshown"
CONFIG_REL = os.path.join("kernel", "swap-build-config.cmake")
SCHEMA = "idroid-kernel-build-manifest-v2"
COMPONENT_NAMES = ("metal2vulkan", "reims-vgpu")


def fail(message):
    print("verify-kernel-build: ERROR: " + message, file=sys.stderr)
    raise SystemExit(1)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def git_value(repo, args):
    try:
        return subprocess.check_output(
            ["git", "-C", repo] + args,
            text=True,
            stderr=subprocess.PIPE,
        ).strip()
    except Exception as exc:
        fail("git command failed in %s: %s" % (repo, exc))


def repo_info(repo):
    if not repo or not os.path.isdir(repo):
        return {"present": False}
    clean = not bool(git_value(repo, ["status", "--porcelain"]))
    info = {
        "present": True,
        "commit": git_value(repo, ["rev-parse", "HEAD"]),
        "clean": clean,
    }
    try:
        run = subprocess.run(
            ["git", "-C", repo, "submodule", "status", "--recursive"],
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        info["submodules"] = run.stdout.strip() if run.returncode == 0 else ""
    except Exception:
        info["submodules"] = ""
    return info


def component_info(gpu_src):
    components = {}
    for name in COMPONENT_NAMES:
        path = os.path.join(gpu_src, name) if gpu_src else ""
        components[name] = repo_info(path) if path else {"present": False}
    return components


def parse_config(source):
    path = os.path.join(source, CONFIG_REL)
    if not os.path.isfile(path):
        fail("missing build configuration: " + path)
    text = open(path, "r", encoding="utf-8").read()

    def one(name):
        matches = re.findall(r"set\(" + re.escape(name) + r"\s+([01])\)", text)
        if len(matches) != 1:
            fail("configuration must set " + name + " to 0 or 1 exactly once")
        return int(matches[0])

    return {
        "pace": one("IDROID_SWAP_PACE_EXPERIMENT"),
        "diag": one("IDROID_SWAP_DIAG_DETAIL"),
        "sha256": sha256_file(path),
    }


def parse_ninja(build_dir, config):
    ninja_path = os.path.join(build_dir, "build.ninja")
    if not os.path.isfile(ninja_path):
        fail("missing build.ninja: run scripts/build.sh first")
    lines = open(ninja_path, "r", encoding="utf-8", errors="replace").read().splitlines()
    block = None
    for i, line in enumerate(lines):
        if "build CMakeFiles/ikernel.dir/kernel/iokit.cpp.o:" in line:
            block = []
            for follow in lines[i + 1:]:
                if not follow.strip():
                    break
                block.append(follow)
            break
    if block is None:
        fail("compile rule for kernel/iokit.cpp not found in build.ninja")
    defines_line = ""
    flags_line = ""
    for line in block:
        stripped = line.strip()
        if stripped.startswith("DEFINES ="):
            defines_line = stripped[len("DEFINES ="):].strip()
        elif stripped.startswith("FLAGS ="):
            flags_line = stripped[len("FLAGS ="):].strip()
    if not defines_line and not flags_line:
        fail("DEFINES/FLAGS not found for kernel/iokit.cpp rule")
    compile_flags = (defines_line + " " + flags_line).strip()
    for name, expected in (
        ("SWAP_PACE_EXPERIMENT", config["pace"]),
        ("SWAP_DIAG_DETAIL", config["diag"]),
    ):
        values = re.findall(r"-D" + name + r"=([0-9]+)\b", compile_flags)
        if not values:
            fail("missing -D%s=... in kernel/iokit.cpp compile flags" % name)
        if any(int(v) != expected for v in values):
            fail("%s compile flags %r do not match configuration %d" % (name, values, expected))

    cache_path = os.path.join(build_dir, "CMakeCache.txt")
    if os.path.isfile(cache_path):
        for line in open(cache_path, "r", encoding="utf-8", errors="replace"):
            if (line.startswith("CMAKE_CXX_FLAGS:") or line.startswith("CMAKE_C_FLAGS:")) and (
                    "SWAP_PACE_EXPERIMENT" in line or "SWAP_DIAG_DETAIL" in line):
                fail("legacy Swap macros found in CMAKE_*_FLAGS cache; rebuild without stale cache")
    return compile_flags


def cache_value(build_dir, key):
    cache_path = os.path.join(build_dir, "CMakeCache.txt")
    if not os.path.isfile(cache_path):
        return None
    for line in open(cache_path, "r", encoding="utf-8", errors="replace"):
        if line.startswith(key + ":"):
            return line.split("=", 1)[1].strip()
    return None


def compiler_value(build_dir):
    """Return CMake's C++ compiler path from the cache or compiler file."""
    value = cache_value(build_dir, "CMAKE_CXX_COMPILER")
    if value:
        return value
    compiler_files = sorted(glob.glob(os.path.join(
        build_dir, "CMakeFiles", "*", "CMakeCXXCompiler.cmake")))
    for path in compiler_files:
        for line in open(path, "r", encoding="utf-8", errors="replace"):
            match = re.match(r'^set\(CMAKE_CXX_COMPILER\s+"([^"]+)"\)$', line.strip())
            if match:
                return match.group(1)
    return None


def compiler_dir_candidates(build_dir):
    """Return candidate bin directories for NDK llvm-nm discovery."""
    dirs = []
    compiler = compiler_value(build_dir)
    if compiler:
        dirs.append(os.path.dirname(compiler))
    for key in ("CMAKE_CXX_COMPILER_AR", "CMAKE_CXX_COMPILER_RANLIB", "CMAKE_C_COMPILER"):
        value = cache_value(build_dir, key)
        if value:
            dirs.append(os.path.dirname(value))
    out = []
    for directory in dirs:
        if directory and directory not in out:
            out.append(directory)
    return out


def find_llvm_nm(explicit=None, android_ndk=None, build_dir=None):
    candidates = []
    if explicit:
        candidates.append(explicit)
    if android_ndk:
        candidates.extend(glob.glob(os.path.join(
            android_ndk, "toolchains", "llvm", "prebuilt", "*", "bin", "llvm-nm")))
    if os.environ.get("LLVM_NM"):
        candidates.append(os.environ["LLVM_NM"])
    ndk = os.environ.get("ANDROID_NDK")
    if ndk:
        candidates.extend(glob.glob(os.path.join(
            ndk, "toolchains", "llvm", "prebuilt", "*", "bin", "llvm-nm")))
    if build_dir:
        for directory in compiler_dir_candidates(build_dir):
            candidates.append(os.path.join(directory, "llvm-nm"))
    default_ndks = []
    if os.environ.get("HOME"):
        default_ndks.append(os.path.join(os.environ["HOME"], "dev", "env", "android-sdk", "ndk", "29.0.14206865"))
        default_ndks.extend(glob.glob(os.path.join(os.environ["HOME"], "dev", "env", "android-sdk", "ndk", "*")))
        default_ndks.extend(glob.glob(os.path.join(os.environ["HOME"], "Library", "Android", "sdk", "ndk", "*")))
    for default_ndk in default_ndks:
        candidates.extend(glob.glob(os.path.join(
            default_ndk, "toolchains", "llvm", "prebuilt", "*", "bin", "llvm-nm")))
    if shutil.which("llvm-nm"):
        candidates.append(shutil.which("llvm-nm"))
    for candidate in candidates:
        if candidate and os.path.isfile(candidate) and os.access(candidate, os.X_OK):
            return candidate
    return None


def binary_symbols(kernel_path, nm_path):
    if not nm_path:
        fail("llvm-nm not found; set ANDROID_NDK or LLVM_NM to verify PACE symbol")
    out = subprocess.check_output([nm_path, "--defined-only", kernel_path], text=True)
    return {line.split()[-1] for line in out.splitlines() if line.strip()}


def verify_binary(kernel_path, config, nm_path):
    if not os.path.isfile(kernel_path):
        fail("missing kernel binary: " + kernel_path)
    data = open(kernel_path, "rb").read()
    if config["diag"] == 0:
        for token in DIAG_STRINGS:
            if token in data:
                fail("DIAG=0 but binary contains %r" % token.decode())
    else:
        for token in DIAG_STRINGS:
            if token not in data:
                fail("DIAG=1 but binary lacks %r" % token.decode())
    symbols = binary_symbols(kernel_path, nm_path)
    has_pace_symbol = any(PACE_SYMBOL in symbol for symbol in symbols)
    if config["pace"] == 1 and not has_pace_symbol:
        fail("PACE=1 but binary lacks g_swaps_unshown symbol")
    if config["pace"] == 0 and has_pace_symbol:
        fail("PACE=0 but binary contains g_swaps_unshown symbol")
    return data


def cmake_version():
    try:
        out = subprocess.check_output(["cmake", "--version"], text=True).splitlines()[0]
        return out.strip()
    except Exception:
        return "unknown"


def build_manifest(source, build_dir, kernel_path, installed_kernel, config,
                   flags_line, gpu_src, android_ndk, llvm_nm):
    status = git_value(source, ["status", "--porcelain"])
    if not os.path.isfile(installed_kernel):
        fail("missing installed kernel copy: " + installed_kernel)
    kernel_sha = sha256_file(kernel_path)
    installed_sha = sha256_file(installed_kernel)
    if kernel_sha != installed_sha:
        fail("installed kernel %s != build kernel %s" % (installed_sha, kernel_sha))
    manifest = {
        "schema": SCHEMA,
        "source_commit": git_value(source, ["rev-parse", "HEAD"]),
        "source_tree_clean": not bool(status),
        "source_repo": repo_info(source),
        "config_file": CONFIG_REL,
        "config_sha256": config["sha256"],
        "swap_pace_experiment": config["pace"],
        "swap_diag_detail": config["diag"],
        "compile_flags": flags_line,
        "build_dir": os.path.relpath(build_dir, source),
        "kernel": os.path.relpath(kernel_path, source),
        "installed_kernel": os.path.relpath(installed_kernel, source),
        "kernel_size": os.path.getsize(kernel_path),
        "kernel_sha256": kernel_sha,
        "installed_kernel_sha256": installed_sha,
        "components": component_info(gpu_src),
        "ndk": android_ndk or os.environ.get("ANDROID_NDK", ""),
        "llvm_nm": llvm_nm or "",
        "cmake_version": cmake_version(),
    }
    compiler = compiler_value(build_dir)
    if compiler:
        manifest["compiler"] = compiler
    build_type = cache_value(build_dir, "CMAKE_BUILD_TYPE")
    if build_type:
        manifest["build_type"] = build_type
    return manifest


def verify_manifest(source, manifest_path, kernel_path, installed_kernel,
                    config, flags_line, gpu_src, require_clean):
    if not os.path.isfile(manifest_path):
        fail("missing kernel build manifest: " + manifest_path + " (run scripts/build.sh)")
    manifest = json.load(open(manifest_path, "r", encoding="utf-8"))
    if manifest.get("schema") != SCHEMA:
        fail("manifest schema %r != %r" % (manifest.get("schema"), SCHEMA))
    head = git_value(source, ["rev-parse", "HEAD"])
    if manifest.get("source_commit") != head:
        fail("manifest source commit %s != current HEAD %s" % (manifest.get("source_commit"), head))
    if manifest.get("swap_pace_experiment") != config["pace"] or manifest.get("swap_diag_detail") != config["diag"]:
        fail("manifest Swap configuration does not match kernel/swap-build-config.cmake")
    if manifest.get("config_sha256") != config["sha256"]:
        fail("manifest config sha256 %s != current %s" % (manifest.get("config_sha256"), config["sha256"]))
    if manifest.get("compile_flags") != flags_line:
        fail("manifest compile flags do not match current build.ninja")

    current_status = git_value(source, ["status", "--porcelain"])
    current_clean = not bool(current_status)
    manifest_clean = manifest.get("source_tree_clean")
    if manifest_clean is True and not current_clean:
        fail("current source tree is dirty after the kernel build; clean/commit changes and rebuild")
    if manifest_clean is False and current_clean:
        fail("manifest records a dirty build-time source tree but current tree is clean; rebuild instead of reusing it")
    if require_clean and not manifest_clean:
        fail("kernel was built from a dirty source tree; commit changes and rebuild before packaging")
    if require_clean and not current_clean:
        fail("current source tree is dirty at packaging time; commit/clean changes before packaging")

    kernel_sha = sha256_file(kernel_path) if os.path.isfile(kernel_path) else None
    if manifest.get("kernel_sha256") != kernel_sha:
        fail("kernel hash %s != manifest hash %s" % (kernel_sha, manifest.get("kernel_sha256")))
    installed_sha = sha256_file(installed_kernel) if os.path.isfile(installed_kernel) else None
    if manifest.get("installed_kernel_sha256") != installed_sha:
        fail("installed kernel hash %s != manifest hash %s" % (installed_sha, manifest.get("installed_kernel_sha256")))
    if installed_sha != kernel_sha:
        fail("installed kernel hash %s != build kernel hash %s" % (installed_sha, kernel_sha))

    manifest_components = manifest.get("components") or {}
    current_components = component_info(gpu_src)
    for name in COMPONENT_NAMES:
        want = manifest_components.get(name)
        got = current_components.get(name)
        if want is None:
            fail("manifest missing component provenance: " + name)
        if bool(want.get("present")) != bool(got.get("present")):
            fail("component %s presence changed since kernel build" % name)
        if not want.get("present"):
            continue
        if want.get("commit") != got.get("commit"):
            fail("component %s commit %s != manifest %s" % (name, got.get("commit"), want.get("commit")))
        if want.get("clean") != got.get("clean"):
            fail("component %s clean state changed since kernel build" % name)
        if want.get("submodules") != got.get("submodules"):
            fail("component %s submodule state changed since kernel build" % name)
        if require_clean and not want.get("clean"):
            fail("component %s was dirty when the kernel was built; clean and rebuild" % name)
        if require_clean and not got.get("clean"):
            fail("component %s is dirty at packaging time; clean before packaging" % name)
    return manifest


def verify_apk(apk_path, expected_sha):
    if not os.path.isfile(apk_path):
        fail("missing APK: " + apk_path)
    try:
        with zipfile.ZipFile(apk_path, "r") as zf:
            data = zf.read("lib/arm64-v8a/libikernel.so")
    except KeyError:
        fail("APK has no lib/arm64-v8a/libikernel.so: " + apk_path)
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected_sha:
        fail("APK libikernel.so sha256 %s != expected %s" % (actual, expected_sha))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--build-dir", default="build/kernel-android")
    parser.add_argument("--source", default=".")
    parser.add_argument("--manifest", default=None)
    parser.add_argument("--installed-kernel", default=None)
    parser.add_argument("--gpu-src", default=None)
    parser.add_argument("--android-ndk", default=None)
    parser.add_argument("--write-manifest", action="store_true")
    parser.add_argument("--apk", default=None)
    parser.add_argument("--llvm-nm", default=None)
    parser.add_argument("--require-clean", action="store_true",
                        help="refuse a kernel manifest built from or packaged with a dirty source tree")
    args = parser.parse_args()

    # R117.1.4: production packaging must never accept an experimental manifest.
    manifest_path = args.manifest or os.path.join(os.path.abspath(args.build_dir),
                                                  "kernel-build-config.json")
    if os.path.isfile(manifest_path):
        try:
            pre_manifest = json.load(open(manifest_path, "r", encoding="utf-8"))
        except Exception as exc:
            fail("unreadable kernel manifest %s: %s" % (manifest_path, exc))
        if isinstance(pre_manifest, dict) and (
                pre_manifest.get("experimental") is True or
                str(pre_manifest.get("schema", "")).startswith("idroid-experimental")):
            fail("experimental kernel manifest rejected by production packaging: " + manifest_path)

    source = os.path.abspath(args.source)
    build_dir = os.path.abspath(args.build_dir)
    installed_kernel = (os.path.abspath(args.installed_kernel) if args.installed_kernel
                        else os.path.join(source, "build", "android", "ikernel"))
    gpu_src = os.path.abspath(args.gpu_src) if args.gpu_src else os.path.join(source, "work", "src")
    config = parse_config(source)
    flags_line = parse_ninja(build_dir, config)
    kernel_path = os.path.join(build_dir, "ikernel")
    nm_path = find_llvm_nm(args.llvm_nm, args.android_ndk, build_dir)
    verify_binary(kernel_path, config, nm_path)
    manifest_path = args.manifest or os.path.join(build_dir, "kernel-build-config.json")
    if args.write_manifest:
        manifest = build_manifest(source, build_dir, kernel_path, installed_kernel,
                                  config, flags_line, gpu_src, args.android_ndk, nm_path)
        with open(manifest_path, "w", encoding="utf-8") as f:
            json.dump(manifest, f, indent=2, sort_keys=True)
            f.write("\n")
    manifest = verify_manifest(source, manifest_path, kernel_path, installed_kernel,
                               config, flags_line, gpu_src, args.require_clean)
    if args.apk:
        verify_apk(args.apk, manifest["kernel_sha256"])
    print("verify-kernel-build: OK PACE=%d DIAG=%d kernel_sha256=%s%s" % (
        config["pace"], config["diag"], manifest["kernel_sha256"],
        " apk_verified" if args.apk else ""))


if __name__ == "__main__":
    main()
