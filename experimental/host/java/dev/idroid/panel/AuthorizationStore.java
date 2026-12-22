// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * R117.1.4 Host AuthorizationStore: loads experiment-auth.json and revocation list,
 * performs real Ed25519 verification and holds token material only in memory.
 * Default state is closed (no token, owner public key unconfigured).
 */
final class AuthorizationStore {
    static final class AuthResult {
        boolean authorized;
        String status = "missing_token";
        String detail = "";
        long serial;
        String nonce = "";
        long generation;
    }

    static final class Revocation {
        boolean ok;
        boolean all;
        List<Long> serials = new ArrayList<Long>();
    }

    private final File ios18Dir;
    private final File tokenFile;
    private final File revocationFile;
    private final boolean ownerKeyConfigured;
    private byte[] ownerPublicKey; // null/empty when unconfigured
    private String tokenJson; // memory only
    private boolean tokenPresent;
    private final List<String> usedNonces = new ArrayList<String>();
    private boolean enforceReplay = true;

    AuthorizationStore(File ios18Dir, boolean ownerKeyConfigured, byte[] ownerPublicKey) {
        this.ios18Dir = ios18Dir;
        this.tokenFile = new File(ios18Dir, "experiment-auth.json");
        this.revocationFile = new File(ios18Dir, "experiment-auth-revoked.json");
        this.ownerKeyConfigured = ownerKeyConfigured;
        this.ownerPublicKey = ownerPublicKey == null ? null : Arrays.copyOf(ownerPublicKey, ownerPublicKey.length);
        reload();
    }

    static AuthorizationStore unconfigured(File ios18Dir) {
        return new AuthorizationStore(ios18Dir, false, null);
    }

    synchronized void reload() {
        if (tokenFile.isFile()) {
            try {
                tokenJson = readLimited(tokenFile, 16384);
                tokenPresent = true;
            } catch (IOException e) {
                tokenJson = null;
                tokenPresent = true; // corrupted token stays present and fails closed
            }
        } else {
            tokenJson = null;
            tokenPresent = false;
        }
    }

    synchronized void clearMemory() {
        tokenJson = null;
        tokenPresent = false;
        if (ownerPublicKey != null) Arrays.fill(ownerPublicKey, (byte) 0);
        usedNonces.clear();
    }

    synchronized void deleteTokenFile() {
        clearMemory();
        if (tokenFile.exists()) tokenFile.delete();
    }

    synchronized void resetReplayCacheForTest() {
        usedNonces.clear();
    }

    synchronized boolean tokenFileExists() {
        return tokenFile.exists();
    }

    synchronized boolean memoryHasToken() {
        return tokenPresent || tokenJson != null;
    }

    synchronized String tokenFilePath() {
        return tokenFile.getAbsolutePath();
    }

