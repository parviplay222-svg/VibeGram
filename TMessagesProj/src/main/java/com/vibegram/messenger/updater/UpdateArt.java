/*
 * This is the source code of VibeGram for Android.
 */

package com.vibegram.messenger.updater;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * The look of the update window and button, in the style of Telegram's collectible gifts: a radial backdrop, a
 * pattern of little paper planes and sparkles circling on rings around the middle, rising glitter, and a progress
 * ring. Only Canvas drawing, sized by {@code density} (px per dp), so the same code draws the window header and the
 * 56dp button.
 */
final class UpdateArt {

    static final int COLOR_CENTER = 0xFF73C4FF;
    static final int COLOR_MIDDLE = 0xFF2F86F0;
    static final int COLOR_EDGE = 0xFF1A3D9C;
    static final int COLOR_READY_CENTER = 0xFF7BE0A6;
    static final int COLOR_READY_MIDDLE = 0xFF27B07A;
    static final int COLOR_READY_EDGE = 0xFF0E5E55;

    private final float d;
    private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path plane = new Path();
    private final Path sparkle = new Path();
    private final RectF rect = new RectF();

    private float shaderW = -1, shaderH, shaderCx, shaderCy, shaderReady = -1;
    private float glowR = -1, glowCx, glowCy;

    UpdateArt(float density) {
        d = density;
        // a paper plane pointing right, about 2×1.6 units, centred on 0,0
        plane.moveTo(1f, 0f);
        plane.lineTo(-1f, -0.8f);
        plane.lineTo(-0.55f, 0f);
        plane.lineTo(-1f, 0.8f);
        plane.close();
        // a four-pointed sparkle with curved sides
        sparkle.moveTo(0f, -1f);
        sparkle.quadTo(0.12f, -0.12f, 1f, 0f);
        sparkle.quadTo(0.12f, 0.12f, 0f, 1f);
        sparkle.quadTo(-0.12f, 0.12f, -1f, 0f);
        sparkle.quadTo(-0.12f, -0.12f, 0f, -1f);
        sparkle.close();
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        fillPaint.setStyle(Paint.Style.FILL);
    }

    private float dp(float v) {
        return v * d;
    }

    static int mix(int a, int b, float f) {
        f = Math.max(0f, Math.min(1f, f));
        int aa = a >>> 24, ar = a >> 16 & 0xFF, ag = a >> 8 & 0xFF, ab = a & 0xFF;
        int ba = b >>> 24, br = b >> 16 & 0xFF, bg = b >> 8 & 0xFF, bb = b & 0xFF;
        return (int) (aa + (ba - aa) * f) << 24 | (int) (ar + (br - ar) * f) << 16 | (int) (ag + (bg - ag) * f) << 8 | (int) (ab + (bb - ab) * f);
    }

