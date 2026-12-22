// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * R117.1.4 Experimental22G100 Host profile. Entirely separate from the production
 * BluetoothBuildProfile; the production gate remains delegated and closed for 22G100.
 */
final class ExperimentalBuildProfile {
    static final String TARGET_MACHINE = "iPhone14,7";
    static final String TARGET_BUILD = "22G100";
    static final String TARGET_DARWIN = "24.6.0";

    enum Identity { UNKNOWN, PRODUCTION_22G100, EXPERIMENTAL_22G100, PRODUCTION_24B156 }

    final boolean valid;
    final Identity identity;
    final String machine;
    final String build;
    final String darwin;
    final boolean experimentalCompiled;
    final boolean experimentalAuthorized;
    final boolean productionApproved;

    private ExperimentalBuildProfile(boolean valid, Identity identity, String machine,
                                     String build, String darwin, boolean compiled,
                                     boolean authorized, boolean productionApproved) {
        this.valid = valid;
        this.identity = identity;
        this.machine = machine;
        this.build = build;
        this.darwin = darwin;
        this.experimentalCompiled = compiled;
        this.experimentalAuthorized = authorized;
        this.productionApproved = productionApproved;
    }

    static ExperimentalBuildProfile select(String machine, String build, String darwin) {
        if (TARGET_MACHINE.equals(machine) && TARGET_BUILD.equals(build)
                && TARGET_DARWIN.equals(darwin)) {
            return new ExperimentalBuildProfile(true, Identity.EXPERIMENTAL_22G100,
                    machine, build, darwin, true, false, false);
        }
        if (TARGET_MACHINE.equals(machine) && "24B156".equals(build) && "24.5.0".equals(darwin)) {
            return new ExperimentalBuildProfile(true, Identity.PRODUCTION_24B156,
                    machine, build, darwin, false, false, true);
        }
        return new ExperimentalBuildProfile(false, Identity.UNKNOWN,
                machine == null ? "" : machine, build == null ? "" : build,
                darwin == null ? "" : darwin, false, false, false);
    }

    /** Production production-host rule is untouched: 22G100 remains disallowed. */
    static boolean productionHostGate(String machine, String build, String darwin) {
        return BluetoothBuildProfileRules.hostAllowed(machine, build, darwin);
    }

    static boolean productionOpenAllowed(String machine, String build, String darwin,
                                         boolean supported, boolean focused, boolean permitted) {
        return BluetoothBuildProfileRules.openAllowed(machine, build, darwin, supported, focused, permitted);
    }

    boolean isExperimental22G100() {
        return valid && identity == Identity.EXPERIMENTAL_22G100 && experimentalCompiled;
    }

    static final class Manifest {
        boolean experimental;
        String targetMachine;
        String targetOsBuild;
        String targetDarwin;
        String kernelSha256;
        String hostSha256;
        boolean productionH4Gate;
        boolean experimentalH4Default;
        boolean tokenRequired;
    }

    static final class ManifestOutcome {
        Manifest manifest;
        String error;
        String detail;
    }

    private static ManifestOutcome mErr(String error, String detail) {
        ManifestOutcome o = new ManifestOutcome();
        o.error = error;
        o.detail = detail;
        return o;
    }

    private static boolean hex64(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < 64; ++i) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    static ManifestOutcome parseManifest(String json) {
        if (json == null || json.length() > 16384) return mErr("unknown_manifest", "size");
        Object root;
        try {
            root = ExperimentalStrictJson.parse(json);
        } catch (ExperimentalStrictJson.ParseException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            return mErr(m.startsWith("duplicate JSON key") ? "duplicate_json_key" : "unknown_manifest", m);
        }
        if (!(root instanceof Map)) return mErr("unknown_manifest", "root not object");
        Map<String, Object> obj = (Map<String, Object>) root;
        List<String> keys = Arrays.asList("experimental", "target_machine", "target_os_build",
                "target_darwin", "kernel_sha256", "host_sha256", "production_h4_gate",
                "experimental_h4_default", "token_required");
        if (obj.size() != keys.size()) return mErr("unknown_manifest", "field count");
        for (String k : obj.keySet()) if (!keys.contains(k)) return mErr("unknown_manifest", "field " + k);
        for (String k : keys) {
            if (!obj.containsKey(k)) return mErr("unknown_manifest", "missing " + k);
            Object v = obj.get(k);
            if (k.equals("experimental") || k.equals("production_h4_gate")
                    || k.equals("experimental_h4_default") || k.equals("token_required")) {
                if (!(v instanceof Boolean)) return mErr("unknown_manifest", "type " + k);
            } else {
                if (!(v instanceof String)) return mErr("unknown_manifest", "type " + k);
            }
        }
        Manifest m = new Manifest();
        m.experimental = (Boolean) obj.get("experimental");
        m.targetMachine = (String) obj.get("target_machine");
        m.targetOsBuild = (String) obj.get("target_os_build");
        m.targetDarwin = (String) obj.get("target_darwin");
        m.kernelSha256 = (String) obj.get("kernel_sha256");
        m.hostSha256 = (String) obj.get("host_sha256");
        m.productionH4Gate = (Boolean) obj.get("production_h4_gate");
        m.experimentalH4Default = (Boolean) obj.get("experimental_h4_default");
        m.tokenRequired = (Boolean) obj.get("token_required");
        if (!m.experimental) return mErr("production_manifest", "experimental=false");
        if (!TARGET_MACHINE.equals(m.targetMachine) || !TARGET_BUILD.equals(m.targetOsBuild)
                || !TARGET_DARWIN.equals(m.targetDarwin))
            return mErr("unknown_manifest", "target identity");
        if (!hex64(m.kernelSha256) || !hex64(m.hostSha256))
            return mErr("unknown_manifest", "sha256 format");
        if (m.productionH4Gate || m.experimentalH4Default || !m.tokenRequired)
            return mErr("unknown_manifest", "gate flags");
        ManifestOutcome ok = new ManifestOutcome();
        ok.manifest = m;
        ok.error = "none";
        return ok;
    }

    static String verifyManifestBinding(String manifestJson, String kernelSha256, String hostSha256) {
        ManifestOutcome o = parseManifest(manifestJson);
        if (o.manifest == null) return o.error;
        if (!o.manifest.kernelSha256.equals(kernelSha256)) return "kernel_hash_mismatch";
        if (!o.manifest.hostSha256.equals(hostSha256)) return "host_hash_mismatch";
        return "none";
    }
}