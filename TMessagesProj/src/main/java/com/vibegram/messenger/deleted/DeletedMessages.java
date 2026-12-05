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
import org.telegram.ui.Components.ColoredImageSpan;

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

    /** The trash-can mark shown before the time of a deleted message. */
    public static CharSequence icon() {
        if (icon == null) {
            SpannableStringBuilder sb = new SpannableStringBuilder("‍");
            ColoredImageSpan span = new ColoredImageSpan(R.drawable.msg_delete);
            span.setSize(AndroidUtilities.dp(13));
            span.setTranslateY(AndroidUtilities.dp(1));
            sb.setSpan(span, 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            icon = sb;
        }
        return icon;
    }
}
