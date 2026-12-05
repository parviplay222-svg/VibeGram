/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.streak;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;

import androidx.core.graphics.ColorUtils;

import java.util.Random;

/**
 * «Искорка» — VibeGram's streak mascot: a round little flame with a face, drawn and animated in code.
 * It breathes, its tongues flicker, it blinks and looks around; tap it and it jumps and laughs.
 * Mood follows the streak: happy (today counted), worried (someone still has to write today),
 * asleep and grey with smoke (burned). Colour follows the level.
 *
 * Everything is drawn in a 200×230 design box scaled to the view; nothing is allocated per frame
 * except gradients when the size or colour changes.
 */
public class StreakMascotView extends View {

    public static final int MOOD_HAPPY = 0, MOOD_WORRIED = 1, MOOD_BURNED = 2;

    private static final float W = 200f, H = 230f;

    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint facePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sparkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path body = new Path();
    private final Path tmpPath = new Path();
    private final RectF rect = new RectF();
    private final Random random = new Random();

    private int topColor = 0xFFFFC233, bottomColor = 0xFFFF6A00;
    private int mood = MOOD_HAPPY;
    private int level;
    private boolean paused;

    private LinearGradient bodyShader;
    private RadialGradient glowShader;
    private int shaderKey;

    private long startTime = SystemClock.uptimeMillis();
    private long nextBlink, blinkStart = -1;
    private long jumpStart = -1;
    private float lookX, lookTarget;
    private long nextLook;

    private static final int SPARKS = 14;
    private final float[] sparkX = new float[SPARKS], sparkY = new float[SPARKS], sparkLife = new float[SPARKS],
            sparkSpeed = new float[SPARKS], sparkSize = new float[SPARKS];

