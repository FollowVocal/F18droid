// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.WindowInsets;

import java.util.Locale;

/**
 * A light, draggable FPS badge over the panel. It is an ordinary child view of the activity's
 * root, not a system overlay: only its own fixed compact bounds take touches, so every touch
 * outside it reaches the panel/iOS unchanged. It draws directly on a fixed-size opaque canvas
 * without requesting layout or using alpha/elevation, and updates once per second only when
 * the formatted value or color actually changes.
 */
final class FpsOverlay extends View {
    private static final long UPDATE_MS = 1000;
    private static final String POS_X = "ios_fps_x";
    private static final String POS_Y = "ios_fps_y";
    private static final int COLOR_OK = 0xff34c759;
    private static final int COLOR_WARN = 0xffffcc00;
    private static final int COLOR_BAD = 0xffff3b30;
    private static final int COLOR_NONE = 0xff9e9e9e;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final PanelView panel;
    private final SharedPreferences prefs;
    private final int edgeMargin;
    private final int badgeW;
    private final int badgeH;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!enabled || !foreground || pip) return;
            sample();
            handler.postDelayed(this, UPDATE_MS);
        }
    };

    private boolean enabled;
    private boolean foreground;
    private boolean pip;
    private boolean dragging;
    private int activePointer = -1;
    private float fracX = 1f, fracY = 0f;
    private int areaLeft, areaTop, areaRight, areaBottom;
    private boolean boundsReady;
    private float downX, downY, downFingerX, downFingerY;
    private long lastFrames;
    private long lastNanos;
    private int lastConnection;
    private String displayText = "-- FPS";
    private int displayColor = COLOR_NONE;

    FpsOverlay(Context context, PanelView panel) {
        super(context);
        this.panel = panel;
        prefs = context.getSharedPreferences(Ui.PREFS, Context.MODE_PRIVATE);
        edgeMargin = dp(8);
        badgeW = dp(88);
        badgeH = dp(30);
        paint.setTextSize(sp(13));
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        setBackgroundColor(0xff000000);
        setClickable(true);
        setFocusable(false);
        setWillNotDraw(false);
        if (prefs.contains(POS_X) && prefs.contains(POS_Y)) {
            fracX = clamp(prefs.getFloat(POS_X, 1f), 0f, 1f);
            fracY = clamp(prefs.getFloat(POS_Y, 0f), 0f, 1f);
        }
        setVisibility(GONE);
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (enabled && foreground && !pip) updateBounds();
        });
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize(badgeW, widthMeasureSpec),
                resolveSize(badgeH, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setColor(displayColor);
        float cy = getHeight() * 0.5f - (paint.ascent() + paint.descent()) * 0.5f;
        canvas.drawText(displayText, getWidth() * 0.5f, cy, paint);
    }

    /** Re-reads the setting and starts/stops the 1 s updates for the current foreground state. */
    void setForeground(boolean inForeground, boolean inPip) {
        foreground = inForeground;
        pip = inPip;
        enabled = Ui.showIosFps(getContext());
        handler.removeCallbacks(tick);
        if (!enabled || !foreground || pip) {
            dragging = false;
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        resetWindow();
        updateBounds();
        handler.postDelayed(tick, UPDATE_MS);
    }

    void stop() {
        handler.removeCallbacks(tick);
        foreground = false;
    }

    private void sample() {
        int connection = panel.connectionSerial();
        long frames = panel.displayAppliedFrames();
        long now = SystemClock.elapsedRealtimeNanos();
        if (!panel.isConnected()) {
            if (lastConnection != connection || !"-- FPS".equals(displayText)) {
                lastConnection = connection;
                lastFrames = frames;
                lastNanos = now;
                showNoData();
            }
            return;
        }
        if (connection != lastConnection) {
            lastConnection = connection;
            lastFrames = frames;
            lastNanos = now;
            showNoData();
            return;
        }
        long elapsed = now - lastNanos;
        long delta = frames >= lastFrames ? frames - lastFrames : 0;
        if (elapsed <= 0) return;
        double fps = delta * 1_000_000_000.0 / elapsed;
        lastFrames = frames;
        lastNanos = now;
        showFps(fps);
    }

    private void resetWindow() {
        lastConnection = panel.connectionSerial();
        lastFrames = panel.displayAppliedFrames();
        lastNanos = SystemClock.elapsedRealtimeNanos();
        showNoData();
    }

    private void showNoData() {
        updateDisplay("-- FPS", COLOR_NONE);
    }

    private void showFps(double fps) {
        int color = fps >= 50 ? COLOR_OK : fps >= 30 ? COLOR_WARN : COLOR_BAD;
        updateDisplay(String.format(Locale.US, "%.1f FPS", fps), color);
    }

    private void updateDisplay(String text, int color) {
        if (text.equals(displayText) && color == displayColor) return;
        displayText = text;
        displayColor = color;
        invalidate();
    }

    /** Safe rectangle in parent coordinates, inset away from bars and cutouts. */
    void updateBounds() {
        View parent = getParent() instanceof View ? (View) getParent() : null;
        if (parent == null || !enabled || !foreground || pip) return;
        int parentW = parent.getWidth(), parentH = parent.getHeight();
        int ownW = getWidth(), ownH = getHeight();
        if (parentW <= 0 || parentH <= 0 || ownW <= 0 || ownH <= 0) {
            post(this::updateBounds);
            return;
        }
        int left = 0, top = 0, right = 0, bottom = 0;
        WindowInsets wi = parent.getRootWindowInsets();
        if (wi != null) {
            if (Build.VERSION.SDK_INT >= 30) {
                int[] safe = safeInsets30(wi);
                left = safe[0];
                top = safe[1];
                right = safe[2];
                bottom = safe[3];
            } else {
                left = stableInsetLeft(wi);
                top = stableInsetTop(wi);
                right = stableInsetRight(wi);
                bottom = stableInsetBottom(wi);
                if (Build.VERSION.SDK_INT >= 28) {
                    int[] cutout = cutoutInsets28(wi);
                    left = Math.max(left, cutout[0]);
                    top = Math.max(top, cutout[1]);
                    right = Math.max(right, cutout[2]);
                    bottom = Math.max(bottom, cutout[3]);
                }
            }
        }
        areaLeft = left + edgeMargin;
        areaTop = top + edgeMargin;
        areaRight = Math.max(areaLeft, parentW - right - edgeMargin);
        areaBottom = Math.max(areaTop, parentH - bottom - edgeMargin);
        boundsReady = true;
        if (!dragging) applyPosition();
    }

    private void applyPosition() {
        if (!boundsReady) return;
        int ownW = getWidth(), ownH = getHeight();
        if (ownW <= 0 || ownH <= 0) return;
        float maxX = Math.max(0f, areaRight - areaLeft - ownW);
        float maxY = Math.max(0f, areaBottom - areaTop - ownH);
        float x = clamp(areaLeft + fracX * maxX, areaLeft, areaLeft + maxX);
        float y = clamp(areaTop + fracY * maxY, areaTop, areaTop + maxY);
        setX(x);
        setY(y);
    }

    private void savePosition() {
        int ownW = getWidth(), ownH = getHeight();
        if (!boundsReady || ownW <= 0 || ownH <= 0) return;
        float maxX = Math.max(0f, areaRight - areaLeft - ownW);
        float maxY = Math.max(0f, areaBottom - areaTop - ownH);
        fracX = maxX > 0 ? clamp((getX() - areaLeft) / maxX, 0f, 1f) : 0f;
        fracY = maxY > 0 ? clamp((getY() - areaTop) / maxY, 0f, 1f) : 0f;
        prefs.edit().putFloat(POS_X, fracX).putFloat(POS_Y, fracY).apply();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!enabled || !foreground || pip) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!boundsReady) updateBounds();
                activePointer = event.getPointerId(0);
                downX = getX();
                downY = getY();
                downFingerX = downX + event.getX();
                downFingerY = downY + event.getY();
                dragging = true;
                ViewParent parent = getParent();
                if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) return true;
                int idx = event.findPointerIndex(activePointer);
                if (idx < 0) return true;
                float fingerX = getX() + event.getX(idx);
                float fingerY = getY() + event.getY(idx);
                int ownW = getWidth(), ownH = getHeight();
                float maxX = Math.max(0f, areaRight - areaLeft - ownW);
                float maxY = Math.max(0f, areaBottom - areaTop - ownH);
                setX(clamp(downX + (fingerX - downFingerX), areaLeft, areaLeft + maxX));
                setY(clamp(downY + (fingerY - downFingerY), areaTop, areaTop + maxY));
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    savePosition();
                }
                activePointer = -1;
                ViewParent owner = getParent();
                if (owner != null) owner.requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public void onDetachedFromWindow() {
        handler.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    @android.annotation.TargetApi(30)
    private static int[] safeInsets30(WindowInsets wi) {
        android.graphics.Insets safe = wi.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        return new int[]{safe.left, safe.top, safe.right, safe.bottom};
    }

    @android.annotation.TargetApi(28)
    private static int[] cutoutInsets28(WindowInsets wi) {
        android.view.DisplayCutout cutout = wi.getDisplayCutout();
        if (cutout == null) return new int[]{0, 0, 0, 0};
        return new int[]{cutout.getSafeInsetLeft(), cutout.getSafeInsetTop(),
                cutout.getSafeInsetRight(), cutout.getSafeInsetBottom()};
    }

    @SuppressWarnings("deprecation")
    private static int stableInsetLeft(WindowInsets wi) {
        return Build.VERSION.SDK_INT >= 30 ? 0 : wi.getStableInsetLeft();
    }

    @SuppressWarnings("deprecation")
    private static int stableInsetTop(WindowInsets wi) {
        return Build.VERSION.SDK_INT >= 30 ? 0 : wi.getStableInsetTop();
    }

    @SuppressWarnings("deprecation")
    private static int stableInsetRight(WindowInsets wi) {
        return Build.VERSION.SDK_INT >= 30 ? 0 : wi.getStableInsetRight();
    }

    @SuppressWarnings("deprecation")
    private static int stableInsetBottom(WindowInsets wi) {
        return Build.VERSION.SDK_INT >= 30 ? 0 : wi.getStableInsetBottom();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
