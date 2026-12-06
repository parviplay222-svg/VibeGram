/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.deleted;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;

import com.vibegram.messenger.VibeConfig;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/**
 * "Keep deleted messages": when someone deletes a message (text, photo, video, round video, voice message, file…),
 * it stays in this chat on this device and gets a trash-can mark next to its time. Only the delete updates from
 * the server are held back; deleting a message yourself in VibeGram still deletes it.
 *
 * Media is kept when it was already loaded or cached: once a message is deleted, Telegram's servers no longer hand
 * out its file.
 *
 * Marks live in a small SQLite file per account (vibe_deleted_N.db) and in memory as dialogKey → message ids:
 * private chats and basic groups share one message id space (dialogKey 0), channels and supergroups have their
 * own (dialogKey = -channelId). Nothing touches the disk on the UI thread: the file is read once in the
 * background, writes go through one queue.
 */
public final class DeletedMessages {

    private static final DispatchQueue queue = new DispatchQueue("vibeDeleted");
    private static final Object lock = new Object();
    @SuppressWarnings("unchecked")
    private static final HashMap<Long, HashSet<Integer>>[] marks = new HashMap[UserConfig.MAX_ACCOUNT_COUNT];
    private static final boolean[] loading = new boolean[UserConfig.MAX_ACCOUNT_COUNT];
    private static final Helper[] helpers = new Helper[UserConfig.MAX_ACCOUNT_COUNT];
    private static CharSequence icon;

    private DeletedMessages() {
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context, int account) {
            super(context, "vibe_deleted_" + account + ".db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE deleted(dialog INTEGER, mid INTEGER, PRIMARY KEY(dialog, mid))");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }

    private static SQLiteDatabase db(int account) {
        synchronized (helpers) {
            if (helpers[account] == null) {
                helpers[account] = new Helper(ApplicationLoader.applicationContext, account);
            }
            return helpers[account].getWritableDatabase();
        }
    }

    /** Closes the files so a backup can be restored over them; they reopen on the next use. */
    public static void closeAll() {
        synchronized (helpers) {
            for (int a = 0; a < helpers.length; a++) {
                if (helpers[a] != null) {
                    try {
                        helpers[a].close();
                    } catch (Throwable t) {
                        FileLog.e(t);
                    }
                    helpers[a] = null;
                }
            }
        }
        synchronized (lock) {
            for (int a = 0; a < marks.length; a++) {
                if (!loading[a]) {
                    marks[a] = null;
                }
            }
        }
    }

    public static DispatchQueue getQueue() {
        return queue;
    }

    public static boolean isEnabled() {
        try {
            return VibeConfig.getSaveDeletedMessages();
        } catch (Throwable t) {
            return false;
        }
    }

    /** The marks of an account, or null while they are being read (then a refresh is posted when ready). */
    private static HashMap<Long, HashSet<Integer>> marks(int account) {
        if (account < 0 || account >= marks.length) {
            return null;
        }
        synchronized (lock) {
            if (marks[account] != null) {
                return marks[account];
            }
            if (loading[account]) {
                return null;
            }
            loading[account] = true;
        }
        queue.postRunnable(() -> load(account));
        return null;
    }

