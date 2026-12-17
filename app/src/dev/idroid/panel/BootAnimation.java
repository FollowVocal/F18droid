// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

/**
 * The splash shown while iOS is starting: the project's anime character (with the F18
 * hairpin) fades in, settles with a soft bounce and breathes gently while it waits.
 * Replaces the earlier Android-robot-eats-apple animation.
 */
final class BootAnimation {
    /** Seconds after which the story has been told; from then it only idles. */
    static final float INTRO = 2.6f;
    /** Logical width and extent above/below the origin. */
    static final float WIDTH = 200, TOP = -100, BOTTOM = 100;

    private final Bitmap art;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();

    BootAnimation(Context context) {
        Bitmap b = null;
        try {
            b = BitmapFactory.decodeResource(context.getResources(), R.drawable.boot_anime);
        } catch (RuntimeException ignored) { }
        art = b;
    }

    /** Draws the picture at t seconds, origin at (cx, cy), unit pixels per logical unit. */
    void draw(Canvas c, float cx, float cy, float unit, float t) {
        if (art == null) return;
        float half = WIDTH / 2f;
        // fade + spring-in
        float u = Math.max(0, Math.min(1, t / 0.65f));
        float v = u - 1;
        float back = 1 + v * v * (2.70158f * v + 1.70158f);
        float alpha = Math.min(1, t / 0.45f);
        float scale = (0.72f + 0.28f * back) * (1 + 0.012f * (float) Math.sin(t * 2.1f));
        float y = (float) Math.sin(t * 1.7f) * 2.2f;  // gentle breathing bob

        // soft mint glow behind the character
        glow.setColor(0xFF8FE0B8);
        glow.setAlpha((int) (48 * alpha * (0.85f + 0.15f * (float) Math.sin(t * 2.1f))));
        c.drawCircle(cx, cy, half * unit * 0.95f * scale, glow);

        float w = WIDTH * unit * scale, h = WIDTH * unit * scale;
        dst.set(cx - w / 2f, cy - h / 2f + y * unit, cx + w / 2f, cy + h / 2f + y * unit);
        paint.setAlpha((int) (255 * alpha));
        c.drawBitmap(art, null, dst, paint);

        // a small sparkle near the F18 hairpin after the character appears
        float sp = Math.max(0, Math.min(1, (t - 0.8f) / 0.5f));
        if (sp > 0) {
            float a = sp * (0.55f + 0.45f * (float) Math.sin(t * 3.4f));
            float px = cx + w * 0.24f, py = cy - h * 0.20f;
            float r = unit * 7.5f * (0.8f + 0.2f * (float) Math.sin(t * 3.4f));
            glow.setColor(0xFFFFFFFF);
            glow.setAlpha((int) (200 * Math.max(0, a)));
            c.save();
            c.rotate(t * 55f, px, py);
            c.drawRect(px - r, py - r * 0.16f, px + r, py + r * 0.16f, glow);
            c.drawRect(px - r * 0.16f, py - r, px + r * 0.16f, py + r, glow);
            c.restore();
        }
    }
}
