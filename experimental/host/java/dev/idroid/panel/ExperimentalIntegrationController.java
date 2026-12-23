// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/**
 * R117.1.4C Host-side experimental integration controller. It is called from
 * Kernel.boot / Kernel.launchKernel in the real application boot path. With no
 * experiment-auth.json it returns RUN_PRODUCTION without reading any
 * experiment-state, manifest or guest-identity file, so production boot is
 * independent of experimental artifacts.
 */
final class ExperimentalIntegrationController {
    static final class Request {
        File ios18Dir;
        File guestRoot;
        File hostApk;
        File productionKernel;
        File experimentalKernel;
        String packageName = "";
        int versionCode = -1;
        String versionName = "";
        String signerCertSha256 = "";
        boolean ownerKeyConfigured;
        byte[] ownerPublicKey;
        // Test/deployment override. Null means use ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX.
        byte[] manifestPublicKey;
        File nativeLibraryDir;
        long nowEpochSeconds;
        String deviceSerial = "";
        String sessionId = "";
        String expectedProductionKernelSha = ApprovedBuildHashes.PRODUCTION_KERNEL_SHA256;
        String expectedExperimentalKernelSha = ApprovedBuildHashes.EXPERIMENTAL_KERNEL_SHA256;
        String expectedManifestSha = null; // null: use ApprovedBuildHashes pin if set
        File procRoot = new File("/proc");
    }

    static final class Outcome {
        KernelSelectionPolicy.Decision decision = KernelSelectionPolicy.Decision.BLOCKED;
        String reason = "not_evaluated";
        File selectedKernel;
        String productionKernelSha = "";
        String experimentalKernelSha = "";
        String hostApkSha = "";
        String manifestSha = "";
        boolean tokenPresent;
        boolean experimentalRejected;
        String manifestTrustError = "";
        String kernelVerifyError = "";
        boolean testManifestAdmission;
        long testGeneration;
        String testAdmissionError = "";
        ExperimentSessionManager.BeginResult session;
    }

    private ExperimentalIntegrationController() { }

    private static String safeSha(File f) {
        try { return HostRuntimeHash.sha256(f); } catch (Exception e) { return ""; }
    }

