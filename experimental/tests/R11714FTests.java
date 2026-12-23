// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4F offline tests for the limited TEST_KEY_BUILD admission path.
package dev.idroid.panel;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class R11714FTests {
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

    private static final class Case {
        File base, home, guest, kernel, host, prod;
    }

    private static Case prepare(String tag, String signedFixture, long stateGen) throws Exception {
        Case c = new Case();
        c.base = Files.createTempDirectory("f18exp-r11714f-" + tag + "-").toFile();
        c.home = new File(c.base, "home");
        c.guest = new File(c.base, "guest");
        c.kernel = new File(c.base, "lib/libikernel_exp22g100.so");
        c.host = new File(c.base, "host.apk");
        c.prod = new File(c.base, "prod.so");
        new File(c.base, "lib").mkdirs();
        write(new File(c.home, "kernel-manifest-exp.json"),
                read(new File(fixtures, "manifest_r11714f_unit_legacy.json")));
        write(new File(c.home, "experiment-state.json"),
                "{\"experiment_generation\":" + stateGen + ",\"high_water\":" + stateGen + "}\n");
        write(c.kernel, "F18DROID-R117.1.4F-TEST-KERNEL\n");
        write(c.host, "F18DROID-R117.1.4F-TEST-HOST\n");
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
        r.ownerKeyConfigured = false;
        r.ownerPublicKey = null;
        r.manifestPublicKey = null; // use embedded TEST_DEPLOYMENT_PUBLIC_KEY_HEX
        r.nowEpochSeconds = 1798027200L;
        r.deviceSerial = "3B169C00P0B00000";
        r.sessionId = "r11714f-test-session";
        r.expectedProductionKernelSha = HostRuntimeHash.sha256(c.prod);
        r.expectedExperimentalKernelSha = HostRuntimeHash.sha256(c.kernel);
        r.procRoot = new File("/proc");
        return r;
    }

    public static void main(String[] args) throws Exception {
        fixtures = new File(args.length > 0 ? args[0] : "experimental/tests/fixtures");

        // Static build identity and H4/owner isolation.
        check("TestBuildFlagsAndOwnerFalseTest",
                ApprovedBuildHashes.TEST_KEY_BUILD
                        && ApprovedBuildHashes.VERSION_CODE == 1220
                        && "r117.1.4G-exp22g100-test".equals(ApprovedBuildHashes.VERSION_NAME)
                        && !ApprovedBuildHashes.OWNER_KEY_CONFIGURED
                        && ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX.isEmpty()
                        && !ApprovedBuildHashes.PRODUCTION_H4_GATE
                        && !ApprovedBuildHashes.EXPERIMENTAL_H4_DEFAULT
                        && ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX.length() == 64
                        && !ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX.equals(
                                ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX),
                "1220 TEST_KEY_BUILD; owner key unconfigured; H4 false");

        // Test-signed manifest admits without owner token, consumes nonce, increments generation.
        {
            Case c = prepare("admit", "deployment_manifest_r11714f_unit_gen1.json", 0L);
            ExperimentalIntegrationController.Outcome o =
                    ExperimentalIntegrationController.evaluate(request(c));
            check("TestManifestAdmitsWithoutOwnerTokenTest",
                    o.decision == KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100
                            && "experimental_admitted".equals(o.reason)
                            && "ok".equals(o.manifestTrustError)
                            && o.testManifestAdmission && o.testGeneration == 1
                            && o.session != null && o.session.authorized && !o.session.h4Authorized
                            && "test_manifest_admitted_h4_closed".equals(o.session.status),
                    o.reason + "/" + o.manifestTrustError + "/" + o.testAdmissionError + "/"
                            + (o.session == null ? "null" : o.session.status));
            check("TestManifestH4ClosedAndNoOwnerKeyTest",
                    o.session != null && !o.session.h4Authorized
                            && !ApprovedBuildHashes.OWNER_KEY_CONFIGURED
                            && !ApprovedBuildHashes.PRODUCTION_H4_GATE
                            && !ApprovedBuildHashes.EXPERIMENTAL_H4_DEFAULT,
                    "H4=false transport=false owner=false");
            long gen = new ExperimentGenerationStore(c.home).read();
            String nonces = read(new File(c.home, "experiment-test-nonces.txt"));
            String log = read(new File(c.home, "experiment-test-admission.log"));
            check("TestManifestConsumesNonceAndGenerationTest",
                    gen == 1L && nonces.contains("r11714f-unit-test-nonce-0001")
                            && log.contains("h4=false transport=false")
                            && log.contains("owner_key_configured=false")
                            && !new File(c.home, "experiment-auth.json").exists(),
                    "generation=" + gen + " nonce recorded; no owner token file");
            deleteTree(c.base);
        }

        // Replaying the same nonce with a fresh generation is rejected.
        {
            Case c = prepare("replay", "deployment_manifest_r11714f_unit_gen2_same_nonce.json", 1L);
            write(new File(c.home, "experiment-test-nonces.txt"), "r11714f-unit-test-nonce-0001\n");
            ExperimentalIntegrationController.Outcome o =
                    ExperimentalIntegrationController.evaluate(request(c));
            long gen = new ExperimentGenerationStore(c.home).read();
            check("TestManifestNonceReplayRejectTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "experimental_token_rejected".equals(o.reason)
                            && "test_nonce_replayed".equals(o.testAdmissionError)
                            && gen == 1L,
                    o.reason + "/" + o.testAdmissionError + "/gen=" + gen);
            deleteTree(c.base);
        }

        // Device serial mismatch rejects before any nonce/generation consumption.
        {
            Case c = prepare("serial", "deployment_manifest_r11714f_unit_gen1.json", 0L);
            ExperimentalIntegrationController.Request r = request(c);
            r.deviceSerial = "WRONG-SERIAL";
            ExperimentalIntegrationController.Outcome o =
                    ExperimentalIntegrationController.evaluate(r);
            long gen = new ExperimentGenerationStore(c.home).read();
            check("TestManifestDeviceSerialMismatchRejectTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "manifest_invalid".equals(o.reason)
                            && "manifest_device_serial_mismatch".equals(o.manifestTrustError)
                            && gen == 0L && !new File(c.home, "experiment-test-nonces.txt").exists(),
                    o.reason + "/" + o.manifestTrustError + "/gen=" + gen);
            deleteTree(c.base);
        }

        // Missing legacy manifest fails closed with no generation increment.
        {
            Case c = prepare("nolegacy", "deployment_manifest_r11714f_unit_gen1.json", 0L);
            new File(c.home, "kernel-manifest-exp.json").delete();
            ExperimentalIntegrationController.Outcome o =
                    ExperimentalIntegrationController.evaluate(request(c));
            long gen = new ExperimentGenerationStore(c.home).read();
            check("TestManifestLegacyManifestRequiredTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "manifest_invalid".equals(o.reason) && gen == 0L,
                    o.reason + "/" + o.manifestTrustError + "/gen=" + gen);
            deleteTree(c.base);
        }

        // Explicitly unconfigured key fails closed.
        {
            Case c = prepare("nokey", "deployment_manifest_r11714f_unit_gen1.json", 0L);
            ExperimentalIntegrationController.Request r = request(c);
            r.manifestPublicKey = new byte[0];
            ExperimentalIntegrationController.Outcome o =
                    ExperimentalIntegrationController.evaluate(r);
            check("TestManifestNoKeyFailClosedTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "manifest_invalid".equals(o.reason)
                            && "manifest_public_key_unconfigured".equals(o.manifestTrustError),
                    o.reason + "/" + o.manifestTrustError);
            deleteTree(c.base);
        }

        System.out.println("R11714F_HOST total=" + total + " passed=" + (total - failed)
                + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
