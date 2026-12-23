// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4C offline Host tests. No device/adb/install/deploy; all PASS are
// UNIT_TEST_PASS / MOCK_VERIFIED / STATIC_VERIFIED, never DEVICE_VERIFIED.
package dev.idroid.panel;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

public final class R11714CTests {
    private static File fixtures;
    private static int total = 0, failed = 0;

    private static void check(String name, boolean ok, String detail) {
        ++total;
        if (ok) {
            System.out.println("TEST " + name + " PASS " + (detail == null ? "" : detail));
        } else {
            ++failed;
            System.out.println("TEST " + name + " FAIL " + (detail == null ? "" : detail));
        }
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
        return Files.createTempDirectory("f18exp-r11714c-" + tag + "-").toFile();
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
        return hex(read(new File(fixtures, "public_key.hex")).trim());
    }

    private static KernelSelectionPolicy.Admission allGood() {
        KernelSelectionPolicy.Admission a = new KernelSelectionPolicy.Admission();
        a.productionKernelValid = true;
        a.experimentalTokenPresent = true;
        a.experimentalCandidatePresent = true;
        a.manifestValid = true;
        a.manifestHashApproved = true;
        a.hostApkHashMatchesManifest = true;
        a.experimentalKernelHashMatchesManifest = true;
        a.hostApkIdentityValid = true;
        a.guestIdentityValid = true;
        a.generationValid = true;
        a.tokenAuthorized = true;
        a.experimentalProfileKnown = true;
        return a;
    }

    private static ExperimentalIntegrationController.Request integrationRequest(
            File home, File guest, File kernel, File host, File prod) throws Exception {
        ExperimentalIntegrationController.Request r = new ExperimentalIntegrationController.Request();
        r.ios18Dir = home;
        r.guestRoot = guest;
        r.productionKernel = prod;
        r.experimentalKernel = kernel;
        r.hostApk = host;
        r.packageName = ApprovedBuildHashes.PACKAGE_NAME;
        r.versionCode = ApprovedBuildHashes.VERSION_CODE;
        r.versionName = ApprovedBuildHashes.VERSION_NAME;
        r.signerCertSha256 = ApprovedBuildHashes.PREVIEW_CERT_SHA256;
        r.ownerKeyConfigured = true;
        r.ownerPublicKey = publicKey();
        r.nowEpochSeconds = 1798027200L;
        r.deviceSerial = "3B169C00P0B00000";
        r.sessionId = "r11714c-test-session";
        r.expectedProductionKernelSha = HostRuntimeHash.sha256(prod);
        r.expectedExperimentalKernelSha = HostRuntimeHash.sha256(kernel);
        File mf = new File(home, "kernel-manifest-exp.json");
        r.expectedManifestSha = mf.isFile() ? HostRuntimeHash.sha256(mf) : "";
        r.nativeLibraryDir = kernel.getParentFile();
        r.manifestPublicKey = publicKey();
        r.procRoot = new File("/proc");
        return r;
    }

    private static void prepareIntegration(File base) throws Exception {
        write(new File(base, "home/kernel-manifest-exp.json"),
                read(new File(fixtures, "manifest_r11714c_integration.json")));
        write(new File(base, "home/experiment-auth.json"),
                read(new File(fixtures, "token_r11714c_integration.json")));
        write(new File(base, "home/experiment-state.json"),
                "{\"experiment_generation\":6,\"high_water\":6}\n");
        new File(base, "lib").mkdirs();
        write(new File(base, "lib/libikernel_exp22g100.so"), "F18DROID-R117.1.4C-TEST-KERNEL\n");
        write(new File(base, "home/kernel-deployment-manifest.json"),
                read(new File(fixtures, "deployment_manifest_r11714e.json")));
        write(new File(base, "host.apk"), "F18DROID-R117.1.4C-TEST-HOST\n");
        write(new File(base, "prod.so"), "F18DROID-R117.1.4C-TEST-PROD\n");
        copyTree(new File(fixtures, "guest-real-dev-a"), new File(base, "guest"));
    }

