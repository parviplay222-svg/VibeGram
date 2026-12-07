/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.AvatarDrawable;

import java.util.ArrayList;
import java.util.Locale;

/**
 * The cards of "Итоги года", styled as a New Year postcard: a garland of twinkling bulbs along the top, falling snow,
 * snowdrifts with little fir trees, Merriweather serif numbers in gold, people as tree ornaments, icicles for the months,
 * a wreath for the hours, a candy cane for the balance and a candle for the streak.
 *
 * <p>Each card draws itself on any canvas at any size, laid out on a 360×640 design area (the saved picture is exactly
 * that area), so the picture looks like the screen.
 */
final class YearCards {

    interface Avatars {
        Bitmap bitmap(long dialogId);
    }

    static final float DESIGN_W = 360, DESIGN_H = 640;

    // palette: a winter night, pine, cranberry, cream paper; gold, red, green, ice
    static final int NIGHT_TOP = 0xFF0A1530, NIGHT_BOTTOM = 0xFF1B2F5C;
    static final int PINE_TOP = 0xFF0E3B2D, PINE_BOTTOM = 0xFF082419;
    static final int BERRY_TOP = 0xFFA0172F, BERRY_BOTTOM = 0xFF5A0819;
    static final int PAPER_TOP = 0xFFF8F2E6, PAPER_BOTTOM = 0xFFEFE3CB;
    static final int GOLD = 0xFFF2C14E, GOLD_LIGHT = 0xFFFFEBB0, GOLD_DARK = 0xFFB97A1A;
    static final int RED = 0xFFD7263D, GREEN = 0xFF1F8A5B, BLUE = 0xFF3A86FF, ICE = 0xFFD6ECFF;
    static final int INK = 0xFF1B2433, INK_SOFT = 0xFF6B6455, SNOW = 0xFFFFFFFF;

    private YearCards() {
    }

    static ArrayList<Card> build(YearReviewData d, Avatars avatars) {
        ArrayList<Card> cards = new ArrayList<>();
        cards.add(new IntroCard(d));
        if (d.isEmpty()) {
            cards.add(new EmptyCard(d));
            return cards;
        }
        cards.add(new MessagesCard(d));
        cards.add(new PeopleCard(d, avatars));
        cards.add(new TopPersonCard(d, avatars));
        if (d.top.size() >= 2) {
            cards.add(new TopFiveCard(d, avatars));
        }
        if (d.busiestMonth() >= 0) {
            cards.add(new MonthCard(d));
        }
        if (d.persona() >= 0) {
            cards.add(new PersonaCard(d));
        }
        if (d.balance() >= 0) {
            cards.add(new BalanceCard(d));
        }
        if (d.streakDays >= 2) {
            cards.add(new StreakCard(d, avatars));
        }
        cards.add(new SummaryCard(d, avatars));
        return cards;
    }

    /** The night with snow and the garland, nothing on it: behind the loading screen. */
    static Card backdrop(YearReviewData d) {
        return new Card(d, NIGHT_TOP, NIGHT_BOTTOM, true) {
            @Override
            void content(Canvas c, float w, float h, float u, float t, float time) {
            }
        };
    }

    // ================================================================== fonts

    static Typeface serif() {
        return AndroidUtilities.getTypeface("fonts/mw_bold.ttf");
    }

    static Typeface serifItalic() {
        return AndroidUtilities.getTypeface("fonts/mw_bolditalic.ttf");
    }

    static Typeface condensed() {
        return AndroidUtilities.getTypeface("fonts/rcondensedbold.ttf");
    }

    static Typeface medium() {
        return AndroidUtilities.getTypeface("fonts/rmedium.ttf");
    }

    static Typeface regular() {
        return Typeface.DEFAULT;
    }

    // ================================================================== base

    abstract static class Card {
        final YearReviewData d;
        final int top, bottom;
        final boolean dark;
        boolean garland = true, trees = true;

        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final RectF rect = new RectF();
        final Path path = new Path();

        Card(YearReviewData d, int top, int bottom, boolean dark) {
            this.d = d;
            this.top = top;
            this.bottom = bottom;
            this.dark = dark;
        }

        int ink() {
            return dark ? SNOW : INK;
        }

        int inkSoft() {
            return dark ? 0xB8FFFFFF : INK_SOFT;
        }

        final void draw(Canvas c, float w, float h, float appear, float time) {
            draw(c, w, h, appear, time, 0, 0);
        }

        /**
         * Background and snow fill the whole canvas; everything else is laid out on the 360×640 design area fitted
         * between the insets. The snowdrift at the bottom of the design area is extended down to the canvas edge.
         */
        final void draw(Canvas c, float w, float h, float appear, float time, float topInset, float bottomInset) {
            float availH = Math.max(1, h - topInset - bottomInset);
            float u = Math.min(w / DESIGN_W, availH / DESIGN_H);
            float dw = DESIGN_W * u, dh = DESIGN_H * u;
            float ox = (w - dw) / 2, oy = topInset + (availH - dh) / 2;

            paint.setShader(new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
            snow(c, w, h, u, time);

            int save = c.save();
            c.translate(ox, oy);
            if (garland) {
                garland(c, dw, u, time);
            }
            float t = ease(appear);
            int inner = c.save();
            c.translate(0, (1f - t) * 18 * u);
            content(c, dw, dh, u, t, time);
            c.restoreToCount(inner);
            drifts(c, dw, dh, u, h - (oy + dh), ox);
            footer(c, dw, dh, u);
            c.restoreToCount(save);
        }

        abstract void content(Canvas c, float w, float h, float u, float t, float time);

        // ---------------------------------------------------------- the season

        /** Falling snow, the same flakes every time (no random), drifting with time. */
        void snow(Canvas c, float w, float h, float u, float time) {
            int count = 90;
            for (int i = 0; i < count; i++) {
                float seedX = fract(i * 0.6180339f + 0.13f), seedY = fract(i * 0.7548776f + 0.41f), seedS = fract(i * 0.5698403f);
                float size = (0.8f + seedS * 2.2f) * u;
                float speed = (10 + seedS * 26) * u;
                float y = (seedY * (h + 20 * u) + time * speed) % (h + 20 * u) - 10 * u;
                float x = seedX * w + (float) Math.sin(time * (0.6f + seedS) + i) * 8 * u;
                paint.setColor(dark ? ColorUtils.setAlphaComponent(SNOW, (int) (110 + 120 * seedS)) : ColorUtils.setAlphaComponent(0xFFB8C6D8, (int) (90 + 90 * seedS)));
                c.drawCircle(x, y, size, paint);
            }
        }

        /** A sagging wire with bulbs that twinkle, across the top. */
        void garland(Canvas c, float w, float u, float time) {
            float[] ax = {-12 * u, w * 0.33f, w * 0.67f, w + 12 * u};
            float[] ay = {14 * u, 20 * u, 16 * u, 22 * u};
            float sag = 26 * u;
            int[] colors = {RED, GOLD, GREEN, BLUE};
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.6f * u);
            paint.setColor(dark ? 0xFF2D3B2F : 0xFF4B5A45);
            path.reset();
            path.moveTo(ax[0], ay[0]);
            for (int s = 0; s < 3; s++) {
                float cx = (ax[s] + ax[s + 1]) / 2, cy = Math.max(ay[s], ay[s + 1]) + sag;
                path.quadTo(cx, cy, ax[s + 1], ay[s + 1]);
            }
            c.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            int bulb = 0;
            for (int s = 0; s < 3; s++) {
                float cx = (ax[s] + ax[s + 1]) / 2, cy = Math.max(ay[s], ay[s + 1]) + sag;
                for (int k = 1; k <= 4; k++) {
                    float tt = k / 5f;
                    float x = (1 - tt) * (1 - tt) * ax[s] + 2 * (1 - tt) * tt * cx + tt * tt * ax[s + 1];
                    float y = (1 - tt) * (1 - tt) * ay[s] + 2 * (1 - tt) * tt * cy + tt * tt * ay[s + 1];
                    int color = colors[bulb % colors.length];
                    float glow = 0.55f + 0.45f * (float) Math.sin(time * 2.2f + bulb * 1.9f);
                    // glow
                    paint.setShader(new RadialGradient(x, y + 9 * u, 18 * u, ColorUtils.setAlphaComponent(color, (int) (150 * glow)),
                            ColorUtils.setAlphaComponent(color, 0), Shader.TileMode.CLAMP));
                    c.drawCircle(x, y + 9 * u, 18 * u, paint);
                    paint.setShader(null);
                    // socket
                    paint.setColor(0xFF3A3F36);
                    rect.set(x - 2.6f * u, y - 1 * u, x + 2.6f * u, y + 4 * u);
                    c.drawRoundRect(rect, 1 * u, 1 * u, paint);
                    // bulb
                    paint.setColor(ColorUtils.blendARGB(ColorUtils.blendARGB(color, 0xFF000000, 0.25f), color, glow));
                    rect.set(x - 4 * u, y + 3 * u, x + 4 * u, y + 15 * u);
                    c.drawOval(rect, paint);
                    paint.setColor(ColorUtils.setAlphaComponent(SNOW, (int) (160 * glow)));
                    rect.set(x - 2.2f * u, y + 5 * u, x - 0.4f * u, y + 9 * u);
                    c.drawOval(rect, paint);
                    bulb++;
                }
            }
        }