    private static void logRejection(File ios18Dir, Outcome o) {
        if (ios18Dir == null) return;
        try {
            if (!ios18Dir.isDirectory()) return;
            String line = "event=experimental_rejected reason=" + o.reason
                    + " host_sha256=" + o.hostApkSha + " manifest_sha256=" + o.manifestSha
                    + " experimental_kernel_sha256=" + o.experimentalKernelSha + "\n";
            File log = new File(ios18Dir, "experiment-integration-rejections.log");
            try (FileOutputStream out = new FileOutputStream(log, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        } catch (Exception ignored) { }
    }


    private static void appendSync(File f, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f, true)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }

    private static void writeAtomic(File target, String text) throws IOException {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Consumes a one-time test nonce and increments the experiment generation. */
    private static String admitTestManifest(File ios18Dir, ExperimentalDeploymentManifest.Manifest sm,
                                            byte[] manifestKey, long currentGeneration) {
        if (!ApprovedBuildHashes.TEST_KEY_BUILD) return "test_key_build_required";
        byte[] expected = ExperimentalDeploymentManifest.hexBytes(
                ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX);
        if (expected == null || expected.length != 32 || manifestKey == null
                || !Arrays.equals(expected, manifestKey)) return "test_public_key_unconfigured";
        try {
            long cur = new ExperimentGenerationStore(ios18Dir).read();
            if (cur != currentGeneration) return "test_generation_changed";
            if (sm.guestGeneration != cur + 1) return "manifest_generation_mismatch";
            File nonceFile = new File(ios18Dir, "experiment-test-nonces.txt");
            if (nonceFile.length() > 65536) return "test_nonce_store_too_large";
            String existing = nonceFile.isFile() ? HostRuntimeHash.readText(nonceFile, 65536) : "";
            for (String line : existing.split("\n")) {
                if (line.trim().equals(sm.nonce)) return "test_nonce_replayed";
            }
            String updated = existing;
            if (!updated.isEmpty() && !updated.endsWith("\n")) updated += "\n";
            updated += sm.nonce + "\n";
            writeAtomic(nonceFile, updated);
            long next = new ExperimentGenerationStore(ios18Dir).nextGeneration();
            if (next != sm.guestGeneration) return "test_generation_state_error";
            String line = "event=test_manifest_admitted generation=" + next
                    + " device_serial=" + sm.deviceSerial + " nonce=" + sm.nonce
                    + " host_sha256=" + sm.hostApkSha256
                    + " experimental_kernel_sha256=" + sm.experimentalKernelSha256
                    + " purpose=" + sm.experimentPurpose
                    + " owner_key_configured=false h4=false transport=false\n";
            appendSync(new File(ios18Dir, "experiment-test-admission.log"), line);
            return "ok";
        } catch (IOException e) {
            return "test_admission_io_error";
        }
    }

    private static final class LocalGuest {
        boolean valid;
        String machine = "";
        String build = "";
        String darwin = "";
        static LocalGuest parse(File root) {
            LocalGuest g = new LocalGuest();
            GuestIdentity.Outcome gi = GuestIdentity.parse(root);
            g.valid = gi.valid;
            if (gi.valid) { g.machine = gi.machine; g.build = gi.build; g.darwin = gi.darwin; }
            return g;
        }
    }

    static Outcome evaluate(Request r) {
        Outcome o = new Outcome();
        o.productionKernelSha = safeSha(r == null ? null : r.productionKernel);
        boolean prodValid = r != null && !o.productionKernelSha.isEmpty()
                && o.productionKernelSha.equals(r.expectedProductionKernelSha);
        File tokenFile = r == null || r.ios18Dir == null ? null
                : new File(r.ios18Dir, "experiment-auth.json");
        o.tokenPresent = tokenFile != null && tokenFile.isFile();
        File signedFile = new File(r.ios18Dir, ExperimentalDeploymentManifest.FILE_NAME);
        // R117.1.4F limited test-build admission: when this is a TEST_KEY_BUILD and
        // no owner token exists, a signed deployment manifest in the experiment
        // directory is the admission input. It is validated by a dedicated test
        // public key; owner key remains unconfigured and H4/transport stay closed.
        boolean testManifestMode = ApprovedBuildHashes.TEST_KEY_BUILD && !o.tokenPresent
                && signedFile.isFile();

        KernelSelectionPolicy.Admission a = new KernelSelectionPolicy.Admission();
        a.productionKernelValid = prodValid;
        a.experimentalTokenPresent = o.tokenPresent || testManifestMode;
        if (!a.experimentalTokenPresent) {
            // Production path: do not read experimental manifest/state/token files.
            KernelSelectionPolicy.Evaluation ev = KernelSelectionPolicy.decide(a);
            o.decision = ev.decision;
            o.reason = ev.reason;
            if (prodValid) o.selectedKernel = r.productionKernel;
            return o;
        }

        o.experimentalKernelSha = safeSha(r.experimentalKernel);
        o.hostApkSha = safeSha(r.hostApk);
        File manifestFile = new File(r.ios18Dir, "kernel-manifest-exp.json");
        String manifestJson = null;
        try {
            if (manifestFile.isFile() && manifestFile.length() <= 16384) {
                manifestJson = HostRuntimeHash.readText(manifestFile, 16384);
                o.manifestSha = HostRuntimeHash.sha256(manifestFile);
            }
        } catch (Exception e) {
            o.manifestSha = "";
        }

        ExperimentalBuildProfile.ManifestOutcome mo =
                manifestJson == null ? null : ExperimentalBuildProfile.parseManifest(manifestJson);
        ExperimentalBuildProfile.Manifest m = mo == null ? null : mo.manifest;
        boolean legacyParsed = m != null;
        boolean legacyHostOk = m != null && o.hostApkSha.length() == 64
                && o.hostApkSha.equals(m.hostSha256);
        boolean legacyKernelOk = m != null && o.experimentalKernelSha.length() == 64
                && o.experimentalKernelSha.equals(m.kernelSha256);

        // R117.1.4E Stage 2: the external Ed25519-signed deployment manifest is
        // the trust anchor. The APK never embeds this manifest's own SHA-256.
        String signedJson = null;
        try {
            if (signedFile.isFile() && signedFile.length() <= 16384)
                signedJson = HostRuntimeHash.readText(signedFile, 16384);
        } catch (Exception e) {
            signedJson = null;
        }
        ExperimentalDeploymentManifest.Outcome signedOutcome =
                signedJson == null ? null : ExperimentalDeploymentManifest.parse(signedJson);
        long currentGeneration = -1;
        try {
            currentGeneration = new ExperimentGenerationStore(r.ios18Dir).read();
        } catch (Exception e) {
            currentGeneration = -1;
        }
        byte[] manifestKey;
        if (r.manifestPublicKey != null) {
            manifestKey = r.manifestPublicKey;
        } else if (ApprovedBuildHashes.TEST_KEY_BUILD
                && ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX != null
                && !ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX.isEmpty()) {
            manifestKey = ExperimentalDeploymentManifest.hexBytes(
                    ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX);
        } else if (ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX != null
                && !ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX.isEmpty()) {
            manifestKey = ExperimentalDeploymentManifest.hexBytes(
                    ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX);
        } else {
            manifestKey = null;
        }
        boolean signedParsed = signedOutcome != null && signedOutcome.manifest != null;
        ExperimentalDeploymentManifest.Manifest sm = signedParsed ? signedOutcome.manifest : null;
        boolean sigOk = signedParsed && ExperimentalDeploymentManifest.verifySignature(sm, manifestKey);
        if (sigOk) signedOutcome.signatureVerified = true;
        LocalGuest lg = LocalGuest.parse(r.guestRoot);
        boolean expiryOk = signedParsed && r.nowEpochSeconds > 0 && r.nowEpochSeconds <= sm.expiresEpoch;
        boolean targetOk = signedParsed
                && ApprovedBuildHashes.TARGET_MACHINE.equals(sm.guestMachine)
                && ApprovedBuildHashes.TARGET_OS_BUILD.equals(sm.guestOsBuild)
                && ApprovedBuildHashes.TARGET_DARWIN.equals(sm.guestDarwin);
        boolean signedGuestOk = signedParsed && lg.valid
                && sm.guestMachine.equals(lg.machine) && sm.guestOsBuild.equals(lg.build)
                && sm.guestDarwin.equals(lg.darwin);
        boolean signedHostOk = signedParsed && o.hostApkSha.length() == 64
                && o.hostApkSha.equals(sm.hostApkSha256);
        boolean signedKernelOk = signedParsed && o.experimentalKernelSha.length() == 64
                && o.experimentalKernelSha.equals(sm.experimentalKernelSha256);
        boolean signedSerialOk = signedParsed
                && r.deviceSerial != null && !r.deviceSerial.isEmpty()
                && r.deviceSerial.equals(sm.deviceSerial);
        boolean signedGenOk = signedParsed && currentGeneration >= 0
                && sm.guestGeneration == currentGeneration + 1;
        String signedErr = !signedParsed ? (signedOutcome == null ? "manifest_missing" : signedOutcome.error)
                : manifestKey == null || manifestKey.length != 32 ? "manifest_public_key_unconfigured"
                : !sigOk ? "manifest_signature_invalid"
                : !expiryOk ? "manifest_expired"
                : !targetOk ? "manifest_guest_target_mismatch"
                : !signedGuestOk ? "manifest_guest_identity_mismatch"
                : !signedSerialOk ? "manifest_device_serial_mismatch"
                : !signedHostOk ? "host_apk_hash_mismatch"
                : !signedKernelOk ? "experimental_kernel_hash_mismatch"
                : !signedGenOk ? "manifest_generation_mismatch" : "ok";
        o.manifestTrustError = signedErr;
        a.manifestValid = legacyParsed && signedParsed && sigOk && targetOk && signedSerialOk;
        // Signature + freshness passed.
        a.manifestHashApproved = a.manifestValid && expiryOk;
        boolean candidatePathOk = o.experimentalKernelSha.length() == 64
                && o.experimentalKernelSha.equals(r.expectedExperimentalKernelSha);
        if (r.nativeLibraryDir != null) {
            ExperimentalKernelStore.Verify kv =
                    ExperimentalKernelStore.verify(r.nativeLibraryDir, r.expectedExperimentalKernelSha);
            candidatePathOk = kv.ok;
            o.kernelVerifyError = kv.detail;
            if (kv.sha256.length() == 64) o.experimentalKernelSha = kv.sha256;
        } else {
            o.kernelVerifyError = "nativeLibraryDir_missing";
            candidatePathOk = false;
        }
        a.experimentalCandidatePresent = candidatePathOk;
        a.hostApkHashMatchesManifest = legacyHostOk && signedHostOk;
        a.experimentalKernelHashMatchesManifest = candidatePathOk && legacyKernelOk && signedKernelOk;
        a.hostApkIdentityValid = ApprovedBuildHashes.PACKAGE_NAME.equals(r.packageName)
                && ApprovedBuildHashes.VERSION_CODE == r.versionCode
                && ApprovedBuildHashes.VERSION_NAME.equals(r.versionName)
                && ApprovedBuildHashes.PREVIEW_CERT_SHA256.equals(r.signerCertSha256);
        a.guestIdentityValid = lg.valid && signedGuestOk;
        a.experimentalProfileKnown = lg.valid && GuestIdentity.TARGET_BUILD.equals(lg.build);
        a.generationValid = signedGenOk;

        if (a.experimentalCandidatePresent && a.manifestValid && a.manifestHashApproved
                && a.hostApkHashMatchesManifest && a.experimentalKernelHashMatchesManifest
                && a.hostApkIdentityValid && a.guestIdentityValid && a.generationValid) {
            String sid = (r.sessionId == null || r.sessionId.isEmpty())
                    ? "r117.1.4c-" + r.nowEpochSeconds : r.sessionId;
            if (testManifestMode && !o.tokenPresent) {
                String testErr = admitTestManifest(r.ios18Dir, sm, manifestKey, currentGeneration);
                o.testAdmissionError = testErr;
                if ("ok".equals(testErr)) {
                    ExperimentSessionManager.BeginResult br = new ExperimentSessionManager.BeginResult();
                    br.authorized = true;
                    br.h4Authorized = false;
                    br.status = "test_manifest_admitted_h4_closed";
                    br.detail = "signed test deployment manifest admitted; H4/transport closed";
                    br.sessionId = sid;
                    br.generation = sm.guestGeneration;
                    o.session = br;
                    o.testManifestAdmission = true;
                    o.testGeneration = sm.guestGeneration;
                    a.tokenAuthorized = true;
                }
            } else {
                ExperimentSessionManager manager = new ExperimentSessionManager(
                        r.ios18Dir, r.ownerKeyConfigured, r.ownerPublicKey, false);
                ExperimentSessionManager.BeginResult br = manager.beginSession(sid, lg.build,
                        lg.machine, lg.build, lg.darwin, o.experimentalKernelSha,
                        o.hostApkSha, manifestJson, r.nowEpochSeconds);
                o.session = br;
                a.tokenAuthorized = br.authorized;
            }
        }

        KernelSelectionPolicy.Evaluation ev = KernelSelectionPolicy.decide(a);
        o.decision = ev.decision;
        o.reason = ev.reason;
        o.experimentalRejected = ev.experimentalRejected;
        if (ev.decision == KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100) {
            o.selectedKernel = r.experimentalKernel;
        } else if (ev.decision == KernelSelectionPolicy.Decision.RUN_PRODUCTION
                || ev.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION) {
            o.selectedKernel = r.productionKernel;
        }
        if (o.experimentalRejected) logRejection(r.ios18Dir, o);
        return o;
    }
}