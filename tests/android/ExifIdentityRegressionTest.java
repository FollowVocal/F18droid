// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class ExifIdentityRegressionTest {
    public static void main(String[] args) throws Exception {
        Iphone14ExifTest.main(new String[0]);
        GuestDeviceMakeModelTest.main(new String[0]);
        System.out.println("ExifIdentityRegressionTest OK");
    }
}
