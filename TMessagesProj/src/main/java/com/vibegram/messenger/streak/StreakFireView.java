/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.streak;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.Emoji;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RLottieDrawable;

import java.util.ArrayList;
import java.util.Random;

/**
 * The big flame of the streak screen: Telegram's own animated 🔥 (the one that plays when the emoji is sent alone),
 * with a warm glow in the level colour and embers rising from it. Worried — paler and fewer embers; burned out — grey and still.
 * Until the animated emoji set is loaded the ordinary 🔥 emoji is shown.
 */
@SuppressLint("ViewConstructor")
public class StreakFireView extends FrameLayout implements NotificationCenter.NotificationCenterDelegate {

    public static final int MOOD_HAPPY = 0, MOOD_WORRIED = 1, MOOD_BURNED = 2;
    private static final String FIRE = "🔥";

    private final int account;
    private final GlowView glow;
    private final BackupImageView fire;
    private boolean animatedSet, paused, attached;
    private int mood = MOOD_HAPPY;
    private int glowColor = 0xFFFF6A00;
    private long jumpUntil;

    public StreakFireView(Context context, int account) {
        super(context);
        this.account = account;
        glow = new GlowView(context);
        addView(glow, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fire = new BackupImageView(context);
        fire.setAspectFit(true);
        addView(fire, LayoutHelper.createFrame(170, 170, Gravity.CENTER));
        setClipChildren(false);
        load();
    }

    private void load() {
        if (animatedSet) {
            return;
        }
        TLRPC.Document doc = null;
        try {
            doc = MediaDataController.getInstance(account).getEmojiAnimatedSticker(FIRE);
        } catch (Throwable ignore) {
        }
        if (doc != null) {
            animatedSet = true;
            fire.getImageReceiver().setAutoRepeat(1);
            fire.setImage(ImageLocation.getForDocument(doc), "340_340", "tgs", staticFire(), doc);
        } else {
            fire.setImageDrawable(staticFire());
            try {
                MediaDataController.getInstance(account).checkStickers(MediaDataController.TYPE_EMOJI);
            } catch (Throwable ignore) {
            }
        }
        applyMood();
    }

    private static Drawable staticFire() {
        Drawable d = Emoji.getEmojiBigDrawable(FIRE);
        if (d instanceof Emoji.EmojiDrawable) {
            ((Emoji.EmojiDrawable) d).fullSize = false;
        }
        return d;
    }

    /** {@code count} picks the glow colour, {@code mood} one of the MOOD_ constants. */
    public void setLook(int count, int mood) {
        int[] c = StreakArt.colors(count, mood == MOOD_BURNED);
        glowColor = c[1];
        if (this.mood != mood) {
            this.mood = mood;
            applyMood();
        }
        glow.invalidate();
    }

    private void applyMood() {
        ColorMatrix m = new ColorMatrix();
        if (mood == MOOD_BURNED) {
            m.setSaturation(0f);
        } else if (mood == MOOD_WORRIED) {
            m.setSaturation(0.45f);
        }
        fire.getImageReceiver().setColorFilter(mood == MOOD_HAPPY ? null : new ColorMatrixColorFilter(m));
        fire.setAlpha(mood == MOOD_BURNED ? 0.55f : 1f);
        playLottie(mood != MOOD_BURNED && !paused);
    }

    private void playLottie(boolean play) {
        RLottieDrawable lottie = fire.getImageReceiver().getLottieAnimation();
        if (lottie == null) {
            fire.getImageReceiver().setAllowStartLottieAnimation(play);
            return;
        }
        if (play) {
            lottie.start();
        } else {
            lottie.stop();
        }
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        playLottie(!paused && mood != MOOD_BURNED);
        glow.invalidate();
    }

    /** A hop with a burst of embers, for a new day or a new level. */
    public void jump() {
        if (mood == MOOD_BURNED) {
            return;
        }
        fire.animate().cancel();
        jumpUntil = SystemClock.uptimeMillis() + 560;
        fire.setPivotX(fire.getWidth() / 2f);
        fire.setPivotY(fire.getHeight() * 0.9f);
        fire.setScaleX(0.8f);
        fire.setScaleY(0.8f);
        fire.animate().scaleX(1f).scaleY(1f).setDuration(520).setInterpolator(new OvershootInterpolator(3f)).start();
        RLottieDrawable lottie = fire.getImageReceiver().getLottieAnimation();
        if (lottie != null && !paused) {
            lottie.setCurrentFrame(0, false);
            lottie.start();
        }
        glow.burst(26);
        try {
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Exception ignore) {
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.stickersDidLoad);
        load();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        attached = false;
        NotificationCenter.getInstance(account).removeObserver(this, NotificationCenter.stickersDidLoad);
    }

    @Override
    public void didReceivedNotification(int id, int acc, Object... args) {
        if (id == NotificationCenter.stickersDidLoad && attached) {
            load();
        }
    }

    /** The glow behind the flame and the embers flying up from it. */
    private class GlowView extends View {
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ember = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ArrayList<float[]> embers = new ArrayList<>(); // x, y, vx, vy, life, size
        private final Random random = new Random();
        private final long start = SystemClock.uptimeMillis();
        private long last;
        private RadialGradient shader;
        private int shaderColor, shaderSize;

        GlowView(Context context) {
            super(context);
        }

        void burst(int n) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f + dp(20);
            for (int i = 0; i < n; i++) {
                double a = -Math.PI / 2 + (random.nextFloat() - 0.5f) * 2.2f;
                float speed = dp(120 + random.nextInt(160));
                embers.add(new float[]{cx + (random.nextFloat() - 0.5f) * dp(60), cy,
                        (float) Math.cos(a) * speed, (float) Math.sin(a) * speed, 1f, dp(2 + random.nextInt(3))});
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w <= 0) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            float dt = last == 0 ? 0 : Math.min(0.05f, (now - last) / 1000f);
            last = now;
            float t = (now - start) / 1000f;
            boolean burned = mood == MOOD_BURNED;

            // a soft glow that breathes with the flame
            float r = Math.min(w, h) * 0.46f * (burned ? 0.9f : 1f + 0.04f * (float) Math.sin(t * 2.6f));
            int key = (int) r;
            if (shader == null || shaderColor != glowColor || Math.abs(shaderSize - key) > 1) {
                int c = burned ? 0xFFBDBDBD : glowColor;
                shader = new RadialGradient(0, 0, r, new int[]{ColorUtils.setAlphaComponent(c, burned ? 60 : 120),
                        ColorUtils.setAlphaComponent(c, burned ? 18 : 40), 0}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
                shaderColor = glowColor;
                shaderSize = key;
            }
            glowPaint.setShader(shader);
            canvas.save();
            canvas.translate(w / 2f, h / 2f + dp(8));
            canvas.drawCircle(0, 0, r, glowPaint);
            canvas.restore();

            // embers: a steady trickle while alive, more when happy
            if (!burned && !paused && dt > 0) {
                float rate = mood == MOOD_HAPPY ? 7f : 2.5f;
                if (random.nextFloat() < rate * dt) {
                    float cx = w / 2f + (random.nextFloat() - 0.5f) * dp(70);
                    embers.add(new float[]{cx, h / 2f + dp(30), (random.nextFloat() - 0.5f) * dp(30),
                            -dp(50 + random.nextInt(60)), 1f, dp(1.5f + random.nextFloat() * 2.5f)});
                }
            }
            int ec = ColorUtils.blendARGB(glowColor, 0xFFFFE08A, 0.45f);
            for (int i = embers.size() - 1; i >= 0; i--) {
                float[] e = embers.get(i);
                e[0] += (e[2] + (float) Math.sin(t * 3 + i) * dp(12)) * dt;
                e[1] += e[3] * dt;
                e[3] += dp(30) * dt; // a little drag back down
                e[4] -= dt * 0.7f;
                if (e[4] <= 0) {
                    embers.remove(i);
                    continue;
                }
                ember.setColor(burned ? 0xFF9E9E9E : ec);
                ember.setAlpha((int) (230 * Math.min(1f, e[4] * 1.5f)));
                canvas.drawCircle(e[0], e[1], e[5] * (0.5f + e[4] * 0.5f), ember);
            }

            // the flame breathes a little too
            if (!burned && !paused && now > jumpUntil) {
                float s = 1f + 0.025f * (float) Math.sin(t * 2.6f);
                fire.setPivotX(fire.getWidth() / 2f);
                fire.setPivotY(fire.getHeight() * 0.9f);
                fire.setScaleX(s);
                fire.setScaleY(s);
            }

            if (!paused && isShown() && (!burned || !embers.isEmpty())) {
                postInvalidateOnAnimation();
            }
        }
    }
}
