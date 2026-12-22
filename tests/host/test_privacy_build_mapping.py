# SPDX-License-Identifier: GPL-3.0-or-later
"""R116.10 privacy-build mapping integration preflight (no full build, no device)."""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def read(rel):
    return (ROOT / rel).read_text(encoding="utf-8")


class PrivacyBuildMappingTest(unittest.TestCase):
    def test_01_gpu_env_opt_in_default_off(self):
        with tempfile.TemporaryDirectory() as d:
            base = Path(d)
            (base / "ndk").mkdir()
            (base / "gpu" / "reims-vgpu").mkdir(parents=True)
            (base / "gpu" / "metal2vulkan").mkdir(parents=True)
            env = os.environ.copy()
            env.pop("RUSTFLAGS", None)
            env.pop("IDROID_PRIV_CFLAGS", None)
            env.pop("IDROID_PRIVACY_BUILD", None)
            env["ANDROID_NDK"] = str(base / "ndk")
            env["IDROID_GPU_SRC"] = str(base / "gpu")
            cmd = ['bash', '-c', '. "$1/gpu/env.sh"; printf "%s\\n%s\\n" "${RUSTFLAGS:-}" "${IDROID_PRIV_CFLAGS:-}"',
                   "_", str(ROOT)]
            out = subprocess.run(cmd, env=env, check=True, capture_output=True, text=True).stdout
            self.assertNotIn("remap-path-prefix", out)
            self.assertNotIn("-ffile-prefix-map", out)

    def test_02_gpu_env_maps_toolchain_ndk_gpu_and_repo_when_enabled(self):
        with tempfile.TemporaryDirectory() as d:
            base = Path(d)
            (base / "ndk").mkdir()
            (base / "gpu" / "reims-vgpu").mkdir(parents=True)
            (base / "gpu" / "metal2vulkan").mkdir(parents=True)
            env = os.environ.copy()
            env.pop("RUSTFLAGS", None)
            env.pop("IDROID_PRIV_CFLAGS", None)
            env["IDROID_PRIVACY_BUILD"] = "1"
            env["ANDROID_NDK"] = str(base / "ndk")
            env["IDROID_GPU_SRC"] = str(base / "gpu")
            cmd = ['bash', '-c', '. "$1/gpu/env.sh"; printf "%s\\n%s\\n" "$RUSTFLAGS" "$IDROID_PRIV_CFLAGS"',
                   "_", str(ROOT)]
            rust, cflags = subprocess.run(cmd, env=env, check=True, capture_output=True,
                                          text=True).stdout.splitlines()
            tool_root = str(base)
            for expected in (
                    f"--remap-path-prefix={tool_root}=/toolchain",
                    f"--remap-path-prefix={base / 'ndk'}=/ndk",
                    f"--remap-path-prefix={base / 'gpu'}=/gpu-src",
                    f"--remap-path-prefix={ROOT}=/idroid"):
                self.assertIn(expected, rust)
            for expected in (
                    f"-ffile-prefix-map={tool_root}=/toolchain",
                    f"-ffile-prefix-map={base / 'ndk'}=/ndk",
                    f"-ffile-prefix-map={base / 'gpu'}=/gpu-src",
                    f"-ffile-prefix-map={ROOT}=/idroid"):
                self.assertIn(expected, cflags)

    def test_03_kernel_and_gpu_mapping_is_gated(self):
        build = read("scripts/build.sh")
        self.assertIn('if [ "${IDROID_PRIVACY_BUILD:-0}" = 1 ]; then', build)
        self.assertIn('SRC_PREFIX_MAP="-ffile-prefix-map=$TOOL_ROOT=/toolchain', build)
        self.assertIn('${SRC_PREFIX_MAP:+"-DCMAKE_ASM_FLAGS=$SRC_PREFIX_MAP"}', build)
        # C/CXX flags are empty in a normal build (same as 1197).
        self.assertIn('"-DCMAKE_C_FLAGS=$SRC_PREFIX_MAP" "-DCMAKE_CXX_FLAGS=$SRC_PREFIX_MAP"', build)

        gpu = read("scripts/build-gpu.sh")
        self.assertGreaterEqual(gpu.count("${IDROID_PRIV_CFLAGS:-}"), 6)
        self.assertIn('[ "${IDROID_PRIVACY_BUILD:-0}" = 1 ] && PRIV_SDK="-ffile-prefix-map=$SDK=/iphoneos-sdk"', gpu)
        self.assertIn('-Wno-unused-parameter $PRIV_SDK ${IDROID_PRIV_CFLAGS:-}', gpu)
        self.assertIn('${IDROID_PRIV_CFLAGS:+"-DCMAKE_C_FLAGS=$IDROID_PRIV_CFLAGS"}', gpu)

    def test_04_guest_assets_mapping_is_gated(self):
        for rel, needle in [
            ("scripts/build-audio.sh", "iDroidAudio"),
            ("scripts/build-installer.sh", "idroid-installd"),
        ]:
            source = read(rel)
            self.assertIn('if [ "${IDROID_PRIVACY_BUILD:-0}" = 1 ]; then', source, rel)
            self.assertIn("-ffile-prefix-map=$(pwd -P)=/idroid", source, rel)
            self.assertIn("-ffile-prefix-map=$SDK=/iphoneos-sdk", source, rel)
            self.assertIn("-ffile-prefix-map=$DEV=/toolchain", source, rel)
            self.assertIn(needle, source, rel)

    def test_05_packaging_and_build_consistency_untouched(self):
        apk = read("scripts/build-apk.sh")
        self.assertIn('"$STRIP" -o "$O/lib/arm64-v8a/libreims_vgpu_compile.so" build/gpu/host/bin/reims-vgpu-compile', apk)
        self.assertIn("verify-kernel-build.py", apk)
        for forbidden in ("#1587", "SWAP_PACE_EXPERIMENT", "SEMANTICS_VERSION", "RUNTIME_VERSION"):
            self.assertNotIn(forbidden, read("scripts/build.sh") + read("scripts/build-gpu.sh"))


if __name__ == "__main__":
    unittest.main(verbosity=2)