        /** Snowdrifts with a few fir trees, filled down to the bottom of the canvas. */
        void drifts(Canvas c, float w, float h, float u, float extraBelow, float extraSide) {
            float bottomY = h + Math.max(0, extraBelow) + 2;
            float l = -extraSide - 2, r = w + extraSide + 2;
            if (trees) {
                tree(c, 28 * u, h - 44 * u, 46 * u);
                tree(c, 52 * u, h - 40 * u, 30 * u);
                tree(c, w - 34 * u, h - 46 * u, 52 * u);
            }
            // back drift, a little blue
            path.reset();
            path.moveTo(l, h - 34 * u);
            path.cubicTo(w * 0.25f, h - 62 * u, w * 0.45f, h - 30 * u, w * 0.62f, h - 44 * u);
            path.cubicTo(w * 0.78f, h - 58 * u, w * 0.9f, h - 40 * u, r, h - 50 * u);
            path.lineTo(r, bottomY);
            path.lineTo(l, bottomY);
            path.close();
            paint.setColor(dark ? 0xFFDCE8F7 : 0xFFE3EAF2);
            c.drawPath(path, paint);
            // front drift, white
            path.reset();
            path.moveTo(l, h - 22 * u);
            path.cubicTo(w * 0.2f, h - 40 * u, w * 0.38f, h - 14 * u, w * 0.55f, h - 26 * u);
            path.cubicTo(w * 0.72f, h - 38 * u, w * 0.86f, h - 20 * u, r, h - 30 * u);
            path.lineTo(r, bottomY);
            path.lineTo(l, bottomY);
            path.close();
            paint.setColor(SNOW);
            c.drawPath(path, paint);
        }

        void tree(Canvas c, float cx, float baseY, float height) {
            int green = dark ? 0xFF14523A : 0xFF1E6B49;
            float tierH = height / 3f;
            for (int i = 0; i < 3; i++) {
                float tb = baseY - i * tierH * 0.72f;
                float half = height * (0.36f - i * 0.08f);
                path.reset();
                path.moveTo(cx - half, tb);
                path.lineTo(cx + half, tb);
                path.lineTo(cx, tb - tierH * 1.15f);
                path.close();
                paint.setColor(green);
                c.drawPath(path, paint);
                // snow on the branches
                paint.setColor(0xE6FFFFFF);
                rect.set(cx - half * 0.9f, tb - height * 0.03f, cx + half * 0.9f, tb + height * 0.02f);
                c.drawRoundRect(rect, height * 0.02f, height * 0.02f, paint);
            }
            sparkle(c, cx, baseY - height * 1.05f, height * 0.09f, GOLD);
        }

        void footer(Canvas c, float w, float h, float u) {
            text.setShader(null);
            text.setTypeface(condensed());
            text.setTextSize(11.5f * u);
            text.setLetterSpacing(0.14f);
            text.setColor(0xCC2A3550);
            text.setTextAlign(Paint.Align.CENTER);
            c.drawText(footerText().toUpperCase(), w / 2, h - 10 * u, text);
            text.setLetterSpacing(0f);
            text.setTextAlign(Paint.Align.LEFT);
        }

        /** The line at the very bottom of the card. */
        String footerText() {
            return LocaleController.formatString(R.string.VgYearFooter, d.year);
        }

        // ---------------------------------------------------------- type

        /** A small spaced-out uppercase heading. */
        void kicker(Canvas c, String s, float x, float y, float u, int color, Paint.Align align) {
            text.setShader(null);
            text.setTypeface(condensed());
            text.setTextSize(13 * u);
            text.setLetterSpacing(0.16f);
            text.setColor(color);
            text.setTextAlign(align);
            c.drawText(s.toUpperCase(LocaleController.getInstance().getCurrentLocale() != null ? LocaleController.getInstance().getCurrentLocale() : Locale.getDefault()), x, y, text);
            text.setLetterSpacing(0f);
            text.setTextAlign(Paint.Align.LEFT);
        }

        /** Serif display text; gold with a soft shadow when {@code gold}. */
        void display(Canvas c, String s, float x, float y, float sizeU, float u, boolean gold, int color, Paint.Align align) {
            text.setTypeface(serif());
            text.setTextSize(sizeU * u);
            text.setTextAlign(align);
            text.setLetterSpacing(-0.01f);
            if (gold) {
                text.setShader(null);
                text.setColor(0x66000000);
                c.drawText(s, x, y + sizeU * 0.035f * u, text);
                text.setShader(new LinearGradient(0, y - sizeU * 0.8f * u, 0, y, new int[]{GOLD_LIGHT, GOLD, GOLD_DARK}, null, Shader.TileMode.CLAMP));
                text.setColor(Color.WHITE);
            } else {
                text.setShader(null);
                text.setColor(color);
            }
            c.drawText(s, x, y, text);
            text.setShader(null);
            text.setLetterSpacing(0f);
            text.setTextAlign(Paint.Align.LEFT);
        }

