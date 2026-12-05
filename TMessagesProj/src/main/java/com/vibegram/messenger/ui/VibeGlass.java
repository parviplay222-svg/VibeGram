/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.vibegram.messenger.VibeConfig;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;

/**
 * The «Стекло» design: screens lie on the soft colour waves of the app icon (coral, yellow, blue, lilac), and the
 * panels, lists and bars above them are glass. This class gives a screen that backdrop instead of a flat colour.
 * Off in the Appearance settings, every screen gets its flat theme colour again.
 */
public final class VibeGlass {

    private VibeGlass() {
    }

    public static boolean isEnabled() {
        try {
            return VibeConfig.getGlassBackdrop();
        } catch (Throwable t) {
            return false;
        }
    }

    /** The background of a screen: the wave backdrop when glass is on, the flat theme colour otherwise. */
    public static void applyBackground(View view, int colorKey) {
        applyBackground(view, colorKey, null);
    }

    public static void applyBackground(View view, int colorKey, Theme.ResourcesProvider resourcesProvider) {
        if (view == null) {
            return;
        }
        if (isEnabled()) {
            if (!(view.getBackground() instanceof Backdrop)) {
                ThemeBind.clear(view); // a theme change must not paint the flat colour over the backdrop
                view.setBackground(new Backdrop(colorKey, resourcesProvider));
            } else {
                view.getBackground().invalidateSelf();
            }
        } else {
            ThemeBind.backgroundColor(view, colorKey, resourcesProvider);
        }
    }

    /** The colour waves of the icon over the theme's background colour; follows theme changes by itself. */
    public static class Backdrop extends Drawable {
        private static final int[] WAVES = {0xFFFF8A7A, 0xFFFFD866, 0xFF8AB8FF, 0xFFD2B5F7};
        // where each wave sits (fractions of the width/height) and how big it is (fraction of the diagonal)
        private static final float[][] SPOTS = {{0.05f, 0.04f, 0.55f}, {0.98f, 0.20f, 0.50f}, {0.08f, 0.80f, 0.55f}, {0.95f, 0.98f, 0.58f}};

        private final int colorKey;
        private final Theme.ResourcesProvider resourcesProvider;
        private final Paint basePaint = new Paint();
        private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RadialGradient[] shaders = new RadialGradient[WAVES.length];
        private int builtWidth, builtHeight, builtBase;
        private boolean builtDark;

        public Backdrop(int colorKey, Theme.ResourcesProvider resourcesProvider) {
            this.colorKey = colorKey;
            this.resourcesProvider = resourcesProvider;
        }

        private void build(Rect b, int base, boolean dark) {
            float diag = (float) Math.hypot(b.width(), b.height());
            for (int i = 0; i < WAVES.length; i++) {
                float[] s = SPOTS[i];
                int alpha = dark ? 70 : 150;
                int color = ColorUtils.setAlphaComponent(WAVES[i], alpha);
                shaders[i] = new RadialGradient(b.left + b.width() * s[0], b.top + b.height() * s[1], Math.max(1f, diag * s[2]),
                        new int[]{color, ColorUtils.setAlphaComponent(WAVES[i], alpha / 3), Color.TRANSPARENT},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
            }
            builtWidth = b.width();
            builtHeight = b.height();
            builtBase = base;
            builtDark = dark;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) {
                return;
            }
            int base = Theme.getColor(colorKey, resourcesProvider) | 0xFF000000;
            boolean dark = resourcesProvider != null ? resourcesProvider.isDark() : Theme.isCurrentThemeDark();
            if (b.width() != builtWidth || b.height() != builtHeight || base != builtBase || dark != builtDark || shaders[0] == null) {
                build(b, base, dark);
            }
            basePaint.setColor(base);
            canvas.drawRect(b, basePaint);
            for (RadialGradient shader : shaders) {
                wavePaint.setShader(shader);
                canvas.drawRect(b, wavePaint);
            }
            // a light veil keeps text on top of the waves easy to read
            basePaint.setColor(ColorUtils.setAlphaComponent(base, dark ? 60 : 90));
            canvas.drawRect(b, basePaint);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }
}