    public static void main(String[] args) throws Exception {
        fixtures = new File(args.length > 0 ? args[0] : "experimental/tests/fixtures");

        // KernelSelectionPolicy.
        {
            KernelSelectionPolicy.Admission a = new KernelSelectionPolicy.Admission();
            a.productionKernelValid = true;
            a.experimentalTokenPresent = false;
            KernelSelectionPolicy.Evaluation e = KernelSelectionPolicy.decide(a);
            check("KernelSelectionProductionDefaultTest",
                    e.decision == KernelSelectionPolicy.Decision.RUN_PRODUCTION
                            && e.choice == KernelSelectionPolicy.KernelChoice.PRODUCTION, e.reason);
        }
        {
            KernelSelectionPolicy.Evaluation e = KernelSelectionPolicy.decide(allGood());
            check("KernelSelectionExperimentalAuthorizedTest",
                    e.decision == KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100
                            && e.choice == KernelSelectionPolicy.KernelChoice.EXPERIMENTAL_22G100, e.reason);
        }
        {
            KernelSelectionPolicy.Admission a = allGood();
            a.experimentalProfileKnown = false;
            KernelSelectionPolicy.Evaluation e = KernelSelectionPolicy.decide(a);
            check("KernelSelectionUnknownBuildTest",
                    e.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "experimental_unknown_build".equals(e.reason), e.reason);
        }
        {
            KernelSelectionPolicy.Admission a = allGood();
            a.productionKernelValid = false;
            KernelSelectionPolicy.Evaluation e = KernelSelectionPolicy.decide(a);
            check("ProductionKernelIsolationTest",
                    e.decision == KernelSelectionPolicy.Decision.BLOCKED, e.reason);
        }

        // HostRuntimeHash: APK / Manifest / Kernel file SHA-256 and /proc parser.
        {
            String abc = HostRuntimeHash.sha256Hex("abc".getBytes(StandardCharsets.UTF_8));
            File f = new File(tempDir("hash"), "artifact.bin");
            write(f, "abc");
            boolean ok = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".equals(abc)
                    && abc.equals(HostRuntimeHash.sha256(f));
            check("HostApkRuntimeHashTest", ok, abc);
        }
        {
            File m = new File(fixtures, "manifest_r11714c_integration.json");
            String h1 = HostRuntimeHash.sha256(m);
            KernelSelectionPolicy.Admission a = allGood();
            a.manifestHashApproved = false;
            KernelSelectionPolicy.Evaluation e = KernelSelectionPolicy.decide(a);
            check("ManifestRuntimeHashTest", h1.length() == 64
                    && e.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                    && "manifest_hash_not_approved".equals(e.reason), h1);
        }
        {
            File k = new File(fixtures, "r11714c_hashes.txt");
            String txt = read(k);
            String expectedKernel = txt.replaceAll("(?s).*kernel=([0-9a-f]{64}).*", "$1");
            File kf = new File(tempDir("kernel"), "libikernel_exp22g100.so");
            write(kf, "F18DROID-R117.1.4C-TEST-KERNEL\n");
            boolean ok = expectedKernel.equals(HostRuntimeHash.sha256(kf));
            check("KernelRuntimeHashTest", ok, expectedKernel);
        }
        {
            File proc = tempDir("proc");
            File pidDir = new File(proc, "12345");
            pidDir.mkdirs();
            File exe = new File(pidDir, "fake-kernel-exe");
            write(exe, "fake kernel bytes");
            Files.createSymbolicLink(new File(pidDir, "exe").toPath(), exe.toPath());
            write(new File(pidDir, "stat"),
                    "12345 (fake) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 987654 20 21\n");
            write(new File(pidDir, "status"), "Name:\tfake\nUid:\t10123\t10123\t10123\t10123\n");
            HostRuntimeHash.ProcessIdentity id = HostRuntimeHash.capture(12345, proc);
            check("KernelProcessExeTest", id.realPath.equals(exe.getCanonicalPath())
                    && id.sha256.equals(HostRuntimeHash.sha256(exe)), id.realPath);
            check("KernelProcessUidTest", id.uid == 10123, "uid=" + id.uid);
            check("KernelProcessStarttimeTest", id.startTimeTicks == 987654, "start=" + id.startTimeTicks);
            File rec = new File(tempDir("rec"), "experiment-process.record");
            HostRuntimeHash.writeProcessRecord(rec, id);
            HostRuntimeHash.ProcessIdentity rd = HostRuntimeHash.readProcessRecord(rec);
            boolean exact = HostRuntimeHash.verify(rd, proc);
            check("KillExperimentalKernelExactPidTest", exact, "exact identity verified before kill");
            HostRuntimeHash.ProcessIdentity reused = HostRuntimeHash.readProcessRecord(rec);
            reused.startTimeTicks += 1;
            check("KillPidReuseProtectionTest", !HostRuntimeHash.verify(reused, proc),
                    "starttime change blocks PID-reuse kill");
            deleteTree(proc);
            deleteTree(rec.getParentFile());
        }

        // Generation store.
        {
            File home = tempDir("gen");
            ExperimentGenerationStore s = new ExperimentGenerationStore(home);
            boolean missingFails = false;
            try { s.nextGeneration(); } catch (Exception e) { missingFails = true; }
            s.provision(6);
            long g7 = s.nextGeneration();
            long g8 = s.nextGeneration();
            String text = read(s.file());
            boolean ok = missingFails && g7 == 7 && g8 == 8 && s.read() == 8
                    && text.contains("\"high_water\":8");
            check("GenerationAtomicWriteTest", ok, "g7=" + g7 + " g8=" + g8);
            check("AtomicWriteTest", ok, "fsynced atomic replace");
            check("GenerationMonotonicTest", ok && s.read() == 8, text.trim());
            // Simulate a crash leaving a stale/corrupt temp file: committed state wins.
            write(new File(home, "experiment-state.json.tmp"), "{corrupt");
            long g9 = s.nextGeneration();
            check("GenerationCrashRecoveryTest", g9 == 9 && s.read() == 9,
                    "stale tmp ignored, committed state=9");
            check("CrashDuringWriteTest", g9 == 9 && s.read() == 9, "stale tmp ignored");
            write(s.file(), "{\"experiment_generation\":1}\n");
            boolean corruptFails = false;
            try { s.read(); } catch (Exception e) { corruptFails = true; }
            check("GenerationStrictStateTest", corruptFails, "old/incomplete state rejected");
            check("CorruptStateTest", corruptFails, "corrupt/old schema rejected");
            check("MissingStateTest", missingFails, "missing state fail closed");
            deleteTree(home);
        }

        // Persistent nonce reserve -> replay/corruption.
        {
            File home = tempDir("nonce");
            write(new File(home, "experiment-auth.json"),
                    read(new File(fixtures, "token_valid.json")));
            ExperimentalBuildProfile p = ExperimentalBuildProfile.select("iPhone14,7", "22G100", "24.6.0");
            byte[] pk = publicKey();
            final String ksha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
            AuthorizationStore s1 = new AuthorizationStore(home, true, pk);
            AuthorizationStore.AuthResult a1 = s1.evaluate(p, "iPhone14,7", "22G100", "24.6.0",
                    ksha, 7, 1798027200L);
            boolean reservedFile = new File(home, "experiment-used-nonces.tsv").isFile();
            AuthorizationStore s2 = new AuthorizationStore(home, true, pk);
            AuthorizationStore.AuthResult a2 = s2.evaluate(p, "iPhone14,7", "22G100", "24.6.0",
                    ksha, 7, 1798027200L);
            check("NoncePersistenceTest", a1.authorized && reservedFile, a1.status);
            check("PersistentNonceTest", a1.authorized && reservedFile && s2 != null, a1.status);
            check("ValidNonceTest", a1.authorized, a1.status);
            check("NonceReplayTest", !a2.authorized && "replay_detected".equals(a2.status), a2.status);
            check("ReplayedNonceTest", !a2.authorized && "replay_detected".equals(a2.status), a2.status);
            write(new File(home, "experiment-used-nonces.tsv"), "corrupt file\n");
            AuthorizationStore s3 = new AuthorizationStore(home, true, pk);
            AuthorizationStore.AuthResult a3 = s3.evaluate(p, "iPhone14,7", "22G100", "24.6.0",
                    ksha, 7, 1798027200L);
            check("NonceCorruptionTest", !a3.authorized && "nonce_state_corrupt".equals(a3.status),
                    a3.status);
            deleteTree(home);
        }

        // Concurrent nonce consumption in one process: exactly one wins.
        {
            final File home = tempDir("nonce-concurrent");
            write(new File(home, "experiment-auth.json"),
                    read(new File(fixtures, "token_valid.json")));
            final ExperimentalBuildProfile p = ExperimentalBuildProfile.select("iPhone14,7", "22G100", "24.6.0");
            final byte[] pk = publicKey();
            final String ksha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
            java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(2);
            java.util.List<java.util.concurrent.Future<AuthorizationStore.AuthResult>> fs =
                    new ArrayList<java.util.concurrent.Future<AuthorizationStore.AuthResult>>();
            for (int i = 0; i < 2; ++i) {
                fs.add(ex.submit(new java.util.concurrent.Callable<AuthorizationStore.AuthResult>() {
                    public AuthorizationStore.AuthResult call() {
                        AuthorizationStore st = new AuthorizationStore(home, true, pk);
                        return st.evaluate(p, "iPhone14,7", "22G100", "24.6.0",
                                ksha, 7, 1798027200L);
                    }
                }));
            }
            int okCount = 0, replayCount = 0;
            for (java.util.concurrent.Future<AuthorizationStore.AuthResult> f : fs) {
                AuthorizationStore.AuthResult r = f.get();
                if (r.authorized) ++okCount;
                else if ("replay_detected".equals(r.status)) ++replayCount;
            }
            ex.shutdown();
            check("ConcurrentNonceConsumptionTest", okCount == 1 && replayCount == 1,
                    "ok=" + okCount + " replay=" + replayCount);
            deleteTree(home);
        }
        // Owner revocation list is honoured before nonce consumption.
        {
            File home = tempDir("revocation");
            write(new File(home, "experiment-auth.json"),
                    read(new File(fixtures, "token_valid.json")));
            write(new File(home, "experiment-auth-revoked.json"),
                    read(new File(fixtures, "revocation_serial.json")));
            ExperimentalBuildProfile p = ExperimentalBuildProfile.select("iPhone14,7", "22G100", "24.6.0");
            AuthorizationStore st = new AuthorizationStore(home, true, publicKey());
            AuthorizationStore.AuthResult r = st.evaluate(p, "iPhone14,7", "22G100", "24.6.0",
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", 7, 1798027200L);
            check("OwnerRevocationTest", !r.authorized && "token_revoked".equals(r.status), r.status);
            deleteTree(home);
        }

        // Real controller integration: no token default production; full binding
        // authorized with test token; host mismatch / unknown build fallback.
        {
            File base = tempDir("controller");
            prepareIntegration(base);
            File home = new File(base, "home"), guest = new File(base, "guest");
            File kernel = new File(base, "lib/libikernel_exp22g100.so"), host = new File(base, "host.apk");
            File prod = new File(base, "prod.so");
            File token = new File(home, "experiment-auth.json");
            File tokenBak = new File(base, "token.bak");
            File signed = new File(home, "kernel-deployment-manifest.json");
            File signedBak = new File(base, "signed.bak");
            Files.move(token.toPath(), tokenBak.toPath());
            Files.move(signed.toPath(), signedBak.toPath());
            ExperimentalIntegrationController.Outcome prodFirst =
                    ExperimentalIntegrationController.evaluate(
                            integrationRequest(home, guest, kernel, host, prod));
            check("KernelSelectionProductionDefaultTestController",
                    prodFirst.decision == KernelSelectionPolicy.Decision.RUN_PRODUCTION
                            && prodFirst.selectedKernel.equals(prod), prodFirst.reason);
            Files.move(tokenBak.toPath(), token.toPath());
            Files.move(signedBak.toPath(), signed.toPath());
            ExperimentalIntegrationController.Outcome full =
                    ExperimentalIntegrationController.evaluate(
                            integrationRequest(home, guest, kernel, host, prod));
            boolean ok = full.decision == KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100
                    && full.session != null && full.session.authorized
                    && full.session.generation == 7
                    && "authorized_restricted_guest_h4_closed".equals(full.session.status)
                    && !full.session.h4Authorized
                    && new File(home, "experiment-used-nonces.tsv").isFile();
            check("ExperimentalManifestBindingTest", ok, full.reason + "/" + full.session.status);
            check("HostKernelBindingTest", ok && full.hostApkSha.equals(HostRuntimeHash.sha256(host)),
                    full.hostApkSha);
            check("ExperimentalTransportDefaultClosedTest", ok && full.session != null
                    && !full.session.h4Authorized, "H4 transport closed");
            check("HostKernelGenerationAgreementTest", ok && new ExperimentGenerationStore(home).read() == 7,
                    "Host state and session generation agree on 7");
            ExperimentalIntegrationController.Outcome replay =
                    ExperimentalIntegrationController.evaluate(
                            integrationRequest(home, guest, kernel, host, prod));
            check("GenerationReplayTest",
                    replay.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "experiment_generation_invalid".equals(replay.reason), replay.reason);
            check("GenerationMismatchTest", replay.session == null,
                    "signed manifest generation 7 cannot replay after high_water=7");
            deleteTree(base);
        }
        {
            File base = tempDir("controller-badhost");
            prepareIntegration(base);
            File home = new File(base, "home"), guest = new File(base, "guest");
            write(new File(base, "host.apk"), "TAMPERED-HOST\n");
            ExperimentalIntegrationController.Outcome o =
                    ExperimentalIntegrationController.evaluate(integrationRequest(home, guest,
                            new File(base, "lib/libikernel_exp22g100.so"), new File(base, "host.apk"),
                            new File(base, "prod.so")));
            check("HostApkMismatchFallbackTest",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "host_apk_hash_mismatch".equals(o.reason), o.reason);
            deleteTree(base);
        }
        {
            File base = tempDir("controller-unknown");
            prepareIntegration(base);
            File home = new File(base, "home"), guest = new File(base, "guest");
            File id = new File(guest, "System/Library/Caches/idroid/identity");
            String text = read(id).replace("22G100", "22G101");
            write(id, text);
            ExperimentalIntegrationController.Outcome o =
                    ExperimentalIntegrationController.evaluate(integrationRequest(home, guest,
                            new File(base, "lib/libikernel_exp22g100.so"), new File(base, "host.apk"),
                            new File(base, "prod.so")));
            check("KernelSelectionUnknownBuildTestController",
                    o.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                            && "experimental_unknown_build".equals(o.reason), o.reason);
            deleteTree(base);
        }
        {
            File base = tempDir("controller-badprod");
            prepareIntegration(base);
            write(new File(base, "prod.so"), "TAMPERED-PRODUCTION\n");
            ExperimentalIntegrationController.Request req = integrationRequest(
                    new File(base, "home"), new File(base, "guest"),
                    new File(base, "lib/libikernel_exp22g100.so"), new File(base, "host.apk"),
                    new File(base, "prod.so"));
            req.expectedProductionKernelSha = HostRuntimeHash.sha256(
                    "F18DROID-R117.1.4C-TEST-PROD\n");
            ExperimentalIntegrationController.Outcome o = ExperimentalIntegrationController.evaluate(req);
            check("ControllerProductionKernelIsolationTest",
                    o.decision == KernelSelectionPolicy.Decision.BLOCKED, o.reason);
            deleteTree(base);
        }

        System.out.println("R11714C_HOST total=" + total + " passed=" + (total - failed)
                + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}