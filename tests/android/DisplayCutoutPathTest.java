// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Region;

/** Run on an Android runtime with real graphics natives. */
public final class DisplayCutoutPathTest {
    public static void main(String[] args) {
        Path circle = new Path();
        circle.moveTo(0, 0);
        circle.addCircle(540, 66, 36, Path.Direction.CW);
        expect(circle, new Rect(504, 30, 576, 102), false);
        Path window = new Path();
        window.addRect(506, 0, 574, 144, Path.Direction.CW);
        expect(window, new Rect(506, 0, 574, 144), true);
        Path drop = new Path();
        drop.moveTo(504, 0);
        drop.lineTo(576, 0);
        drop.lineTo(576, 84);
        drop.quadTo(576, 120, 540, 120);
        drop.quadTo(504, 120, 504, 84);
        drop.close();
        expect(drop, new Rect(504, 0, 576, 120), false);
        if (Device.cutoutRegion(null, 1080, 2400) != null
                || Device.cutoutRegion(new Path(), 1080, 2400) != null)
            throw new AssertionError("missing/empty path must fall back");
    }

    private static void expect(Path path, Rect expected, boolean rectangular) {
        Region region = Device.cutoutRegion(path, 1080, 2400);
        if (region == null || region.isRect() != rectangular || !expected.equals(region.getBounds()))
            throw new AssertionError("Region bounds/class mismatch: " + region + " expected " + expected);
    }
}
