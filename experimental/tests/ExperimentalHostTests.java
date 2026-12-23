// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 Host-side tests. All experimental tokens are TEST-ONLY fixtures.
package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public final class ExperimentalHostTests {
    private static int total = 0;
    private static int failed = 0;
    private static File fixtures;

    private static void check(String name, boolean ok, String detail) {
        ++total;
        if (ok) {
            System.out.println("TEST " + name + " PASS");
        } else {
            ++failed;
            System.out.println("TEST " + name + " FAIL " + (detail == null ? "" : detail));
        }
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static void write(File f, String text) throws Exception {
        f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] publicKey() throws Exception {
        String hex = read(new File(fixtures, "public_key.hex")).trim();
        byte[] out = new byte[32];
        for (int i = 0; i < 32; ++i) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static File newTempDir(String tag) throws Exception {
        File d = Files.createTempDirectory("f18exp-java-" + tag + "-").toFile();
        return d;
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteTree(c);
        f.delete();
    }

    private static void prepare(File home, String tokenFixture, String manifestFixture,
                                int priorGeneration) throws Exception {
        write(new File(home, "experiment-auth.json"), read(new File(fixtures, tokenFixture)));
        write(new File(home, "kernel-manifest-exp.json"), read(new File(fixtures, manifestFixture)));
        write(new File(home, "experiment-state.json"),
                "{\"experiment_generation\":" + priorGeneration + ",\"high_water\":" + priorGeneration + "}\n");
    }

    private static final String MACHINE = "iPhone14,7";
    private static final String BUILD = "22G100";
    private static final String DARWIN = "24.6.0";
    private static final String KERNEL_SHA = new String(new char[64]).replace('\0', 'a');
    private static final String HOST_SHA = new String(new char[64]).replace('\0', 'b');
    private static final long NOW = 1798027200L;

    private static ExperimentSessionManager.BeginResult begin(File home, boolean mock,
                                                               String sessionId, String manifest)
            throws Exception {
        ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), mock);
        return m.beginSession(sessionId, "22G100", MACHINE, BUILD, DARWIN,
                KERNEL_SHA, HOST_SHA, manifest, NOW);
    }

    public static void main(String[] args) throws Exception {
        fixtures = new File(args.length > 0 ? args[0] : "experimental/tests/fixtures");

        // RFC 8032 vector 1 and fixture verification.
        {
            byte[] pk = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
            byte[] sig = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb"
                    + "8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");
            boolean rfc = ExperimentalEd25519.verify(pk, new byte[0], sig);
            ExperimentalToken.Outcome to = ExperimentalToken.parse(
                    read(new File(fixtures, "token_valid.json")));
            boolean fixture = to.token != null && ExperimentalEd25519.verify(publicKey(),
                    to.token.canonicalPayload.getBytes(StandardCharsets.UTF_8), to.token.signature);
            check("ExperimentalHostEd25519VectorTest", rfc && fixture, "rfc=" + rfc);
        }
        // Default unconfigured owner key must fail closed.
        {
            File home = newTempDir("unconf");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            ExperimentSessionManager m = new ExperimentSessionManager(home, false, null, true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-unconf", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA, HOST_SHA,
                    read(new File(fixtures, "manifest_exp.json")), NOW);
            check("ExperimentalHostOwnerKeyUnconfiguredFailClosedTest",
                    !r.authorized && "owner_key_unconfigured".equals(r.status), r.status);
            deleteTree(home);
        }
        // Hash mismatch in manifest binding.
        {
            File home = newTempDir("hash");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-hash", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA,
                    new String(new char[64]).replace('\0', 'e'),
                    read(new File(fixtures, "manifest_exp.json")), NOW);
            check("ExperimentalHostHashMismatchTest",
                    !r.authorized && "host_hash_mismatch".equals(r.status) && !m.active(), r.status);
            deleteTree(home);
        }
        // Production Host gate untouched.
        {
            boolean prodHost = BluetoothBuildProfileRules.hostAllowed(MACHINE, BUILD, DARWIN);
            boolean prodOpen = BluetoothBuildProfileRules.openAllowed(MACHINE, BUILD, DARWIN,
                    true, true, true);
            boolean expProdGate = ExperimentalBuildProfile.productionHostGate(MACHINE, BUILD, DARWIN);
            ExperimentalBuildProfile p = ExperimentalBuildProfile.select(MACHINE, BUILD, DARWIN);
            boolean ok = !prodHost && !prodOpen && !expProdGate && p.isExperimental22G100()
                    && !p.productionApproved;
            check("ProductionHostGateStillClosedTest", ok, "prodHost=" + prodHost);
        }
        // Valid mock session + log integrity + shutdown + no retry/restart.
        {
            File home = newTempDir("valid");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            String manifest = read(new File(fixtures, "manifest_exp.json"));
            ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-log", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA, HOST_SHA, manifest, NOW);
            boolean auth = r.authorized && "authorized".equals(r.status) && m.active()
                    && m.generation() == 7 && m.gate().experimentalH4Allowed()
                    && m.transport().endpointOpen() && m.transport().workerRunning();
            m.logs().writeKernelSnapshot("[r117.1.4][exp22g100] runtime_authorization=false\n");
            m.onGuestExit();
            boolean shut = !m.active() && !m.gate().experimentalH4Allowed()
                    && !m.transport().endpointOpen() && !m.transport().workerRunning()
                    && !m.transport().autoRetry() && m.transport().retryCount() == 0
                    && m.transport().restartCount() == 0 && "guest_exit".equals(m.transport().stopReason());
            File sd = new File(home, "experiment-logs/sess-log");
            String[] names = {"host.jsonl", "auth.jsonl", "kernel-ikernel.log.snapshot",
                    "manifest.json", "stopped.json"};
            boolean files = true;
            for (String n : names) files = files && new File(sd, n).isFile();
            String all = "";
            for (String n : names) if (new File(sd, n).isFile()) all += read(new File(sd, n));
            boolean noSecret = !all.contains("\"signature\"") && !all.contains("PRIVATE KEY")
                    && !all.contains("signature\":\"");
            boolean fields = all.contains("\"guest_build\"") && all.contains("\"kernel_sha256\"")
                    && all.contains("\"host_sha256\"") && all.contains("\"generation\"")
                    && all.contains("\"token_serial\"") && all.contains("\"gate_state\"")
                    && all.contains("\"endpoint_state\"") && all.contains("\"hci_summary\"")
                    && all.contains("\"time_utc\"") && all.contains("\"auto_restart\":false")
                    && all.contains("\"reason\":\"guest_exit\"");
            check("ExperimentalLogIntegrityTest", auth && shut && files && noSecret && fields,
                    "auth=" + auth + " shut=" + shut + " files=" + files + " secret=" + noSecret);
            deleteTree(home);
        }
        // Generation drift on refresh shuts down.
        {
            File home = newTempDir("gen");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-gen", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA, HOST_SHA,
                    read(new File(fixtures, "manifest_exp.json")), NOW);
            write(new File(home, "experiment-state.json"), "{\"experiment_generation\":8,\"high_water\":8}\n");
            boolean refreshed = m.refresh(NOW);
            check("ExperimentalSessionGenerationDriftTest",
                    r.authorized && !refreshed && !m.active() && "generation_mismatch".equals(m.transport().stopReason()),
                    m.transport().stopReason());
            deleteTree(home);
        }
        // Token deletion on refresh shuts down.
        {
            File home = newTempDir("del");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-del", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA, HOST_SHA,
                    read(new File(fixtures, "manifest_exp.json")), NOW);
            new File(home, "experiment-auth.json").delete();
            boolean refreshed = m.refresh(NOW);
            check("ExperimentalHostTokenDeletionShutdownTest",
                    r.authorized && !refreshed && !m.active() && "missing_token".equals(m.transport().stopReason()),
                    m.transport().stopReason());
            deleteTree(home);
        }
        // Revocation on refresh shuts down and clears memory token.
        {
            File home = newTempDir("rev");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-rev", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA, HOST_SHA,
                    read(new File(fixtures, "manifest_exp.json")), NOW);
            write(new File(home, "experiment-auth-revoked.json"), read(new File(fixtures, "revocation_serial.json")));
            boolean refreshed = m.refresh(NOW);
            boolean cleared = !m.store().memoryHasToken();
            check("ExperimentalHostRevocationRefreshTest",
                    r.authorized && !refreshed && !m.active() && "token_revoked".equals(m.transport().stopReason())
                            && cleared, m.transport().stopReason());
            deleteTree(home);
        }
        // Expiry on refresh.
        {
            File home = newTempDir("exp");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-exp", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA, HOST_SHA,
                    read(new File(fixtures, "manifest_exp.json")), NOW);
            boolean refreshed = m.refresh(NOW + 40L * 86400L);
            check("ExperimentalHostExpiryRefreshTest",
                    r.authorized && !refreshed && !m.active() && "token_expired".equals(m.transport().stopReason()),
                    m.transport().stopReason());
            deleteTree(home);
        }
        // Production manifest is rejected by experimental Host.
        {
            File home = newTempDir("prodman");
            prepare(home, "token_valid.json", "manifest_prod.json", 6);
            ExperimentSessionManager m = new ExperimentSessionManager(home, true, publicKey(), true);
            ExperimentSessionManager.BeginResult r = m.beginSession("sess-prod", "22G100",
                    MACHINE, BUILD, DARWIN, KERNEL_SHA, HOST_SHA,
                    read(new File(fixtures, "manifest_prod.json")), NOW);
            check("ExperimentalHostRejectsProductionManifestTest",
                    !r.authorized && "production_manifest".equals(r.status), r.status);
            deleteTree(home);
        }
        // Default Host transport is closed (real hardware path unavailable).
        {
            TransportShutdownController t = new TransportShutdownController();
            ExperimentalBluetoothGate g = new ExperimentalBluetoothGate();
            boolean opened = t.connect(g, 7, 7);
            boolean ok = !opened && !t.endpointOpen() && !t.workerRunning()
                    && t.retryCount() == 0 && t.restartCount() == 0;
            check("ExperimentalHostTransportDefaultClosedTest", ok, t.state());
        }
        // Direct AuthorizationStore replay check.
        {
            File home = newTempDir("replay");
            prepare(home, "token_valid.json", "manifest_exp.json", 6);
            AuthorizationStore store = new AuthorizationStore(home, true, publicKey());
            ExperimentalBuildProfile p = ExperimentalBuildProfile.select(MACHINE, BUILD, DARWIN);
            AuthorizationStore.AuthResult a = store.evaluate(p, MACHINE, BUILD, DARWIN,
                    KERNEL_SHA, 7, NOW);
            AuthorizationStore.AuthResult b = store.evaluate(p, MACHINE, BUILD, DARWIN,
                    KERNEL_SHA, 7, NOW);
            check("ExperimentalHostReplayTest",
                    a.authorized && !b.authorized && "replay_detected".equals(b.status), b.status);
            deleteTree(home);
        }

        System.out.println("EXPERIMENTAL_HOST total=" + total + " passed=" + (total - failed) + " failed=" + failed);
        if (failed != 0) System.exit(1);
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; ++i) {
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }
}