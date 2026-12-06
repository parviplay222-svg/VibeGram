/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.streak;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.style.ReplacementSpan;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;

/** Colours of the streak levels and the small flame icon (list, header, milestones). */
public final class StreakArt {

    private StreakArt() {
    }

    /** Level colours: {flame top, flame bottom, text, screen top, screen bottom}. */
    private static final int[][] TIERS = {
            {0xFFFFD45C, 0xFFFF9500, 0xFFF08A00, 0xFFFFE7B8, 0xFFFFF6E8}, //   1–2  sunny
            {0xFFFFC233, 0xFFFF6A00, 0xFFF26A00, 0xFFFFD9A8, 0xFFFFF3E6}, //   3+   orange
            {0xFFFF9A3D, 0xFFFF3B2F, 0xFFF0452F, 0xFFFFC7B0, 0xFFFFF0EA}, //  10+   ember
            {0xFFFF6B7A, 0xFFE8194F, 0xFFE0234F, 0xFFFFB8C6, 0xFFFFEEF2}, //  30+   red
            {0xFFFF8AE2, 0xFFD52FD8, 0xFFCC2FCF, 0xFFF9B2EE, 0xFFFDEEFB}, // 100+   pink
            {0xFFC9A0FF, 0xFF7C3AED, 0xFF7C3AED, 0xFFD9C2FF, 0xFFF4EEFF}, // 200+   violet
            {0xFF7FDBFF, 0xFF2F6BFF, 0xFF2F6BFF, 0xFFB9D7FF, 0xFFEEF5FF}, // 365+   blue
    };
    private static final int[] BURNED = {0xFFCFCFCF, 0xFF8E8E8E, 0xFF8E8E8E, 0xFFE3E3E3, 0xFFF5F5F5};

    public static int tierOf(int count) {
        if (count >= 365) return 6;
        if (count >= 200) return 5;
        if (count >= 100) return 4;
        if (count >= 30) return 3;
        if (count >= 10) return 2;
        if (count >= 3) return 1;
        return 0;
    }

    public static int[] colors(int count, boolean burned) {
        return burned ? BURNED : TIERS[tierOf(count)];
    }

    /** Colours of a milestone badge (3, 10, 30, 100, 200, 365 days). */
    public static int[] milestoneColors(int milestone) {
        return TIERS[tierOf(milestone)];
    }

    private static final Path flamePath = new Path();
    private static final Path corePath = new Path();
    private static final android.util.LongSparseArray<LinearGradient> shaders = new android.util.LongSparseArray<>();

    static {
        // a 24×24 flame with a small notch on the left, and its light core
        flamePath.moveTo(12f, 1.6f);
        flamePath.cubicTo(13.2f, 4.8f, 19.4f, 8.4f, 19.4f, 14.2f);
        flamePath.cubicTo(19.4f, 18.6f, 16.1f, 22.2f, 12f, 22.2f);
        flamePath.cubicTo(7.9f, 22.2f, 4.6f, 18.6f, 4.6f, 14.2f);
        flamePath.cubicTo(4.6f, 11.2f, 6.2f, 8.9f, 8.1f, 7.1f);
        flamePath.cubicTo(8.2f, 9.3f, 9.2f, 10.8f, 10.6f, 11.4f);
        flamePath.cubicTo(10.1f, 8.2f, 10.7f, 4.6f, 12f, 1.6f);
        flamePath.close();
        corePath.moveTo(12f, 11.8f);
        corePath.cubicTo(13.9f, 13.8f, 15.3f, 15.4f, 15.3f, 17.4f);
        corePath.cubicTo(15.3f, 19.3f, 13.8f, 20.7f, 12f, 20.7f);
        corePath.cubicTo(10.2f, 20.7f, 8.7f, 19.3f, 8.7f, 17.4f);
        corePath.cubicTo(8.7f, 15.7f, 10.3f, 13.8f, 12f, 11.8f);
        corePath.close();
    }

    private static android.graphics.drawable.Drawable fireEmoji;
    private static final Paint layerPaint = new Paint();
    private static float layerSaturation = -1f;

