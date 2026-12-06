/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.stats;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.TimeZone;

/**
 * How many messages a chat has for a day or a period: the total, yours and the other side's, and a bar for each
 * of the last 14 days. Telegram itself counts them (a search limited to the dates returns the number), so any date
 * works, even one never scrolled to on this phone. Days are Moscow days, like the streaks.
 */
@SuppressLint("ViewConstructor")
public class MessageStatsSheet extends BottomSheet {

    private static final TimeZone MSK = TimeZone.getTimeZone("Europe/Moscow");
    private static final int CHART_DAYS = 14;
    private static final int GAP_MS = 150; // between requests, so Telegram does not slow us down

    private final int account;
    private final long dialogId;
    private final boolean isUser, isSelf;
    private final String peerName;
    private final Theme.ResourcesProvider rp;

    private final ArrayList<TextView> chips = new ArrayList<>();
    private final TextView periodText, totalText, totalCaption, meLabel, peerLabel, meValue, peerValue, chartTitle, chartHint;
    private final ShareBar meBar, peerBar;
    private final ChartView chart;
    private final LinearLayout splitBox;

    private int generation; // a newer selection cancels the answers of an older one
    private int chartGeneration;
    private boolean destroyed;

    public static void show(BaseFragment fragment, long dialogId) {
        if (fragment == null || fragment.getParentActivity() == null || dialogId == 0) {
            return;
        }
        fragment.showDialog(new MessageStatsSheet(fragment, dialogId));
    }

    private MessageStatsSheet(BaseFragment fragment, long dialogId) {
        super(fragment.getParentActivity(), false, fragment.getResourceProvider());
        Context context = fragment.getParentActivity();
        this.account = fragment.getCurrentAccount();
        this.dialogId = dialogId;
        this.rp = fragment.getResourceProvider();
        this.isUser = DialogObject.isUserDialog(dialogId);
        this.isSelf = dialogId == UserConfig.getInstance(account).getClientUserId();
        String name;
        if (isUser) {
            TLRPC.User user = MessagesController.getInstance(account).getUser(dialogId);
            name = user != null ? UserObject.getFirstName(user) : "";
        } else {
            name = LocaleController.getString(R.string.VgStatsOthers);
        }
        this.peerName = TextUtils.isEmpty(name) ? LocaleController.getString(R.string.VgStreakPeerFallback) : name;
        boolean broadcast = false;
        if (!isUser) {
            TLRPC.Chat chat = MessagesController.getInstance(account).getChat(-dialogId);
            broadcast = ChatObject.isChannelAndNotMegaGroup(chat);
        }

        int textColor = color(Theme.key_dialogTextBlack), grayColor = color(Theme.key_dialogTextGray2), accent = color(Theme.key_featuredStickers_addButton);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, dp(18), 0, dp(14));

