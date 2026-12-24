// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** OFFLINE AUDIT ONLY: known shader from prior audit is calliope_star_fsh; exact current call site UNKNOWN. */
public final class ShaderConfigurationAudit {
    public static void main(String[] args) {
        String d = MetalAuditSupport.doc("docs/history/KNOWN-ISSUES-pre-r114.md");
        MetalAuditSupport.require(d, "calliope_star_fsh", "known shader name");
        MetalAuditSupport.require(d, "pipeline", "pipeline refusal evidence");
        System.out.println("ShaderConfigurationAudit: PASS (known shader calliope_star_fsh; exact 22G100 runtime args UNKNOWN)");
    }
}