    /**
     * Telegram's own 🔥 emoji with its top-left corner at (x, y), {@code size} px square: the same flame people see in chats.
     * {@code saturation} below 1 makes it paler (grey at 0), {@code alpha} fades it. Falls back to the drawn flame.
     */
    public static void drawFire(Canvas canvas, float x, float y, float size, float saturation, float alpha, Paint fallbackPaint, int top, int bottom) {
        if (fireEmoji == null) {
            fireEmoji = org.telegram.messenger.Emoji.getEmojiDrawable("\uD83D\uDD25");
        }
        if (fireEmoji == null) {
            drawFlame(canvas, fallbackPaint, x, y, size, top, bottom, alpha);
            return;
        }
        fireEmoji.setBounds((int) x, (int) y, (int) (x + size), (int) (y + size));
        if (saturation >= 1f && alpha >= 1f) {
            fireEmoji.draw(canvas);
            return;
        }
        if (layerSaturation != saturation) {
            android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
            m.setSaturation(saturation);
            layerPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
            layerSaturation = saturation;
        }
        layerPaint.setAlpha((int) (255 * alpha));
        canvas.saveLayer(x, y, x + size, y + size, layerPaint);
        fireEmoji.draw(canvas);
        canvas.restore();
    }

    /** Draws the flame icon with its top-left corner at (x, y), {@code size} px square. */
    public static void drawFlame(Canvas canvas, Paint paint, float x, float y, float size, int top, int bottom, float alpha) {
        canvas.save();
        canvas.translate(x, y);
        float s = size / 24f;
        canvas.scale(s, s);
        paint.setStyle(Paint.Style.FILL);
        long key = ((long) top << 32) | (bottom & 0xFFFFFFFFL);
        LinearGradient shader = shaders.get(key);
        if (shader == null) {
            shader = new LinearGradient(0, 1.6f, 0, 22.2f, top, bottom, Shader.TileMode.CLAMP);
            shaders.put(key, shader);
        }
        paint.setShader(shader);
        paint.setAlpha((int) (255 * alpha));
        canvas.drawPath(flamePath, paint);
        paint.setShader(null);
        paint.setColor(ColorUtils.blendARGB(top, 0xFFFFFFFF, 0.55f));
        paint.setAlpha((int) (235 * alpha));
        canvas.drawPath(corePath, paint);
        paint.setAlpha(255);
        canvas.restore();
    }

    /** " 🔥 205" after a name: the flame and the number in the level colour; dimmer while today is still open. */
    public static final class Span extends ReplacementSpan {
        private final int count;
        private final boolean atRisk;
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint numberPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final String number;

        public Span(int count, boolean atRisk) {
            this.count = count;
            this.atRisk = atRisk;
            this.number = String.valueOf(count);
            numberPaint.setTypeface(AndroidUtilities.bold());
        }

        private float iconSize(Paint paint) {
            return paint.getTextSize() * 0.95f;
        }

        @Override
        public int getSize(@NonNull Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            numberPaint.setTextSize(paint.getTextSize() * 0.92f);
            if (fm != null) {
                paint.getFontMetricsInt(fm);
            }
            return (int) Math.ceil(AndroidUtilities.dp(5) + iconSize(paint) + AndroidUtilities.dp(1.5f) + numberPaint.measureText(number));
        }

        @Override
        public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end, float x, int top, int y, int bottom, @NonNull Paint paint) {
            int[] c = colors(count, false);
            float alpha = atRisk ? 0.5f : 1f;
            numberPaint.setTextSize(paint.getTextSize() * 0.92f);
            float size = iconSize(paint);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float textCenter = y + (fm.ascent + fm.descent) / 2f;
            float ix = x + AndroidUtilities.dp(5);
            // while today is still open the flame is pale, like a fire that needs feeding
            drawFire(canvas, ix, textCenter - size / 2f - size * 0.06f, size, atRisk ? 0.15f : 1f, atRisk ? 0.7f : 1f, iconPaint, c[0], c[1]);
            numberPaint.setColor(c[2]);
            numberPaint.setAlpha((int) (255 * (atRisk ? 0.6f : 1f)));
            canvas.drawText(number, ix + size + AndroidUtilities.dp(1.5f), y, numberPaint);
        }
    }

    /** The span as text to append to a name: a placeholder character carrying {@link Span}. */
    public static CharSequence suffix(int count, boolean atRisk) {
        android.text.SpannableString s = new android.text.SpannableString("⁠");
        s.setSpan(new Span(count, atRisk), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** Width of {@link #suffix} for a paint, to leave room for it before ellipsizing a name. */
    public static int suffixWidth(int count, Paint paint) {
        return new Span(count, false).getSize(paint, "", 0, 1, null);
    }

    /** A person's name with the streak flame after it, for the chat header. */
    public static CharSequence withStreak(int account, long dialogId, CharSequence name) {
        try {
            StreakController sc = StreakController.getInstance(account);
            int n = sc.visibleCount(dialogId);
            if (n <= 0 || name == null) {
                return name;
            }
            StreakController.Info info = sc.get(dialogId);
            return android.text.TextUtils.concat(name, suffix(n, info != null && info.state == StreakController.STATE_AT_RISK));
        } catch (Throwable t) {
            org.telegram.messenger.FileLog.e(t);
            return name;
        }
    }
}
