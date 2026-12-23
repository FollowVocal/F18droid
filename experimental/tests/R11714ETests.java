// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4E offline audit tests. No device/adb/install/deploy.
// All PASS here are UNIT_TEST_PASS / MOCK_VERIFIED / STATIC_VERIFIED only.
package dev.idroid.panel;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class R11714ETests {
    private static File fixtures;
    private static int total = 0, failed = 0;

    private static void check(String name, boolean ok, String detail) {
        ++total;
        if (ok) System.out.println("TEST " + name + " PASS " + (detail == null ? "" : detail));
        else { ++failed; System.out.println("TEST " + name + " FAIL " + (detail == null ? "" : detail)); }
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static void write(File f, String s) throws Exception {
        File p = f.getParentFile();
        if (p != null && !p.isDirectory()) p.mkdirs();
        Files.write(f.toPath(), s.getBytes(StandardCharsets.UTF_8));
    }

    private static File tempDir(String tag) throws Exception {
        return Files.createTempDirectory("f18exp-r11714e-" + tag + "-").toFile();
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteTree(c);
        f.delete();
    }

    private static void copyTree(File src, File dst) throws Exception {
        Path s = src.toPath(), d = dst.toPath();
        for (Path p : (Iterable<Path>) Files.walk(s)::iterator) {
            Path target = d.resolve(s.relativize(p).toString());
            if (Files.isDirectory(p)) Files.createDirectories(target);
            else {
                Files.createDirectories(target.getParent());
                Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; ++i)
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    private static byte[] publicKey() throws Exception {
        return hex(read(new File(fixtures, "public_key_r11714e.hex")).trim());
    }

    private static final class Case {
        File base, home, guest, kernel, host, prod;
    }

    private static Case prepare(String tag, String signedFixture) throws Exception {
        Case c = new Case();
        c.base = tempDir(tag);
        c.home = new File(c.base, "home");
        c.guest = new File(c.base, "guest");
        c.kernel = new File(c.base, "lib/libikernel_exp22g100.so");
        c.host = new File(c.base, "host.apk");
        c.prod = new File(c.base, "prod.so");
        new File(c.base, "lib").mkdirs();
        write(new File(c.home, "kernel-manifest-exp.json"),
                read(new File(fixtures, "manifest_r11714c_integration.json")));
        write(new File(c.home, "experiment-auth.json"),
                read(new File(fixtures, "token_r11714c_integration.json")));
        write(new File(c.home, "experiment-state.json"),
                "{\"experiment_generation\":6,\"high_water\":6}\n");
        write(c.kernel, "F18DROID-R117.1.4C-TEST-KERNEL\n");
        write(c.host, "F18DROID-R117.1.4C-TEST-HOST\n");
        write(c.prod, "F18DROID-R117.1.4C-TEST-PROD\n");
        copyTree(new File(fixtures, "guest-real-dev-a"), c.guest);
        if (signedFixture != null)
            write(new File(c.home, ExperimentalDeploymentManifest.FILE_NAME),
                    read(new File(fixtures, signedFixture)));
        return c;
    }

    private static ExperimentalIntegrationController.Request request(Case c) throws Exception {
        ExperimentalIntegrationController.Request r = new ExperimentalIntegrationController.Request();
        r.ios18Dir = c.home;
        r.guestRoot = c.guest;
        r.hostApk = c.host;
        r.productionKernel = c.prod;
        r.experimentalKernel = c.kernel;
        r.nativeLibraryDir = c.kernel.getParentFile();
        r.packageName = ApprovedBuildHashes.PACKAGE_NAME;
        r.versionCode = ApprovedBuildHashes.VERSION_CODE;
        r.versionName = ApprovedBuildHashes.VERSION_NAME;
        r.signerCertSha256 = ApprovedBuildHashes.PREVIEW_CERT_SHA256;
        r.ownerKeyConfigured = true;
        r.ownerPublicKey = publicKey();
        r.manifestPublicKey = publicKey();
        r.nowEpochSeconds = 1798027200L;
        r.deviceSerial = "3B169C00P0B00000";
        r.sessionId = "r11714e-test-session";
        r.expectedProductionKernelSha = HostRuntimeHash.sha256(c.prod);
        r.expectedExperimentalKernelSha = HostRuntimeHash.sha256(c.kernel);
        r.procRoot = new File("/proc");
        return r;
    }

    private static ExperimentalIntegrationController.Outcome eval(Case c) throws Exception {
        return ExperimentalIntegrationController.evaluate(request(c));
    }

    public static void main(String[] args) throws Exception {
        fixtures = new File(args.length > 0 ? args[0] : "experimental/tests/fixtures");

        // Two-stage manifest schema, canonical bytes and Ed25519 verification.
        ExperimentalDeploymentManifest.Outcome good = ExperimentalDeploymentManifest.parse(
                read(new File(fixtures, "deployment_manifest_r11714e.json")));
        check("ExternalManifestStrictParseTest", good.manifest != null && "unknown".equals(good.error),
                good.error + "/" + good.detail);
        boolean sigOk = good.manifest != null
                && ExperimentalDeploymentManifest.verifySignature(good.manifest, publicKey());
        check("ExternalManifestEd25519VerifyTest", sigOk, "test-key signature");
        check("ExternalManifestCanonicalStableTest", good.manifest != null
                        && new String(ExperimentalDeploymentManifest.canonicalPayload(good.manifest),
                        StandardCharsets.US_ASCII).startsWith("{\"manifest_version\":1,\"host_apk_sha256\":"),
                "fixed field order, no signature field");
        ExperimentalDeploymentManifest.Outcome badSig = ExperimentalDeploymentManifest.parse(
                read(new File(fixtures, "deployment_manifest_bad_signature.json")));
        check("ExternalManifestBadSignatureRejectTest", badSig.manifest != null
                && !ExperimentalDeploymentManifest.verifySignature(badSig.manifest, publicKey()),
                "flipped signature bit rejected");
        ExperimentalDeploymentManifest.Outcome tampered = ExperimentalDeploymentManifest.parse(
                read(new File(fixtures, "deployment_manifest_payload_tampered.json")));
        check("ExternalManifestPayloadTamperRejectTest", tampered.manifest != null
                && !ExperimentalDeploymentManifest.verifySignature(tampered.manifest, publicKey()),
                "signed payload changed to generation 8");
        ExperimentalDeploymentManifest.Outcome missingKey = ExperimentalDeploymentManifest.parse(
                read(new File(fixtures, "deployment_manifest_r11714e.json")));
        check("ExternalManifestUnconfiguredKeyFailClosedTest",
                !ExperimentalDeploymentManifest.verifySignature(missingKey.manifest, null),
                "null public key rejected");
        check("DeprecatedSelfHashPinUnusedTest",
                ApprovedBuildHashes.APPROVED_MANIFEST_SHA256.isEmpty()
                        && good.manifest != null
                        && ExperimentalDeploymentManifest.verifySignature(good.manifest, publicKey()),
                "empty APPROVED_MANIFEST_SHA256 does not block signed manifest");

        // Full controller with valid signed manifest still admits experimental.
        {
            Case c = prepare("valid", "deployment_manifest_r11714e.json");
            ExperimentalIntegrationController.Outcome o = eval(c);
            check("ControllerSignedManifestAdmitTest",
                    o.decision == KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100
                            && "ok".equals(o.manifestTrustError) && o.session != null
                            && o.session.authorized && !o.session.h4Authorized,
                    o.reason + "/" + o.manifestTrustError + "/" + (o.session == null ? "null" : o.session.status));
            check("ControllerH4StillClosedTest", o.session != null && !o.session.h4Authorized
                    && "authorized_restricted_guest_h4_closed".equals(o.session.status),
                    o.session == null ? "null" : o.session.status);
            deleteTree(c.base);
        }
        // Every signed-manifest failure falls back to the verified production kernel.
        String[][] failures = {
                {"deployment_manifest_bad_signature.json", "manifest_invalid"},
                {"deployment_manifest_payload_tampered.json", "manifest_invalid"},
                {"deployment_manifest_expired.json", "manifest_hash_not_approved"},
                {"deployment_manifest_bad_generation.json", "experiment_generation_invalid"},
                {"deployment_manifest_bad_host.json", "host_apk_hash_mismatch"},
                {"deployment_manifest_bad_kernel.json", "experimental_kernel_hash_mismatch"},
                {"deployment_manifest_bad_guest.json", "manifest_invalid"},
        };
        for (String[] f : failures) {
            Case c = prepare("fail-" + f[1], f[0]);
            ExperimentalIntegrationController.Outcome o = eval(c);
            boolean rejected = o.decision
                    == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                    && f[1].equals(o.reason) && o.selectedKernel != null
                    && o.selectedKernel.equals(c.prod);
            check("ControllerSignedManifestReject_" + f[1], rejected,
                    o.reason + "/trust=" + o.manifestTrustError);
            deleteTree(c.base);
        }
        // Missing external signed manifest -> fallback production even if legacy manifest is valid.
        {
            Case c = prepare("missing-signed", null);
            ExperimentalIntegrationController.Outcome o = eval(c);
            check("ControllerMissingSignedManifestFallbackTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "manifest_invalid".equals(o.reason) && o.selectedKernel.equals(c.prod),
                    o.reason + "/" + o.manifestTrustError);
            deleteTree(c.base);
        }
        // No test/embedded public key configured -> fail closed.
        {
            Case c = prepare("no-key", "deployment_manifest_r11714e.json");
            ExperimentalIntegrationController.Request r = request(c);
            r.manifestPublicKey = new byte[0]; // explicitly unconfigured key, no fallback
            ExperimentalIntegrationController.Outcome o = ExperimentalIntegrationController.evaluate(r);
            check("ControllerNoPublicKeyFailClosedTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "manifest_invalid".equals(o.reason)
                            && "manifest_public_key_unconfigured".equals(o.manifestTrustError),
                    o.reason + "/" + o.manifestTrustError);
            deleteTree(c.base);
        }
        // No token -> never reads/needs the experimental manifest; production default remains.
        {
            Case c = prepare("prod-default", null);
            new File(c.home, "experiment-auth.json").delete();
            ExperimentalIntegrationController.Outcome o = eval(c);
            check("ControllerProductionDefaultNoExperimentalFilesTest",
                    o.decision == KernelSelectionPolicy.Decision.RUN_PRODUCTION
                            && o.selectedKernel.equals(c.prod) && !o.tokenPresent,
                    o.reason);
            deleteTree(c.base);
        }

        // Independent kernel location verification.
        {
            Case c = prepare("kernel-store", "deployment_manifest_r11714e.json");
            String sha = HostRuntimeHash.sha256(c.kernel);
            ExperimentalKernelStore.Verify v =
                    ExperimentalKernelStore.verify(c.kernel.getParentFile(), sha);
            check("KernelStoreExactPathVerifyTest", v.ok, v.detail + "/" + v.detail);
            check("KernelStoreHashMismatchRejectTest",
                    !ExperimentalKernelStore.verify(c.kernel.getParentFile(), "0000000000000000000000000000000000000000000000000000000000000000").ok,
                    "wrong pin rejected");
            new File(c.kernel.getParentFile(), "other.so").delete();
            check("KernelStoreMissingRejectTest",
                    !ExperimentalKernelStore.verify(new File(c.base, "empty"), sha).ok,
                    "missing dir rejected");
            File outside = new File(c.base, "outside-kernel");
            Files.move(c.kernel.toPath(), outside.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Files.createSymbolicLink(c.kernel.toPath(), outside.toPath());
            check("KernelStoreNoSymlinkTest",
                    !ExperimentalKernelStore.verify(c.kernel.getParentFile(), sha).ok,
                    "symlink target rejected even with matching bytes");
            deleteTree(c.base);
        }
        // Tampered kernel bytes in place -> manifest binding rejection and production fallback.
        {
            Case c = prepare("tamper-kernel", "deployment_manifest_r11714e.json");
            write(c.kernel, "TAMPERED-EXPERIMENTAL-KERNEL\n");
            ExperimentalIntegrationController.Outcome o = eval(c);
            check("ControllerTamperedKernelFallbackTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && o.selectedKernel.equals(c.prod),
                    o.reason + "/" + o.manifestTrustError + "/" + o.kernelVerifyError);
            deleteTree(c.base);
        }
        // Test-key signed manifest for the real 1216 fixed hashes is parseable/verifiable offline only.
        {
            ExperimentalDeploymentManifest.Outcome realVec = ExperimentalDeploymentManifest.parse(
                    read(new File(fixtures, "deployment_manifest_r11714e_1216_testkey.json")));
            boolean ok = realVec.manifest != null
                    && ExperimentalDeploymentManifest.verifySignature(realVec.manifest, publicKey())
                    && "e3daa3e6a96f7cc3cce8b41d704eb6ff9dcd46681832694e709c6a65d1e0c7cc"
                        .equals(realVec.manifest.hostApkSha256)
                    && "2523da21e459248707c6f92e7666e6d7203bc0a27c5c7ce309fd491c2cbf03e0"
                        .equals(realVec.manifest.experimentalKernelSha256);
            check("Real1216HashesTestKeyManifestVectorTest", ok,
                    "TEST KEY ONLY; not a deployment authorization");
        }

        System.out.println("R11714E_HOST total=" + total + " passed=" + (total - failed)
                + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}