        float block(Canvas c, CharSequence s, float x, float y, float width, float sizeU, float u, int color, Typeface tf, Layout.Alignment align) {
            text.setShader(null);
            text.setTypeface(tf);
            text.setTextSize(sizeU * u);
            text.setColor(color);
            text.setLetterSpacing(0f);
            StaticLayout layout = new StaticLayout(s == null ? "" : s, text, Math.max(1, (int) width), align, 1.08f, 0, false);
            c.save();
            c.translate(x, y);
            layout.draw(c);
            c.restore();
            return layout.getHeight();
        }

        void line(Canvas c, String s, float x, float y, float sizeU, float u, int color, Typeface tf, Paint.Align align) {
            text.setShader(null);
            text.setTypeface(tf);
            text.setTextSize(sizeU * u);
            text.setColor(color);
            text.setLetterSpacing(0f);
            text.setTextAlign(align);
            c.drawText(s, x, y, text);
            text.setTextAlign(Paint.Align.LEFT);
        }

        String fit(String s, Typeface tf, float sizeU, float u, float width) {
            text.setTypeface(tf);
            text.setTextSize(sizeU * u);
            text.setLetterSpacing(0f);
            return TextUtils.ellipsize(s, text, width, TextUtils.TruncateAt.END).toString();
        }

        /** Shrinks the size until the text fits the width (not below {@code minU}). */
        float fitSize(String s, Typeface tf, float sizeU, float minU, float u, float width) {
            text.setTypeface(tf);
            float size = sizeU;
            text.setTextSize(size * u);
            while (size > minU && text.measureText(s) > width) {
                size -= 1;
                text.setTextSize(size * u);
            }
            return size;
        }

        // ---------------------------------------------------------- ornaments

        /** A cream gift tag with a notched left end, a hole and a string. */
        void tag(Canvas c, float l, float t, float r, float b, float u, String s, int stringColor, float k) {
            float right = l + (r - l) * k;
            float notch = 14 * u, mid = (t + b) / 2;
            path.reset();
            path.moveTo(l + notch, t);
            path.lineTo(right - 6 * u, t);
            path.quadTo(right, t, right, t + 6 * u);
            path.lineTo(right, b - 6 * u);
            path.quadTo(right, b, right - 6 * u, b);
            path.lineTo(l + notch, b);
            path.lineTo(l, mid);
            path.close();
            paint.setColor(0xFFF6EEDC);
            c.drawPath(path, paint);
            paint.setColor(bottom);
            c.drawCircle(l + notch, mid, 3.4f * u, paint);
            paint.setColor(stringColor);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.6f * u);
            path.reset();
            path.moveTo(l + notch, mid);
            path.quadTo(l - 2 * u, mid + 14 * u, l - 12 * u, mid + 6 * u);
            c.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            if (k > 0.6f) {
                line(c, fit(s, medium(), 16, u, right - l - notch - 22 * u), l + notch + 12 * u, mid + 6 * u, 16, u, INK, medium(), Paint.Align.LEFT);
            }
        }


        /** A divider: a line, a snowflake, a line. */
        void divider(Canvas c, float cx, float y, float halfWidth, float u, int color) {
            paint.setColor(color);
            paint.setStrokeWidth(1.2f * u);
            paint.setStyle(Paint.Style.STROKE);
            c.drawLine(cx - halfWidth, y, cx - 12 * u, y, paint);
            c.drawLine(cx + 12 * u, y, cx + halfWidth, y, paint);
            paint.setStyle(Paint.Style.FILL);
            snowflake(c, cx, y, 7 * u, u, color);
        }

