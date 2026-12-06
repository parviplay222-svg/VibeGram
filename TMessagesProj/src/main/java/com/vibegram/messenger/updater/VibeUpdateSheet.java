/*
 * This is the source code of VibeGram for Android.
 */

package com.vibegram.messenger.updater;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;

import java.lang.ref.WeakReference;

/**
 * The update window: a collectible-gift style card with the app icon in the middle, then the size / progress and two
 * buttons. "Обновить" starts the download, which goes on after the window is closed ("Свернуть"); when it is done
 * the window (or the button in the chat list) offers "Установить".
 */
public class VibeUpdateSheet extends BottomSheet implements VibeUpdater.Listener {

    private static WeakReference<VibeUpdateSheet> current;

    public static boolean isOpen() {
        VibeUpdateSheet sheet = current != null ? current.get() : null;
        return sheet != null && sheet.isShown();
    }

    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing() || isOpen() || !VibeUpdater.getInstance().hasUpdate()) {
            return;
        }
        try {
            VibeUpdateSheet sheet = new VibeUpdateSheet(activity);
            current = new WeakReference<>(sheet);
            sheet.show();
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    private final Activity activity;
    private final VibeUpdater updater = VibeUpdater.getInstance();
    private final HeaderView header;
    private final TextView titleView;
    private final TextView subtitleView;
    private final TextView statusView;
    private final TextView notesView;
    private final ProgressBarView progressBar;
    private final ButtonWithCounterView mainButton;
    private final TextView secondButton;
    private boolean actionTaken;
    private int shownState = -1;

    private VibeUpdateSheet(Activity activity) {
        super(activity, false);
        this.activity = activity;
        Context context = activity;
        setApplyTopPadding(false);
        setApplyBottomPadding(false);
        fixNavigationBar();

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);

        FrameLayout card = new FrameLayout(context);
        header = new HeaderView(context);
        card.addView(header, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        titleView = new TextView(context);
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        titleView.setTypeface(AndroidUtilities.bold());
        titleView.setGravity(Gravity.CENTER);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(titleView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM, 20, 0, 20, 46));

        subtitleView = new TextView(context);
        subtitleView.setTextColor(0xD9FFFFFF);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(subtitleView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM, 20, 0, 20, 22));

        ImageView close = new ImageView(context);
        close.setImageResource(R.drawable.ic_close_white);
        close.setScaleType(ImageView.ScaleType.CENTER);
        close.setBackground(Theme.createCircleDrawable(dp(30), 0x33000000));
        close.setContentDescription(LocaleController.getString(R.string.Close));
        close.setOnClickListener(v -> dismiss());
        card.addView(close, LayoutHelper.createFrame(30, 30, Gravity.TOP | Gravity.RIGHT, 0, 12, 12, 0));

        layout.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 300, 10, 10, 10, 0));

        statusView = new TextView(context);
        statusView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        statusView.setGravity(Gravity.CENTER);
        statusView.setLineSpacing(dp(2), 1f);
        layout.addView(statusView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 16, 24, 0));

        progressBar = new ProgressBarView(context);
        layout.addView(progressBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 8, 32, 12, 32, 0));

        notesView = new TextView(context);
        notesView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        notesView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        notesView.setLineSpacing(dp(2), 1f);
        notesView.setMaxLines(6);
        notesView.setEllipsize(TextUtils.TruncateAt.END);
        notesView.setPadding(dp(14), dp(10), dp(14), dp(10));
        notesView.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.multAlpha(Theme.getColor(Theme.key_dialogTextBlack), 0.06f)));
        layout.addView(notesView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 14, 16, 0));

        mainButton = new ButtonWithCounterView(context, null).setRound();
        mainButton.setOnClickListener(v -> onMainButton());
        layout.addView(mainButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 16, 18, 16, 0));

        secondButton = new TextView(context);
        secondButton.setTextColor(Theme.getColor(Theme.key_featuredStickers_addButton));
        secondButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        secondButton.setTypeface(AndroidUtilities.bold());
        secondButton.setGravity(Gravity.CENTER);
        secondButton.setBackground(Theme.createRadSelectorDrawable(Theme.multAlpha(Theme.getColor(Theme.key_featuredStickers_addButton), 0.12f), 24, 24));
        secondButton.setOnClickListener(v -> onSecondButton());
        layout.addView(secondButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 16, 6, 16, 12));

        setCustomView(layout);
        bind(false);
    }

    @Override
    public void show() {
        super.show();
        updater.addListener(this);
        header.start();
    }

    @Override
    public void dismiss() {
        updater.removeListener(this);
        header.stop();
        if (!actionTaken && updater.getState() != VibeUpdater.STATE_DOWNLOADING) {
            updater.later(); // closed without choosing: same as "Позже"
        }
        super.dismiss();
        if (current != null && current.get() == this) {
            current = null;
        }
    }

    @Override
    public void onUpdateStateChanged() {
        if (!updater.hasUpdate()) {
            actionTaken = true;
            dismiss();
            return;
        }
        bind(true);
    }

    private void onMainButton() {
        switch (updater.getState()) {
            case VibeUpdater.STATE_AVAILABLE:
                actionTaken = true;
                updater.startDownload();
                break;
            case VibeUpdater.STATE_DOWNLOADING:
                actionTaken = true; // "Свернуть": the download goes on
                dismiss();
                break;
            case VibeUpdater.STATE_READY:
                actionTaken = true;
                dismiss();
                updater.install(activity);
                break;
        }
    }

    private void onSecondButton() {
        if (updater.getState() == VibeUpdater.STATE_DOWNLOADING) {
            updater.cancelDownload();
            return;
        }
        actionTaken = true;
        updater.later();
        dismiss();
    }

    private void bind(boolean animated) {
        int state = updater.getState();
        String size = AndroidUtilities.formatFileSize(updater.getTotalBytes());
        String version = updater.getVersionName();
        String date = updater.getBuildDate();
        String versionLine = TextUtils.isEmpty(date)
                ? LocaleController.formatString(R.string.VgUpdateVersion, version)
                : LocaleController.formatString(R.string.VgUpdateVersionDate, version, date);

        if (state == VibeUpdater.STATE_DOWNLOADING) {
            int percent = Math.round(updater.getProgress() * 100f);
            statusView.setText(LocaleController.formatString(R.string.VgUpdateProgress,
                    AndroidUtilities.formatFileSize(updater.getLoadedBytes()), size, percent));
        } else if (state == VibeUpdater.STATE_READY) {
            statusView.setText(LocaleController.getString(R.string.VgUpdateReadyText));
        } else {
            statusView.setText(LocaleController.formatString(R.string.VgUpdateSizeText, size));
        }
        progressBar.setProgress(updater.getProgress(), animated && shownState == state);
        header.setState(state, updater.getProgress());

        if (shownState == state) {
            return;
        }
        shownState = state;
        progressBar.setVisibility(state == VibeUpdater.STATE_DOWNLOADING ? View.VISIBLE : View.GONE);
        String notes = updater.getNotes();
        boolean showNotes = state != VibeUpdater.STATE_DOWNLOADING && !TextUtils.isEmpty(notes) && !notes.startsWith("🆕");
        notesView.setText(showNotes ? notes : null);
        notesView.setVisibility(showNotes ? View.VISIBLE : View.GONE);
        switch (state) {
            case VibeUpdater.STATE_DOWNLOADING:
                titleView.setText(LocaleController.getString(R.string.VgUpdateDownloadingTitle));
                subtitleView.setText(LocaleController.getString(R.string.VgUpdateDownloadingHint));
                mainButton.setText(LocaleController.getString(R.string.VgUpdateHide), animated);
                secondButton.setText(LocaleController.getString(R.string.VgUpdateCancel));
                break;
            case VibeUpdater.STATE_READY:
                titleView.setText(LocaleController.getString(R.string.VgUpdateReadyTitle));
                subtitleView.setText(versionLine);
                mainButton.setText(LocaleController.getString(R.string.VgUpdateInstall), animated);
                secondButton.setText(LocaleController.getString(R.string.VgUpdateLater));
                break;
            default:
                titleView.setText(LocaleController.getString(R.string.VgUpdateTitle));
                subtitleView.setText(versionLine);
                mainButton.setText(LocaleController.getString(R.string.VgUpdateButton), animated);
                secondButton.setText(LocaleController.getString(R.string.VgUpdateLater));
                break;
        }
    }

    // ------------------------------------------------------------------ the card

    private class HeaderView extends View {

        private final UpdateArt art = new UpdateArt(AndroidUtilities.density);
        private final Path clip = new Path();
        private final RectF rect = new RectF();
        private Drawable icon;
        private final long startTime = SystemClock.elapsedRealtime();
        private boolean running;
        private int state;
        private float progress, shownProgress;
        private float ready, readyTarget;
        private long lastFrame;

        HeaderView(Context context) {
            super(context);
            try {
                icon = context.getPackageManager().getApplicationIcon(context.getApplicationInfo());
            } catch (Throwable t) {
                icon = context.getResources().getDrawable(R.drawable.ic_launcher_dr);
            }
        }

        void start() {
            running = true;
            lastFrame = 0;
            invalidate();
        }

        void stop() {
            running = false;
        }

        void setState(int state, float progress) {
            this.state = state;
            this.progress = progress;
            readyTarget = state == VibeUpdater.STATE_READY ? 1f : 0f;
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            clip.reset();
            rect.set(0, 0, w, h);
            clip.addRoundRect(rect, dp(20), dp(20), Path.Direction.CW);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            float dt = lastFrame == 0 ? 0f : Math.min(0.05f, (now - lastFrame) / 1000f);
            lastFrame = now;
            float t = (now - startTime) / 1000f;
            ready += (readyTarget - ready) * Math.min(1f, dt * 5f);
            if (Math.abs(readyTarget - ready) < 0.002f) {
                ready = readyTarget;
            }
            shownProgress += (progress - shownProgress) * Math.min(1f, dt * 8f);

            int save = canvas.save();
            canvas.clipPath(clip);
            float cx = w / 2f, cy = dp(118);
            art.drawBackdrop(canvas, w, h, cx, cy, ready, t, false);
            art.drawGlow(canvas, cx, cy, dp(96), (int) (120 + 40 * ready));
            if (ready > 0f) {
                art.drawPulse(canvas, cx, cy, dp(50), t);
            }
            // the icon floats a little
            float bob = (float) Math.sin(t * 1.6f) * dp(3);
            float r = dp(44);
            int iconSave = canvas.save();
            clipCircle(canvas, cx, cy + bob, r);
            if (icon != null) {
                icon.setBounds((int) (cx - r), (int) (cy + bob - r), (int) (cx + r), (int) (cy + bob + r));
                icon.draw(canvas);
            }
            canvas.restoreToCount(iconSave);
            if (state == VibeUpdater.STATE_DOWNLOADING) {
                art.drawProgressRing(canvas, cx, cy + bob, dp(56), dp(4), shownProgress, t, 64);
            }
            art.drawCheckBadge(canvas, cx + dp(31), cy + bob + dp(31), dp(13), 0xFF22B573, ready);
            canvas.restoreToCount(save);

            if (running && isAttachedToWindow()) {
                postInvalidateOnAnimation();
            }
        }

        private final Path circle = new Path();

        private void clipCircle(Canvas canvas, float cx, float cy, float r) {
            circle.reset();
            circle.addCircle(cx, cy, r, Path.Direction.CW);
            canvas.clipPath(circle);
        }
    }

    /** A rounded progress bar with a moving shine. */
    private static class ProgressBarView extends View {

        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float progress, shown;
        private long lastFrame;

        ProgressBarView(Context context) {
            super(context);
            track.setColor(Theme.multAlpha(Theme.getColor(Theme.key_featuredStickers_addButton), 0.15f));
            fill.setColor(Theme.getColor(Theme.key_featuredStickers_addButton));
            shine.setColor(0x55FFFFFF);
        }

        void setProgress(float p, boolean animated) {
            progress = Math.max(0f, Math.min(1f, p));
            if (!animated) {
                shown = progress;
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            long now = SystemClock.elapsedRealtime();
            float dt = lastFrame == 0 ? 0f : Math.min(0.05f, (now - lastFrame) / 1000f);
            lastFrame = now;
            shown += (progress - shown) * Math.min(1f, dt * 8f);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, track);
            float fw = Math.max(h, w * shown);
            rect.set(0, 0, fw, h);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, fill);
            float sx = ((now % 1600) / 1600f) * (fw + dp(60)) - dp(60);
            int save = canvas.save();
            canvas.clipRect(0, 0, fw, h);
            rect.set(sx, 0, sx + dp(40), h);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, shine);
            canvas.restoreToCount(save);
            if (getVisibility() == VISIBLE && isAttachedToWindow()) {
                postInvalidateOnAnimation();
            }
        }
    }
}
