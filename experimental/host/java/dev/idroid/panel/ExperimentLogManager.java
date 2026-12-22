// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** R117.1.4 experimental session logging; never records private keys or signatures. */
final class ExperimentLogManager {
    private final File ios18Dir;
    private final File logsRoot;
    private File sessionDir;
    private String sessionId = "";
    private long generation;
    private String guestBuild = "";
    private String kernelSha256 = "";
    private String hostSha256 = "";

    ExperimentLogManager(File ios18Dir) {
        this.ios18Dir = ios18Dir;
        this.logsRoot = new File(ios18Dir, "experiment-logs");
    }

    synchronized void openSession(String sessionId, long generation, String guestBuild,
                                  String kernelSha256, String hostSha256) throws IOException {
        if (sessionId == null || !sessionId.matches("[A-Za-z0-9._-]{1,64}"))
            throw new IOException("invalid session id");
        this.sessionId = sessionId;
        this.sessionDir = new File(logsRoot, sessionId);
        if (!sessionDir.mkdirs() && !sessionDir.isDirectory())
            throw new IOException("cannot create session log dir");
        this.generation = generation;
        this.guestBuild = guestBuild == null ? "" : guestBuild;
        this.kernelSha256 = kernelSha256 == null ? "" : kernelSha256;
        this.hostSha256 = hostSha256 == null ? "" : hostSha256;
    }

    synchronized File sessionDir() { return sessionDir; }

    synchronized void writeHost(String event, String gateState, String endpointState,
                                String hciSummary, String reason) throws IOException {
        Map<String, Object> m = base();
        m.put("event", event);
        m.put("gate_state", gateState);
        m.put("endpoint_state", endpointState);
        m.put("hci_summary", hciSummary);
        m.put("reason", reason);
        append("host.jsonl", m);
    }

    synchronized void writeAuth(String result, long serial, String detail) throws IOException {
        Map<String, Object> m = base();
        m.put("result", result);
        m.put("token_serial", serial);
        m.put("detail", detail == null ? "" : detail);
        append("auth.jsonl", m);
    }

    synchronized void writeManifest(String manifestJson) throws IOException {
        if (sessionDir == null) throw new IOException("session not open");
        writeFile(new File(sessionDir, "manifest.json"), manifestJson);
    }

    synchronized void writeStopped(String reason, boolean tokenCleared, boolean autoRestart) throws IOException {
        Map<String, Object> m = base();
        m.put("stopped", true);
        m.put("reason", reason == null ? "unknown" : reason);
        m.put("token_cleared", tokenCleared);
        m.put("auto_restart", autoRestart);
        writeFile(new File(sessionDir, "stopped.json"), toJson(m) + "\n");
    }

    synchronized void writeKernelSnapshot(String snapshot) throws IOException {
        if (sessionDir == null) throw new IOException("session not open");
        writeFile(new File(sessionDir, "kernel-ikernel.log.snapshot"),
                snapshot == null ? "" : snapshot);
    }

    private Map<String, Object> base() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("time_utc", isoNow(System.currentTimeMillis() / 1000L));
        m.put("session_id", sessionId);
        m.put("guest_build", guestBuild);
        m.put("kernel_sha256", kernelSha256);
        m.put("host_sha256", hostSha256);
        m.put("generation", generation);
        return m;
    }

    static String isoNow(long epoch) {
        long days = Math.floorDiv(epoch, 86400L);
        long rem = Math.floorMod(epoch, 86400L);
        // civil_from_days
        long z = days + 719468L;
        long era = (z >= 0 ? z : z - 146096L) / 146097L;
        long doe = z - era * 146097L;
        long yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        long y = yoe + era * 400;
        long doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        long mp = (5 * doy + 2) / 153;
        long d = doy - (153 * mp + 2) / 5 + 1;
        long m = mp + (mp < 10 ? 3 : -9);
        y += m <= 2 ? 1 : 0;
        long hh = rem / 3600, mm = (rem % 3600) / 60, ss = rem % 60;
        return String.format("%04d-%02d-%02dT%02d:%02d:%02dZ", y, m, d, hh, mm, ss);
    }

    private void append(String name, Map<String, Object> m) throws IOException {
        if (sessionDir == null) throw new IOException("session not open");
        File f = new File(sessionDir, name);
        try (FileOutputStream out = new FileOutputStream(f, true)) {
            out.write((toJson(m) + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void writeFile(File f, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f, false)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    static String toJson(Map<String, Object> m) throws IOException {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            String k = e.getKey();
            String kl = k.toLowerCase();
            if (kl.contains("signature") || kl.contains("private") || kl.contains("secret"))
                throw new IOException("refusing sensitive log field: " + k);
            if (!first) sb.append(',');
            first = false;
            sb.append(ExperimentalToken.jsonEscape(k)).append(':');
            Object v = e.getValue();
            if (v instanceof Boolean || v instanceof Number) sb.append(v);
            else sb.append(ExperimentalToken.jsonEscape(String.valueOf(v)));
        }
        return sb.append('}').toString();
    }
}