// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.IOException;

/**
 * R117.1.4 experimental session manager. Owns AuthorizationStore, Gate, generation
 * binding, logs and shutdown. Any failure closes the gate, stops transport, clears
 * in-memory token, preserves logs and never auto-restarts or retries.
 */
final class ExperimentSessionManager {
    static final class BeginResult {
        boolean authorized;
        String status = "not_started";
        String detail = "";
        String sessionId = "";
        long generation;
        boolean h4Authorized;
    }

    private final File ios18Dir;
    private final AuthorizationStore store;
    private final ExperimentalBluetoothGate gate = new ExperimentalBluetoothGate();
    private final ExperimentGenerationStore generationStore;
    private final ExperimentLogManager logs;
    private final TransportShutdownController transport;

    private boolean active;
    private String sessionId = "";
    private ExperimentalBuildProfile profile;
    private String machine = "";
    private String build = "";
    private String darwin = "";
    private String kernelSha = "";
    private String hostSha = "";
    private String guestBuild = "";
    private long generation;

    ExperimentSessionManager(File ios18Dir, boolean ownerKeyConfigured, byte[] ownerPublicKey,
                             boolean mockTransportForTest) {
        this.ios18Dir = ios18Dir;
        this.store = new AuthorizationStore(ios18Dir, ownerKeyConfigured, ownerPublicKey);
        this.generationStore = new ExperimentGenerationStore(ios18Dir);
        this.logs = new ExperimentLogManager(ios18Dir);
        this.transport = new TransportShutdownController(mockTransportForTest);
    }

    synchronized BeginResult beginSession(String sessionId, String guestBuild, String machine,
                                          String build, String darwin, String kernelSha256,
                                          String hostSha256, String manifestJson, long nowEpoch) {
        BeginResult res = new BeginResult();
        res.sessionId = sessionId == null ? "" : sessionId;
        if (active) shutdown("session_replaced");

        ExperimentalBuildProfile.ManifestOutcome mo =
                ExperimentalBuildProfile.parseManifest(manifestJson);
        if (mo.manifest == null) {
            res.status = mo.error;
            res.detail = "manifest rejected: " + mo.detail;
            return res;
        }
        if (!mo.manifest.kernelSha256.equals(kernelSha256)) {
            res.status = "kernel_hash_mismatch";
            res.detail = "manifest kernel sha256 mismatch";
            return res;
        }
        if (!mo.manifest.hostSha256.equals(hostSha256)) {
            res.status = "host_hash_mismatch";
            res.detail = "manifest host sha256 mismatch";
            return res;
        }
        ExperimentalBuildProfile p = ExperimentalBuildProfile.select(machine, build, darwin);
        if (!p.isExperimental22G100()) {
            res.status = "experimental_profile_required";
            res.detail = "unknown or non-experimental guest identity";
            return res;
        }

        this.sessionId = sessionId;
        this.profile = p;
        this.guestBuild = guestBuild == null ? "" : guestBuild;
        this.machine = machine;
        this.build = build;
        this.darwin = darwin;
        this.kernelSha = kernelSha256;
        this.hostSha = hostSha256;
        try {
            store.reload();
            this.generation = generationStore.nextGeneration();
            res.generation = this.generation;
            logs.openSession(sessionId, generation, guestBuild, kernelSha256, hostSha256);
            logs.writeManifest(manifestJson);
            logs.writeHost("session_begin", "evaluating", "closed", "none", "");
        } catch (IOException e) {
            res.status = "state_or_log_error";
            res.detail = e.getMessage() == null ? "io error" : e.getMessage();
            gate.close(res.status);
            store.clearMemory();
            return res;
        }

        AuthorizationStore.AuthResult ar = gate.evaluate(p, store, machine, build, darwin,
                kernelSha256, generation, nowEpoch);
        try {
            logs.writeAuth(ar.status, ar.serial, ar.detail);
        } catch (IOException ignored) { }
        if (!ar.authorized) {
            res.status = ar.status;
            res.detail = ar.detail;
            gate.close(ar.status);
            store.clearMemory();
            try {
                logs.writeHost("authorization_denied", gate.status(), "closed", "none", ar.status);
                logs.writeStopped(ar.status, true, false);
            } catch (IOException ignored) { }
            generation = 0;
            return res;
        }

        boolean opened = transport.connect(gate, generation, currentGenerationSafe());
        if (!opened) {
            // R117.1.4C: a granted experimental token permits only the restricted
            // Experimental Kernel/Guest path while real H4 transport stays closed.
            // This is NOT H4 authorization; active/H4 remains false.
            active = false;
            res.authorized = true;
            res.h4Authorized = false;
            res.status = "authorized_restricted_guest_h4_closed";
            res.detail = "token admitted kernel path; real H4 transport remains closed";
            gate.close("transport_unavailable");
            store.clearMemory();
            try {
                logs.writeHost("restricted_guest_h4_closed", gate.status(), transport.state(), "none",
                        "transport_unavailable");
                logs.writeStopped("transport_unavailable", true, false);
            } catch (IOException ignored) { }
            return res;
        }
        active = true;
        res.authorized = true;
        res.h4Authorized = true;
        res.status = "authorized";
        res.detail = "experimental session active";
        try {
            logs.writeHost("session_active", "authorized", transport.state(), "none", "");
        } catch (IOException ignored) { }
        return res;
    }

