// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/**
 * R117.1.4E independent Experimental Kernel location verification.
 *
 * Deployment location is the APK's package-managed native library directory:
 * {@code <nativeLibraryDir>/libikernel_exp22g100.so}. It is separate from the
 * production {@code libikernel.so}, is installed atomically by PackageManager,
 * is read-only to the app, and cannot be replaced by another app. Runtime
 * code never copies the experimental ELF into a mutable data directory.
 */
final class ExperimentalKernelStore {
    static final String EXPERIMENTAL_NAME = "libikernel_exp22g100.so";
    static final String PRODUCTION_NAME = "libikernel.so";

    static final class Verify {
        boolean ok;
        String sha256 = "";
        String detail = "";
    }

    private ExperimentalKernelStore() { }

    static File target(File nativeLibraryDir) {
        return new File(nativeLibraryDir, EXPERIMENTAL_NAME);
    }

    /**
     * Verifies candidate is a regular, non-symlink file whose canonical path is
     * exactly nativeLibraryDir/EXPERIMENTAL_NAME, and whose SHA-256 equals the
     * compile-time approved hash. Runs before every experimental launch.
     */
    static Verify verify(File nativeLibraryDir, String expectedSha256) {
        Verify v = new Verify();
        if (nativeLibraryDir == null || expectedSha256 == null
                || !ExperimentalDeploymentManifest.isHex(expectedSha256, 64)) {
            v.detail = "expected_hash_invalid";
            return v;
        }
        File expected = target(nativeLibraryDir);
        if (!expected.isFile() || Files.isSymbolicLink(expected.toPath())) {
            v.detail = "kernel_missing_or_symlink";
            return v;
        }
        try {
            String dirCanonical = nativeLibraryDir.getCanonicalPath();
            String candidateCanonical = expected.getCanonicalPath();
            if (!candidateCanonical.equals(new File(dirCanonical, EXPERIMENTAL_NAME).getCanonicalPath())) {
                v.detail = "kernel_path_escape";
                return v;
            }
            long len = expected.length();
            if (len <= 0 || len > (512L << 20)) {
                v.detail = "kernel_size_invalid";
                return v;
            }
            String sha = HostRuntimeHash.sha256(expected);
            v.sha256 = sha;
            if (!sha.equals(expectedSha256)) {
                v.detail = "kernel_hash_mismatch";
                return v;
            }
            v.ok = true;
            v.detail = "ok";
            return v;
        } catch (IOException e) {
            v.detail = "kernel_verify_io_error";
            return v;
        }
    }
}