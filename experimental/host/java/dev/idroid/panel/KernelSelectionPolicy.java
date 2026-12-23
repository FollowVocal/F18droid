// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/**
 * R117.1.4C dual-kernel selection policy. Production is always the default. An
 * Experimental22G100 kernel is selected only when every admission condition is
 * proven; any denial with an experimental token present falls back to the
 * approved production kernel and records the reason. Production must itself be
 * hash-valid, otherwise the boot is blocked.
 */
final class KernelSelectionPolicy {
    enum KernelChoice { PRODUCTION, EXPERIMENTAL_22G100, UNKNOWN }

    enum Decision {
        RUN_PRODUCTION,
        RUN_EXPERIMENTAL_22G100,
        REJECTED_EXPERIMENT_FALLBACK_PRODUCTION,
        BLOCKED
    }

    static final class Admission {
        boolean productionKernelValid;
        boolean experimentalTokenPresent;
        boolean experimentalCandidatePresent;
        boolean manifestValid;
        boolean manifestHashApproved;
        boolean hostApkHashMatchesManifest;
        boolean experimentalKernelHashMatchesManifest;
        boolean hostApkIdentityValid;
        boolean guestIdentityValid;
        boolean generationValid;
        boolean tokenAuthorized;
        boolean experimentalProfileKnown;
    }

    static final class Evaluation {
        final Decision decision;
        final KernelChoice choice;
        final String reason;
        final boolean experimentalRejected;

        private Evaluation(Decision decision, KernelChoice choice, String reason,
                           boolean experimentalRejected) {
            this.decision = decision;
            this.choice = choice;
            this.reason = reason;
            this.experimentalRejected = experimentalRejected;
        }
    }

    private KernelSelectionPolicy() { }

    private static Evaluation blocked(String reason) {
        return new Evaluation(Decision.BLOCKED, KernelChoice.UNKNOWN, reason, false);
    }

    private static Evaluation production(String reason, boolean rejected) {
        return new Evaluation(rejected ? Decision.REJECTED_EXPERIMENT_FALLBACK_PRODUCTION
                        : Decision.RUN_PRODUCTION,
                KernelChoice.PRODUCTION, reason, rejected);
    }

    static Evaluation decide(Admission a) {
        if (a == null) return blocked("admission_missing");
        // The production kernel is the mandatory recovery path. Never launch a
        // kernel whose bytes do not match the compiled-in production hash.
        if (!a.productionKernelValid) return blocked("production_kernel_invalid");
        // No experimental token: default production, and do not make ordinary
        // production boot depend on experiment-state/manifest files.
        if (!a.experimentalTokenPresent) return production("production_default_no_experiment_token", false);

        // From here an experimental token file exists. Every failure is an
        // explicit experimental rejection with recorded reason; the only
        // fallback allowed is the already hash-valid production kernel.
        if (!a.experimentalCandidatePresent) return production("experimental_kernel_missing", true);
        if (!a.experimentalProfileKnown) return production("experimental_unknown_build", true);
        if (!a.manifestValid) return production("manifest_invalid", true);
        if (!a.manifestHashApproved) return production("manifest_hash_not_approved", true);
        if (!a.hostApkHashMatchesManifest) return production("host_apk_hash_mismatch", true);
        if (!a.experimentalKernelHashMatchesManifest) return production("experimental_kernel_hash_mismatch", true);
        if (!a.hostApkIdentityValid) return production("host_apk_identity_invalid", true);
        if (!a.guestIdentityValid) return production("guest_identity_invalid", true);
        if (!a.generationValid) return production("experiment_generation_invalid", true);
        if (!a.tokenAuthorized) return production("experimental_token_rejected", true);
        return new Evaluation(Decision.RUN_EXPERIMENTAL_22G100,
                KernelChoice.EXPERIMENTAL_22G100, "experimental_admitted", false);
    }
}