// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Production camera zoom control for the rear Guest camera.
 *
 * <p>The Guest Camera app currently exposes 0.5/1x/2x inconsistently across capture modes.
 * This strip is shown only while the rear camera preview is live, above the panel, and drives
 * the same CameraLink zoom path as the Guest zoom socket (0.5 -> Host 0.6, 1 -> 1, 2 -> 2).
 * It does not replace or fake the Guest native lens buttons; it is the compatibility entry.
 */
final class CameraZoomBar {
    private static final float[] BASE_ZOOMS = {0.5f, 1.0f, 2.0f};
    private static final String[] BASE_LABELS = {"0.5×", "1×", "2×"};
    // D93's native rear row only offers 1x/2x; add a 5x compatibility shortcut on top of the
    // same continuous CameraLink zoom path (Host logical camera 0.6..20.0). This is a shortcut,
    // not a claim that 5x is optical telephoto; the actual physical lens is chosen by the HAL.
    private static final float[] D93_ZOOMS = {0.5f, 1.0f, 2.0f, 5.0f};
    private static final String[] D93_LABELS = {"0.5×", "1×", "2×", "5×"};
    private final MainActivity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout bar;
    private final float[] zooms;
    private final TextView[] buttons;
    private boolean active;
    private float lastZoom = -1f;

    CameraZoomBar(MainActivity activity) {
        this.activity = activity;
        boolean teleShortcut = Device.current(activity) == Device.IPHONE16PRO;
        zooms = teleShortcut ? D93_ZOOMS : BASE_ZOOMS;
        String[] labels = teleShortcut ? D93_LABELS : BASE_LABELS;
        buttons = new TextView[zooms.length];
        int dp = Math.round(activity.getResources().getDisplayMetrics().density);
        bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        int p = dp * 4;
        bar.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xcc14181e);
        bg.setCornerRadius(dp * 24);
        bar.setBackground(bg);
        bar.setVisibility(View.GONE);

        for (int i = 0; i < zooms.length; i++) {
            final int index = i;
            TextView b = new TextView(activity);
            b.setText(labels[i]);
            b.setTextColor(Color.WHITE);
            b.setTextSize(13);
            b.setGravity(Gravity.CENTER);
            b.setMinWidth(dp * 44);
            b.setPadding(dp * 7, dp * 8, dp * 7, dp * 8);
            b.setContentDescription("F18 相机倍率 " + labels[i]);
            b.setOnClickListener(v -> {
                CameraLink camera = activity.cameraLink();
                if (camera != null) camera.setUiZoom(zooms[index]);
                refresh();
            });
            buttons[i] = b;
            bar.addView(b, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        lp.setMargins(0, 0, dp * 6, 0);
        android.view.View parent = activity.findViewById(android.R.id.content);
        if (parent instanceof FrameLayout) ((FrameLayout) parent).addView(bar, lp);
        else bar.setVisibility(View.GONE);
    }

    void setActive(boolean active) {
        this.active = active;
        handler.removeCallbacks(tick);
        if (active) {
            refresh();
            handler.postDelayed(tick, 350);
        } else {
            bar.setVisibility(View.GONE);
            lastZoom = -1f;
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!active) return;
            refresh();
            handler.postDelayed(this, 350);
        }
    };

    private void refresh() {
        CameraLink camera = activity.cameraLink();
        boolean show = active && camera != null && camera.hasRearPreviewForUi();
        bar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        float zoom = camera.uiZoom();
        if (Math.abs(zoom - lastZoom) < 0.001f) return;
        lastZoom = zoom;
        int selected = 0;
        for (int i = 1; i < zooms.length; i++)
            if (Math.abs(zooms[i] - zoom) < Math.abs(zooms[selected] - zoom)) selected = i;
        for (int i = 0; i < buttons.length; i++) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(20f);
            bg.setColor(i == selected ? 0xffffcc00 : 0x00000000);
            buttons[i].setBackground(bg);
            buttons[i].setTextColor(i == selected ? Color.BLACK : Color.WHITE);
        }
    }
}
