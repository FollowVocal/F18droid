// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * R117-CAMERA-04 offline production-kernel gate tests.
 *
 * Compiled against the build-generated ApprovedBuildHashes copy (never the fail-closed
 * repository placeholder). No Android device, adb or Guest process is used.
 */
final class R117Camera04GateTests {
    private static final List<String> failures = new ArrayList<>();
    private static int checks = 0;

    private static void check(String name, boolean ok, String detail) {
        checks++;
        System.out.println("TEST " + name + " " + (ok ? "PASS" : "FAIL") + " " + detail);
        if (!ok) failures.add(name + ": " + detail);
    }

    private static ExperimentalIntegrationController.Request baseRequest(
            File ios18Dir, File guestRoot, File hostApk, File productionKernel) {
        ExperimentalIntegrationController.Request r = new ExperimentalIntegrationController.Request();
        r.ios18Dir = ios18Dir;
        r.guestRoot = guestRoot;
        r.hostApk = hostApk;
        r.productionKernel = productionKernel;
        r.packageName = ApprovedBuildHashes.PACKAGE_NAME;
        r.versionCode = ApprovedBuildHashes.VERSION_CODE;
        r.versionName = ApprovedBuildHashes.VERSION_NAME;
        r.signerCertSha256 = ApprovedBuildHashes.PREVIEW_CERT_SHA256;
        r.ownerKeyConfigured = ApprovedBuildHashes.OWNER_KEY_CONFIGURED;
        r.ownerPublicKey = null;
        r.expectedProductionKernelSha = ApprovedBuildHashes.PRODUCTION_KERNEL_SHA256;
        r.expectedExperimentalKernelSha = ApprovedBuildHashes.EXPERIMENTAL_KERNEL_SHA256;
        return r;
    }

    private static void write(File f, byte[] data) throws Exception {
        File p = f.getParentFile();
        if (p != null) p.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
            out.getFD().sync();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 6) {
            System.err.println("usage: R117Camera04GateTests <newKernel> <mismatchKernel> <missingKernel> "
                    + "<oldKernel> <oldSha256> <tempDir>");
            System.exit(2);
        }
        File newKernel = new File(args[0]);
        File mismatchKernel = new File(args[1]);
        File missingKernel = new File(args[2]);
        File oldKernel = new File(args[3]);
        String oldSha = args[4];
        File temp = new File(args[5]);
        temp.mkdirs();
        File ios18 = new File(temp, "ios18");
        File guestRoot = new File(temp, "guest-root");
        ios18.mkdirs();
        guestRoot.mkdirs();
        File hostApk = new File(temp, "host-dummy.apk");
        write(hostApk, "host-apk-identity-fixture".getBytes("UTF-8"));
        File experimentDir = new File(temp, "native-lib-experiment");
        experimentDir.mkdirs();
        File fakeExp = new File(experimentDir, ExperimentalKernelStore.EXPERIMENTAL_NAME);
        write(fakeExp, "unauthorized-experimental-kernel-fixture".getBytes("UTF-8"));

        String whitelist = ApprovedBuildHashes.PRODUCTION_KERNEL_SHA256;
        check("GateA_WhitelistGeneratedNonEmpty",
                whitelist != null && whitelist.matches("[0-9a-f]{64}"),
                "PRODUCTION_KERNEL_SHA256=" + whitelist);

        // Test A: matching kernel + compiled generated whitelist -> RUN_PRODUCTION.
        ExperimentalIntegrationController.Outcome a = ExperimentalIntegrationController.evaluate(
                baseRequest(ios18, guestRoot, hostApk, newKernel));
        check("GateA_MatchingHash_RunProduction",
                a.decision == KernelSelectionPolicy.Decision.RUN_PRODUCTION
                        && newKernel.equals(a.selectedKernel)
                        && whitelist.equals(a.productionKernelSha),
                "decision=" + a.decision + " reason=" + a.reason + " sha=" + a.productionKernelSha);

