// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Single source of truth for the current Guest camera's virtual capture identity.
 * D27 exposes Apple iPhone 14 (iPhone14,7); D93 exposes Apple iPhone 16 Pro (iPhone17,1).
 * Never derive these values from Android Build.MODEL / Build.MANUFACTURER.
 */
final class VirtualCameraMetadata {
    static final String MAKE = "Apple";
    static final String SOFTWARE = "F18droid R118.3.4 virtual camera";

    private VirtualCameraMetadata() {}

    static String model(Device guest) {
        return guest == null ? "iPhone 14" : guest.name;
    }

    static String productType(Device guest) {
        return guest == null ? "iPhone14,7" : guest.productType();
    }

    static String software(Device guest) {
        return SOFTWARE + " (" + productType(guest) + ")";
    }

    /** Replace Host vendor lens identity (e.g. OPPO Find X9) with the Guest camera's identity. */
    static boolean isHostVendorLens(String lens) {
        if (lens == null) return false;
        String lower = lens.toLowerCase(java.util.Locale.US);
        return lower.contains("oppo") || lower.contains("oneplus") || lower.contains("realme")
                || lower.contains("find x") || lower.contains("plj110");
    }

    static String lensModel(Device guest, String rawLens) {
        if (rawLens == null || rawLens.trim().isEmpty()) return null;
        String lower = rawLens.toLowerCase(java.util.Locale.US);
        String side = lower.contains("front") ? " front camera" : " back camera";
        if (isHostVendorLens(rawLens)) return model(guest) + side;
        return rawLens;
    }
}
