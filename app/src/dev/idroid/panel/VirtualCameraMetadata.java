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
}