        // Test B: different kernel bytes + same whitelist -> BLOCKED production_kernel_invalid.
        ExperimentalIntegrationController.Outcome b = ExperimentalIntegrationController.evaluate(
                baseRequest(ios18, guestRoot, hostApk, mismatchKernel));
        check("GateB_MismatchedHash_Blocked",
                b.decision == KernelSelectionPolicy.Decision.BLOCKED
                        && "production_kernel_invalid".equals(b.reason)
                        && b.selectedKernel == null,
                "decision=" + b.decision + " reason=" + b.reason + " sha=" + b.productionKernelSha);

        // Test C: missing kernel -> BLOCKED production_kernel_invalid.
        ExperimentalIntegrationController.Outcome c = ExperimentalIntegrationController.evaluate(
                baseRequest(ios18, guestRoot, hostApk, missingKernel));
        check("GateC_MissingKernel_Blocked",
                c.decision == KernelSelectionPolicy.Decision.BLOCKED
                        && "production_kernel_invalid".equals(c.reason)
                        && c.selectedKernel == null,
                "decision=" + c.decision + " reason=" + c.reason);

        // Offline phase-7 combination 5: historical R0200 kernel + its historical whitelist.
        ExperimentalIntegrationController.Request oldReq =
                baseRequest(ios18, guestRoot, hostApk, oldKernel);
        oldReq.expectedProductionKernelSha = oldSha;
        ExperimentalIntegrationController.Outcome oldOk = ExperimentalIntegrationController.evaluate(oldReq);
        check("GateF_R0200HistoricalCombo_RunProduction",
                oldOk.decision == KernelSelectionPolicy.Decision.RUN_PRODUCTION
                        && oldKernel.equals(oldOk.selectedKernel)
                        && oldSha.equals(oldOk.productionKernelSha),
                "expected_old=" + oldSha + " decision=" + oldOk.decision + " reason=" + oldOk.reason);

        // Old R0200 kernel against the new generated whitelist must be blocked.
        ExperimentalIntegrationController.Outcome oldAgainstNew = ExperimentalIntegrationController.evaluate(
                baseRequest(ios18, guestRoot, hostApk, oldKernel));
        check("GateG_OldKernelAgainstNewWhitelist_Blocked",
                oldAgainstNew.decision == KernelSelectionPolicy.Decision.BLOCKED
                        && "production_kernel_invalid".equals(oldAgainstNew.reason),
                "decision=" + oldAgainstNew.decision + " reason=" + oldAgainstNew.reason);

        // Offline phase-7 combination 3: new kernel + random wrong whitelist -> BLOCKED.
        ExperimentalIntegrationController.Request wrongReq =
                baseRequest(ios18, guestRoot, hostApk, newKernel);
        wrongReq.expectedProductionKernelSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        ExperimentalIntegrationController.Outcome wrong = ExperimentalIntegrationController.evaluate(wrongReq);
        check("GateG_RandomWrongWhitelist_Blocked",
                wrong.decision == KernelSelectionPolicy.Decision.BLOCKED
                        && "production_kernel_invalid".equals(wrong.reason),
                "decision=" + wrong.decision + " reason=" + wrong.reason);

        // Offline phase-7 combination 6: switch old/new combinations both directions.
        ExperimentalIntegrationController.Request newWithOldReq =
                baseRequest(ios18, guestRoot, hostApk, newKernel);
        newWithOldReq.expectedProductionKernelSha = oldSha;
        ExperimentalIntegrationController.Outcome newWithOld = ExperimentalIntegrationController.evaluate(newWithOldReq);
        check("GateG_SwitchNewKernelWithOldWhitelist_Blocked",
                newWithOld.decision == KernelSelectionPolicy.Decision.BLOCKED
                        && "production_kernel_invalid".equals(newWithOld.reason),
                "decision=" + newWithOld.decision + " reason=" + newWithOld.reason);

