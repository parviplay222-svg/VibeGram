/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.streak;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.LayoutHelper;

/**
 * The streak screen of one chat: the days in a row, both avatars, Telegram's animated 🔥, what is left to do today,
 * the way to the next level and the level badges. Its own light palette in the level colour, like a card, in any theme.
 * When a new level is reached it opens with a short celebration.
 */
public class StreakActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int INK = 0xFF1A1D21, INK_SOFT = 0xFF6B6570;

    private final long dialogId;
    private FrameLayout root;
    private GradientDrawable background;
    private TextView titleChip, daysLabel, daysNumber, statusText, progressText, meRow, peerRow, recordText;
    private ImageView meCheck, peerCheck;
    private StreakFireView fireView;
    private ProgressView progressView;
    private BadgesView badgesView;
    private FrameLayout celebration;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            update();
            AndroidUtilities.runOnUIThread(this, 30_000);
        }
    };

    public static void open(BaseFragment from, long dialogId) {
        if (from == null || dialogId <= 0) {
            return;
        }
        from.presentFragment(new StreakActivity(dialogId));
    }

    public StreakActivity(long dialogId) {
        super(new Bundle());
        this.dialogId = dialogId;
    }

    @Override
    public boolean onFragmentCreate() {
        NotificationCenter.getInstance(currentAccount).addObserver(this, NotificationCenter.vibeStreaksChanged);
        StreakController.getInstance(currentAccount).backfill(dialogId);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.vibeStreaksChanged);
        AndroidUtilities.cancelRunOnUIThread(ticker);
        super.onFragmentDestroy();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.vibeStreaksChanged) {
            update();
        }
    }

    @Override
    public boolean isLightStatusBar() {
        return true;
    }

    private TLRPC.User peer() {
        return MessagesController.getInstance(currentAccount).getUser(dialogId);
    }

    private String peerName() {
        TLRPC.User user = peer();
        String name = user != null ? UserObject.getFirstName(user) : "";
        return TextUtils.isEmpty(name) ? LocaleController.getString(R.string.VgStreakPeerFallback) : name;
    }

    private static TextView text(Context context, float sp, int color, boolean bold) {
        TextView tv = new TextView(context);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp);
        tv.setTextColor(color);
        if (bold) {
            tv.setTypeface(AndroidUtilities.bold());
        }
        return tv;
    }

    private static GradientDrawable card(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);
        hasOwnBackground = true;

        root = new FrameLayout(context);
        background = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFFFFE7B8, 0xFFFFF6E8});
        root.setBackground(background);

        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, AndroidUtilities.statusBarHeight + dp(64), 0, dp(28));
        scroll.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // days + avatars
        FrameLayout header = new FrameLayout(context);
        LinearLayout left = new LinearLayout(context);
        left.setOrientation(LinearLayout.VERTICAL);
        daysLabel = text(context, 18, INK, true);
        daysLabel.setText(LocaleController.getString(R.string.VgStreakDaysTitle));
        left.addView(daysLabel);
        daysNumber = text(context, 76, INK, false);
        daysNumber.setTypeface(AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_EXTRA_BOLD));
        daysNumber.setIncludeFontPadding(false);
        daysNumber.setLetterSpacing(-0.02f);
        left.addView(daysNumber, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        header.addView(left, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP, 22, 0, 0, 0));
        header.addView(avatars(context), LayoutHelper.createFrame(116, 68, Gravity.RIGHT | Gravity.TOP, 0, 6, 20, 0));
        content.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // fireView
        fireView = new StreakFireView(context, currentAccount);
        content.addView(fireView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 250, 0, 4, 0, 0));

        // status under the fireView
        statusText = text(context, 15, INK, true);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(dp(18), dp(10), dp(18), dp(10));
        statusText.setBackground(card(0xB3FFFFFF, 22));
        content.addView(statusText, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 24, 6, 24, 0));

        // way to the next level
        progressView = new ProgressView(context);
        content.addView(progressView, LayoutHelper.createLinear(260, 26, Gravity.CENTER_HORIZONTAL, 0, 18, 0, 0));
        progressText = text(context, 14, INK_SOFT, false);
        progressText.setGravity(Gravity.CENTER);
        content.addView(progressText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

        // today
        LinearLayout todayCard = new LinearLayout(context);
        todayCard.setOrientation(LinearLayout.VERTICAL);
        todayCard.setBackground(card(0xFFFFFFFF, 24));
        todayCard.setPadding(dp(20), dp(18), dp(20), dp(14));
        TextView todayTitle = text(context, 19, INK, true);
        todayTitle.setText(LocaleController.getString(R.string.VgStreakKeepTitle));
        todayCard.addView(todayTitle);
        meCheck = new ImageView(context);
        meRow = text(context, 16, INK, false);
        todayCard.addView(checkRow(context, meCheck, meRow), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 0, 10, 0, 0));
        peerCheck = new ImageView(context);
        peerRow = text(context, 16, INK, false);
        todayCard.addView(checkRow(context, peerCheck, peerRow), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));
        TextView rule = text(context, 14, INK_SOFT, false);
        rule.setLineSpacing(dp(2), 1f);
        rule.setText(LocaleController.getString(R.string.VgStreakRule));
        todayCard.addView(rule, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));
        content.addView(todayCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 14, 22, 14, 0));

        // levels
        LinearLayout badgesCard = new LinearLayout(context);
        badgesCard.setOrientation(LinearLayout.VERTICAL);
        badgesCard.setBackground(card(0xFFFFFFFF, 24));
        badgesCard.setPadding(dp(20), dp(18), dp(20), dp(16));
        TextView badgesTitle = text(context, 19, INK, true);
        badgesTitle.setText(LocaleController.getString(R.string.VgStreakBadgesTitle));
        badgesCard.addView(badgesTitle);
        badgesView = new BadgesView(context);
        badgesCard.addView(badgesView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 76, 0, 14, 0, 0));
        content.addView(badgesCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 14, 12, 14, 0));

        recordText = text(context, 13, INK_SOFT, false);
        recordText.setGravity(Gravity.CENTER);
        recordText.setLineSpacing(dp(2), 1f);
        content.addView(recordText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 28, 18, 28, 0));

        // top bar: back + name
        FrameLayout top = new FrameLayout(context);
        ImageView back = new ImageView(context);
        back.setImageResource(R.drawable.ic_ab_back);
        back.setColorFilter(INK);
        back.setScaleType(ImageView.ScaleType.CENTER);
        back.setBackground(card(0x59FFFFFF, 20));
        back.setOnClickListener(v -> finishFragment());
        back.setContentDescription(LocaleController.getString(R.string.Back));
        top.addView(back, LayoutHelper.createFrame(40, 40, Gravity.LEFT | Gravity.CENTER_VERTICAL, 14, 0, 0, 0));
        titleChip = text(context, 17, INK, true);
        titleChip.setSingleLine(true);
        titleChip.setEllipsize(TextUtils.TruncateAt.END);
        titleChip.setPadding(dp(18), dp(8), dp(18), dp(8));
        titleChip.setBackground(card(0x59FFFFFF, 20));
        top.addView(titleChip, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER, 70, 0, 70, 0));
        root.addView(top, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 56, Gravity.TOP, 0, AndroidUtilities.statusBarHeight / AndroidUtilities.density + 4, 0, 0));

        fragmentView = root;
        update();
        return root;
    }

    private View avatars(Context context) {
        FrameLayout box = new FrameLayout(context);
        TLRPC.User me = UserConfig.getInstance(currentAccount).getCurrentUser();
        TLRPC.User other = peer();
        BackupImageView a = avatar(context, me);
        BackupImageView b = avatar(context, other);
        box.addView(a, LayoutHelper.createFrame(68, 68, Gravity.LEFT | Gravity.TOP));
        box.addView(b, LayoutHelper.createFrame(68, 68, Gravity.RIGHT | Gravity.TOP));
        return box;
    }

    private BackupImageView avatar(Context context, TLRPC.User user) {
        BackupImageView view = new BackupImageView(context);
        view.setRoundRadius(dp(34));
        AvatarDrawable drawable = new AvatarDrawable();
        if (user != null) {
            drawable.setInfo(currentAccount, user);
            view.setForUserOrChat(user, drawable);
        } else {
            view.setImageDrawable(drawable);
        }
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.WHITE);
        view.setBackground(ring);
        view.setPadding(dp(3), dp(3), dp(3), dp(3));
        return view;
    }

    private View checkRow(Context context, ImageView check, TextView label) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        check.setScaleType(ImageView.ScaleType.CENTER);
        row.addView(check, LayoutHelper.createLinear(34, 34));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 14, 0, 0, 0));
        return row;
    }

    private void setCheck(ImageView view, boolean done, int accent) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(done ? ColorUtils.blendARGB(accent, Color.WHITE, 0.82f) : 0xFFF1EFF2);
        view.setBackground(bg);
        view.setImageResource(R.drawable.msg_check_s);
        view.setColorFilter(done ? accent : 0xFFB9B4BC);
        view.setScaleX(1.25f);
        view.setScaleY(1.25f);
    }

    private static int nextMilestone(int count) {
        for (int ms : StreakController.MILESTONES) {
            if (count < ms) {
                return ms;
            }
        }
        return 0;
    }

    private static String milestoneName(int ms) {
        return ms >= 365 ? LocaleController.getString(R.string.VgStreakYear) : LocaleController.formatPluralString("VgStreakDays", ms);
    }

    private static String timeLeft(int seconds) {
        int h = seconds / 3600, m = (seconds % 3600) / 60;
        return h > 0 ? LocaleController.formatString(R.string.VgStreakHoursMinutes, h, m) : LocaleController.formatString(R.string.VgStreakMinutes, Math.max(1, m));
    }

    private void update() {
        if (fragmentView == null) {
            return;
        }
        StreakController.Info info = StreakController.getInstance(currentAccount).get(dialogId);
        if (info == null) {
            info = new StreakController.Info(); // still loading: a refresh comes by itself
        }
        final boolean burned = info.state == StreakController.STATE_BURNED;
        final int[] c = StreakArt.colors(Math.max(info.count, 1), burned);
        background.setColors(new int[]{c[3], c[4]});
        String name = peerName();
        titleChip.setText(name);
        daysNumber.setText(String.valueOf(info.count));
        fireView.setLook(Math.max(info.count, 1), burned ? StreakFireView.MOOD_BURNED
                : info.state == StreakController.STATE_AT_RISK ? StreakFireView.MOOD_WORRIED : StreakFireView.MOOD_HAPPY);

        switch (info.state) {
            case StreakController.STATE_ACTIVE:
                statusText.setText(LocaleController.getString(R.string.VgStreakStatusActive));
                break;
            case StreakController.STATE_AT_RISK:
                statusText.setText(LocaleController.formatString(R.string.VgStreakStatusRisk, timeLeft(info.secondsLeft)));
                break;
            case StreakController.STATE_BURNED:
                statusText.setText(LocaleController.getString(R.string.VgStreakStatusBurned));
                break;
            default:
                statusText.setText(LocaleController.getString(info.meToday || info.peerToday ? R.string.VgStreakStatusStarting : R.string.VgStreakStatusNone));
                break;
        }

        int next = nextMilestone(info.count);
        int prev = 0;
        for (int ms : StreakController.MILESTONES) {
            if (info.count >= ms) {
                prev = ms;
            }
        }
        if (next == 0) {
            progressView.set(1f, info.count + "", c);
            progressText.setText(LocaleController.getString(R.string.VgStreakMaxLevel));
        } else {
            float p = info.count / (float) next; // the whole way to the next level, not just the last stretch
            progressView.set(p, info.count + " / " + next, c);
            progressText.setText(LocaleController.formatString(R.string.VgStreakToNext, LocaleController.formatPluralString("VgStreakDays", next - info.count), milestoneName(next)));
        }

        setCheck(meCheck, info.meToday, c[2]);
        setCheck(peerCheck, info.peerToday, c[2]);
        meRow.setText(LocaleController.getString(info.meToday ? R.string.VgStreakMeDone : R.string.VgStreakMeTodo));
        peerRow.setText(LocaleController.formatString(info.peerToday ? R.string.VgStreakPeerDone : R.string.VgStreakPeerTodo, name));

        badgesView.set(Math.max(info.best, info.count));
        recordText.setText(LocaleController.formatString(R.string.VgStreakRecord, LocaleController.formatPluralString("VgStreakDays", Math.max(info.best, info.count))));

        if (celebration == null && !burned) {
            int milestone = StreakController.getInstance(currentAccount).peekNewMilestone(dialogId);
            if (milestone > 0) {
                showCelebration(milestone, info.count);
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (fireView != null) {
            fireView.setPaused(false);
        }
        AndroidUtilities.cancelRunOnUIThread(ticker);
        ticker.run();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (fireView != null) {
            fireView.setPaused(true);
        }
        AndroidUtilities.cancelRunOnUIThread(ticker);
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (celebration != null) {
            if (invoked) {
                closeCelebration();
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    // ------------------------------------------------------------------ new level

    private void showCelebration(int milestone, int count) {
        Context context = getContext();
        if (context == null || root == null) {
            return;
        }
        celebration = new FrameLayout(context);
        celebration.setBackgroundColor(0xB3141019);
        celebration.setClickable(true);

        int[] c = StreakArt.colors(count, false);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = text(context, 34, Color.WHITE, false);
        title.setTypeface(AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_EXTRA_BOLD));
        title.setGravity(Gravity.CENTER);
        title.setText(LocaleController.getString(R.string.VgStreakCongrats));
        box.addView(title, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        TextView sub = text(context, 16, 0xDDFFFFFF, true);
        sub.setGravity(Gravity.CENTER);
        sub.setText(LocaleController.formatString(R.string.VgStreakCongratsInfo, peerName(), milestoneName(milestone)));
        box.addView(sub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 32, 8, 32, 0));

        FrameLayout cardView = new FrameLayout(context);
        cardView.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{c[0], c[1]}) {{
            setCornerRadius(dp(28));
        }});
        cardView.setClipToOutline(true);
        RaysView rays = new RaysView(context);
        cardView.addView(rays, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        StreakFireView big = new StreakFireView(context, currentAccount);
        big.setLook(count, StreakFireView.MOOD_HAPPY);
        cardView.addView(big, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER, 20, 30, 20, 20));
        TextView badge = text(context, 15, Color.WHITE, true);
        badge.setText(milestoneName(milestone));
        badge.setPadding(dp(14), dp(5), dp(14), dp(5));
        badge.setBackground(card(0x40FFFFFF, 16));
        cardView.addView(badge, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 16, 0, 0));
        box.addView(cardView, LayoutHelper.createLinear(280, 320, Gravity.CENTER_HORIZONTAL, 0, 26, 0, 0));

        TextView next = text(context, 17, INK, true);
        next.setGravity(Gravity.CENTER);
        next.setText(LocaleController.getString(R.string.VgStreakNext));
        next.setBackground(card(Color.WHITE, 26));
        next.setOnClickListener(v -> closeCelebration());
        box.addView(next, LayoutHelper.createLinear(260, 52, Gravity.CENTER_HORIZONTAL, 0, 28, 0, 0));

        celebration.addView(box, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));
        root.addView(celebration, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        celebration.setAlpha(0f);
        cardView.setScaleX(0.6f);
        cardView.setScaleY(0.6f);
        cardView.setRotation(-8f);
        celebration.animate().alpha(1f).setDuration(220).start();
        cardView.animate().scaleX(1f).scaleY(1f).rotation(0f).setStartDelay(80).setDuration(520).setInterpolator(new android.view.animation.OvershootInterpolator(1.6f)).start();
        AndroidUtilities.runOnUIThread(big::jump, 650);
        try {
            root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        } catch (Exception ignore) {
        }
    }

    private void closeCelebration() {
        final FrameLayout view = celebration;
        if (view == null) {
            return;
        }
        StreakController.getInstance(currentAccount).takeNewMilestone(dialogId);
        view.animate().alpha(0f).setDuration(200).setListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (view.getParent() instanceof ViewGroup) {
                    ((ViewGroup) view.getParent()).removeView(view);
                }
                if (celebration == view) {
                    celebration = null;
                }
            }
        }).start();
        if (fireView != null) {
            AndroidUtilities.runOnUIThread(fireView::jump, 150);
        }
    }

    // ------------------------------------------------------------------ small views

    /** Rounded progress bar with moving diagonal stripes and the "205 / 365" label. */
    private static class ProgressView extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stripe = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final android.graphics.Path clip = new android.graphics.Path();
        private float progress, shown = -1;
        private String text = "";
        private int top = 0xFFFFC233, bottom = 0xFFFF6A00, ink = 0xFFF26A00;
        private LinearGradient shader;
        private int shaderWidth, shaderKey;
        private final long start = SystemClock.uptimeMillis();

        ProgressView(Context context) {
            super(context);
            track.setColor(Color.WHITE);
            stripe.setColor(0x33FFFFFF);
            stripe.setStrokeWidth(dp(6));
            label.setTypeface(AndroidUtilities.bold());
            label.setTextSize(dp(14));
            label.setTextAlign(Paint.Align.CENTER);
        }

        void set(float progress, String text, int[] colors) {
            this.progress = Math.max(0f, Math.min(1f, progress));
            this.text = text;
            this.top = colors[0];
            this.bottom = colors[1];
            this.ink = colors[2];
            if (shown < 0) {
                shown = this.progress;
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w <= 0) {
                return;
            }
            shown += (progress - shown) * 0.12f;
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, track);
            int key = top * 31 + bottom;
            if (shader == null || shaderWidth != (int) w || shaderKey != key) {
                shader = new LinearGradient(0, 0, w, 0, top, bottom, Shader.TileMode.CLAMP);
                shaderWidth = (int) w;
                shaderKey = key;
            }
            float fw = Math.max(h, (w - dp(4)) * shown);
            rect.set(dp(2), dp(2), dp(2) + fw, h - dp(2));
            fill.setShader(shader);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, fill);
            canvas.save();
            clip.reset();
            clip.addRoundRect(rect, h / 2f, h / 2f, android.graphics.Path.Direction.CW);
            canvas.clipPath(clip);
            float off = ((SystemClock.uptimeMillis() - start) / 40f) % dp(18);
            for (float x = -h + off; x < fw + h; x += dp(18)) {
                canvas.drawLine(x, h, x + h, 0, stripe);
            }
            canvas.restore();
            Paint.FontMetrics fm = label.getFontMetrics();
            float y = h / 2f - (fm.ascent + fm.descent) / 2f;
            label.setStyle(Paint.Style.STROKE);
            label.setStrokeWidth(dp(3));
            label.setColor(ink);
            canvas.drawText(text, w / 2f, y, label);
            label.setStyle(Paint.Style.FILL);
            label.setColor(Color.WHITE);
            canvas.drawText(text, w / 2f, y, label);
            if (isShown()) {
                postInvalidateOnAnimation();
            }
        }
    }

    /** The level badges: 3, 10, 30, 100, 200 days and a year, coloured once reached. */
    private static class BadgesView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int reached;

        BadgesView(Context context) {
            super(context);
            line.setStrokeWidth(dp(2.5f));
            line.setStrokeCap(Paint.Cap.ROUND);
            label.setTextSize(dp(13));
            label.setTextAlign(Paint.Align.CENTER);
        }

        void set(int best) {
            if (reached != best) {
                reached = best;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int n = StreakController.MILESTONES.length;
            float w = getWidth();
            float step = w / n;
            float size = Math.min(dp(38), step - dp(10));
            for (int i = 0; i < n; i++) {
                int ms = StreakController.MILESTONES[i];
                float cx = step * i + step / 2f;
                boolean done = reached >= ms;
                if (i > 0) {
                    line.setColor(done ? ColorUtils.blendARGB(StreakArt.milestoneColors(ms)[1], Color.WHITE, 0.55f) : 0xFFE9E5EA);
                    canvas.drawLine(cx - step + size / 2f + dp(9), size / 2f + dp(6), cx - size / 2f - dp(9), size / 2f + dp(6), line);
                }
                int[] c = StreakArt.milestoneColors(ms);
                if (done) {
                    // the level colour as a soft disc under a real 🔥
                    paint.setColor(ColorUtils.blendARGB(c[1], Color.WHITE, 0.78f));
                    canvas.drawCircle(cx, size / 2f + dp(6), size / 2f + dp(5), paint);
                    StreakArt.drawFire(canvas, cx - size * 0.38f, size * 0.12f + dp(6) - size * 0.04f, size * 0.76f, 1f, 1f, paint, c[0], c[1]);
                } else {
                    paint.setColor(0xFFF1EFF2);
                    canvas.drawCircle(cx, size / 2f + dp(6), size / 2f + dp(5), paint);
                    StreakArt.drawFire(canvas, cx - size * 0.38f, size * 0.12f + dp(6) - size * 0.04f, size * 0.76f, 0f, 0.45f, paint, 0xFFE4E0E6, 0xFFCDC7D0);
                }
                label.setColor(done ? INK : 0xFFA59FA8);
                label.setTypeface(done ? AndroidUtilities.bold() : Typeface.DEFAULT);
                String t = ms >= 365 ? LocaleController.getString(R.string.VgStreakYearShort) : LocaleController.formatString(R.string.VgStreakDaysShort, ms);
                canvas.drawText(t, cx, size + dp(30), label);
            }
        }
    }

    /** Slowly turning light rays behind the fireView on the celebration card. */
    private static class RaysView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path ray = new android.graphics.Path();
        private final long start = SystemClock.uptimeMillis();

        RaysView(Context context) {
            super(context);
            paint.setColor(0x2EFFFFFF);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f + dp(10), r = (float) Math.hypot(w, h);
            float angle = ((SystemClock.uptimeMillis() - start) / 60f) % 360f;
            canvas.save();
            canvas.rotate(angle, cx, cy);
            for (int i = 0; i < 12; i++) {
                ray.reset();
                ray.moveTo(cx, cy);
                double a1 = Math.toRadians(i * 30 - 6), a2 = Math.toRadians(i * 30 + 6);
                ray.lineTo(cx + (float) Math.cos(a1) * r, cy + (float) Math.sin(a1) * r);
                ray.lineTo(cx + (float) Math.cos(a2) * r, cy + (float) Math.sin(a2) * r);
                ray.close();
                canvas.drawPath(ray, paint);
            }
            canvas.restore();
            if (isShown()) {
                postInvalidateOnAnimation();
            }
        }
    }
}