    public StreakMascotView(Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < SPARKS; i++) {
            resetSpark(i, true);
        }
        nextBlink = startTime + 1500;
        nextLook = startTime + 2500;
        setOnClickListener(v -> jump());
    }

    public void setLook(int count, int mood) {
        int[] c = StreakArt.colors(count, mood == MOOD_BURNED);
        this.topColor = c[0];
        this.bottomColor = c[1];
        this.mood = mood;
        this.level = StreakArt.tierOf(count);
        shaderKey = 0;
        invalidate();
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        if (!paused) {
            invalidate();
        }
    }

    public void jump() {
        if (mood == MOOD_BURNED) {
            // a sleepy wobble, no jump
            jumpStart = SystemClock.uptimeMillis() - 600;
        } else {
            jumpStart = SystemClock.uptimeMillis();
            for (int i = 0; i < SPARKS; i++) {
                resetSpark(i, false);
                sparkLife[i] = random.nextFloat() * 0.3f;
                sparkSpeed[i] *= 2.2f;
            }
        }
        try {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Exception ignore) {
        }
        invalidate();
    }

    private void resetSpark(int i, boolean anywhere) {
        sparkX[i] = 40 + random.nextFloat() * 120;
        sparkY[i] = anywhere ? 30 + random.nextFloat() * 160 : 140 + random.nextFloat() * 50;
        sparkLife[i] = anywhere ? random.nextFloat() : 0;
        sparkSpeed[i] = 0.25f + random.nextFloat() * 0.35f;
        sparkSize[i] = 1.6f + random.nextFloat() * 2.4f;
    }

    private void ensureShaders() {
        int key = topColor * 31 + bottomColor;
        if (shaderKey == key && bodyShader != null) {
            return;
        }
        shaderKey = key;
        bodyShader = new LinearGradient(0, 20, 0, 210, topColor, bottomColor, Shader.TileMode.CLAMP);
        glowShader = new RadialGradient(100, 130, 110,
                new int[]{ColorUtils.setAlphaComponent(bottomColor, mood == MOOD_BURNED ? 30 : 90), ColorUtils.setAlphaComponent(topColor, 30), Color.TRANSPARENT},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    private static float ease(float t) {
        return 1f - (1f - t) * (1f - t);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final long now = SystemClock.uptimeMillis();
        final float t = (now - startTime) / 1000f;
        final float vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) {
            return;
        }
        ensureShaders();
        final boolean burned = mood == MOOD_BURNED;

        // timers: blink, look around
        if (!burned && now >= nextBlink && blinkStart < 0) {
            blinkStart = now;
        }
        float blink = 1f;
        if (blinkStart >= 0) {
            float p = (now - blinkStart) / 160f;
            if (p >= 1f) {
                blinkStart = -1;
                nextBlink = now + 2200 + random.nextInt(2600);
            } else {
                blink = Math.abs(1f - 2f * p);
            }
        }
        if (now >= nextLook) {
            lookTarget = burned ? 0 : (random.nextFloat() * 2f - 1f) * 4f;
            nextLook = now + 1800 + random.nextInt(2500);
        }
        lookX += (lookTarget - lookX) * 0.08f;

        // jump: up and back with a squash on landing
        float jumpY = 0, squash = 0;
        boolean laughing = false;
        if (jumpStart >= 0) {
            float p = (now - jumpStart) / 900f;
            if (p >= 1f) {
                jumpStart = -1;
            } else {
                laughing = !burned;
                if (!burned) {
                    if (p < 0.45f) {
                        jumpY = -34f * ease(p / 0.45f);
                    } else if (p < 0.8f) {
                        float q = (p - 0.45f) / 0.35f;
                        jumpY = -34f * (1f - q * q);
                    } else {
                        squash = (float) Math.sin((p - 0.8f) / 0.2f * Math.PI) * 0.08f;
                    }
                } else {
                    squash = (float) Math.sin(p * Math.PI * 3) * 0.02f * (1f - p);
                }
            }
        }

        float breathe = (float) Math.sin(t * (burned ? 1.2f : 2.4f)) * (burned ? 0.015f : 0.03f);
        float sx = 1f - breathe * 0.6f + squash, sy = 1f + breathe - squash;
        float bob = burned ? 0 : (float) Math.sin(t * 2.4f) * 2f;

        float scale = Math.min(vw / W, vh / H);
        canvas.save();
        canvas.translate((vw - W * scale) / 2f, (vh - H * scale) / 2f);
        canvas.scale(scale, scale);

        // glow and shadow
        glowPaint.setShader(glowShader);
        canvas.drawCircle(100, 130, 110, glowPaint);
        glowPaint.setShader(null);
        float shadowW = 62f * (1f + jumpY / 120f);
        glowPaint.setColor(0x26000000);
        rect.set(100 - shadowW, 214, 100 + shadowW, 226);
        canvas.drawOval(rect, glowPaint);

        // body
        canvas.save();
        canvas.translate(0, jumpY + bob);
        canvas.scale(sx, sy, 100, 210);
        float f1 = burned ? 0 : (float) Math.sin(t * 5.3f) * 4f;
        float f2 = burned ? 0 : (float) Math.sin(t * 6.1f + 1.3f) * 3.5f;
        float f3 = burned ? 0 : (float) Math.sin(t * 4.4f + 2.1f) * 3f;
        float tipH = burned ? 46 : 18 + (float) Math.sin(t * 3.7f) * 3f;
        buildBody(f1, f2, f3, tipH, burned);
        bodyPaint.setShader(bodyShader);
        canvas.drawPath(body, bodyPaint);

        // inner light
        shinePaint.setColor(ColorUtils.setAlphaComponent(0xFFFFFFFF, burned ? 40 : 70));
        rect.set(58, 112, 142, 200);
        canvas.drawOval(rect, shinePaint);
        shinePaint.setColor(ColorUtils.setAlphaComponent(0xFFFFFFFF, burned ? 70 : 150));
        rect.set(52, 96, 66, 124);
        canvas.save();
        canvas.rotate(-18, 59, 110);
        canvas.drawOval(rect, shinePaint);
        canvas.restore();

        drawFace(canvas, blink, laughing, burned);
        canvas.restore();

        if (burned) {
            drawSmoke(canvas, t);
        } else {
            drawSparks(canvas, now);
            if (level >= 3) {
                drawStars(canvas, t);
            }
        }
        canvas.restore();

        if (!paused && isShown()) {
            postInvalidateOnAnimation();
        }
    }

    /** The flame outline: a round bottom and three tongues on top that sway independently. */
    private void buildBody(float f1, float f2, float f3, float tipH, boolean burned) {
        body.reset();
        body.moveTo(100, 210);
        body.cubicTo(52, 210, 34, 180, 34, 150);
        body.cubicTo(34, 122, 46, 104, 54 + f2 * 0.4f, 86);
        if (burned) {
            body.cubicTo(62, 70, 80, 58, 100, 56);
            body.cubicTo(120, 58, 138, 70, 146, 86);
        } else {
            body.cubicTo(56 + f2, 70, 52 + f2, 58, 50 + f2, 46);       // left tongue
            body.cubicTo(64 + f2 * 0.5f, 54, 74, 64, 78, 72);
            body.cubicTo(80 + f1 * 0.4f, 52, 94 + f1, 32, 100 + f1, tipH); // main tip
            body.cubicTo(108 + f1, 34, 120, 52, 122, 70);
            body.cubicTo(128, 62, 138 + f3 * 0.5f, 54, 150 + f3, 50);  // right tongue
            body.cubicTo(149 + f3, 62, 148, 76, 146, 86);
        }
        body.cubicTo(156, 104, 166, 122, 166, 150);
        body.cubicTo(166, 180, 148, 210, 100, 210);
        body.close();
    }

    private void drawFace(Canvas canvas, float blink, boolean laughing, boolean burned) {
        int ink = ColorUtils.blendARGB(bottomColor, 0xFF2A1630, 0.72f);
        float ex = lookX;
        // cheeks
        if (!burned) {
            facePaint.setColor(ColorUtils.setAlphaComponent(0xFFFF5D8F, 70));
            rect.set(58, 152, 78, 164);
            canvas.drawOval(rect, facePaint);
            rect.set(122, 152, 142, 164);
            canvas.drawOval(rect, facePaint);
        }
        strokePaint.setColor(ink);
        if (burned || laughing) {
            // closed eyes: little arcs (asleep when burned, squinting with laughter)
            strokePaint.setStrokeWidth(4f);
            tmpPath.reset();
            if (burned) {
                tmpPath.moveTo(74, 138);
                tmpPath.quadTo(81, 144, 88, 138);
                tmpPath.moveTo(112, 138);
                tmpPath.quadTo(119, 144, 126, 138);
            } else {
                tmpPath.moveTo(73, 140);
                tmpPath.quadTo(81, 130, 89, 140);
                tmpPath.moveTo(111, 140);
                tmpPath.quadTo(119, 130, 127, 140);
            }
            canvas.drawPath(tmpPath, strokePaint);
        } else {
            // open eyes with a highlight; blinking squeezes them
            facePaint.setColor(ink);
            float eh = 12f * Math.max(0.12f, blink);
            rect.set(73 + ex, 138 - eh, 89 + ex, 138 + eh);
            canvas.drawOval(rect, facePaint);
            rect.set(111 + ex, 138 - eh, 127 + ex, 138 + eh);
            canvas.drawOval(rect, facePaint);
            if (blink > 0.5f) {
                facePaint.setColor(0xFFFFFFFF);
                canvas.drawCircle(84 + ex, 132, 3.4f, facePaint);
                canvas.drawCircle(122 + ex, 132, 3.4f, facePaint);
                canvas.drawCircle(78.5f + ex, 142, 1.6f, facePaint);
                canvas.drawCircle(116.5f + ex, 142, 1.6f, facePaint);
            }
            if (mood == MOOD_WORRIED) {
                strokePaint.setStrokeWidth(3.4f);
                tmpPath.reset();
                tmpPath.moveTo(72, 121);
                tmpPath.lineTo(88, 115);
                tmpPath.moveTo(128, 121);
                tmpPath.lineTo(112, 115);
                canvas.drawPath(tmpPath, strokePaint);
            }
        }
        // mouth
        tmpPath.reset();
        if (laughing) {
            facePaint.setColor(ink);
            tmpPath.moveTo(88, 160);
            tmpPath.quadTo(100, 160, 112, 160);
            tmpPath.quadTo(110, 178, 100, 178);
            tmpPath.quadTo(90, 178, 88, 160);
            tmpPath.close();
            canvas.drawPath(tmpPath, facePaint);
            facePaint.setColor(0xFFFF6F8E);
            rect.set(94, 169, 106, 177);
            canvas.drawOval(rect, facePaint);
        } else if (burned) {
            strokePaint.setStrokeWidth(3.4f);
            tmpPath.moveTo(93, 166);
            tmpPath.quadTo(100, 162, 107, 166);
            canvas.drawPath(tmpPath, strokePaint);
        } else if (mood == MOOD_WORRIED) {
            strokePaint.setStrokeWidth(3.4f);
            tmpPath.moveTo(90, 166);
            tmpPath.quadTo(95, 162, 100, 166);
            tmpPath.quadTo(105, 170, 110, 166);
            canvas.drawPath(tmpPath, strokePaint);
        } else {
            strokePaint.setStrokeWidth(3.8f);
            tmpPath.moveTo(89, 160);
            tmpPath.quadTo(100, 172, 111, 160);
            canvas.drawPath(tmpPath, strokePaint);
        }
    }

    private void drawSparks(Canvas canvas, long now) {
        int light = ColorUtils.blendARGB(topColor, 0xFFFFFFFF, 0.45f);
        for (int i = 0; i < SPARKS; i++) {
            sparkLife[i] += 0.006f * (1f + sparkSpeed[i]);
            sparkY[i] -= sparkSpeed[i];
            if (sparkLife[i] >= 1f || sparkY[i] < 0) {
                resetSpark(i, false);
            }
            float a = (float) Math.sin(sparkLife[i] * Math.PI);
            sparkPaint.setColor(ColorUtils.setAlphaComponent(light, (int) (200 * a)));
            canvas.drawCircle(sparkX[i] + (float) Math.sin(sparkLife[i] * 9 + i) * 3f, sparkY[i], sparkSize[i] * (0.6f + a * 0.4f), sparkPaint);
        }
    }

    /** Twinkling four-point stars for higher levels (more of them the higher the level). */
    private static final float[][] STARS = {{28, 70}, {176, 84}, {20, 150}, {182, 160}, {44, 30}, {160, 28}};

    private void drawStars(Canvas canvas, float t) {
        int n = Math.min(6, level);
        for (int i = 0; i < n; i++) {
            float a = 0.5f + 0.5f * (float) Math.sin(t * 2.2f + i * 1.7f);
            float r = 4f + 3f * a;
            sparkPaint.setColor(ColorUtils.setAlphaComponent(0xFFFFFFFF, (int) (230 * a)));
            tmpPath.reset();
            float cx = STARS[i][0], cy = STARS[i][1];
            tmpPath.moveTo(cx, cy - r * 1.6f);
            tmpPath.quadTo(cx, cy, cx + r * 1.6f, cy);
            tmpPath.quadTo(cx, cy, cx, cy + r * 1.6f);
            tmpPath.quadTo(cx, cy, cx - r * 1.6f, cy);
            tmpPath.quadTo(cx, cy, cx, cy - r * 1.6f);
            canvas.drawPath(tmpPath, sparkPaint);
        }
    }

    private void drawSmoke(Canvas canvas, float t) {
        for (int i = 0; i < 3; i++) {
            float p = ((t * 0.35f) + i / 3f) % 1f;
            float y = 50 - p * 46;
            float x = 100 + (float) Math.sin(p * 6 + i) * 10;
            sparkPaint.setColor(ColorUtils.setAlphaComponent(0xFF9E9E9E, (int) (120 * (1f - p))));
            canvas.drawCircle(x, y, 6 + p * 10, sparkPaint);
        }
    }
}
