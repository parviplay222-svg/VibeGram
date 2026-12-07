/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.DialogsActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * "Итоги года": counts the year with a lively loading screen, then shows story-like cards (tap right / left, hold to
 * pause). Any card can be saved to the gallery, sent to a chat or shared to another app as a 1080×1920 picture.
 */
public class YearReviewActivity extends BaseFragment {

    private static final int PICTURE_W = 1080, PICTURE_H = 1920;
    private static final long CARD_MS = 7000, FADE_MS = 320;

    private FrameLayout root;
    private LoadingView loadingView;
    private StoryView storyView;
    private LinearLayout buttons;

    private YearReviewLoader loader;
    private YearReviewData data;
    // "Мы с тобой": the same screen about one private chat
    private final long pairDialog;
    private PairLoader pairLoader;
    private PairData pairData;
    private final HashMap<Long, ImageReceiver> avatarReceivers = new HashMap<>();
    private boolean busy;

    public static void open(BaseFragment from) {
        if (from != null) {
            from.presentFragment(new YearReviewActivity());
        }
    }

    public YearReviewActivity() {
        this(new Bundle());
    }

    public YearReviewActivity(Bundle args) {
        super(args);
        pairDialog = args != null ? args.getLong("pair", 0) : 0;
    }

    /** "Мы с тобой" for the private chat with this user. */
    public static void openPair(BaseFragment from, long userId) {
        if (from == null || userId <= 0) {
            return;
        }
        Bundle args = new Bundle();
        args.putLong("pair", userId);
        from.presentFragment(new YearReviewActivity(args));
    }

    @Override
    public void onFragmentDestroy() {
        if (loader != null) {
            loader.cancel();
        }
        if (pairLoader != null) {
            pairLoader.cancel();
        }
        for (ImageReceiver r : avatarReceivers.values()) {
            r.onDetachedFromWindow();
        }
        avatarReceivers.clear();
        super.onFragmentDestroy();
    }

    @Override
    public boolean isLightStatusBar() {
        return false;
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);
        hasOwnBackground = true;

        root = new FrameLayout(context);
        root.setBackgroundColor(0xFF0E1030);

        storyView = new StoryView(context);
        storyView.setVisibility(View.GONE);
        root.addView(storyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        loadingView = new LoadingView(context);
        root.addView(loadingView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        buttons.addView(button(context, R.drawable.msg_download, R.string.VgYearSave, v -> savePicture()), LayoutHelper.createLinear(0, 46, 1f, 0, 0, 6, 0));
        buttons.addView(button(context, R.drawable.msg_forward, R.string.VgYearSend, v -> sendPicture()), LayoutHelper.createLinear(0, 46, 1f, 6, 0, 6, 0));
        buttons.addView(button(context, R.drawable.msg_share, R.string.VgYearShare, v -> sharePicture()), LayoutHelper.createLinear(0, 46, 1f, 6, 0, 0, 0));
        buttons.setVisibility(View.GONE);
        root.addView(buttons, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 46, Gravity.BOTTOM, 14, 0, 14, 16));

        ImageView close = new ImageView(context);
        close.setImageResource(R.drawable.ic_close_white);
        close.setScaleType(ImageView.ScaleType.CENTER);
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.OVAL);
        closeBg.setColor(0x33000000);
        close.setBackground(closeBg);
        close.setOnClickListener(v -> finishFragment());
        close.setContentDescription(LocaleController.getString(R.string.Close));
        root.addView(close, LayoutHelper.createFrame(40, 40, Gravity.TOP | Gravity.RIGHT, 0, AndroidUtilities.statusBarHeight / AndroidUtilities.density + 18, 12, 0));

