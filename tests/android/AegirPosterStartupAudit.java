// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** OFFLINE AUDIT ONLY: AegirPoster respawns after signal 5 during both normal boot and recovery. */
public final class AegirPosterStartupAudit {
    public static void main(String[] args) {
        String f = MetalAuditSupport.fixture();
        MetalAuditSupport.require(f, "pids 128,137,138,139,140,141,142", "10.10 respawn loop");
        MetalAuditSupport.require(f, "pids 153,158,159", "10.9.1 normal-boot respawn");
        MetalAuditSupport.require(f, "guest restart at 11842-11844", "restart correlation");
        if (!f.contains("correlation")) throw new AssertionError("no correlation marker");
        System.out.println("AegirPosterStartupAudit: PASS (respawn loop in normal + recovery; causal root cause UNKNOWN)");
    }
}