        TextView title = text(context, 20, textColor, true);
        title.setText(LocaleController.getString(R.string.VgStats));
        root.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 22, 0, 22, 0));

        // periods
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(18), 0, dp(18), 0);
        LinearLayout chipRow = new LinearLayout(context);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] labels = {R.string.VgStatsToday, R.string.VgStatsYesterday, R.string.VgStats7Days, R.string.VgStats30Days, R.string.VgStatsPickDate};
        for (int i = 0; i < labels.length; i++) {
            TextView chip = text(context, 14, textColor, true);
            chip.setText(LocaleController.getString(labels[i]));
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), 0, dp(14), 0);
            final int index = i;
            chip.setOnClickListener(v -> onChip(index));
            chips.add(chip);
            chipRow.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34, 0, 0, 8, 0));
        }
        scroll.addView(chipRow);
        root.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 14, 0, 0));

        // the number
        periodText = text(context, 14, grayColor, false);
        root.addView(periodText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 22, 18, 22, 0));
        LinearLayout totalRow = new LinearLayout(context);
        totalRow.setOrientation(LinearLayout.HORIZONTAL);
        totalRow.setGravity(Gravity.BOTTOM);
        totalText = text(context, 44, textColor, true);
        totalText.setIncludeFontPadding(false);
        totalRow.addView(totalText, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        totalCaption = text(context, 16, grayColor, false);
        totalRow.addView(totalCaption, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 8, 0, 0, 6));
        root.addView(totalRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 22, 2, 22, 0));

        // you / them
        splitBox = new LinearLayout(context);
        splitBox.setOrientation(LinearLayout.VERTICAL);
        meLabel = text(context, 15, textColor, false);
        meLabel.setText(LocaleController.getString(R.string.VgStatsYou));
        meValue = text(context, 15, textColor, true);
        meBar = new ShareBar(context, accent);
        peerLabel = text(context, 15, textColor, false);
        peerLabel.setText(peerName);
        peerValue = text(context, 15, textColor, true);
        peerBar = new ShareBar(context, ColorUtils.blendARGB(accent, 0xFFFF5FA2, 0.6f));
        splitBox.addView(splitRow(context, meLabel, meValue), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        splitBox.addView(meBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 8, 0, 6, 0, 0));
        splitBox.addView(splitRow(context, peerLabel, peerValue), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 12, 0, 0));
        splitBox.addView(peerBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 8, 0, 6, 0, 0));
        splitBox.setVisibility(isSelf || broadcast ? View.GONE : View.VISIBLE);
        root.addView(splitBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 22, 18, 22, 0));

        // last 14 days
        chartTitle = text(context, 15, textColor, true);
        chartTitle.setText(LocaleController.getString(R.string.VgStatsLast14));
        root.addView(chartTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 22, 24, 22, 0));
        chart = new ChartView(context, accent, grayColor);
        root.addView(chart, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 130, 18, 10, 18, 0));
        chartHint = text(context, 13, grayColor, false);
        chartHint.setText(LocaleController.getString(R.string.VgStatsChartHint));
        root.addView(chartHint, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 22, 6, 22, 0));

        setCustomView(root);
        onChip(0);
        loadChart();
    }

    @Override
    public void dismiss() {
        destroyed = true;
        super.dismiss();
    }

    private int color(int key) {
        return Theme.getColor(key, rp);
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

    private static View splitRow(Context context, TextView label, TextView value) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        row.addView(value, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 12, 0, 0, 0));
        return row;
    }

    // ------------------------------------------------------------------ days

    /** Start of the Moscow day {@code daysAgo} days before today, in unix seconds. */
    private static int dayStart(int daysAgo) {
        Calendar c = Calendar.getInstance(MSK);
        c.setTimeInMillis(System.currentTimeMillis());
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_MONTH, -daysAgo);
        return (int) (c.getTimeInMillis() / 1000);
    }

    private static int nextDay(int start) {
        Calendar c = Calendar.getInstance(MSK);
        c.setTimeInMillis(start * 1000L);
        c.add(Calendar.DAY_OF_MONTH, 1);
        return (int) (c.getTimeInMillis() / 1000);
    }

    private static String dateText(int start) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMMM yyyy", LocaleController.getInstance().getCurrentLocale());
        f.setTimeZone(MSK);
        return f.format(new java.util.Date(start * 1000L));
    }

    private void onChip(int index) {
        if (index == 4) {
            BottomSheet.Builder builder = AlertsCreator.createCalendarPickerDialog(getContext(), 1375315200000L, date -> {
                // the picker gives local midnight: take its day and make it a Moscow day
                Calendar local = Calendar.getInstance();
                local.setTimeInMillis(date * 1000L);
                Calendar c = Calendar.getInstance(MSK);
                c.clear();
                c.set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH), 0, 0, 0);
                int start = (int) (c.getTimeInMillis() / 1000);
                select(4, start, nextDay(start), dateText(start));
            }, rp);
            if (builder != null) {
                builder.show();
            }
            return;
        }
        int today = dayStart(0), tomorrow = nextDay(today);
        switch (index) {
            case 0:
                select(0, today, tomorrow, LocaleController.getString(R.string.VgStatsToday));
                break;
            case 1:
                select(1, dayStart(1), today, LocaleController.getString(R.string.VgStatsYesterday));
                break;
            case 2:
                select(2, dayStart(6), tomorrow, LocaleController.getString(R.string.VgStats7Days));
                break;
            default:
                select(3, dayStart(29), tomorrow, LocaleController.getString(R.string.VgStats30Days));
                break;
        }
    }

    private void markChip(int index) {
        int textColor = color(Theme.key_dialogTextBlack), accent = color(Theme.key_featuredStickers_addButton);
        for (int i = 0; i < chips.size(); i++) {
            TextView chip = chips.get(i);
            boolean on = i == index;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(17));
            bg.setColor(on ? accent : ColorUtils.setAlphaComponent(textColor, 18));
            chip.setBackground(bg);
            chip.setTextColor(on ? 0xFFFFFFFF : textColor);
        }
    }

    private void select(int chip, int from, int to, String label) {
        markChip(chip);
        chart.select(-1);
        periodText.setText(label);
        showLoading();
        final int gen = ++generation;
        rangeTotal(from, to, total -> {
            if (gen != generation || destroyed) {
                return;
            }
            if (total < 0) {
                showError();
                return;
            }
            showTotal(total, false);
            if (splitBox.getVisibility() != View.VISIBLE) {
                return;
            }
            countMine(gen, from, to, total);
        });
    }

    private void showLoading() {
        totalText.setText("…");
        totalCaption.setText(LocaleController.getString(R.string.VgStatsCounting));
        meValue.setText("…");
        peerValue.setText("…");
        meBar.set(0);
        peerBar.set(0);
    }

    private void showTotal(int total, boolean approx) {
        totalText.setText((approx ? "≈" : "") + total);
        totalCaption.setText(LocaleController.formatPluralString("VgStatsMessages", total).replaceFirst("^\\d+\\s*", ""));
    }

    private void showError() {
        totalText.setText("—");
        totalCaption.setText(LocaleController.getString(R.string.VgStatsError));
        meValue.setText("—");
        peerValue.setText("—");
    }

    // ------------------------------------------------------------------ counting

    private interface Count {
        void done(int n); // -1 when it could not be found out
    }

    private static final int PAGE = 100, MAX_PAGES = 40;

    /**
     * How many messages of this chat are newer than {@code date} (sent at it or later). Telegram tells it directly:
     * the history asked from a date says where its first message stands from the newest one (offset_id_offset).
     * A search limited to dates does not work for this: with no text Telegram ignores the dates and counts everything.
     */
    private void newerThan(int date, Count callback) {
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null) {
            callback.done(-1);
            return;
        }
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.offset_date = date;
        req.limit = 1;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (!(response instanceof TLRPC.messages_Messages) || response instanceof TLRPC.TL_messages_messagesNotModified) {
                callback.done(-1);
                return;
            }
            TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
            if (res instanceof TLRPC.TL_messages_messages) {
                callback.done(-1); // a tiny chat: no position given, counted by pages instead
            } else if ((res.flags & 4) != 0) {
                callback.done(Math.max(0, res.offset_id_offset));
            } else if (res.messages.isEmpty()) {
                callback.done(Math.max(0, res.count)); // nothing older: every message is newer
            } else {
                callback.done(-1);
            }
        }));
    }

    /** The messages sent in [from, to): the difference of two positions, two quick requests. */
    private void rangeTotal(int from, int to, Count callback) {
        newerThan(to, newerThanTo -> {
            if (destroyed) {
                return;
            }
            AndroidUtilities.runOnUIThread(() -> newerThan(from, newerThanFrom -> {
                if (newerThanTo < 0 || newerThanFrom < 0) {
                    countPages(from, to, (total, mine, capped) -> callback.done(capped ? -1 : total));
                } else {
                    callback.done(Math.max(0, newerThanFrom - newerThanTo));
                }
            }), GAP_MS);
        });
    }

    private interface Pages {
        void done(int total, int mine, boolean capped); // total -1 on error
    }

    /** Reads the messages of [from, to) page by page (up to MAX_PAGES) and counts them and the ones sent by me. */
    private void countPages(int from, int to, Pages callback) {
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null) {
            callback.done(-1, 0, false);
            return;
        }
        int[] acc = new int[2];
        countPage(peer, from, to, 0, 0, acc, callback);
    }

    private void countPage(TLRPC.InputPeer peer, int from, int to, int offsetId, int page, int[] acc, Pages callback) {
        if (destroyed) {
            return;
        }
        if (page >= MAX_PAGES) {
            callback.done(acc[0], acc[1], true);
            return;
        }
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        if (offsetId != 0) {
            req.offset_id = offsetId;
        } else {
            req.offset_date = to;
        }
        req.limit = PAGE;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (!(response instanceof TLRPC.messages_Messages) || response instanceof TLRPC.TL_messages_messagesNotModified) {
                callback.done(-1, 0, false);
                return;
            }
            ArrayList<TLRPC.Message> list = ((TLRPC.messages_Messages) response).messages;
            int lastId = 0;
            boolean reachedStart = list.isEmpty();
            for (TLRPC.Message m : list) {
                lastId = m.id;
                if (m.date >= to) {
                    continue;
                }
                if (m.date < from) {
                    reachedStart = true;
                    break;
                }
                acc[0]++;
                if (m.out) {
                    acc[1]++;
                }
            }
            if (reachedStart || list.size() < PAGE || lastId == 0) {
                callback.done(acc[0], acc[1], false);
            } else {
                final int next = lastId;
                AndroidUtilities.runOnUIThread(() -> countPage(peer, from, to, next, page + 1, acc, callback), GAP_MS);
            }
        }));
    }

    /** Yours and theirs: counted from the messages themselves; for a very busy period estimated from the newest ones. */
    private void countMine(int gen, int from, int to, int total) {
        if (total == 0) {
            setSplit(0, 0, false);
            return;
        }
        countPages(from, to, (seen, mine, capped) -> {
            if (gen != generation || destroyed) {
                return;
            }
            if (seen <= 0) {
                meValue.setText("—");
                peerValue.setText("—");
                return;
            }
            if (!capped) {
                setSplit(mine, Math.max(0, total - mine), false);
            } else {
                int estimate = Math.round(total * (mine / (float) seen));
                setSplit(estimate, Math.max(0, total - estimate), true);
            }
        });
    }

    private void setSplit(int mine, int other, boolean approx) {
        String p = approx ? "≈" : "";
        meValue.setText(p + mine);
        peerValue.setText(p + other);
        int total = mine + other;
        meBar.set(total == 0 ? 0 : mine / (float) total);
        peerBar.set(total == 0 ? 0 : other / (float) total);
    }

    /** Bars for the last 14 days: the positions of 15 day starts, newest first, give each day's count. */
    private void loadChart() {
        final int gen = ++chartGeneration;
        final int[] starts = new int[CHART_DAYS];
        for (int i = 0; i < CHART_DAYS; i++) {
            starts[i] = dayStart(CHART_DAYS - 1 - i);
        }
        chart.setDays(starts);
        newerThan(nextDay(starts[CHART_DAYS - 1]), newest -> {
            if (destroyed || gen != chartGeneration) {
                return;
            }
            if (newest < 0) {
                chartHint.setText(LocaleController.getString(R.string.VgStatsError));
                return;
            }
            AndroidUtilities.runOnUIThread(() -> loadChartDay(gen, starts, CHART_DAYS - 1, newest), GAP_MS);
        });
    }

    private void loadChartDay(int gen, int[] starts, int i, int newerThanEnd) {
        if (i < 0 || destroyed || gen != chartGeneration) {
            return;
        }
        newerThan(starts[i], newerThanStart -> {
            if (destroyed || gen != chartGeneration) {
                return;
            }
            if (newerThanStart < 0) {
                chartHint.setText(LocaleController.getString(R.string.VgStatsError));
                return; // most likely a flood wait: stop here, what we have is shown
            }
            chart.setValue(i, Math.max(0, newerThanStart - newerThanEnd));
            AndroidUtilities.runOnUIThread(() -> loadChartDay(gen, starts, i - 1, newerThanStart), GAP_MS);
        });
    }

    // ------------------------------------------------------------------ views

    private static class ShareBar extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float value, shown;

        ShareBar(Context context, int color) {
            super(context);
            fill.setColor(color);
            track.setColor(ColorUtils.setAlphaComponent(color, 40));
        }

        void set(float v) {
            value = Math.max(0, Math.min(1, v));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, h / 2, h / 2, track);
            shown += (value - shown) * 0.2f;
            if (Math.abs(value - shown) < 0.002f) {
                shown = value;
            }
            if (shown > 0.001f) {
                rect.set(0, 0, Math.max(h, w * shown), h);
                canvas.drawRoundRect(rect, h / 2, h / 2, fill);
            }
            if (shown != value) {
                postInvalidateOnAnimation();
            }
        }
    }

    /** One bar per day; tap a bar to see that day above. */
    private class ChartView extends View {
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG), number = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int accent, gray;
        private int[] starts = new int[0];
        private int[] values = new int[0];
        private int selected = -1;

        ChartView(Context context, int accent, int gray) {
            super(context);
            this.accent = accent;
            this.gray = gray;
            label.setTextSize(dp(11));
            label.setColor(gray);
            label.setTextAlign(Paint.Align.CENTER);
            number.setTextSize(dp(11));
            number.setTypeface(AndroidUtilities.bold());
            number.setTextAlign(Paint.Align.CENTER);
        }

        void setDays(int[] starts) {
            this.starts = starts;
            this.values = new int[starts.length];
            java.util.Arrays.fill(values, -1);
            invalidate();
        }

        void setValue(int i, int v) {
            values[i] = v;
            invalidate();
        }

        void select(int i) {
            selected = i;
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (starts.length == 0) {
                return false;
            }
            if (event.getAction() == MotionEvent.ACTION_UP) {
                int i = (int) (event.getX() / (getWidth() / (float) starts.length));
                if (i >= 0 && i < starts.length) {
                    int start = starts[i];
                    int days = (dayStart(0) - start) / 86400;
                    select(-1);
                    if (days == 0) {
                        onChip(0);
                    } else if (days == 1) {
                        onChip(1);
                    } else {
                        MessageStatsSheet.this.select(4, start, nextDay(start), dateText(start));
                    }
                    select(i);
                }
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int n = starts.length;
            if (n == 0) {
                return;
            }
            float w = getWidth(), h = getHeight();
            float step = w / n, bw = Math.min(dp(16), step * 0.6f);
            float top = dp(16), bottom = h - dp(20);
            int max = 0, maxIndex = -1;
            for (int i = 0; i < values.length; i++) {
                if (values[i] > max) {
                    max = values[i];
                    maxIndex = i;
                }
            }
            max = Math.max(max, 1);
            Calendar c = Calendar.getInstance(MSK);
            for (int i = 0; i < n; i++) {
                float cx = step * i + step / 2f;
                int v = values[i];
                float bh = v < 0 ? dp(4) : Math.max(dp(4), (bottom - top) * v / (float) max);
                rect.set(cx - bw / 2, bottom - bh, cx + bw / 2, bottom);
                bar.setColor(v < 0 ? ColorUtils.setAlphaComponent(gray, 50)
                        : i == selected ? ColorUtils.blendARGB(accent, 0xFFFF5FA2, 0.6f) : accent);
                canvas.drawRoundRect(rect, bw / 2, bw / 2, bar);
                if (v > 0 && (i == selected || selected < 0 && i == maxIndex)) {
                    number.setColor(i == selected ? ColorUtils.blendARGB(accent, 0xFFFF5FA2, 0.6f) : accent);
                    canvas.drawText(String.valueOf(v), cx, bottom - bh - dp(4), number);
                }
                if (i % 2 == (n - 1) % 2) { // every other day, today always
                    c.setTimeInMillis(starts[i] * 1000L);
                    canvas.drawText(String.valueOf(c.get(Calendar.DAY_OF_MONTH)), cx, h - dp(4), label);
                }
            }
        }
    }
}
