// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class DisplaySocketName {
    static final String ENV = "IDROID_DISPLAY_SOCKET";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    // Stable for this install across Activity/app process restarts, even for a long package name.
    static String forApp(String packageName, int uid) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(packageName.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder("idroid-display-").append(uid).append('-');
            for (byte value : digest) {
                name.append(HEX[(value >>> 4) & 15]).append(HEX[value & 15]);
            }
            return name.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);  // Required by the Java platform.
        }
    }

    private DisplaySocketName() { }
}
