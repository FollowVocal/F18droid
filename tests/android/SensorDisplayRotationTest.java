// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** HOST MOCK: sensor orientation + display rotation + lens facing matrix. */
public final class SensorDisplayRotationTest {
    static int o(int sensor, int facing, int device, int pixel) {
        return CameraExifMetadata.orientationForCapture(0, sensor, facing, device, pixel);
    }
    static void expect(int actual, int expected, String label) {
        if (actual != expected) throw new AssertionError(label + " expected=" + expected + " actual=" + actual);
    }
    public static void main(String[] args) {
        int back = CameraExifMetadata.LENS_FACING_BACK;
        int front = CameraExifMetadata.LENS_FACING_FRONT;
        // Back camera: (sensor - device) % 360.
        expect(o(90, back, 0, 0), 6, "back 90/0");
        expect(o(90, back, 90, 0), 1, "back 90/90");
        expect(o(90, back, 180, 0), 8, "back 90/180");
        expect(o(90, back, 270, 0), 3, "back 90/270");
        expect(o(0, back, 0, 0), 1, "back 0/0");
        expect(o(180, back, 0, 0), 3, "back 180/0");
        expect(o(270, back, 0, 0), 8, "back 270/0");
        // Front camera: (sensor + device) % 360, mirrored horizontally.
        expect(o(270, front, 0, 0), 5, "front 270/0");
        expect(o(270, front, 90, 0), 2, "front 270/90");
        expect(o(270, front, 180, 0), 7, "front 270/180");
        expect(o(270, front, 270, 0), 4, "front 270/270");
        // Unknown facing is treated as non-mirrored; negative rotations normalize.
        expect(CameraExifMetadata.normalizeRotation(-90), 270, "normalize");
        System.out.println("SensorDisplayRotationTest: PASS");
    }
}