    /**
     * The backdrop: gradient, rings of planes and sparkles turning (odd rings the other way), glitter.
     *
     * @param ready 0 = blue (an update to get), 1 = green (downloaded, ready to install); in between while it changes
     * @param t     seconds, drives the motion
     */
    void drawBackdrop(Canvas canvas, float w, float h, float cx, float cy, float ready, float t, boolean small) {
        if (shaderW != w || shaderH != h || shaderCx != cx || shaderCy != cy || shaderReady != ready) {
            shaderW = w;
            shaderH = h;
            shaderCx = cx;
            shaderCy = cy;
            shaderReady = ready;
            float r = (float) Math.hypot(Math.max(cx, w - cx), Math.max(cy, h - cy));
            backgroundPaint.setShader(new RadialGradient(cx, cy, Math.max(1f, r),
                    new int[]{mix(COLOR_CENTER, COLOR_READY_CENTER, ready), mix(COLOR_MIDDLE, COLOR_READY_MIDDLE, ready), mix(COLOR_EDGE, COLOR_READY_EDGE, ready)},
                    new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        }
        canvas.drawRect(0, 0, w, h, backgroundPaint);

        if (small) {
            // the 56dp button: one ring of six, no glitter
            drawRing(canvas, cx, cy, Math.min(w, h) * 0.36f, 6, dp(4.2f), 46, t * 22f, 0);
            return;
        }
        float maxR = (float) Math.hypot(Math.max(cx, w - cx), Math.max(cy, h - cy));
        float[] radii = {dp(82), dp(122), dp(164), dp(208), dp(254)};
        int[] counts = {7, 10, 13, 16, 19};
        float[] sizes = {dp(8.5f), dp(8f), dp(7.2f), dp(6.4f), dp(5.6f)};
        int[] alphas = {92, 70, 52, 38, 26};
        for (int i = 0; i < radii.length; i++) {
            if (radii[i] - sizes[i] > maxR) {
                break;
            }
            float speed = (i % 2 == 0 ? 1f : -1f) * (7f - i);
            drawRing(canvas, cx, cy, radii[i], counts[i], sizes[i], alphas[i], t * speed, i);
        }
        drawGlitter(canvas, w, h, t);
    }

    private void drawRing(Canvas canvas, float cx, float cy, float radius, int count, float size, int alpha, float turnDeg, int ring) {
        for (int k = 0; k < count; k++) {
            float deg = turnDeg + k * 360f / count + ring * 13f;
            double rad = Math.toRadians(deg);
            float x = cx + (float) Math.cos(rad) * radius;
            float y = cy + (float) Math.sin(rad) * radius;
            boolean star = (k + ring) % 3 == 2;
            if (star) {
                drawSparkle(canvas, x, y, size * 0.85f, alpha);
            } else {
                // planes fly along the ring
                float heading = deg + (turnDeg >= 0 ? 90f : -90f) * (ring % 2 == 0 ? 1 : -1);
                drawPlane(canvas, x, y, size, heading, alpha);
            }
        }
    }

    void drawPlane(Canvas canvas, float x, float y, float size, float headingDeg, int alpha) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFFFFFF);
        fillPaint.setAlpha(alpha);
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.rotate(headingDeg);
        canvas.scale(size, size);
        canvas.drawPath(plane, fillPaint);
        canvas.restoreToCount(save);
    }