    private long currentGenerationSafe() {
        try {
            long g = generationStore.read();
            return g == 0 ? generation : g;
        } catch (IOException e) {
            return -1;
        }
    }

    /** Periodic refresh: token deletion/expiry/revocation/generation drift closes session. */
    synchronized boolean refresh(long nowEpoch) {
        if (!active) return false;
        AuthorizationStore.AuthResult ar;
        try {
            store.reload();
            long current = generationStore.read();
            if (current != generation) {
                shutdown("generation_mismatch");
                return false;
            }
            ar = store.evaluateRefresh(profile, machine, build, darwin, kernelSha, generation, nowEpoch);
        } catch (IOException e) {
            shutdown("state_error");
            return false;
        } catch (RuntimeException e) {
            shutdown("authorization_error");
            return false;
        }
        try {
            logs.writeAuth("refresh_" + ar.status, ar.serial, ar.detail);
        } catch (IOException ignored) { }
        if (!ar.authorized) {
            shutdown(ar.status);
            return false;
        }
        return true;
    }

    synchronized void shutdown(String reason) {
        String r = reason == null ? "shutdown" : reason;
        active = false;
        gate.close(r);
        transport.shutdown(r);
        store.clearMemory();
        try {
            logs.writeHost("shutdown", gate.status(), transport.state(), "none", r);
            logs.writeStopped(r, true, false);
        } catch (IOException ignored) { }
    }

    synchronized void onTokenDeleted() { shutdown("token_deleted"); }
    synchronized void onTokenExpired() { shutdown("token_expired"); }
    synchronized void onRevoked() { shutdown("token_revoked"); }
    synchronized void onGenerationDrift(long currentGeneration) {
        if (currentGeneration != generation) {
            gate.refreshGeneration(currentGeneration);
            shutdown("generation_mismatch");
        }
    }
    synchronized void onKernelHashMismatch() { shutdown("kernel_hash_mismatch"); }
    synchronized void onGuestIdentityMismatch() { shutdown("guest_identity_mismatch"); }
    synchronized void onGuestExit() { shutdown("guest_exit"); }
    synchronized void onKernelFault() { shutdown("kernel_fault"); }
    synchronized void onHostFault() { shutdown("host_fault"); }

    synchronized boolean active() { return active; }
    synchronized long generation() { return generation; }
    synchronized String sessionId() { return sessionId; }
    synchronized ExperimentalBluetoothGate gate() { return gate; }
    synchronized TransportShutdownController transport() { return transport; }
    synchronized AuthorizationStore store() { return store; }
    synchronized ExperimentGenerationStore generationStore() { return generationStore; }
    synchronized ExperimentLogManager logs() { return logs; }
}