    private static void load(int account) {
        HashMap<Long, HashSet<Integer>> map = new HashMap<>();
        try {
            SQLiteDatabase db = db(account);
            migrateFromPrefs(account, db);
            try (Cursor c = db.rawQuery("SELECT dialog, mid FROM deleted", null)) {
                while (c.moveToNext()) {
                    put(map, c.getLong(0), c.getInt(1));
                }
            }
        } catch (Throwable t) {
            FileLog.e(t);
        }
        synchronized (lock) {
            marks[account] = map;
            loading[account] = false;
        }
        if (!map.isEmpty()) {
            AndroidUtilities.runOnUIThread(() -> NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.vibeMessagesMarkedDeleted));
        }
    }

    /** Earlier builds kept the marks in SharedPreferences as "dialogKey:id" strings. */
    private static void migrateFromPrefs(int account, SQLiteDatabase db) {
        SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences("vibe_deleted_" + account, Context.MODE_PRIVATE);
        Set<String> saved = prefs.getStringSet("ids", null);
        if (saved == null || saved.isEmpty()) {
            return;
        }
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            for (String key : saved) {
                int i = key.indexOf(':');
                if (i <= 0) {
                    continue;
                }
                try {
                    values.clear();
                    values.put("dialog", Long.parseLong(key.substring(0, i)));
                    values.put("mid", Integer.parseInt(key.substring(i + 1)));
                    db.insertWithOnConflict("deleted", null, values, SQLiteDatabase.CONFLICT_IGNORE);
                } catch (NumberFormatException ignore) {
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        prefs.edit().clear().apply();
    }

    private static void put(HashMap<Long, HashSet<Integer>> map, long dialogKey, int id) {
        HashSet<Integer> set = map.get(dialogKey);
        if (set == null) {
            set = new HashSet<>();
            map.put(dialogKey, set);
        }
        set.add(id);
    }

    /**
     * Called for the ids the server says were deleted. Returns the ids that should really be deleted here:
     * all of them when the feature is off, none when it is on (they are only marked).
     */
    public static ArrayList<Integer> filterDeleted(int account, long dialogKey, ArrayList<Integer> ids) {
        if (ids == null || ids.isEmpty() || !isEnabled() || account < 0 || account >= marks.length) {
            return ids;
        }
        try {
            final ArrayList<Integer> copy = new ArrayList<>(ids);
            synchronized (lock) {
                HashMap<Long, HashSet<Integer>> map = marks[account];
                if (map != null) {
                    for (Integer id : copy) {
                        if (id != null) {
                            put(map, dialogKey, id);
                        }
                    }
                }
            }
            queue.postRunnable(() -> {
                try {
                    SQLiteDatabase db = db(account);
                    db.beginTransaction();
                    try {
                        ContentValues values = new ContentValues();
                        for (Integer id : copy) {
                            if (id == null) {
                                continue;
                            }
                            values.clear();
                            values.put("dialog", dialogKey);
                            values.put("mid", id);
                            db.insertWithOnConflict("deleted", null, values, SQLiteDatabase.CONFLICT_IGNORE);
                        }
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                } catch (Throwable t) {
                    FileLog.e(t);
                }
                // the queue is serial: a read that was pending has finished by now, so add the ids to it too
                synchronized (lock) {
                    HashMap<Long, HashSet<Integer>> map = marks[account];
                    if (map != null) {
                        for (Integer id : copy) {
                            if (id != null) {
                                put(map, dialogKey, id);
                            }
                        }
                    }
                }
                AndroidUtilities.runOnUIThread(() -> NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.vibeMessagesMarkedDeleted));
            });
            return new ArrayList<>();
        } catch (Throwable t) {
            FileLog.e(t);
            return ids;
        }
    }

    public static boolean isDeleted(MessageObject message) {
        if (message == null || message.messageOwner == null || message.getId() <= 0 || !isEnabled()) {
            return false;
        }
        long channelId = message.messageOwner.peer_id != null ? message.messageOwner.peer_id.channel_id : 0;
        long dialogKey = channelId != 0 ? -channelId : 0;
        synchronized (lock) {
            HashMap<Long, HashSet<Integer>> map = marks(message.currentAccount);
            if (map == null) {
                return false;
            }
            HashSet<Integer> set = map.get(dialogKey);
            return set != null && set.contains(message.getId());
        }
    }

    /** The mark shown before the time of a deleted message: a small red pill with a trash can and «удалено». */
    public static CharSequence icon() {
        if (icon == null || iconLocale != org.telegram.messenger.LocaleController.getInstance().getCurrentLocale()) {
            SpannableStringBuilder sb = new SpannableStringBuilder("\u200d");
            sb.setSpan(new DeletedPillSpan(), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            icon = sb;
            iconLocale = org.telegram.messenger.LocaleController.getInstance().getCurrentLocale();
        }
        return icon;
    }

    private static java.util.Locale iconLocale;

    /**
     * Over the bubble of a deleted message, under its content: a faint red tint and a dashed red outline, so the
     * message stays fully readable but plainly marked as deleted.
     */
    public static void drawBubbleMark(android.graphics.Canvas canvas, android.graphics.Rect bounds, float alpha) {
        if (bounds == null || bounds.isEmpty() || alpha <= 0f) {
            return;
        }
        if (markFill == null) {
            markFill = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            markStroke = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            markStroke.setStyle(android.graphics.Paint.Style.STROKE);
            markStroke.setStrokeWidth(AndroidUtilities.dp(1.5f));
            markStroke.setPathEffect(new android.graphics.DashPathEffect(new float[]{AndroidUtilities.dp(6), AndroidUtilities.dp(4)}, 0));
            markRect = new android.graphics.RectF();
        }
        markFill.setColor(MARK_RED);
        markFill.setAlpha((int) (22 * alpha));
        markStroke.setColor(MARK_RED);
        markStroke.setAlpha((int) (200 * alpha));
        float inset = AndroidUtilities.dp(0.75f);
        markRect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset);
        float r = AndroidUtilities.dp(Math.max(6, org.telegram.messenger.SharedConfig.bubbleRadius));
        canvas.drawRoundRect(markRect, r, r, markFill);
        canvas.drawRoundRect(markRect, r, r, markStroke);
    }

    private static final int MARK_RED = 0xFFE5484D;
    private static android.graphics.Paint markFill, markStroke;
    private static android.graphics.RectF markRect;

    /** «🗑 удалено» in white on a red pill, sized to sit on the time line of any bubble, in any theme. */
    private static final class DeletedPillSpan extends android.text.style.ReplacementSpan {
        private final android.text.TextPaint textPaint = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint bg = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF rect = new android.graphics.RectF();
        private final String label = org.telegram.messenger.LocaleController.getString(R.string.VgDeletedMark);
        private android.graphics.drawable.Drawable trash;

        DeletedPillSpan() {
            textPaint.setTextSize(AndroidUtilities.dp(10.5f));
            textPaint.setTypeface(AndroidUtilities.bold());
            textPaint.setColor(0xFFFFFFFF);
            bg.setColor(MARK_RED);
        }

        private int iconSize() {
            return AndroidUtilities.dp(11);
        }

        @Override
        public int getSize(android.graphics.Paint paint, CharSequence text, int start, int end, android.graphics.Paint.FontMetricsInt fm) {
            return (int) Math.ceil(AndroidUtilities.dp(6) + iconSize() + AndroidUtilities.dp(3) + textPaint.measureText(label) + AndroidUtilities.dp(7));
        }

        @Override
        public void draw(android.graphics.Canvas canvas, CharSequence text, int start, int end, float x, int top, int y, int bottom, android.graphics.Paint paint) {
            float h = AndroidUtilities.dp(15);
            // centred on the time text: its x-height middle is about 0.35 of the text size above the baseline
            float cy = y - paint.getTextSize() * 0.35f;
            float w = getSize(paint, text, start, end, null);
            int alpha = paint.getAlpha();
            rect.set(x, cy - h / 2f, x + w - AndroidUtilities.dp(1), cy + h / 2f);
            bg.setAlpha(alpha);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, bg);
            if (trash == null) {
                trash = androidx.core.content.ContextCompat.getDrawable(ApplicationLoader.applicationContext, R.drawable.msg_delete);
                if (trash != null) {
                    trash = trash.mutate();
                    trash.setColorFilter(new android.graphics.PorterDuffColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN));
                }
            }
            int s = iconSize();
            float ix = x + AndroidUtilities.dp(6);
            if (trash != null) {
                trash.setAlpha(alpha);
                trash.setBounds((int) ix, (int) (cy - s / 2f), (int) ix + s, (int) (cy + s / 2f));
                trash.draw(canvas);
            }
            textPaint.setAlpha(alpha);
            android.graphics.Paint.FontMetrics fmx = textPaint.getFontMetrics();
            float baseline = cy - (fmx.ascent + fmx.descent) / 2f;
            canvas.drawText(label, ix + s + AndroidUtilities.dp(3), baseline, textPaint);
        }
    }
}