    void drawSparkle(Canvas canvas, float x, float y, float size, int alpha) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFFFFFF);
        fillPaint.setAlpha(alpha);
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.scale(size, size);
        canvas.drawPath(sparkle, fillPaint);
        canvas.restoreToCount(save);
    }

    /** Tiny sparkles rising and twinkling; positions come from fixed seeds so nothing is allocated per frame. */
    private void drawGlitter(Canvas canvas, float w, float h, float t) {
        for (int i = 0; i < 22; i++) {
            float seed = i * 12.9898f;
            float rx = fract((float) Math.sin(seed) * 43758.547f);
            float speed = 0.05f + 0.06f * fract((float) Math.sin(seed * 1.7f) * 24634.63f);
            float phase = fract(rx * 7.31f + t * speed);
            float x = rx * w + (float) Math.sin(t * 0.9f + i) * dp(6);
            float y = h * (1.08f - phase * 1.16f);
            float twinkle = 0.5f + 0.5f * (float) Math.sin(t * (2.2f + i % 5 * 0.4f) + i);
            float fade = Math.min(1f, Math.min(phase * 4f, (1f - phase) * 4f));
            int alpha = (int) (200 * twinkle * fade);
            if (alpha > 4) {
                drawSparkle(canvas, x, y, dp(1.6f + 2.4f * fract(rx * 3.3f)), alpha);
            }
        }
    }

    private static float fract(float v) {
        return v - (float) Math.floor(v);
    }

    /** A soft white glow behind the icon. */
    void drawGlow(Canvas canvas, float cx, float cy, float radius, int alpha) {
        if (glowR != radius || glowCx != cx || glowCy != cy) {
            glowR = radius;
            glowCx = cx;
            glowCy = cy;
            glowPaint.setShader(new RadialGradient(cx, cy, Math.max(1f, radius), 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        }
        glowPaint.setAlpha(alpha);
        canvas.drawCircle(cx, cy, radius, glowPaint);
    }

    /** Track + arc + a bright head that runs along it; {@code progress} 0..1. */
    void drawProgressRing(Canvas canvas, float cx, float cy, float r, float stroke, float progress, float t, int trackAlpha) {
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(stroke);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setAlpha(trackAlpha);
        canvas.drawCircle(cx, cy, r, strokePaint);
        rect.set(cx - r, cy - r, cx + r, cy + r);
        float sweep = Math.max(4f, 360f * progress);
        strokePaint.setAlpha(255);
        canvas.drawArc(rect, -90f, sweep, false, strokePaint);
        double a = Math.toRadians(-90f + sweep);
        float hx = cx + (float) Math.cos(a) * r, hy = cy + (float) Math.sin(a) * r;
        float pulse = 0.75f + 0.25f * (float) Math.sin(t * 6f);
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFFFFFF);
        fillPaint.setAlpha((int) (110 * pulse));
        canvas.drawCircle(hx, hy, stroke * 1.6f, fillPaint);
        fillPaint.setAlpha(255);
        canvas.drawCircle(hx, hy, stroke * 0.7f, fillPaint);
    }

    /** Rings spreading out from the icon, used when the update is ready. */
    void drawPulse(Canvas canvas, float cx, float cy, float r0, float t) {
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        for (int i = 0; i < 2; i++) {
            float p = fract(t * 0.55f + i * 0.5f);
            strokePaint.setStrokeWidth(dp(2.2f) * (1f - p) + dp(0.6f));
            strokePaint.setAlpha((int) (150 * (1f - p)));
            canvas.drawCircle(cx, cy, r0 + dp(34) * p, strokePaint);
        }
    }

    /** A rounded download arrow (into a tray) in white, centred; {@code s} = icon size. */
    void drawDownloadIcon(Canvas canvas, float cx, float cy, float s, float bounce, int alpha) {
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setAlpha(alpha);
        strokePaint.setStrokeWidth(s * 0.11f);
        float top = cy - s * 0.42f + bounce, tip = cy + s * 0.12f + bounce;
        canvas.drawLine(cx, top, cx, tip, strokePaint);
        canvas.drawLine(cx - s * 0.22f, tip - s * 0.22f, cx, tip, strokePaint);
        canvas.drawLine(cx + s * 0.22f, tip - s * 0.22f, cx, tip, strokePaint);
        float trayY = cy + s * 0.40f;
        canvas.drawLine(cx - s * 0.34f, trayY - s * 0.14f, cx - s * 0.34f, trayY, strokePaint);
        canvas.drawLine(cx - s * 0.34f, trayY, cx + s * 0.34f, trayY, strokePaint);
        canvas.drawLine(cx + s * 0.34f, trayY, cx + s * 0.34f, trayY - s * 0.14f, strokePaint);
    }

    /** An arrow going up out of a circle: "install". */
    void drawInstallIcon(Canvas canvas, float cx, float cy, float s, float lift, int alpha) {
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setAlpha(alpha);
        strokePaint.setStrokeWidth(s * 0.11f);
        float tip = cy - s * 0.36f - lift, bottom = cy + s * 0.30f - lift;
        canvas.drawLine(cx, bottom, cx, tip, strokePaint);
        canvas.drawLine(cx - s * 0.24f, tip + s * 0.24f, cx, tip, strokePaint);
        canvas.drawLine(cx + s * 0.24f, tip + s * 0.24f, cx, tip, strokePaint);
        canvas.drawLine(cx - s * 0.30f, cy + s * 0.44f, cx + s * 0.30f, cy + s * 0.44f, strokePaint);
    }

    /** A white check on a coloured badge. */
    void drawCheckBadge(Canvas canvas, float cx, float cy, float r, int badgeColor, float appear) {
        if (appear <= 0f) {
            return;
        }
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, r * appear + dp(2.5f) * appear, fillPaint);
        fillPaint.setColor(badgeColor);
        canvas.drawCircle(cx, cy, r * appear, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setAlpha((int) (255 * appear));
        strokePaint.setStrokeWidth(r * 0.24f);
        float s = r * 0.5f * appear;
        canvas.drawLine(cx - s * 0.9f, cy + s * 0.05f, cx - s * 0.25f, cy + s * 0.65f, strokePaint);
        canvas.drawLine(cx - s * 0.25f, cy + s * 0.65f, cx + s * 0.95f, cy - s * 0.6f, strokePaint);
    }
}
