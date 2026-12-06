/*
 * This is the source code of VibeGram for Android.
 */

package com.vibegram.messenger.updater;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import com.vibegram.messenger.utils.ui.FabUiHelper;
import org.telegram.ui.Components.LayoutHelper;

/**
 * The update button in the bottom-left corner of the chat list (opposite the "new message" button). It is there only
 * while an update is waiting: an arrow on the gift backdrop, then a progress ring with percent while downloading,
 * then a green "install" button. Tapping it opens {@link VibeUpdateSheet}.
 */
public class VibeUpdateFab extends View implements VibeUpdater.Listener {

    private final UpdateArt art = new UpdateArt(AndroidUtilities.density);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path circle = new Path();
    private final long startTime = SystemClock.elapsedRealtime();
    private final VibeUpdater updater = VibeUpdater.getInstance();

    private boolean allowed;
    private float shown;        // 0..1, animated
    private float ready;        // 0..1, animated
    private float shownProgress;
    private long lastFrame;
    private float baseTranslationY;
    private boolean attached;

    public VibeUpdateFab(Context context) {
        super(context);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(AndroidUtilities.bold());
        textPaint.setTextSize(dp(13));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        setTranslationZ(dp(4));
        setContentDescription(LocaleController.getString(R.string.VgUpdateTitle));
        setOnClickListener(v -> {
            Context c = getContext();
            while (c instanceof android.content.ContextWrapper && !(c instanceof Activity)) {
                c = ((android.content.ContextWrapper) c).getBaseContext();
            }
            if (c instanceof Activity) {
                VibeUpdateSheet.show((Activity) c);
            }
        });
        setVisibility(GONE);
        setAlpha(0f);
    }

    /** Mirrors FragmentFloatingButton.createDefaultLayoutParams() on the other side. */
    public static FrameLayout.LayoutParams createLayoutParams() {
        return LayoutHelper.createFrame(FabUiHelper.getFabSizeDp(), FabUiHelper.getFabSizeDp(),
                (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.BOTTOM,
                20, 0, 20, FabUiHelper.getFabBottomMarginDp());
    }

    /** Whether the chat list would show its floating buttons now (not searching, not scrolled away, …). */
    public void setAllowed(boolean allowed) {
        if (this.allowed != allowed) {
            this.allowed = allowed;
            kick();
        }
    }

    /** The same offset DialogsActivity gives its compose button (bottom tabs, navigation bar). */
    public void setBaseTranslationY(float y) {
        baseTranslationY = y;
        applyTranslation();
    }

    private void applyTranslation() {
        setTranslationY(baseTranslationY + dp(40) * (1f - shown));
    }

    private boolean wanted() {
        return allowed && updater.hasUpdate();
    }

    private boolean ticking;
    private boolean paused;

    /** The chat list is covered by another screen: stop animating until it comes back. */
    public void setPaused(boolean paused) {
        if (this.paused != paused) {
            this.paused = paused;
            if (!paused) {
                kick();
            }
        }
    }

    /**
     * Animation runs from a frame callback, not from onDraw: a view with alpha 0 may not be drawn at all, so
     * onDraw could never bring it back.
     */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            step();
            if (attached && !paused && (wanted() || shown > 0f)) {
                ticking = true;
                postOnAnimation(this);
            }
        }
    };

    private void kick() {
        if (wanted() && getVisibility() != VISIBLE) {
            setVisibility(VISIBLE);
        }
        if (attached && !paused && !ticking) {
            ticking = true;
            lastFrame = 0;
            postOnAnimation(tick);
        }
    }

    private void step() {
        long now = SystemClock.elapsedRealtime();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        float t = (now - startTime) / 1000f;

        boolean want = wanted();
        float target = want ? 1f : 0f;
        shown += (target - shown) * Math.min(1f, dt * 9f);
        if (Math.abs(target - shown) < 0.01f) {
            shown = target;
        }
        float readyTarget = updater.getState() == VibeUpdater.STATE_READY ? 1f : 0f;
        ready += (readyTarget - ready) * Math.min(1f, dt * 5f);
        shownProgress += (updater.getProgress() - shownProgress) * Math.min(1f, dt * 8f);

        float breathe = ready > 0f ? 1f + 0.05f * ready * (0.5f + 0.5f * (float) Math.sin(t * 3.2f)) : 1f;
        float scale = (0.4f + 0.6f * shown) * breathe;
        setAlpha(shown);
        setScaleX(scale);
        setScaleY(scale);
        applyTranslation();
        setClickable(shown > 0.9f);
        if (shown <= 0f && !want) {
            setVisibility(GONE);
        } else {
            invalidate();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        updater.addListener(this);
        ready = updater.getState() == VibeUpdater.STATE_READY ? 1f : 0f;
        shownProgress = updater.getProgress();
        kick();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        attached = false;
        updater.removeListener(this);
        removeCallbacks(tick);
        ticking = false;
    }

    @Override
    public void onUpdateStateChanged() {
        kick();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        circle.reset();
        circle.addCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, Path.Direction.CW);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float t = (SystemClock.elapsedRealtime() - startTime) / 1000f;
        int state = updater.getState();
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f, s = Math.min(w, h);
        int save = canvas.save();
        canvas.clipPath(circle);
        art.drawBackdrop(canvas, w, h, cx, cy, ready, t, true);
        if (ready > 0.01f) {
            art.drawPulse(canvas, cx, cy, s * 0.18f, t);
        }
        canvas.restoreToCount(save);

        float icon = s * 0.43f;
        if (state == VibeUpdater.STATE_DOWNLOADING) {
            art.drawProgressRing(canvas, cx, cy, s / 2f - dp(6), dp(2.6f), shownProgress, t, 70);
            int percent = Math.round(updater.getProgress() * 100f);
            canvas.drawText(percent + "%", cx, cy + textPaint.getTextSize() * 0.36f, textPaint);
        } else if (state == VibeUpdater.STATE_READY || ready > 0.5f) {
            float lift = (float) Math.abs(Math.sin(t * 2.6f)) * dp(2);
            art.drawInstallIcon(canvas, cx, cy, icon, lift, (int) (255 * Math.max(ready, 0.3f)));
        } else {
            float bounce = (float) Math.abs(Math.sin(t * 2.2f)) * dp(2.2f);
            art.drawDownloadIcon(canvas, cx, cy, icon, bounce, 255);
        }
    }
}
