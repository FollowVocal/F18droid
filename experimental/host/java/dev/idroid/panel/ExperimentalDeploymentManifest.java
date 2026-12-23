// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * R117.1.4E Stage 2 external signed deployment manifest.
 *
 * The manifest is outside the APK and signed with an offline-held Ed25519 key.
 * Its signature covers a fixed canonical byte string built from the payload
 * fields (no "signature" field, no JSON whitespace, fixed field order). The APK
 * embeds only the public key and compile-time pin values, never the manifest's
 * own hash and never a private key.
 */
final class ExperimentalDeploymentManifest {
    static final String FILE_NAME = "kernel-deployment-manifest.json";
    static final int VERSION = 1;

    static final class Manifest {
        int manifestVersion;
        String hostApkSha256;
        String experimentalKernelSha256;
        String guestMachine;
        String guestOsBuild;
        String guestDarwin;
        String deviceSerial;
        long guestGeneration;
        String experimentPurpose;
        long expiresEpoch;
        long serial;
        String nonce;
        String signatureHex;
    }

    static final class Outcome {
        Manifest manifest;
        String error = "unknown";
        String detail = "";
        boolean signatureVerified;
    }

    private ExperimentalDeploymentManifest() { }

    private static Outcome fail(String error, String detail) {
        Outcome o = new Outcome();
        o.error = error;
        o.detail = detail == null ? "" : detail;
        return o;
    }

