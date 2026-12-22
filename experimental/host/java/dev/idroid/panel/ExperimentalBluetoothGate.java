// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** R117.1.4 independent experimental Bluetooth gate; default closed. */
final class ExperimentalBluetoothGate {
    private boolean experimentalAllowed;
    private String status = "default_closed";
    private long authorizedGeneration;
    private long authorizedSerial;
    private String authorizedNonce = "";
    private ExperimentalBuildProfile profile;

    boolean experimentalH4Allowed() { return experimentalAllowed; }
    boolean runtimeAuthorization() { return experimentalAllowed; }
    String status() { return status; }
    long authorizedGeneration() { return authorizedGeneration; }
    long authorizedSerial() { return authorizedSerial; }
    String authorizedNonce() { return authorizedNonce; }

    /** Must remain false for 22G100: production Host Build Gate is untouched. */
    boolean productionHostGate(String machine, String build, String darwin) {
        return ExperimentalBuildProfile.productionHostGate(machine, build, darwin);
    }

    synchronized AuthorizationStore.AuthResult evaluate(ExperimentalBuildProfile p,
                                                         AuthorizationStore store, String machine,
                                                         String build, String darwin,
                                                         String kernelSha256, long generation,
                                                         long nowEpoch) {
        experimentalAllowed = false;
        authorizedGeneration = 0;
        authorizedSerial = 0;
        authorizedNonce = "";
        profile = p;
        AuthorizationStore.AuthResult r = store.evaluate(p, machine, build, darwin,
                kernelSha256, generation, nowEpoch);
        if (!r.authorized) {
            status = r.status;
            return r;
        }
        if (p == null || !p.isExperimental22G100() || p.productionApproved) {
            r.authorized = false;
            r.status = "experimental_profile_required";
            r.detail = "experimental 22G100 profile required";
            status = r.status;
            return r;
        }
        experimentalAllowed = true;
        authorizedGeneration = generation;
        authorizedSerial = r.serial;
        authorizedNonce = r.nonce;
        status = "authorized";
        return r;
    }

    synchronized boolean refreshGeneration(long currentGeneration) {
        if (!experimentalAllowed) return false;
        if (currentGeneration != authorizedGeneration) {
            close("generation_mismatch");
            return false;
        }
        return true;
    }

    synchronized void close(String reason) {
        experimentalAllowed = false;
        status = reason == null ? "closed" : reason;
        authorizedNonce = "";
    }

    synchronized void revoke() { close("token_revoked"); }
}