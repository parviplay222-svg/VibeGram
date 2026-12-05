/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.history;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.TextUtils;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.List;

/**
 * VibeGram's own message history, kept apart from Telegram's cache (clearing the cache does not touch it):
 * - the text of every message that reached this device (new ones and history you scrolled through),
 * - every earlier version of an edited message (edit history),
 * - search over all of it without internet.
 * Everything is written on a background queue; the UI thread never waits for the database.
 */
public final class MessageHistory {

    private static final DispatchQueue queue = new DispatchQueue("vibeHistory");
    private static final Helper[] helpers = new Helper[UserConfig.MAX_ACCOUNT_COUNT];

    public static final class Entry {
        public long dialogId;
        public int messageId;
        public int date;
        public long fromId;
        public boolean out;
        public String text;
    }

    public static final class Version {
        public int date;
        public String text;
    }

    private MessageHistory() {
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context, int account) {
            super(context, "vibe_history_" + account + ".db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE msgs(dialog INTEGER, mid INTEGER, date INTEGER, from_id INTEGER, out INTEGER, text TEXT, PRIMARY KEY(dialog, mid))");
            db.execSQL("CREATE INDEX msgs_date ON msgs(date)");
            db.execSQL("CREATE TABLE edits(dialog INTEGER, mid INTEGER, date INTEGER, text TEXT)");
            db.execSQL("CREATE INDEX edits_msg ON edits(dialog, mid)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }

    public static DispatchQueue getQueue() {
        return queue;
    }

    /** Closes the files (WAL is folded in) so a backup can copy or replace them; call on {@link #getQueue()}. They reopen on the next use. */
    public static void closeAll() {
        synchronized (helpers) {
            for (int a = 0; a < helpers.length; a++) {
                if (helpers[a] != null) {
                    try {
                        helpers[a].close();
                    } catch (Throwable t) {
                        org.telegram.messenger.FileLog.e(t);
                    }
                    helpers[a] = null;
                }
            }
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

    private static String textOf(TLRPC.Message message) {
        if (message == null) {
            return null;
        }
        String text = message.message;
        return TextUtils.isEmpty(text) ? null : text;
    }

    /** New messages and loaded history: remember their text. */
    public static void record(int account, List<MessageObject> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        final ArrayList<TLRPC.Message> copy = new ArrayList<>(messages.size());
        for (MessageObject m : messages) {
            if (m != null && m.messageOwner != null && m.getId() > 0) {
                copy.add(m.messageOwner);
            }
        }
        recordRaw(account, copy);
    }

    public static void recordRaw(int account, List<TLRPC.Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        final ArrayList<TLRPC.Message> copy = new ArrayList<>(messages);
        queue.postRunnable(() -> {
            try {
                SQLiteDatabase db = db(account);
                db.beginTransaction();
                try {
                    for (TLRPC.Message m : copy) {
                        String text = textOf(m);
                        if (text == null || m.id <= 0) {
                            continue;
                        }
                        ContentValues values = new ContentValues();
                        values.put("dialog", MessageObject.getDialogId(m));
                        values.put("mid", m.id);
                        values.put("date", m.date);
                        values.put("from_id", MessageObject.getFromChatId(m));
                        values.put("out", m.out ? 1 : 0);
                        values.put("text", text);
                        // keep an older stored text: an edit arriving through history load is handled by onEdited
                        db.insertWithOnConflict("msgs", null, values, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
    }

    /** An edited message arrived: keep the text it had before. */
    public static void onEdited(int account, TLRPC.Message message) {
        if (message == null || message.id <= 0) {
            return;
        }
        final long dialogId = MessageObject.getDialogId(message);
        final int mid = message.id;
        final String newText = textOf(message);
        final int editDate = message.edit_date != 0 ? message.edit_date : message.date;
        queue.postRunnable(() -> {
            try {
                SQLiteDatabase db = db(account);
                String old = null;
                int oldDate = 0;
                try (Cursor c = db.rawQuery("SELECT text, date FROM msgs WHERE dialog = ? AND mid = ?",
                        new String[]{String.valueOf(dialogId), String.valueOf(mid)})) {
                    if (c.moveToFirst()) {
                        old = c.getString(0);
                        oldDate = c.getInt(1);
                    }
                }
                if (old != null && !TextUtils.equals(old, newText)) {
                    ContentValues edit = new ContentValues();
                    edit.put("dialog", dialogId);
                    edit.put("mid", mid);
                    edit.put("date", oldDate);
                    edit.put("text", old);
                    db.insert("edits", null, edit);
                }
                if (newText != null) {
                    ContentValues values = new ContentValues();
                    values.put("dialog", dialogId);
                    values.put("mid", mid);
                    values.put("date", editDate);
                    values.put("from_id", MessageObject.getFromChatId(message));
                    values.put("out", message.out ? 1 : 0);
                    values.put("text", newText);
                    db.insertWithOnConflict("msgs", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                }
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
    }

    /** Earlier versions of a message, oldest first. Blocking: call off the UI thread or via loadVersions. */
    public static void loadVersions(int account, long dialogId, int mid, org.telegram.messenger.Utilities.Callback<ArrayList<Version>> callback) {
        queue.postRunnable(() -> {
            ArrayList<Version> result = new ArrayList<>();
            try (Cursor c = db(account).rawQuery("SELECT date, text FROM edits WHERE dialog = ? AND mid = ? ORDER BY rowid",
                    new String[]{String.valueOf(dialogId), String.valueOf(mid)})) {
                while (c.moveToNext()) {
                    Version v = new Version();
                    v.date = c.getInt(0);
                    v.text = c.getString(1);
                    result.add(v);
                }
            } catch (Throwable t) {
                FileLog.e(t);
            }
            org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> callback.run(result));
        });
    }

    /** Text search over everything stored, newest first. */
    public static void search(int account, String query, int limit, org.telegram.messenger.Utilities.Callback<ArrayList<Entry>> callback) {
        final String q = query == null ? "" : query.trim();
        queue.postRunnable(() -> {
            ArrayList<Entry> result = new ArrayList<>();
            if (q.length() >= 2) {
                String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                try (Cursor c = db(account).rawQuery("SELECT dialog, mid, date, from_id, out, text FROM msgs WHERE text LIKE ? ESCAPE '\\' ORDER BY date DESC LIMIT " + limit,
                        new String[]{like})) {
                    while (c.moveToNext()) {
                        Entry e = new Entry();
                        e.dialogId = c.getLong(0);
                        e.messageId = c.getInt(1);
                        e.date = c.getInt(2);
                        e.fromId = c.getLong(3);
                        e.out = c.getInt(4) != 0;
                        e.text = c.getString(5);
                        result.add(e);
                    }
                } catch (Throwable t) {
                    FileLog.e(t);
                }
            }
            org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> callback.run(result));
        });
    }

    public static int countVersionsCached(int account, long dialogId, int mid) {
        // used only for the menu: a cheap synchronous check on a small indexed table
        try (Cursor c = db(account).rawQuery("SELECT COUNT(*) FROM edits WHERE dialog = ? AND mid = ?",
                new String[]{String.valueOf(dialogId), String.valueOf(mid)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Throwable t) {
            FileLog.e(t);
            return 0;
        }
    }
}