    static boolean isHex(String s, int chars) {
        if (s == null || s.length() != chars) return false;
        for (int i = 0; i < chars; ++i) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    static byte[] hexBytes(String hex) {
        if (hex == null || (hex.length() & 1) != 0) return null;
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; ++i) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static String jsonString(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2);
        b.append('"');
        for (int i = 0; i < s.length(); ++i) {
            char c = s.charAt(i);
            if (c == '"') b.append("\\\"");
            else if (c == '\\') b.append("\\\\");
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
        return b.toString();
    }

    /** Canonical payload bytes signed by the offline Ed25519 owner key. */
    static byte[] canonicalPayload(Manifest m) {
        String s = "{"
                + "\"manifest_version\":" + m.manifestVersion
                + ",\"host_apk_sha256\":" + jsonString(m.hostApkSha256)
                + ",\"experimental_kernel_sha256\":" + jsonString(m.experimentalKernelSha256)
                + ",\"guest_machine\":" + jsonString(m.guestMachine)
                + ",\"guest_os_build\":" + jsonString(m.guestOsBuild)
                + ",\"guest_darwin\":" + jsonString(m.guestDarwin)
                + ",\"device_serial\":" + jsonString(m.deviceSerial)
                + ",\"guest_generation\":" + m.guestGeneration
                + ",\"experiment_purpose\":" + jsonString(m.experimentPurpose)
                + ",\"expires_epoch\":" + m.expiresEpoch
                + ",\"serial\":" + m.serial
                + ",\"nonce\":" + jsonString(m.nonce)
                + "}";
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    @SuppressWarnings("unchecked")
    static Outcome parse(String json) {
        if (json == null || json.length() > 16384) return fail("manifest_malformed", "size");
        Object root;
        try {
            root = ExperimentalStrictJson.parse(json);
        } catch (ExperimentalStrictJson.ParseException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            return fail(m.startsWith("duplicate JSON key") ? "duplicate_json_key" : "manifest_malformed", m);
        }
        if (!(root instanceof Map)) return fail("manifest_malformed", "root not object");
        Map<String, Object> obj = (Map<String, Object>) root;
        List<String> strKeys = Arrays.asList("host_apk_sha256", "experimental_kernel_sha256",
                "guest_machine", "guest_os_build", "guest_darwin", "device_serial",
                "experiment_purpose", "nonce", "signature");
        List<String> numKeys = Arrays.asList("manifest_version", "guest_generation",
                "expires_epoch", "serial");
        if (obj.size() != strKeys.size() + numKeys.size())
            return fail("manifest_unknown_field", "field count");
        for (String k : obj.keySet())
            if (!strKeys.contains(k) && !numKeys.contains(k))
                return fail("manifest_unknown_field", "field " + k);
        for (String k : strKeys) {
            if (!obj.containsKey(k)) return fail("manifest_missing_field", k);
            if (!(obj.get(k) instanceof String)) return fail("manifest_type_error", k);
        }
        for (String k : numKeys) {
            if (!obj.containsKey(k)) return fail("manifest_missing_field", k);
            if (!(obj.get(k) instanceof Long)) return fail("manifest_type_error", k);
        }
        Manifest m = new Manifest();
        m.manifestVersion = ((Long) obj.get("manifest_version")).intValue();
        m.hostApkSha256 = (String) obj.get("host_apk_sha256");
        m.experimentalKernelSha256 = (String) obj.get("experimental_kernel_sha256");
        m.guestMachine = (String) obj.get("guest_machine");
        m.guestOsBuild = (String) obj.get("guest_os_build");
        m.guestDarwin = (String) obj.get("guest_darwin");
        m.deviceSerial = (String) obj.get("device_serial");
        m.guestGeneration = (Long) obj.get("guest_generation");
        m.experimentPurpose = (String) obj.get("experiment_purpose");
        m.expiresEpoch = (Long) obj.get("expires_epoch");
        m.serial = (Long) obj.get("serial");
        m.nonce = (String) obj.get("nonce");
        m.signatureHex = (String) obj.get("signature");

        if (m.manifestVersion != VERSION) return fail("manifest_version_unsupported", "" + m.manifestVersion);
        if (!isHex(m.hostApkSha256, 64)) return fail("manifest_malformed", "host sha256");
        if (!isHex(m.experimentalKernelSha256, 64)) return fail("manifest_malformed", "kernel sha256");
        if (!isHex(m.signatureHex, 128)) return fail("manifest_malformed", "signature");
        if (m.guestGeneration <= 0) return fail("manifest_malformed", "generation");
        if (m.expiresEpoch <= 0) return fail("manifest_malformed", "expires");
        if (m.serial <= 0) return fail("manifest_malformed", "serial");
        if (m.deviceSerial == null || m.deviceSerial.isEmpty() || m.deviceSerial.length() > 64
                || !m.deviceSerial.matches("[A-Za-z0-9._:-]+"))
            return fail("manifest_malformed", "device_serial");
        if (m.experimentPurpose == null || m.experimentPurpose.isEmpty() || m.experimentPurpose.length() > 96)
            return fail("manifest_malformed", "purpose");
        if (m.nonce == null || m.nonce.isEmpty() || m.nonce.length() > 128)
            return fail("manifest_malformed", "nonce");
        Outcome o = new Outcome();
        o.manifest = m;
        return o;
    }

    static boolean verifySignature(Manifest m, byte[] publicKey) {
        if (m == null || publicKey == null || publicKey.length != 32) return false;
        byte[] sig = hexBytes(m.signatureHex);
        if (sig == null || sig.length != 64) return false;
        return ExperimentalEd25519.verify(publicKey, canonicalPayload(m), sig);
    }

    /**
     * Verifies signature and all runtime bindings. Returns "ok" on success or a
     * stable rejection code. Fail closed on every missing/expired/mismatched value.
     */
    static String verifyBinding(Outcome parsed, byte[] trustedPublicKey, String embeddedPublicKeyHex,
                                String actualHostSha, String actualKernelSha,
                                String actualMachine, String actualBuild, String actualDarwin,
                                String actualDeviceSerial,
                                long currentGeneration, long nowEpochSeconds,
                                String embeddedMachine, String embeddedBuild, String embeddedDarwin) {
        if (parsed == null || parsed.manifest == null)
            return parsed == null ? "manifest_missing" : parsed.error;
        if (trustedPublicKey == null && embeddedPublicKeyHex != null && !embeddedPublicKeyHex.isEmpty())
            trustedPublicKey = hexBytes(embeddedPublicKeyHex);
        if (trustedPublicKey == null || trustedPublicKey.length != 32)
            return "manifest_public_key_unconfigured";
        Manifest m = parsed.manifest;
        if (!verifySignature(m, trustedPublicKey)) return "manifest_signature_invalid";
        parsed.signatureVerified = true;
        if (nowEpochSeconds <= 0 || nowEpochSeconds > m.expiresEpoch) return "manifest_expired";
        if (!embeddedMachine.equals(m.guestMachine)
                || !embeddedBuild.equals(m.guestOsBuild)
                || !embeddedDarwin.equals(m.guestDarwin)) return "manifest_guest_target_mismatch";
        if (!m.guestMachine.equals(actualMachine) || !m.guestOsBuild.equals(actualBuild)
                || !m.guestDarwin.equals(actualDarwin)) return "manifest_guest_identity_mismatch";
        if (actualHostSha == null || !actualHostSha.equals(m.hostApkSha256))
            return "host_apk_hash_mismatch";
        if (actualKernelSha == null || !actualKernelSha.equals(m.experimentalKernelSha256))
            return "experimental_kernel_hash_mismatch";
        if (actualDeviceSerial == null || actualDeviceSerial.isEmpty()
                || !actualDeviceSerial.equals(m.deviceSerial))
            return "manifest_device_serial_mismatch";
        if (currentGeneration < 0 || m.guestGeneration != currentGeneration + 1)
            return "manifest_generation_mismatch";
        return "ok";
    }
}