        ExperimentalIntegrationController.Outcome newAgain = ExperimentalIntegrationController.evaluate(
                baseRequest(ios18, guestRoot, hostApk, newKernel));
        check("GateG_SwitchBackToNewKernel_RunProduction",
                newAgain.decision == KernelSelectionPolicy.Decision.RUN_PRODUCTION
                        && newKernel.equals(newAgain.selectedKernel),
                "decision=" + newAgain.decision + " reason=" + newAgain.reason);

        // Test G: experimental authorization isolation.
        File expIos18 = new File(temp, "ios18-exp-token");
        expIos18.mkdirs();
        write(new File(expIos18, "experiment-auth.json"), "{\"unauthorized\":true}\n".getBytes("UTF-8"));
        ExperimentalIntegrationController.Request expReq =
                baseRequest(expIos18, guestRoot, hostApk, newKernel);
        expReq.nativeLibraryDir = experimentDir;
        expReq.experimentalKernel = fakeExp;
        ExperimentalIntegrationController.Outcome exp = ExperimentalIntegrationController.evaluate(expReq);
        check("GateG_ExperimentalUnauthorized_BlockedOrFallback",
                exp.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                        && exp.experimentalRejected
                        && exp.selectedKernel != null
                        && exp.selectedKernel.equals(newKernel)
                        && exp.decision != KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100,
                "decision=" + exp.decision + " reason=" + exp.reason
                        + " kernelVerifyError=" + exp.kernelVerifyError);

        check("GateG_HardeningFlagsUnchanged",
                !ApprovedBuildHashes.TEST_KEY_BUILD
                        && !ApprovedBuildHashes.OWNER_KEY_CONFIGURED
                        && !ApprovedBuildHashes.PRODUCTION_H4_GATE
                        && !ApprovedBuildHashes.EXPERIMENTAL_H4_DEFAULT
                        && (ApprovedBuildHashes.OWNER_PUBLIC_KEY_HEX == null
                                || ApprovedBuildHashes.OWNER_PUBLIC_KEY_HEX.isEmpty())
                        && (ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX == null
                                || ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX.isEmpty())
                        && (ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX == null
                                || ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX.isEmpty()),
                "TEST_KEY_BUILD=" + ApprovedBuildHashes.TEST_KEY_BUILD
                        + " OWNER_KEY_CONFIGURED=" + ApprovedBuildHashes.OWNER_KEY_CONFIGURED
                        + " PRODUCTION_H4_GATE=" + ApprovedBuildHashes.PRODUCTION_H4_GATE
                        + " EXPERIMENTAL_H4_DEFAULT=" + ApprovedBuildHashes.EXPERIMENTAL_H4_DEFAULT);

        // Direct policy invariants: production gate remains mandatory; experimental needs every proof.
        KernelSelectionPolicy.Admission invalidProd = new KernelSelectionPolicy.Admission();
        invalidProd.productionKernelValid = false;
        invalidProd.experimentalTokenPresent = true;
        KernelSelectionPolicy.Evaluation p = KernelSelectionPolicy.decide(invalidProd);
        check("GateG_PolicyInvalidProductionAlwaysBlocked",
                p.decision == KernelSelectionPolicy.Decision.BLOCKED
                        && "production_kernel_invalid".equals(p.reason),
                "decision=" + p.decision + " reason=" + p.reason);

        KernelSelectionPolicy.Admission expIncomplete = new KernelSelectionPolicy.Admission();
        expIncomplete.productionKernelValid = true;
        expIncomplete.experimentalTokenPresent = true;
        expIncomplete.experimentalCandidatePresent = true;
        KernelSelectionPolicy.Evaluation p2 = KernelSelectionPolicy.decide(expIncomplete);
        check("GateG_PolicyIncompleteExperimentNotAdmitted",
                p2.decision == KernelSelectionPolicy.Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                        && p2.experimentalRejected,
                "decision=" + p2.decision + " reason=" + p2.reason);

        if (!failures.isEmpty()) {
            for (String f : failures) System.err.println("FAILED: " + f);
            System.exit(1);
        }
        System.out.println("R117Camera04GateTests: ALL PASS (" + checks + " checks)");
    }
}