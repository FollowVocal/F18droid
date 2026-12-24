// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** OFFLINE AUDIT ONLY: prior XRProbe evidence says ExtendedRangeRead/BGR10_XR formats are refused. */
public final class PixelFormatAudit {
    public static void main(String[] args) {
        String d = MetalAuditSupport.doc("docs/history/KNOWN-ISSUES-pre-r114.md");
        MetalAuditSupport.require(d, "ExtendedRangeRead", "ExtendedRangeRead evidence");
        MetalAuditSupport.require(d, "BGR10_XR_sRGB", "BGR10_XR format evidence");
        MetalAuditSupport.require(d, "NotImplemented", "format refusal evidence");
        System.out.println("PixelFormatAudit: PASS (prior format evidence; exact pixelFormat0/1 for this crash UNKNOWN)");
    }
}