        fragmentView = root;
        startLoading();
        return root;
    }

    private View button(Context context, int icon, int textRes, View.OnClickListener click) {
        LinearLayout b = new LinearLayout(context);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(23));
        bg.setColor(0xF0101C36);
        bg.setStroke(dp(1), 0x99F2C14E);
        b.setBackground(bg);
        ImageView iv = new ImageView(context);
        iv.setImageResource(icon);
        iv.setColorFilter(YearCards.GOLD);
        b.addView(iv, LayoutHelper.createLinear(22, 22, Gravity.CENTER_VERTICAL, 0, 0, 6, 0));
        TextView tv = new TextView(context);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(0xFFFFFFFF);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setText(LocaleController.getString(textRes));
        b.addView(tv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        b.setOnClickListener(click);
        return b;
    }

    // ------------------------------------------------------------------ loading

    private void startLoading() {
        if (pairDialog != 0) {
            pairLoader = new PairLoader(currentAccount, pairDialog, new PairLoader.Listener() {
                @Override
                public void onProgress(float progress) {
                    if (loadingView != null) {
                        loadingView.setProgress(progress);
                    }
                }

                @Override
                public void onDone(PairData result) {
                    showPairCards(result);
                }
            });
            pairLoader.start();
            return;
        }
        loader = new YearReviewLoader(currentAccount, new YearReviewLoader.Listener() {
            @Override
            public void onProgress(float progress) {
                if (loadingView != null) {
                    loadingView.setProgress(progress);
                }
            }

            @Override
            public void onDone(YearReviewData result) {
                showCards(result);
            }
        });
        loader.start();
    }

    private YearCards.Avatars avatarSource() {
        return dialogId -> {
            ImageReceiver r = avatarReceivers.get(dialogId);
            return r != null ? r.getBitmap() : null;
        };
    }

    private void showPairCards(PairData result) {
        if (fragmentView == null || getParentActivity() == null) {
            return;
        }
        pairData = result;
        ArrayList<TLRPC.User> users = new ArrayList<>();
        users.add(result.me);
        users.add(result.peer);
        loadAvatars(users);
        reveal(PairCards.build(result, getConnectionsManager().getCurrentTime(), avatarSource()));
    }

    private void showCards(YearReviewData result) {
        if (fragmentView == null || getParentActivity() == null) {
            return;
        }
        data = result;
        ArrayList<TLRPC.User> users = new ArrayList<>();
        for (YearReviewData.Person p : data.top) {
            users.add(p.user);
        }
        if (data.streakUser != null) {
            users.add(data.streakUser);
        }
        loadAvatars(users);
        reveal(YearCards.build(result, avatarSource()));
    }

    private void reveal(ArrayList<YearCards.Card> cards) {
        storyView.setCards(cards);
        storyView.setVisibility(View.VISIBLE);
        storyView.setAlpha(0f);
        storyView.animate().alpha(1f).setDuration(350).start();
        loadingView.animate().alpha(0f).setDuration(350).withEndAction(() -> loadingView.setVisibility(View.GONE)).start();
        buttons.setVisibility(View.VISIBLE);
        buttons.setAlpha(0f);
        buttons.animate().alpha(1f).setStartDelay(250).setDuration(300).start();
    }

    private void loadAvatars(ArrayList<TLRPC.User> users) {
        for (TLRPC.User user : users) {
            if (user == null || avatarReceivers.containsKey(user.id)) {
                continue;
            }
            ImageReceiver r = new ImageReceiver(storyView);
            AvatarDrawable placeholder = new AvatarDrawable();
            placeholder.setInfo(currentAccount, user);
            r.setImage(ImageLocation.getForUserOrChat(user, ImageLocation.TYPE_BIG), "320_320",
                    ImageLocation.getForUserOrChat(user, ImageLocation.TYPE_SMALL), "50_50", placeholder, user, 0);
            r.onAttachedToWindow();
            avatarReceivers.put(user.id, r);
        }
    }

    // ------------------------------------------------------------------ the picture

    /**
     * Draws the current card as a 1080×1920 picture (on the UI thread, it is quick) and writes the PNG in the
     * background; {@code action} gets the file (in the cache folder, shared through the app's FileProvider) on the UI
     * thread.
     */
    private void withPicture(Utilities.Callback<File> action) {
        YearCards.Card card = storyView != null ? storyView.current() : null;
        if (busy || card == null) {
            return;
        }
        busy = true;
        storyView.setPaused(true);
        final Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(PICTURE_W, PICTURE_H, Bitmap.Config.ARGB_8888);
            card.draw(new Canvas(bitmap), PICTURE_W, PICTURE_H, 1f, 3f);
        } catch (Throwable t) {
            FileLog.e(t);
            pictureFailed();
            return;
        }
        final String prefix = pairDialog != 0 ? "VibeGram_pair" : "VibeGram_" + (data != null ? data.year : 0);
        final int number = storyView.index() + 1;
        Utilities.globalQueue.postRunnable(() -> {
            File result = null;
            try {
                File dir = new File(pictureRoot(), "vibe_year");
                if (dir.exists() || dir.mkdirs()) {
                    File file = new File(dir, prefix + "_" + number + ".png");
                    try (FileOutputStream out = new FileOutputStream(file)) {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                    }
                    result = file;
                }
            } catch (Throwable t) {
                FileLog.e(t);
            } finally {
                bitmap.recycle();
            }
            final File done = result;
            AndroidUtilities.runOnUIThread(() -> {
                busy = false;
                if (fragmentView == null || getParentActivity() == null) {
                    return;
                }
                if (done == null) {
                    pictureFailed();
                } else {
                    action.run(done);
                }
            });
        });
    }

    private void pictureFailed() {
        busy = false;
        BulletinFactory.of(this).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.VgYearPictureError)).show();
        if (storyView != null) {
            storyView.setPaused(false);
        }
    }

    /**
     * Telegram refuses to save or send files that live in the app's private /data/data folder
     * ({@link AndroidUtilities#isInternalUri}), so the picture goes into the app's folder on shared storage.
     */
    private static File pictureRoot() {
        File dir = null;
        try {
            dir = ApplicationLoader.applicationContext.getExternalCacheDir();
        } catch (Throwable t) {
            FileLog.e(t);
        }
        if (dir == null || !(dir.exists() || dir.mkdirs())) {
            dir = AndroidUtilities.getCacheDir();
        }
        return dir;
    }

    private static final int PERMISSION_SAVE = 4207;

    private void savePicture() {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        if (Build.VERSION.SDK_INT < 29
                && activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            storyView.setPaused(true);
            activity.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, PERMISSION_SAVE);
            return;
        }
        withPicture(file -> {
            storyView.setPaused(true);
            busy = true;
            Utilities.globalQueue.postRunnable(() -> {
                final boolean ok = GallerySaver.savePng(ApplicationLoader.applicationContext, file, "VibeGram");
                AndroidUtilities.runOnUIThread(() -> {
                    busy = false;
                    if (fragmentView == null) {
                        return;
                    }
                    if (ok) {
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.ic_save_to_gallery, LocaleController.getString(R.string.VgYearSaved)).show();
                    } else {
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.VgYearPictureError)).show();
                    }
                    if (storyView != null) {
                        storyView.setPaused(false);
                    }
                });
            });
        });
    }

    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        if (requestCode != PERMISSION_SAVE) {
            return;
        }
        if (grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            savePicture();
        } else {
            if (storyView != null) {
                storyView.setPaused(false);
            }
            BulletinFactory.of(this).createSimpleBulletin(R.raw.permission_request_folder, LocaleController.getString(R.string.VgYearNoPermission)).show();
        }
    }

    private void sendPicture() {
        withPicture(file -> {
            Bundle args = new Bundle();
            args.putBoolean("onlySelect", true);
            args.putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_FORWARD);
            DialogsActivity picker = new DialogsActivity(args);
            picker.setDelegate((fragment, dids, message, param, notify, scheduleDate, scheduleRepeatPeriod, topicsFragment) -> {
                AccountInstance accountInstance = AccountInstance.getInstance(currentAccount);
                for (MessagesStorage.TopicKey key : dids) {
                    SendMessagesHelper.prepareSendingPhoto(accountInstance, file.getAbsolutePath(), null, key.dialogId, null, null, null,
                            message, null, null, null, 0, null, notify, scheduleDate, 0, null);
                }
                fragment.finishFragment();
                if (topicsFragment != null) {
                    topicsFragment.removeSelfFromStack();
                }
                AndroidUtilities.runOnUIThread(() -> BulletinFactory.of(this).createSimpleBulletin(R.raw.forward,
                        LocaleController.getString(R.string.VgYearSent)).show(), 400);
                return true;
            });
            presentFragment(picker);
        });
    }

    private void sharePicture() {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        withPicture(file -> {
            try {
                Uri uri = FileProvider.getUriForFile(ApplicationLoader.applicationContext, ApplicationLoader.getApplicationId() + ".provider", file);
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("image/png");
                intent.putExtra(Intent.EXTRA_STREAM, uri);
                intent.putExtra(Intent.EXTRA_TEXT, pairDialog != 0 ? LocaleController.getString(R.string.VgPairShareText)
                        : LocaleController.formatString(R.string.VgYearShareText, data != null ? data.year : 0));
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivity(Intent.createChooser(intent, LocaleController.getString(R.string.VgYearShare)));
            } catch (Throwable t) {
                FileLog.e(t);
                BulletinFactory.of(this).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.VgYearPictureError)).show();
            }
            storyView.setPaused(false);
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (storyView != null) {
            storyView.setPaused(false);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        if (storyView != null) {
            storyView.setPaused(true);
        }
    }

    // ------------------------------------------------------------------ views

    /** Night sky with the icon's colours, a ring of progress and changing captions while the year is counted. */
    private class LoadingView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final YearCards.Card backdrop;
        private final long started = SystemClock.elapsedRealtime();
        private float progress, shown;
        private final int[] captions = pairDialog != 0
                ? new int[]{R.string.VgPairLoading1, R.string.VgPairLoading2, R.string.VgPairLoading3}
                : new int[]{R.string.VgYearLoading1, R.string.VgYearLoading2, R.string.VgYearLoading3, R.string.VgYearLoading4};

        LoadingView(Context context) {
            super(context);
            backdrop = YearCards.backdrop(new YearReviewData(YearReviewData.currentReviewYear()));
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        void setProgress(float p) {
            progress = Math.max(progress, p);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float time = (SystemClock.elapsedRealtime() - started) / 1000f;
            backdrop.draw(canvas, w, h, 1f, time);
            shown += (progress - shown) * 0.08f;
            float cx = w / 2, cy = h * 0.42f, r = dp(64);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(8));
            paint.setShader(null);
            paint.setColor(0x26FFFFFF);
            canvas.drawCircle(cx, cy, r, paint);
            rect.set(cx - r, cy - r, cx + r, cy + r);
            paint.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r,
                    new int[]{YearCards.GOLD_LIGHT, YearCards.GOLD, YearCards.GOLD_DARK, YearCards.GOLD_LIGHT}, null, Shader.TileMode.CLAMP));
            float sweep = Math.max(8, 360 * shown);
            canvas.drawArc(rect, -90 + (shown < 0.02f ? time * 240 % 360 : 0), sweep, false, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);

            textPaint.setColor(Color.WHITE);
            textPaint.setTypeface(YearCards.serif());
            textPaint.setTextSize(dp(30));
            canvas.drawText(Math.round(shown * 100) + "%", cx, cy + dp(11), textPaint);

            textPaint.setTypeface(YearCards.serif());
            textPaint.setTextSize(dp(20));
            canvas.drawText(pairDialog != 0 ? LocaleController.getString(R.string.VgPairLoadingTitle)
                    : LocaleController.formatString(R.string.VgYearLoadingTitle, YearReviewData.currentReviewYear()), cx, cy + r + dp(52), textPaint);
            int caption = captions[(int) (time / 2.6f) % captions.length];
            textPaint.setTypeface(null);
            textPaint.setTextSize(dp(15));
            textPaint.setColor(0xB3FFFFFF);
            canvas.drawText(LocaleController.getString(caption), cx, cy + r + dp(80), textPaint);
            if (getVisibility() == VISIBLE) {
                postInvalidateOnAnimation();
            }
        }
    }

    /** The cards, one at a time, like stories. */
    private class StoryView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final long started = SystemClock.elapsedRealtime();
        private ArrayList<YearCards.Card> cards = new ArrayList<>();
        private int index, previous = -1;
        private long shownAt, elapsedBeforePause;
        private boolean paused, touching;
        private float downX, downY;
        private long downAt;

        StoryView(Context context) {
            super(context);
        }

        void setCards(ArrayList<YearCards.Card> list) {
            cards = list;
            index = 0;
            previous = -1;
            elapsedBeforePause = 0;
            shownAt = SystemClock.elapsedRealtime();
            invalidate();
        }

        YearCards.Card current() {
            return index >= 0 && index < cards.size() ? cards.get(index) : null;
        }

        int index() {
            return index;
        }

        void setPaused(boolean pause) {
            if (pause == paused) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (pause) {
                elapsedBeforePause += now - shownAt;
            } else {
                shownAt = now;
            }
            paused = pause;
            invalidate();
        }

        private long elapsed() {
            return paused ? elapsedBeforePause : elapsedBeforePause + SystemClock.elapsedRealtime() - shownAt;
        }

        void go(int to) {
            if (to < 0 || to >= cards.size() || to == index) {
                return;
            }
            previous = index;
            index = to;
            elapsedBeforePause = 0;
            shownAt = SystemClock.elapsedRealtime();
            invalidate();
        }

        private float topInset() {
            return AndroidUtilities.statusBarHeight + dp(28);
        }

        private float bottomInset() {
            return dp(78);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            for (ImageReceiver r : avatarReceivers.values()) {
                r.onAttachedToWindow();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            for (ImageReceiver r : avatarReceivers.values()) {
                r.onDetachedFromWindow();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            YearCards.Card card = current();
            if (card == null) {
                return;
            }
            float w = getWidth(), h = getHeight();
            float time = (SystemClock.elapsedRealtime() - started) / 1000f;
            long el = elapsed();
            float appear = Math.min(1f, el / 900f);
            if (previous >= 0 && previous < cards.size() && el < FADE_MS) {
                cards.get(previous).draw(canvas, w, h, 1f, time, topInset(), bottomInset());
                int alpha = Math.round(255 * Math.min(1f, el / (float) FADE_MS));
                int save = canvas.saveLayerAlpha(0, 0, w, h, alpha);
                card.draw(canvas, w, h, appear, time, topInset(), bottomInset());
                canvas.restoreToCount(save);
            } else {
                card.draw(canvas, w, h, appear, time, topInset(), bottomInset());
            }
            // a soft shade under the status bar and the segments
            paint.setShader(new LinearGradient(0, 0, 0, topInset() + dp(16), 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, topInset() + dp(16), paint);
            paint.setShader(null);
            drawSegments(canvas, w, el);

            if (!paused && el >= CARD_MS && index < cards.size() - 1) {
                go(index + 1);
            }
            if (getVisibility() == VISIBLE) {
                postInvalidateOnAnimation();
            }
        }

        private void drawSegments(Canvas canvas, float w, long el) {
            int n = cards.size();
            float gap = dp(4), side = dp(12), top = AndroidUtilities.statusBarHeight + dp(8);
            float segW = (w - 2 * side - gap * (n - 1)) / n;
            for (int i = 0; i < n; i++) {
                float l = side + i * (segW + gap);
                rect.set(l, top, l + segW, top + dp(3));
                paint.setColor(0x59FFFFFF);
                canvas.drawRoundRect(rect, dp(1.5f), dp(1.5f), paint);
                float fill = i < index ? 1f : i > index ? 0f : (index == n - 1 ? 1f : Math.min(1f, el / (float) CARD_MS));
                if (fill > 0) {
                    rect.set(l, top, l + segW * fill, top + dp(3));
                    paint.setColor(Color.WHITE);
                    canvas.drawRoundRect(rect, dp(1.5f), dp(1.5f), paint);
                }
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    touching = true;
                    downX = e.getX();
                    downY = e.getY();
                    downAt = SystemClock.elapsedRealtime();
                    setPaused(true);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (touching) {
                        touching = false;
                        boolean tap = SystemClock.elapsedRealtime() - downAt < 300
                                && Math.abs(e.getX() - downX) < dp(20) && Math.abs(e.getY() - downY) < dp(20);
                        float dx = e.getX() - downX;
                        setPaused(false);
                        if (Math.abs(dx) > dp(60) && Math.abs(dx) > Math.abs(e.getY() - downY)) {
                            go(dx < 0 ? index + 1 : index - 1); // swipe
                        } else if (tap) {
                            go(e.getX() < getWidth() / 3f ? index - 1 : index + 1);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    touching = false;
                    setPaused(false);
                    return true;
            }
            return true;
        }
    }
}