        void snowflake(Canvas c, float cx, float cy, float r, float u, int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, r * 0.14f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 6; i++) {
                double a = Math.PI / 3 * i - Math.PI / 2;
                float ex = cx + (float) Math.cos(a) * r, ey = cy + (float) Math.sin(a) * r;
                c.drawLine(cx, cy, ex, ey, paint);
                float bx = cx + (float) Math.cos(a) * r * 0.55f, by = cy + (float) Math.sin(a) * r * 0.55f;
                for (int sgn = -1; sgn <= 1; sgn += 2) {
                    double b = a + sgn * Math.PI / 4;
                    c.drawLine(bx, by, bx + (float) Math.cos(b) * r * 0.35f, by + (float) Math.sin(b) * r * 0.35f, paint);
                }
            }
            paint.setStyle(Paint.Style.FILL);
        }

        /** A four-pointed twinkle. */
        void sparkle(Canvas c, float cx, float cy, float r, int color) {
            path.reset();
            path.moveTo(cx, cy - r);
            path.quadTo(cx, cy, cx + r, cy);
            path.quadTo(cx, cy, cx, cy + r);
            path.quadTo(cx, cy, cx - r, cy);
            path.quadTo(cx, cy, cx, cy - r);
            path.close();
            paint.setColor(color);
            c.drawPath(path, paint);
        }

        /**
         * A tree ornament: a thread from {@code threadTop}, a gold cap, the ball (an avatar when given) with a gold rim and
         * a shine.
         */
        void bauble(Canvas c, Avatars avatars, YearReviewData.Person person, float cx, float cy, float r, float threadTop, float u, int ballColor) {
            paint.setColor(dark ? 0x99FFFFFF : 0x995B4A2E);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f * u);
            c.drawLine(cx, threadTop, cx, cy - r - r * 0.22f, paint);
            // loop of the cap
            c.drawCircle(cx, cy - r - r * 0.26f, r * 0.08f + 1.2f * u, paint);
            paint.setStyle(Paint.Style.FILL);
            // cap
            paint.setShader(new LinearGradient(cx - r * 0.25f, 0, cx + r * 0.25f, 0, new int[]{GOLD_DARK, GOLD_LIGHT, GOLD_DARK}, null, Shader.TileMode.CLAMP));
            rect.set(cx - r * 0.24f, cy - r - r * 0.2f, cx + r * 0.24f, cy - r + r * 0.06f);
            c.drawRoundRect(rect, r * 0.05f, r * 0.05f, paint);
            // rim
            paint.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, new int[]{GOLD_LIGHT, GOLD, GOLD_DARK}, null, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, paint);
            paint.setShader(null);
            float inner = r - Math.max(2 * u, r * 0.07f);
            if (person != null) {
                avatar(c, paint, avatars, person.dialogId, person.user, cx, cy, inner);
            } else {
                paint.setColor(ballColor);
                c.drawCircle(cx, cy, inner, paint);
            }
            // shine
            paint.setColor(0x40FFFFFF);
            rect.set(cx - inner * 0.72f, cy - inner * 0.8f, cx - inner * 0.1f, cy - inner * 0.3f);
            c.drawOval(rect, paint);
        }

        /** A red and white striped bar (a candy cane) filled to {@code fraction}, on a green track. */
        void candyBar(Canvas c, float l, float t, float r, float b, float fraction, float u, float time) {
            float rad = (b - t) / 2;
            rect.set(l, t, r, b);
            paint.setColor(GREEN);
            c.drawRoundRect(rect, rad, rad, paint);
            float fill = l + (r - l) * Math.max(0, Math.min(1, fraction));
            if (fill - l < 1) {
                return;
            }
            int save = c.save();
            path.reset();
            rect.set(l, t, fill, b);
            path.addRoundRect(rect, rad, rad, Path.Direction.CW);
            c.clipPath(path);
            paint.setColor(SNOW);
            c.drawRect(l, t, fill, b, paint);
            paint.setColor(RED);
            float stripe = 9 * u, shift = (time * 12 * u) % (stripe * 2);
            for (float x = l - (b - t) - stripe * 2 + shift; x < fill + stripe; x += stripe * 2) {
                path.reset();
                path.moveTo(x, b);
                path.lineTo(x + stripe, b);
                path.lineTo(x + stripe + (b - t), t);
                path.lineTo(x + (b - t), t);
                path.close();
                c.drawPath(path, paint);
            }
            c.restoreToCount(save);
        }

        /** Two holly leaves and three berries. */
        void holly(Canvas c, float x, float y, float s) {
            paint.setColor(0xFF1E7A4F);
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                path.reset();
                path.moveTo(x, y);
                path.cubicTo(x + sgn * s * 0.4f, y - s * 0.45f, x + sgn * s * 1.1f, y - s * 0.3f, x + sgn * s * 1.4f, y - s * 0.05f);
                path.cubicTo(x + sgn * s * 1.0f, y + s * 0.25f, x + sgn * s * 0.4f, y + s * 0.3f, x, y);
                path.close();
                c.drawPath(path, paint);
            }
            paint.setColor(RED);
            c.drawCircle(x - s * 0.16f, y - s * 0.08f, s * 0.2f, paint);
            c.drawCircle(x + s * 0.18f, y - s * 0.12f, s * 0.2f, paint);
            c.drawCircle(x + s * 0.02f, y + s * 0.18f, s * 0.2f, paint);
        }

        static void avatar(Canvas c, Paint p, Avatars avatars, long dialogId, TLRPC.User user, float cx, float cy, float r) {
            Bitmap b = avatars != null && dialogId != 0 ? avatars.bitmap(dialogId) : null;
            if (b != null && !b.isRecycled()) {
                p.setColor(Color.WHITE);
                BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix m = new Matrix();
                float scale = 2 * r / Math.min(b.getWidth(), b.getHeight());
                m.setScale(scale, scale);
                m.postTranslate(cx - b.getWidth() * scale / 2, cy - b.getHeight() * scale / 2);
                shader.setLocalMatrix(m);
                p.setShader(shader);
                c.drawCircle(cx, cy, r, p);
                p.setShader(null);
            } else {
                AvatarDrawable drawable = new AvatarDrawable();
                if (user != null) {
                    drawable.setInfo(user);
                }
                drawable.setBounds((int) (cx - r), (int) (cy - r), (int) (cx + r), (int) (cy + r));
                drawable.draw(c);
            }
        }

        static String name(TLRPC.User user) {
            String n = user != null ? UserObject.getUserName(user) : "";
            return TextUtils.isEmpty(n) ? LocaleController.getString(R.string.VgStreakPeerFallback) : n;
        }

        static String firstName(TLRPC.User user) {
            String n = user != null ? UserObject.getFirstName(user) : "";
            return TextUtils.isEmpty(n) ? LocaleController.getString(R.string.VgStreakPeerFallback) : n;
        }

        static String number(int n) {
            return String.format(Locale.US, "%,d", n).replace(',', ' ');
        }

        static int counted(int n, float t) {
            return Math.round(n * Math.min(1f, t * 1.15f));
        }

        static String plural(String key, int n) {
            return LocaleController.formatPluralString(key, n).replaceFirst("^\\d+\\s*", "");
        }
    }

    static float ease(float t) {
        t = Math.max(0, Math.min(1, t));
        return 1f - (float) Math.pow(1f - t, 3);
    }

    static float fract(float v) {
        return v - (float) Math.floor(v);
    }

    static String monthName(int month) {
        if (month < 0 || month > 11) {
            return "";
        }
        Locale locale = LocaleController.getInstance().getCurrentLocale();
        if (locale == null) {
            locale = Locale.getDefault();
        }
        java.util.Calendar cal = java.util.Calendar.getInstance(YearReviewData.MSK);
        cal.clear();
        cal.set(2026, month, 15);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("LLLL", locale); // stand-alone: «Октябрь», not «октября»
        f.setTimeZone(YearReviewData.MSK);
        String name = f.format(cal.getTime());
        if (TextUtils.isEmpty(name)) {
            return String.valueOf(month + 1);
        }
        return name.substring(0, 1).toUpperCase(locale) + name.substring(1);
    }

    // ================================================================== cards

    static final class IntroCard extends Card {
        IntroCard(YearReviewData d) {
            super(d, NIGHT_TOP, NIGHT_BOTTOM, true);
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            float cx = w / 2;
            kicker(c, LocaleController.getString(R.string.VgYearIntroKicker), cx, 150 * u, u, GOLD, Paint.Align.CENTER);
            display(c, String.valueOf(d.year), cx, 262 * u, 104, u, true, 0, Paint.Align.CENTER);
            sparkle(c, cx + 128 * u, 178 * u, 9 * u * (0.7f + 0.3f * (float) Math.sin(time * 3)), GOLD_LIGHT);
            sparkle(c, cx - 132 * u, 236 * u, 6 * u * (0.7f + 0.3f * (float) Math.cos(time * 2.4f)), GOLD_LIGHT);
            divider(c, cx, 296 * u, 90 * u, u, GOLD);
            float y = 318 * u;
            y += block(c, LocaleController.getString(R.string.VgYearIntroTitle), 30 * u, y, w - 60 * u, 26, u, SNOW, serif(), Layout.Alignment.ALIGN_CENTER);
            block(c, LocaleController.getString(R.string.VgYearIntroText), 44 * u, y + 12 * u, w - 88 * u, 14.5f, u, 0xB8FFFFFF, regular(), Layout.Alignment.ALIGN_CENTER);
        }
    }

    static final class EmptyCard extends Card {
        EmptyCard(YearReviewData d) {
            super(d, PAPER_TOP, PAPER_BOTTOM, false);
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            snowflake(c, w / 2, 230 * u, 52 * u * (0.8f + 0.2f * t), u, 0xFF7FA6CF);
            float y = 314 * u;
            y += block(c, LocaleController.getString(R.string.VgYearEmptyTitle), 30 * u, y, w - 60 * u, 28, u, INK, serif(), Layout.Alignment.ALIGN_CENTER);
            block(c, LocaleController.getString(R.string.VgYearEmptyText), 40 * u, y + 12 * u, w - 80 * u, 15, u, INK_SOFT, regular(), Layout.Alignment.ALIGN_CENTER);
        }
    }

    /** The big number, with three gift tags. */
    static final class MessagesCard extends Card {
        MessagesCard(YearReviewData d) {
            super(d, PINE_TOP, PINE_BOTTOM, true);
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            kicker(c, LocaleController.formatString(R.string.VgYearMessagesKicker, d.year), 28 * u, 104 * u, u, GOLD, Paint.Align.LEFT);
            String n = number(counted(d.totalMessages, t));
            float size = fitSize(number(d.totalMessages), serif(), 76, 40, u, w - 56 * u);
            display(c, n, 26 * u, 104 * u + (size + 8) * u, size, u, true, 0, Paint.Align.LEFT);
            float y = 104 * u + (size + 8) * u + 34 * u;
            line(c, plural("VgStatsMessages", d.totalMessages), 28 * u, y, 24, u, SNOW, serifItalic(), Paint.Align.LEFT);
            y += 30 * u;
            ArrayList<String> tags = new ArrayList<>();
            tags.add(LocaleController.formatString(R.string.VgYearPerDay, number(d.perDay())));
            if (d.mineMessages >= 0) {
                tags.add(LocaleController.formatString(R.string.VgYearYouSent, number(d.mineMessages)));
            }
            tags.add(LocaleController.formatString(R.string.VgYearChats, number(d.people)));
            int[] strings = {RED, GOLD, ICE};
            for (int i = 0; i < tags.size(); i++) {
                float k = Math.max(0, Math.min(1, t * 1.6f - 0.2f - i * 0.15f));
                if (k <= 0) {
                    continue;
                }
                float top = y + i * 54 * u;
                tag(c, 28 * u, top, w - 60 * u - i * 18 * u, top + 42 * u, u, tags.get(i), strings[i], ease(k));
            }
            if (d.partial) {
                block(c, LocaleController.getString(R.string.VgYearPartial), 28 * u, y + tags.size() * 54 * u + 4 * u, w - 56 * u, 11.5f, u, 0x99FFFFFF, regular(), Layout.Alignment.ALIGN_NORMAL);
            }
        }

    }

    /** The people hanging on the garland like ornaments. */
    static final class PeopleCard extends Card {
        private final Avatars avatars;

        PeopleCard(YearReviewData d, Avatars avatars) {
            super(d, BERRY_TOP, BERRY_BOTTOM, true);
            this.avatars = avatars;
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            int n = Math.min(10, d.top.size());
            // two rows of ornaments on threads of different length, swinging a little
            float[] xs = {44, 108, 180, 252, 316, 76, 144, 216, 284, 180};
            float[] ys = {96, 128, 104, 132, 98, 196, 222, 200, 226, 288};
            float[] rs = {24, 26, 30, 25, 23, 22, 24, 23, 22, 20};
            for (int i = 0; i < n; i++) {
                float k = Math.max(0, Math.min(1, t * 1.7f - i * 0.07f));
                if (k <= 0) {
                    continue;
                }
                float swing = (float) Math.sin(time * 1.3f + i) * 3 * u;
                float cx = xs[i] * u + swing, cy = (ys[i] - (1 - ease(k)) * 30) * u;
                bauble(c, avatars, d.top.get(i), cx, cy, rs[i] * u, 24 * u, u, RED);
            }
            float y = (n > 9 ? 340 : 300) * u;
            kicker(c, LocaleController.getString(R.string.VgYearPeopleKicker), 28 * u, y, u, GOLD, Paint.Align.LEFT);
            display(c, number(counted(d.people, t)), 26 * u, y + 82 * u, 80, u, true, 0, Paint.Align.LEFT);
            line(c, plural("VgYearPeople", d.people), 28 * u, y + 118 * u, 26, u, SNOW, serifItalic(), Paint.Align.LEFT);
        }
    }

    /** Person of the year: one big ornament under the garland. */
    static final class TopPersonCard extends Card {
        private final Avatars avatars;

        TopPersonCard(YearReviewData d, Avatars avatars) {
            super(d, NIGHT_TOP, NIGHT_BOTTOM, true);
            this.avatars = avatars;
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            YearReviewData.Person p = d.topPerson();
            if (p == null) {
                return;
            }
            float cx = w / 2;
            kicker(c, LocaleController.getString(R.string.VgYearTopKicker), cx, 76 * u, u, GOLD, Paint.Align.CENTER);
            float r = 84 * u, swing = (float) Math.sin(time * 1.1f) * 4 * u;
            float cy = (204 - (1 - t) * 40) * u;
            paint.setShader(new RadialGradient(cx, cy, r * 1.9f, 0x55F2C14E, 0x00F2C14E, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r * 1.9f, paint);
            paint.setShader(null);
            bauble(c, avatars, p, cx + swing, cy, r, 34 * u, u, RED);
            sparkle(c, cx + r + 14 * u, cy - r * 0.6f, 8 * u * (0.7f + 0.3f * (float) Math.sin(time * 3.1f)), GOLD_LIGHT);
            sparkle(c, cx - r - 18 * u, cy + r * 0.3f, 6 * u * (0.7f + 0.3f * (float) Math.cos(time * 2.6f)), GOLD_LIGHT);
            float y = cy + r + 28 * u;
            String nm = name(p.user);
            float size = fitSize(nm, serif(), 30, 20, u, w - 48 * u);
            display(c, fit(nm, serif(), size, u, w - 48 * u), cx, y + size * u, size, u, false, SNOW, Paint.Align.CENTER);
            y += size * u + 20 * u;
            divider(c, cx, y, 80 * u, u, GOLD);
            y += 36 * u;
            display(c, number(counted(p.count, t)), cx, y, 34, u, true, 0, Paint.Align.CENTER);
            y += 24 * u;
            line(c, plural("VgStatsMessages", p.count), cx, y, 15, u, 0xB8FFFFFF, medium(), Paint.Align.CENTER);
            int share = d.totalMessages > 0 ? Math.round(100f * p.count / d.totalMessages) : 0;
            block(c, LocaleController.formatString(R.string.VgYearTopShare, share), 40 * u, y + 14 * u, w - 80 * u, 14, u, 0x99FFFFFF, regular(), Layout.Alignment.ALIGN_CENTER);
        }
    }

    /** The top five on cream paper, with candy cane bars. */
    static final class TopFiveCard extends Card {
        private final Avatars avatars;

        TopFiveCard(YearReviewData d, Avatars avatars) {
            super(d, PAPER_TOP, PAPER_BOTTOM, false);
            this.avatars = avatars;
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            holly(c, w - 46 * u, 84 * u, 18 * u);
            kicker(c, LocaleController.getString(R.string.VgYearTopFiveKicker), 28 * u, 84 * u, u, RED, Paint.Align.LEFT);
            float y = 84 * u + 14 * u;
            y += block(c, LocaleController.getString(R.string.VgYearTopFiveTitle), 26 * u, y, w - 90 * u, 30, u, INK, serif(), Layout.Alignment.ALIGN_NORMAL);
            y += 18 * u;
            int n = Math.min(5, d.top.size());
            int max = Math.max(1, d.top.get(0).count);
            for (int i = 0; i < n; i++) {
                YearReviewData.Person p = d.top.get(i);
                float k = Math.max(0, Math.min(1, t * 1.5f - i * 0.1f));
                float rowTop = y + i * 70 * u;
                display(c, String.valueOf(i + 1), 40 * u, rowTop + 40 * u, 30, u, false, i == 0 ? RED : INK, Paint.Align.CENTER);
                paint.setColor(0xFFFFFFFF);
                c.drawCircle(88 * u, rowTop + 26 * u, 21 * u, paint);
                avatar(c, paint, avatars, p.dialogId, p.user, 88 * u, rowTop + 26 * u, 19 * u);
                String nm = fit(name(p.user), medium(), 16, u, w - 200 * u);
                line(c, nm, 120 * u, rowTop + 22 * u, 16, u, INK, medium(), Paint.Align.LEFT);
                line(c, number(Math.round(p.count * ease(k))), w - 28 * u, rowTop + 22 * u, 15, u, INK, condensed(), Paint.Align.RIGHT);
                candyBar(c, 120 * u, rowTop + 32 * u, w - 28 * u, rowTop + 42 * u, p.count / (float) max * ease(k), u, time);
                if (i < n - 1) {
                    paint.setColor(0x33000000);
                    for (float x = 24 * u; x < w - 24 * u; x += 6 * u) {
                        c.drawCircle(x, rowTop + 60 * u, 0.9f * u, paint);
                    }
                }
            }
        }
    }

    /** The busiest month: twelve icicles hanging from a snowy ledge. */
    static final class MonthCard extends Card {
        MonthCard(YearReviewData d) {
            super(d, NIGHT_TOP, NIGHT_BOTTOM, true);
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            int best = d.busiestMonth();
            kicker(c, LocaleController.getString(R.string.VgYearMonthKicker), 28 * u, 92 * u, u, GOLD, Paint.Align.LEFT);
            String month = monthName(best);
            float size = fitSize(month, serif(), 54, 30, u, w - 56 * u);
            display(c, month, 26 * u, 92 * u + (size + 8) * u, size, u, true, 0, Paint.Align.LEFT);
            float y = 92 * u + (size + 8) * u + 16 * u;
            y += block(c, LocaleController.getString(R.string.VgYearMonthText), 28 * u, y, w - 56 * u, 14.5f, u, 0xB8FFFFFF, regular(), Layout.Alignment.ALIGN_NORMAL);
            // the ledge
            float ledgeTop = y + 30 * u, ledgeH = 22 * u;
            float l = 22 * u, r = w - 22 * u;
            rect.set(l, ledgeTop, r, ledgeTop + ledgeH);
            paint.setColor(0xFFE8F1FB);
            c.drawRoundRect(rect, ledgeH / 2, ledgeH / 2, paint);
            int max = 1;
            for (int v : d.months) {
                max = Math.max(max, v);
            }
            float step = (r - l - 12 * u) / 12f;
            float maxLen = 200 * u;
            for (int i = 0; i < 12; i++) {
                float cx = l + 6 * u + step * i + step / 2;
                float len = Math.max(10 * u, maxLen * d.months[i] / (float) max * ease(t));
                float half = step * 0.36f;
                float top = ledgeTop + ledgeH - 2 * u;
                path.reset();
                path.moveTo(cx - half, top);
                path.lineTo(cx + half, top);
                path.lineTo(cx + half * 0.25f, top + len * 0.7f);
                path.lineTo(cx, top + len);
                path.lineTo(cx - half * 0.3f, top + len * 0.62f);
                path.close();
                boolean on = i == best;
                paint.setShader(new LinearGradient(0, top, 0, top + len, on ? new int[]{GOLD_LIGHT, GOLD} : new int[]{0xFFF2F8FF, 0x99BFDDFF}, null, Shader.TileMode.CLAMP));
                c.drawPath(path, paint);
                paint.setShader(null);
                if (on) {
                    sparkle(c, cx, top + len + 12 * u, 7 * u * (0.7f + 0.3f * (float) Math.sin(time * 3)), GOLD_LIGHT);
                }
                String label = monthName(i);
                text.setLetterSpacing(0f);
                line(c, label.substring(0, 1), cx, ledgeTop + 15.5f * u, 10.5f, u, on ? RED : 0xFF5B6B85, condensed(), Paint.Align.CENTER);
            }
        }
    }

    /** The hours as a wreath: 24 sprigs, the busiest hour with berries. */
    static class PersonaCard extends Card {
        private final int persona;

        PersonaCard(YearReviewData d) {
            super(d, d.persona() == YearReviewData.PERSONA_NIGHT || d.persona() == YearReviewData.PERSONA_EVENING ? NIGHT_TOP : PINE_TOP,
                    d.persona() == YearReviewData.PERSONA_NIGHT || d.persona() == YearReviewData.PERSONA_EVENING ? NIGHT_BOTTOM : PINE_BOTTOM, true);
            this.persona = d.persona();
        }

        String kickerText() {
            return LocaleController.getString(R.string.VgYearPersonaKicker);
        }

        String titleFor(int persona, String standard) {
            return standard;
        }

        String subFor(int persona, String standard) {
            return standard;
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            String emoji, title, sub;
            switch (persona) {
                case YearReviewData.PERSONA_NIGHT:
                    emoji = "🦉";
                    title = LocaleController.getString(R.string.VgYearPersonaNight);
                    sub = LocaleController.getString(R.string.VgYearPersonaNightText);
                    break;
                case YearReviewData.PERSONA_MORNING:
                    emoji = "🌅";
                    title = LocaleController.getString(R.string.VgYearPersonaMorning);
                    sub = LocaleController.getString(R.string.VgYearPersonaMorningText);
                    break;
                case YearReviewData.PERSONA_EVENING:
                    emoji = "🌙";
                    title = LocaleController.getString(R.string.VgYearPersonaEvening);
                    sub = LocaleController.getString(R.string.VgYearPersonaEveningText);
                    break;
                default:
                    emoji = "☀️";
                    title = LocaleController.getString(R.string.VgYearPersonaDay);
                    sub = LocaleController.getString(R.string.VgYearPersonaDayText);
                    break;
            }
            title = titleFor(persona, title);
            sub = subFor(persona, sub);
            float cx = w / 2;
            kicker(c, kickerText(), cx, 76 * u, u, GOLD, Paint.Align.CENTER);
            float cy = 196 * u, inner = 62 * u, maxLen = 40 * u;
            int max = 1;
            for (int v : d.hours) {
                max = Math.max(max, v);
            }
            int peak = d.peakHour();
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStyle(Paint.Style.STROKE);
            // the ring of the wreath
            paint.setColor(0xFF0F5A3C);
            paint.setStrokeWidth(10 * u);
            c.drawCircle(cx, cy, inner, paint);
            for (int i = 0; i < 24; i++) {
                double a = Math.PI * 2 * i / 24 - Math.PI / 2;
                float len = (6 * u + maxLen * d.hours[i] / (float) max) * ease(t);
                float sx = cx + (float) Math.cos(a) * inner, sy = cy + (float) Math.sin(a) * inner;
                float ex = cx + (float) Math.cos(a) * (inner + len), ey = cy + (float) Math.sin(a) * (inner + len);
                paint.setStrokeWidth(5 * u);
                paint.setColor(i % 2 == 0 ? 0xFF2E9E6B : 0xFF1F7A52);
                c.drawLine(sx, sy, ex, ey, paint);
                // needles
                paint.setStrokeWidth(1.6f * u);
                for (int nIdx = 1; nIdx <= 2; nIdx++) {
                    float px = sx + (ex - sx) * nIdx / 3f, py = sy + (ey - sy) * nIdx / 3f;
                    double b1 = a + 0.9, b2 = a - 0.9;
                    c.drawLine(px, py, px + (float) Math.cos(b1) * 4 * u, py + (float) Math.sin(b1) * 4 * u, paint);
                    c.drawLine(px, py, px + (float) Math.cos(b2) * 4 * u, py + (float) Math.sin(b2) * 4 * u, paint);
                }
            }
            paint.setStyle(Paint.Style.FILL);
            if (peak >= 0) {
                double a = Math.PI * 2 * peak / 24 - Math.PI / 2;
                float len = (6 * u + maxLen) * ease(t);
                float bx = cx + (float) Math.cos(a) * (inner + len + 8 * u), by = cy + (float) Math.sin(a) * (inner + len + 8 * u);
                paint.setColor(RED);
                c.drawCircle(bx - 4 * u, by, 4.5f * u, paint);
                c.drawCircle(bx + 4 * u, by - 1 * u, 4.5f * u, paint);
                c.drawCircle(bx, by + 5 * u, 4.5f * u, paint);
            }
            // the hours 00 06 12 18 inside the ring
            for (int i = 0; i < 24; i += 6) {
                double a = Math.PI * 2 * i / 24 - Math.PI / 2;
                line(c, String.format(Locale.US, "%02d", i), cx + (float) Math.cos(a) * (inner - 18 * u), cy + (float) Math.sin(a) * (inner - 18 * u) + 4 * u, 10, u, 0x99FFFFFF, condensed(), Paint.Align.CENTER);
            }
            line(c, emoji, cx, cy + 15 * u, 40 * (0.7f + 0.3f * t), u, SNOW, Typeface.DEFAULT, Paint.Align.CENTER);
            float y = cy + inner + maxLen + 34 * u;
            y += block(c, title, 24 * u, y, w - 48 * u, 30, u, SNOW, serif(), Layout.Alignment.ALIGN_CENTER);
            y += 8 * u;
            y += block(c, sub, 40 * u, y, w - 80 * u, 14.5f, u, 0xB8FFFFFF, regular(), Layout.Alignment.ALIGN_CENTER);
            if (peak >= 0) {
                y += 22 * u;
                display(c, LocaleController.formatString(R.string.VgYearPeakHour, String.format(Locale.US, "%02d:00", peak)), cx, y, 20, u, true, 0, Paint.Align.CENTER);
            }
        }
    }

    /** Who writes more: a candy cane split. */
    static final class BalanceCard extends Card {
        BalanceCard(YearReviewData d) {
            super(d, BERRY_TOP, BERRY_BOTTOM, true);
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            int b = d.balance();
            String title = LocaleController.getString(b == YearReviewData.BALANCE_TALKER ? R.string.VgYearBalanceTalker
                    : b == YearReviewData.BALANCE_LISTENER ? R.string.VgYearBalanceListener : R.string.VgYearBalanceEven);
            String sub = LocaleController.getString(b == YearReviewData.BALANCE_TALKER ? R.string.VgYearBalanceTalkerText
                    : b == YearReviewData.BALANCE_LISTENER ? R.string.VgYearBalanceListenerText : R.string.VgYearBalanceEvenText);
            float share = Math.max(0, d.mineShare());
            int mine = Math.round(share * 100);
            kicker(c, LocaleController.getString(R.string.VgYearBalanceKicker), 28 * u, 92 * u, u, GOLD, Paint.Align.LEFT);
            float y = 92 * u + 16 * u;
            y += block(c, title, 26 * u, y, w - 52 * u, 36, u, SNOW, serif(), Layout.Alignment.ALIGN_NORMAL);
            y += 8 * u;
            y += block(c, sub, 28 * u, y, w - 56 * u, 15, u, 0xC8FFFFFF, regular(), Layout.Alignment.ALIGN_NORMAL);
            y += 44 * u;
            display(c, Math.round(mine * ease(t)) + "%", 26 * u, y + 40 * u, 52, u, true, 0, Paint.Align.LEFT);
            display(c, Math.round((100 - mine) * ease(t)) + "%", w - 26 * u, y + 40 * u, 52, u, false, 0xFFBFF0D6, Paint.Align.RIGHT);
            y += 58 * u;
            line(c, LocaleController.getString(R.string.VgYearBalanceYouLabel), 28 * u, y, 14, u, SNOW, medium(), Paint.Align.LEFT);
            line(c, LocaleController.getString(R.string.VgYearBalanceThemLabel), w - 28 * u, y, 14, u, SNOW, medium(), Paint.Align.RIGHT);
            y += 14 * u;
            candyBar(c, 26 * u, y, w - 26 * u, y + 26 * u, share * ease(t), u, time);
            y += 46 * u;
            line(c, LocaleController.getString(R.string.VgYearApprox), w / 2, y, 11.5f, u, 0x99FFFFFF, regular(), Paint.Align.CENTER);
        }
    }

    /** The longest streak: a candle with a living flame. */
    static class StreakCard extends Card {
        private final Avatars avatars;

        StreakCard(YearReviewData d, Avatars avatars) {
            super(d, NIGHT_TOP, NIGHT_BOTTOM, true);
            this.avatars = avatars;
        }

        String kickerText() {
            return LocaleController.getString(R.string.VgYearStreakKicker);
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            float cx = w / 2;
            kicker(c, kickerText(), cx, 76 * u, u, GOLD, Paint.Align.CENTER);
            // candle
            float candleTop = 196 * u, candleW = 46 * u, candleH = 120 * u;
            paint.setShader(new RadialGradient(cx, candleTop - 24 * u, 110 * u, 0x66FFB648, 0x00FFB648, Shader.TileMode.CLAMP));
            c.drawCircle(cx, candleTop - 24 * u, 110 * u, paint);
            paint.setShader(new LinearGradient(cx - candleW / 2, 0, cx + candleW / 2, 0, new int[]{0xFFE9DCC4, 0xFFFFF8EA, 0xFFE0D0B2}, null, Shader.TileMode.CLAMP));
            rect.set(cx - candleW / 2, candleTop, cx + candleW / 2, candleTop + candleH);
            c.drawRoundRect(rect, 6 * u, 6 * u, paint);
            paint.setShader(null);
            // red stripes like a holiday candle
            paint.setColor(RED);
            for (int i = 0; i < 4; i++) {
                float sy = candleTop + 18 * u + i * 26 * u;
                path.reset();
                path.moveTo(cx - candleW / 2, sy);
                path.lineTo(cx + candleW / 2, sy - 10 * u);
                path.lineTo(cx + candleW / 2, sy - 2 * u);
                path.lineTo(cx - candleW / 2, sy + 8 * u);
                path.close();
                c.drawPath(path, paint);
            }
            // wick and flame
            paint.setColor(0xFF2B2B2B);
            c.drawRect(cx - 1.2f * u, candleTop - 9 * u, cx + 1.2f * u, candleTop + 1 * u, paint);
            float flick = (float) Math.sin(time * 9) * 0.06f + (float) Math.sin(time * 5.3f) * 0.05f;
            float fh = 44 * u * (1 + flick), fw = 15 * u * (1 - flick * 0.5f);
            float fb = candleTop - 6 * u;
            path.reset();
            path.moveTo(cx, fb - fh);
            path.cubicTo(cx + fw * 1.1f, fb - fh * 0.45f, cx + fw, fb, cx, fb);
            path.cubicTo(cx - fw, fb, cx - fw * 1.1f, fb - fh * 0.45f, cx, fb - fh);
            path.close();
            paint.setShader(new LinearGradient(0, fb - fh, 0, fb, new int[]{0xFFFFF4C2, 0xFFFFB13B, 0xFFE8541E}, null, Shader.TileMode.CLAMP));
            c.drawPath(path, paint);
            paint.setShader(null);
            float y = candleTop + candleH + 70 * u;
            display(c, number(counted(d.streakDays, t)), cx, y, 66, u, true, 0, Paint.Align.CENTER);
            y += 30 * u;
            line(c, plural("VgStreakDays", d.streakDays), cx, y, 22, u, SNOW, serifItalic(), Paint.Align.CENTER);
            y += 30 * u;
            String with = fit(LocaleController.formatString(R.string.VgYearStreakWith, firstName(d.streakUser)), medium(), 16, u, w - 120 * u);
            text.setTypeface(medium());
            text.setTextSize(16 * u);
            float tw = text.measureText(with);
            float startX = cx - (tw + 36 * u) / 2;
            paint.setColor(GOLD);
            c.drawCircle(startX + 14 * u, y - 5 * u, 15 * u, paint);
            avatar(c, paint, avatars, d.streakDialog, d.streakUser, startX + 14 * u, y - 5 * u, 13.5f * u);
            line(c, with, startX + 36 * u, y + 1 * u, 16, u, SNOW, medium(), Paint.Align.LEFT);
        }
    }

    /** The postcard everyone posts. */
    static final class SummaryCard extends Card {
        private final Avatars avatars;

        SummaryCard(YearReviewData d, Avatars avatars) {
            super(d, PINE_TOP, PINE_BOTTOM, true);
            this.avatars = avatars;
            this.garland = true;
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            // a double gold frame
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xCCF2C14E);
            paint.setStrokeWidth(1.6f * u);
            rect.set(16 * u, 52 * u, w - 16 * u, h - 62 * u);
            c.drawRoundRect(rect, 10 * u, 10 * u, paint);
            paint.setStrokeWidth(0.8f * u);
            rect.set(21 * u, 57 * u, w - 21 * u, h - 67 * u);
            c.drawRoundRect(rect, 7 * u, 7 * u, paint);
            paint.setStyle(Paint.Style.FILL);

            float cx = w / 2;
            kicker(c, LocaleController.getString(R.string.VgYearSummaryTitle), cx, 92 * u, u, GOLD, Paint.Align.CENTER);
            display(c, String.valueOf(d.year), cx, 156 * u, 62, u, true, 0, Paint.Align.CENTER);
            divider(c, cx, 176 * u, 100 * u, u, GOLD);

            int persona = d.persona();
            String personaEmoji = persona == YearReviewData.PERSONA_NIGHT ? "🦉" : persona == YearReviewData.PERSONA_MORNING ? "🌅"
                    : persona == YearReviewData.PERSONA_EVENING ? "🌙" : persona == YearReviewData.PERSONA_DAY ? "☀️" : "✨";
            int month = d.busiestMonth();
            String[][] stats = {
                    {number(d.totalMessages), plural("VgStatsMessages", d.totalMessages)},
                    {number(d.people), LocaleController.getString(R.string.VgYearSummaryPeople)},
                    {d.streakDays >= 2 ? String.valueOf(d.streakDays) : "—", LocaleController.getString(R.string.VgYearSummaryStreak)},
                    {month >= 0 ? monthName(month) : personaEmoji, LocaleController.getString(month >= 0 ? R.string.VgYearSummaryMonth : R.string.VgYearSummaryVibe)},
            };
            float gridTop = 196 * u, cellH = 74 * u, colW = (w - 56 * u) / 2;
            paint.setColor(0x55F2C14E);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(0.8f * u);
            c.drawLine(cx, gridTop + 8 * u, cx, gridTop + cellH * 2 - 8 * u, paint);
            c.drawLine(36 * u, gridTop + cellH, w - 36 * u, gridTop + cellH, paint);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 4; i++) {
                float colX = 28 * u + (i % 2) * colW + colW / 2;
                float rowY = gridTop + (i / 2) * cellH;
                float size = fitSize(stats[i][0], serif(), 28, 16, u, colW - 20 * u);
                display(c, stats[i][0], colX, rowY + 40 * u, size, u, true, 0, Paint.Align.CENTER);
                line(c, fit(stats[i][1], medium(), 12.5f, u, colW - 16 * u), colX, rowY + 60 * u, 12.5f, u, 0xC8FFFFFF, medium(), Paint.Align.CENTER);
            }
            float y = gridTop + cellH * 2 + 26 * u;
            kicker(c, LocaleController.getString(R.string.VgYearSummaryTop), cx, y, u, GOLD, Paint.Align.CENTER);
            y += 14 * u;
            int n = Math.min(3, d.top.size());
            for (int i = 0; i < n; i++) {
                YearReviewData.Person p = d.top.get(i);
                float rowY = y + i * 36 * u + 18 * u;
                paint.setColor(GOLD);
                c.drawCircle(52 * u, rowY, 14 * u, paint);
                avatar(c, paint, avatars, p.dialogId, p.user, 52 * u, rowY, 12.5f * u);
                String nm = fit(name(p.user), medium(), 15, u, w - 190 * u);
                line(c, nm, 74 * u, rowY + 5 * u, 15, u, SNOW, medium(), Paint.Align.LEFT);
                String count = number(p.count);
                text.setTypeface(condensed());
                text.setTextSize(15 * u);
                float cw = text.measureText(count);
                text.setTypeface(medium());
                float nameEnd = 74 * u + text.measureText(nm) + 6 * u;
                paint.setColor(0x66F2C14E);
                for (float x = nameEnd; x < w - 40 * u - cw - 6 * u; x += 5 * u) {
                    c.drawCircle(x, rowY + 2 * u, 0.9f * u, paint);
                }
                line(c, count, w - 40 * u, rowY + 5 * u, 15, u, GOLD, condensed(), Paint.Align.RIGHT);
            }
            y += n * 36 * u + 30 * u;
            display(c, LocaleController.formatString(R.string.VgYearSummaryWish, d.year + 1), cx, y, 19, u, false, GOLD_LIGHT, Paint.Align.CENTER);
        }
    }
}
