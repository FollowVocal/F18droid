// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** R117.1.4 Host token parser and canonical payload builder (must match kernel/token.cpp). */
final class ExperimentalToken {
    static final String PURPOSE = "22G100_H4_MINIMAL_BRINGUP";
    static final String[] PERMISSIONS = {"H4_BRINGUP", "HCI_RESET_ONLY", "RECORD_LOGS"};

    static final class Outcome {
        ExperimentalToken token;
        String error = "none";
        String detail = "";
    }

    long version;
    String purpose;
    String machine;
    String osBuild;
    String darwin;
    String kernelBuildSha256;
    long experimentGeneration;
    long serial;
    String nonce;
    String issuedAt;
    String notBefore;
    String expiresAt;
    long issuedEpoch;
    long notBeforeEpoch;
    long expiresEpoch;
    List<String> permissions = new ArrayList<String>();
    byte[] signature;
    String signatureB64;
    String canonicalPayload;

    private static Outcome fail(String error, String detail) {
        Outcome o = new Outcome();
        o.error = error;
        o.detail = detail;
        return o;
    }

    private static boolean isObject(Object o) { return o instanceof Map; }
    private static boolean isString(Object o) { return o instanceof String; }
    private static boolean isInt(Object o) { return o instanceof Long; }

    private static String hex64(String s) {
        if (s == null || s.length() != 64) return null;
        for (int i = 0; i < s.length(); ++i) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return null;
        }
        return s;
    }

    private static boolean validNonce(String s) {
        if (s == null || s.length() < 8 || s.length() > 128) return false;
        for (int i = 0; i < s.length(); ++i) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == ':')) return false;
        }
        return true;
    }

    static String jsonEscape(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); ++i) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') { sb.append('\\').append(c); }
            else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }

    private static long daysFromCivil(int y, int m, int d) {
        y -= m <= 2 ? 1 : 0;
        int era = (y >= 0 ? y : y - 399) / 400;
        int yoe = y - era * 400;
        int doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return (long) era * 146097L + (long) doe - 719468L;
    }

    static boolean isoToEpoch(String t, long[] out) {
        if (t == null || t.length() != 20 || t.charAt(4) != '-' || t.charAt(7) != '-'
                || t.charAt(10) != 'T' || t.charAt(13) != ':' || t.charAt(16) != ':'
                || t.charAt(19) != 'Z') return false;
        int[] v = new int[6];
        int[] start = {0, 5, 8, 11, 14, 17};
        int[] len = {4, 2, 2, 2, 2, 2};
        for (int i = 0; i < 6; ++i) {
            for (int j = 0; j < len[i]; ++j) {
                char c = t.charAt(start[i] + j);
                if (c < '0' || c > '9') return false;
                v[i] = v[i] * 10 + (c - '0');
            }
        }
        int Y = v[0], M = v[1], D = v[2], h = v[3], min = v[4], s = v[5];
        if (Y < 2020 || Y > 2100 || M < 1 || M > 12 || D < 1 || h > 23 || min > 59 || s > 59)
            return false;
        int[] mdays = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
        boolean leap = (Y % 4 == 0 && Y % 100 != 0) || Y % 400 == 0;
        int maxd = mdays[M - 1] + (M == 2 && leap ? 1 : 0);
        if (D > maxd) return false;
        out[0] = daysFromCivil(Y, M, D) * 86400L + h * 3600L + min * 60L + s;
        return true;
    }

    private static byte[] strictBase64(String in) {
        if (in == null || in.length() != 88 || !in.endsWith("==")) return null;
        for (int i = 0; i < in.length(); ++i) {
            char c = in.charAt(i);
            if (i >= 86) { if (c != '=') return null; }
            else if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '/')) return null;
        }
        try {
            byte[] d = java.util.Base64.getDecoder().decode(in);
            if (d.length != 64) return null;
            String re = java.util.Base64.getEncoder().encodeToString(d);
            return re.equals(in) ? d : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    static Outcome parse(String json) {
        if (json == null) return fail("corrupted_token", "token null");
        if (json.length() > 16384) return fail("corrupted_token", "token exceeds 16 KiB");
        Object root;
        try {
            root = ExperimentalStrictJson.parse(json);
        } catch (ExperimentalStrictJson.ParseException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.startsWith("duplicate JSON key")) return fail("duplicate_json_key", m);
            return fail("corrupted_token", m);
        }
        if (!isObject(root)) return fail("type_mismatch", "root must be object");
        Map<String, Object> obj = (Map<String, Object>) root;
        if (obj.size() != 2 || !obj.containsKey("payload") || !obj.containsKey("signature"))
            return fail("unknown_field", "envelope must contain exactly payload and signature");
        if (!isObject(obj.get("payload")) || !isString(obj.get("signature")))
            return fail("type_mismatch", "payload/signature type");
        Map<String, Object> payload = (Map<String, Object>) obj.get("payload");

        String[] allowed = {"version", "purpose", "machine", "os_build", "darwin",
                "kernel_build_sha256", "experiment_generation", "serial", "nonce",
                "issued_at", "not_before", "expires_at", "permissions"};
        if (payload.size() != allowed.length) return fail("unknown_field", "payload field count mismatch");
        for (String k : payload.keySet()) {
            if (!Arrays.asList(allowed).contains(k)) return fail("unknown_field", "unknown payload field: " + k);
        }
        for (String req : new String[]{"version", "purpose", "machine", "os_build", "darwin",
                "kernel_build_sha256", "experiment_generation", "serial", "nonce",
                "issued_at", "not_before", "expires_at"}) {
            if (!payload.containsKey(req)) return fail("corrupted_token", "missing " + req);
        }
        if (!isInt(payload.get("version")) || !isInt(payload.get("experiment_generation"))
                || !isInt(payload.get("serial"))) return fail("type_mismatch", "integer field type");
        for (String k : new String[]{"purpose", "machine", "os_build", "darwin",
                "kernel_build_sha256", "nonce", "issued_at", "not_before", "expires_at"}) {
            if (!isString(payload.get(k))) return fail("type_mismatch", "string field type: " + k);
        }

        ExperimentalToken t = new ExperimentalToken();
        t.version = (Long) payload.get("version");
        t.purpose = (String) payload.get("purpose");
        t.machine = (String) payload.get("machine");
        t.osBuild = (String) payload.get("os_build");
        t.darwin = (String) payload.get("darwin");
        t.kernelBuildSha256 = (String) payload.get("kernel_build_sha256");
        t.experimentGeneration = (Long) payload.get("experiment_generation");
        t.serial = (Long) payload.get("serial");
        t.nonce = (String) payload.get("nonce");
        t.issuedAt = (String) payload.get("issued_at");
        t.notBefore = (String) payload.get("not_before");
        t.expiresAt = (String) payload.get("expires_at");

        if (t.version != 1) return fail("invalid_token_value", "version");
        if (!PURPOSE.equals(t.purpose)) return fail("invalid_token_value", "purpose");
        if (hex64(t.kernelBuildSha256) == null) return fail("invalid_token_value", "kernel sha format");
        if (t.experimentGeneration <= 0 || t.serial <= 0)
            return fail("invalid_token_value", "generation/serial must be >= 1");
        if (!validNonce(t.nonce)) return fail("invalid_token_value", "nonce format");
        long[] ep = new long[1];
        if (!isoToEpoch(t.issuedAt, ep)) return fail("invalid_token_value", "issued_at format");
        t.issuedEpoch = ep[0];
        if (!isoToEpoch(t.notBefore, ep)) return fail("invalid_token_value", "not_before format");
        t.notBeforeEpoch = ep[0];
        if (!isoToEpoch(t.expiresAt, ep)) return fail("invalid_token_value", "expires_at format");
        t.expiresEpoch = ep[0];
        if (t.issuedEpoch > t.notBeforeEpoch || t.notBeforeEpoch >= t.expiresEpoch)
            return fail("invalid_token_value", "timestamp ordering");

        Object perms = payload.get("permissions");
        if (!(perms instanceof List)) return fail("type_mismatch", "permissions type");
        List<?> pl = (List<?>) perms;
        if (pl.size() != 3) return fail("invalid_permission", "permissions must be exact minimal set");
        List<String> seen = new ArrayList<String>();
        for (Object o : pl) {
            if (!(o instanceof String)) return fail("type_mismatch", "permission element type");
            String p = (String) o;
            if (!Arrays.asList(PERMISSIONS).contains(p))
                return fail("invalid_permission", "unknown or escalated permission: " + p);
            if (seen.contains(p)) return fail("invalid_permission", "duplicate permission");
            seen.add(p);
        }
        t.permissions = new ArrayList<String>(Arrays.asList(PERMISSIONS));

        String sigB64 = (String) obj.get("signature");
        byte[] sig = strictBase64(sigB64);
        if (sig == null) return fail("corrupted_token", "signature base64/length");
        t.signature = sig;
        t.signatureB64 = sigB64;

        StringBuilder cp = new StringBuilder("{");
        cp.append("\"version\":1");
        cp.append(",\"purpose\":").append(jsonEscape(t.purpose));
        cp.append(",\"machine\":").append(jsonEscape(t.machine));
        cp.append(",\"os_build\":").append(jsonEscape(t.osBuild));
        cp.append(",\"darwin\":").append(jsonEscape(t.darwin));
        cp.append(",\"kernel_build_sha256\":").append(jsonEscape(t.kernelBuildSha256));
        cp.append(",\"experiment_generation\":").append(t.experimentGeneration);
        cp.append(",\"serial\":").append(t.serial);
        cp.append(",\"nonce\":").append(jsonEscape(t.nonce));
        cp.append(",\"issued_at\":").append(jsonEscape(t.issuedAt));
        cp.append(",\"not_before\":").append(jsonEscape(t.notBefore));
        cp.append(",\"expires_at\":").append(jsonEscape(t.expiresAt));
        cp.append(",\"permissions\":[\"H4_BRINGUP\",\"HCI_RESET_ONLY\",\"RECORD_LOGS\"]}");
        t.canonicalPayload = cp.toString();

        Outcome ok = new Outcome();
        ok.token = t;
        return ok;
    }
}