    private static String readLimited(File f, int limit) throws IOException {
        if (f.length() > limit) throw new IOException("file too large");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (FileInputStream in = new FileInputStream(f)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n > limit) throw new IOException("file too large");
                out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String mapParseError(String err, String detail) {
        if ("duplicate_json_key".equals(err)) return "duplicate_json_key";
        if ("unknown_field".equals(err)) return "unknown_field";
        if ("type_mismatch".equals(err)) return "type_mismatch";
        if ("invalid_permission".equals(err)) return "invalid_permission";
        if ("invalid_token_value".equals(err)) return "invalid_token_value";
        return "corrupted_token";
    }

    private synchronized Revocation readRevocations() {
        Revocation r = new Revocation();
        r.ok = true;
        if (!revocationFile.exists()) return r;
        try {
            String text = readLimited(revocationFile, 65536);
            Object root = ExperimentalStrictJson.parse(text);
            if (!(root instanceof Map)) { r.ok = false; return r; }
            @SuppressWarnings("unchecked")
            Map<String, Object> obj = (Map<String, Object>) root;
            if (obj.size() != 2 || !obj.containsKey("revoked_serials") || !obj.containsKey("all")) {
                r.ok = false;
                return r;
            }
            for (String k : obj.keySet()) {
                if (!k.equals("revoked_serials") && !k.equals("all")) { r.ok = false; return r; }
            }
            if (!(obj.get("all") instanceof Boolean) || !(obj.get("revoked_serials") instanceof List)) {
                r.ok = false;
                return r;
            }
            r.all = (Boolean) obj.get("all");
            for (Object o : (List<?>) obj.get("revoked_serials")) {
                if (!(o instanceof Long) || (Long) o <= 0) { r.ok = false; return r; }
                r.serials.add((Long) o);
            }
        } catch (Exception e) {
            r.ok = false;
        }
        return r;
    }

    synchronized AuthResult evaluate(ExperimentalBuildProfile profile, String machine, String build,
                                     String darwin, String kernelSha256, long generation, long nowEpoch) {
        return evaluateInternal(profile, machine, build, darwin, kernelSha256, generation, nowEpoch, true);
    }

    /** Refresh path: does not consume the nonce again, still checks revocation/expiry/identity. */
    synchronized AuthResult evaluateRefresh(ExperimentalBuildProfile profile, String machine,
                                            String build, String darwin, String kernelSha256,
                                            long generation, long nowEpoch) {
        return evaluateInternal(profile, machine, build, darwin, kernelSha256, generation, nowEpoch, false);
    }

    private AuthResult evaluateInternal(ExperimentalBuildProfile profile, String machine, String build,
                                        String darwin, String kernelSha256, long generation, long nowEpoch,
                                        boolean replay) {
        enforceReplay = replay;
        AuthResult out = new AuthResult();
        if (!tokenPresent) {
            out.status = "missing_token";
            out.detail = "token file absent";
            return out;
        }
        ExperimentalToken.Outcome po = ExperimentalToken.parse(tokenJson);
        if (po.token == null) {
            out.status = mapParseError(po.error, po.detail);
            out.detail = po.detail;
            return out;
        }
        ExperimentalToken t = po.token;
        out.serial = t.serial;
        out.nonce = t.nonce;
        out.generation = t.experimentGeneration;

        if (!ownerKeyConfigured || ownerPublicKey == null || ownerPublicKey.length != 32) {
            out.status = "owner_key_unconfigured";
            out.detail = "owner public key unconfigured; fail closed";
            return out;
        }
        boolean signatureOk;
        try {
            signatureOk = ExperimentalEd25519.verify(ownerPublicKey,
                    t.canonicalPayload.getBytes(StandardCharsets.UTF_8), t.signature);
        } catch (RuntimeException e) {
            signatureOk = false;
        }
        if (!signatureOk) {
            out.status = "invalid_signature";
            out.detail = "Ed25519 verification failed";
            return out;
        }
        if (!"iPhone14,7".equals(t.machine) || !t.machine.equals(machine)) {
            out.status = "machine_mismatch";
            out.detail = "machine mismatch";
            return out;
        }
        if (!"22G100".equals(t.osBuild) || !t.osBuild.equals(build)) {
            out.status = "build_mismatch";
            out.detail = "os_build mismatch";
            return out;
        }
        if (!"24.6.0".equals(t.darwin) || !t.darwin.equals(darwin)) {
            out.status = "darwin_mismatch";
            out.detail = "darwin mismatch";
            return out;
        }
        if (!t.kernelBuildSha256.equals(kernelSha256)) {
            out.status = "kernel_hash_mismatch";
            out.detail = "kernel build sha256 mismatch";
            return out;
        }
        if (t.experimentGeneration != generation) {
            out.status = "generation_mismatch";
            out.detail = "experiment generation mismatch";
            return out;
        }
        if (nowEpoch < t.notBeforeEpoch) {
            out.status = "token_not_yet_valid";
            out.detail = "now < not_before";
            return out;
        }
        if (nowEpoch >= t.expiresEpoch) {
            out.status = "token_expired";
            out.detail = "now >= expires_at";
            return out;
        }
        Revocation rev = readRevocations();
        if (revocationFile.exists()) {
            if (!rev.ok) {
                out.status = "revocation_list_invalid";
                out.detail = "revocation file malformed; fail closed";
                return out;
            }
            if (rev.all || rev.serials.contains(t.serial)) {
                out.status = "token_revoked";
                out.detail = rev.all ? "all serials revoked" : "serial revoked";
                return out;
            }
        }
        if (enforceReplay && usedNonces.contains(t.nonce)) {
            out.status = "replay_detected";
            out.detail = "nonce already used";
            return out;
        }
        if (profile == null || !profile.isExperimental22G100()) {
            out.status = "experimental_profile_required";
            out.detail = "experimental 22G100 profile required";
            return out;
        }
        if (enforceReplay) usedNonces.add(t.nonce);
        out.authorized = true;
        out.status = "authorized";
        out.detail = "authorized";
        return out;
    }

    /** Kernel hash helper for Host manifest binding and authorization checks. */
    static String sha256Hex(byte[] data) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}