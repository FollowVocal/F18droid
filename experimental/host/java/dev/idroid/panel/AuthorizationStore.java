// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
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
    private final File nonceFile;
    private final File nonceLockFile;
    private static final String NONCE_HEADER = "# f18droid-used-nonces-v1";
    private static final Object NONCE_LOCK = new Object();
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
        this.nonceFile = new File(ios18Dir, "experiment-used-nonces.tsv");
        this.nonceLockFile = new File(ios18Dir, "experiment-used-nonces.lock");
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
        // Persistent consumed/reserved nonces are intentionally NOT cleared: a
        // restart or clearMemory must never make a token reusable.
    }

    synchronized void deleteTokenFile() {
        clearMemory();
        if (tokenFile.exists()) tokenFile.delete();
    }

    synchronized void resetReplayCacheForTest() {
        usedNonces.clear();
        if (nonceFile.exists()) nonceFile.delete();
    }

    synchronized boolean nonceFilePresent() { return nonceFile.exists(); }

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
        if (profile == null || !profile.isExperimental22G100()) {
            out.status = "experimental_profile_required";
            out.detail = "experimental 22G100 profile required";
            return out;
        }
        if (enforceReplay) {
            String nr = reserveNonce(t.nonce, generation, kernelSha256);
            if (nr != null) {
                out.status = nr;
                out.detail = nr.equals("replay_detected") ? "nonce already used"
                        : ("nonce_state_error:" + nr);
                return out;
            }
        }
        out.authorized = true;
        out.status = "authorized";
        out.detail = "authorized";
        return out;
    }

    /**
     * Reserve a nonce in the persistent used-nonce file before a Kernel may be
     * launched. The Kernel changes reserved -> consumed after its own checks.
     * Any existing record (reserved or consumed) rejects replay. File writes are
     * locked, fsynced and atomically replaced; corruption fails closed.
     */
    private String reserveNonce(String nonce, long generation, String kernelSha256) {
        if (!ios18Dir.isDirectory() && !ios18Dir.mkdirs()) return "nonce_state_io";
        synchronized (NONCE_LOCK) {
        try (FileChannel lockChannel = FileChannel.open(nonceLockFile.toPath(),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = lockChannel.lock()) {
            List<String[]> records;
            try {
                records = readNonceRecords();
            } catch (IOException e) {
                return "nonce_state_corrupt";
            }
            for (String[] r : records) {
                if (r[0].equals(nonce)) return "replay_detected";
            }
            records.add(new String[]{nonce, Long.toString(generation), "reserved", kernelSha256});
            try {
                writeNonceRecords(records);
            } catch (IOException e) {
                return "nonce_state_io";
            }
            return null;
        } catch (IOException e) {
            return "nonce_state_io";
        }
        }
    }

    private List<String[]> readNonceRecords() throws IOException {
        List<String[]> out = new ArrayList<String[]>();
        if (!nonceFile.exists()) return out;
        if (nonceFile.length() > 262144) throw new IOException("nonce file too large");
        String text = readLimited(nonceFile, 262144);
        String[] lines = text.split("\n");
        if (lines.length == 0 || !NONCE_HEADER.equals(lines[0].trim()))
            throw new IOException("nonce header");
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (int i = 1; i < lines.length; ++i) {
            String line = lines[i];
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", -1);
            if (f.length != 4) throw new IOException("nonce field count");
            if (!f[0].startsWith("nonce=") || !f[1].startsWith("generation=")
                    || !f[2].startsWith("state=") || !f[3].startsWith("kernel_sha256="))
                throw new IOException("nonce field prefix");
            String nonce = f[0].substring(6);
            String gen = f[1].substring(11);
            String state = f[2].substring(6);
            String sha = f[3].substring(14);
            if (nonce.length() < 8 || nonce.length() > 128) throw new IOException("nonce value");
            for (int j = 0; j < nonce.length(); ++j) {
                char c = nonce.charAt(j);
                if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == ':'))
                    throw new IOException("nonce charset");
            }
            if (!state.equals("reserved") && !state.equals("consumed"))
                throw new IOException("nonce state");
            long g;
            try { g = Long.parseLong(gen); } catch (NumberFormatException e) { throw new IOException("nonce generation"); }
            if (g <= 0 || sha.length() != 64) throw new IOException("nonce values");
            for (int j = 0; j < 64; ++j) {
                char c = sha.charAt(j);
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) throw new IOException("nonce sha");
            }
            if (!seen.add(nonce)) throw new IOException("duplicate nonce");
            out.add(new String[]{nonce, gen, state, sha});
        }
        return out;
    }

    private void writeNonceRecords(List<String[]> records) throws IOException {
        StringBuilder sb = new StringBuilder(NONCE_HEADER).append('\n');
        for (String[] r : records) {
            sb.append("nonce=").append(r[0]).append("\tgeneration=").append(r[1])
                    .append("\tstate=").append(r[2]).append("\tkernel_sha256=").append(r[3]).append('\n');
        }
        File tmp = new File(ios18Dir, "experiment-used-nonces.tsv.tmp");
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        try (FileChannel out = FileChannel.open(tmp.toPath(), StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            while (buf.hasRemaining()) out.write(buf);
            out.force(true);
        }
        try {
            Files.move(tmp.toPath(), nonceFile.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), nonceFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        try (FileChannel d = FileChannel.open(ios18Dir.toPath(), StandardOpenOption.READ)) {
            d.force(true);
        } catch (Exception ignored) { }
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