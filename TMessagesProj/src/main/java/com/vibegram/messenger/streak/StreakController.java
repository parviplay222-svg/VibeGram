/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.streak;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.SparseIntArray;

import com.vibegram.messenger.VibeConfig;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * "Огонёк" — a streak with a person in a private chat, counted on this phone only.
 *
 * Rule: a day counts when BOTH of you sent at least one message that day. The streak is the number of such days in a
 * row; a day without a message from one of you burns it for good (there is no way to restore it). Days are calendar
 * days in Moscow time (UTC+3) for everyone, so two phones in different time zones count the same days.
 *
 * Storage: vibe_streaks_N.db per account — one row per (chat, day) with two bits: I wrote / they wrote. Rows are never
 * deleted, so the streak survives deleting the chat or its messages. All disk work runs on one queue; the UI only
 * reads an in-memory copy (loaded once in the background).
 *
 * Sources of "who wrote when": new messages (MessagesController.updateInterfaceWithMessages), your sent messages once the
 * server confirms them (messageReceivedByServer), history you scroll through, and a one-time look back through the
 * history of each chat (backfill) so a streak that started before VibeGram is counted too.
 */
public final class StreakController implements NotificationCenter.NotificationCenterDelegate {

    public static final int MIN_VISIBLE = 3;              // shown next to the name from this many days
    public static final int[] MILESTONES = {3, 10, 30, 100, 200, 365};
    private static final int MSK_OFFSET = 3 * 3600;
    private static final int BIT_ME = 1, BIT_PEER = 2, BOTH = 3;
    private static final int BACKFILL_PAGE = 100, BACKFILL_MAX_PAGES = 800;

    public static final int STATE_NONE = 0;      // no streak and never had one
    public static final int STATE_ACTIVE = 1;    // today both wrote
    public static final int STATE_AT_RISK = 2;   // yesterday counted, today someone still has to write
    public static final int STATE_BURNED = 3;    // it was there, a day was missed

    /** What the UI shows for one chat. */
    public static final class Info {
        public int count;          // days in a row (0 when none / burned)
        public int state;
        public int best;           // the longest streak this chat ever had (on this phone)
        public boolean meToday, peerToday;
        public int secondsLeft;    // until the end of today (Moscow), for STATE_AT_RISK / ACTIVE
    }

    private static final DispatchQueue queue = new DispatchQueue("vibeStreaks");
    private static final StreakController[] instances = new StreakController[UserConfig.MAX_ACCOUNT_COUNT];

    private final int account;
    private final Object lock = new Object();
    private HashMap<Long, SparseIntArray> days;                 // null until loaded
    private final HashMap<Long, int[]> meta = new HashMap<>();  // dialog -> {backfilled, best, shownMilestone}
    private final HashMap<Long, Info> cache = new HashMap<>();
    private int cacheDay = -1;
    private boolean loading, observing;
    private Helper helper;

    private final ArrayList<Long> backfillQueue = new ArrayList<>();
    private final HashSet<Long> backfillQueued = new HashSet<>();
    private boolean backfillRunning, backfillStopped, warmedUp;
    private boolean midnightScheduled;

    private StreakController(int account) {
        this.account = account;
    }

    public static StreakController getInstance(int account) {
        StreakController c = instances[account];
        if (c == null) {
            synchronized (StreakController.class) {
                c = instances[account];
                if (c == null) {
                    instances[account] = c = new StreakController(account);
                }
            }
        }
        return c;
    }

    public static boolean isEnabled() {
        try {
            return VibeConfig.getStreaks();
        } catch (Throwable t) {
            return true;
        }
    }

    public static DispatchQueue getQueue() {
        return queue;
    }

    // ------------------------------------------------------------------ time

    public static int dayOf(int unixTime) {
        return (int) Math.floorDiv((long) unixTime + MSK_OFFSET, 86400L);
    }

    private int now() {
        return ConnectionsManager.getInstance(account).getCurrentTime();
    }

    public int today() {
        return dayOf(now());
    }

    // ------------------------------------------------------------------ which chats

    /** Private chat with a real person (not you, not a bot, not Telegram's service account). */
    public boolean isStreakDialog(long dialogId) {
        if (dialogId <= 0 || dialogId == UserConfig.getInstance(account).getClientUserId() || dialogId == 777000L) {
            return false;
        }
        TLRPC.User user = MessagesController.getInstance(account).getUser(dialogId);
        if (user == null) {
            return true; // not cached yet: count it, the UI checks again with the user at hand
        }
        return !user.bot && !user.self && !UserObject.isDeleted(user) && !MessagesController.isSupportUser(user);
    }

    private static boolean counts(TLRPC.Message m) {
        return m instanceof TLRPC.TL_message && m.date > 0 && m.id > 0;
    }

    // ------------------------------------------------------------------ recording

    /** New or loaded messages (MessageObject). Called on any thread. */
    public void record(List<MessageObject> messages) {
        if (messages == null || messages.isEmpty() || !isEnabled()) {
            return;
        }
        ArrayList<long[]> rows = null;
        for (int i = 0; i < messages.size(); i++) {
            MessageObject o = messages.get(i);
            if (o == null || o.messageOwner == null || o.scheduled || !counts(o.messageOwner)) {
                continue;
            }
            long did = o.getDialogId();
            if (!isStreakDialog(did)) {
                continue;
            }
            if (rows == null) {
                rows = new ArrayList<>();
            }
            rows.add(new long[]{did, dayOf(o.messageOwner.date), o.isOut() ? BIT_ME : BIT_PEER});
        }
        apply(rows);
    }

    /** Raw messages (history loads, backfill). Called on any thread. */
    public void recordRaw(List<TLRPC.Message> messages) {
        if (messages == null || messages.isEmpty() || !isEnabled()) {
            return;
        }
        ArrayList<long[]> rows = null;
        for (int i = 0; i < messages.size(); i++) {
            TLRPC.Message m = messages.get(i);
            if (!counts(m)) {
                continue;
            }
            long did = MessageObject.getDialogId(m);
            if (!isStreakDialog(did)) {
                continue;
            }
            if (rows == null) {
                rows = new ArrayList<>();
            }
            rows.add(new long[]{did, dayOf(m.date), m.out ? BIT_ME : BIT_PEER});
        }
        apply(rows);
    }

    private void apply(ArrayList<long[]> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        ensureObserving();
        queue.postRunnable(() -> {
            loadIfNeeded();
            HashSet<Long> changedDialogs = new HashSet<>();
            synchronized (lock) {
                for (long[] r : rows) {
                    SparseIntArray map = days.get(r[0]);
                    if (map == null) {
                        days.put(r[0], map = new SparseIntArray());
                    }
                    int day = (int) r[1];
                    int old = map.get(day, 0);
                    int now = old | (int) r[2];
                    if (now != old) {
                        map.put(day, now);
                        changedDialogs.add(r[0]);
                    }
                }
            }
            if (changedDialogs.isEmpty()) {
                return;
            }
            try {
                SQLiteDatabase db = db();
                db.beginTransaction();
                try {
                    ContentValues values = new ContentValues();
                    synchronized (lock) {
                        for (long[] r : rows) {
                            SparseIntArray map = days.get(r[0]);
                            values.clear();
                            values.put("dialog", r[0]);
                            values.put("day", (int) r[1]);
                            values.put("mask", map.get((int) r[1], 0));
                            db.insertWithOnConflict("days", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                        }
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } catch (Throwable t) {
                FileLog.e(t);
            }
            onDialogsChanged(changedDialogs);
        });
    }

    /** Recomputes the changed chats and tells the UI when something visible changed. Runs on the queue. */
    private void onDialogsChanged(HashSet<Long> dialogs) {
        boolean visibleChange = false;
        synchronized (lock) {
            for (Long did : dialogs) {
                Info old = cache.remove(did);
                Info now = computeLocked(did, today());
                cache.put(did, now);
                if (old == null || old.count != now.count || old.state != now.state || old.meToday != now.meToday || old.peerToday != now.peerToday) {
                    visibleChange = true;
                }
                storeBestLocked(did, now.best);
            }
        }
        if (visibleChange) {
            notifyChanged();
        }
    }

    private void notifyChanged() {
        AndroidUtilities.runOnUIThread(() -> {
            NotificationCenter nc = NotificationCenter.getInstance(account);
            nc.postNotificationName(NotificationCenter.vibeStreaksChanged);
            nc.postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_NAME);
        });
    }

    // ------------------------------------------------------------------ reading

    /** The streak of a chat for the UI, or null while the data is still being read (a refresh is posted). UI thread. */
    public Info get(long dialogId) {
        if (!isEnabled() || dialogId <= 0) {
            return null;
        }
        int today = today();
        synchronized (lock) {
            if (days == null) {
                requestLoad();
                return null;
            }
            if (cacheDay != today) {
                cache.clear();
                cacheDay = today;
            }
            Info info = cache.get(dialogId);
            if (info == null) {
                info = computeLocked(dialogId, today);
                cache.put(dialogId, info);
            } else {
                info.secondsLeft = secondsLeft();
            }
            scheduleMidnightRefresh();
            return info;
        }
    }

    /** The count to show next to a name, or 0 for none. */
    public int visibleCount(long dialogId) {
        Info info = get(dialogId);
        return info != null && info.count >= MIN_VISIBLE && isStreakDialog(dialogId) ? info.count : 0;
    }

    /**
     * The longest run of days in a row when both wrote, counting only days in [fromDay, toDay] (see {@link #dayOf}),
     * over all chats with people: {dialogId, days}, or null while the data is still being read. UI thread.
     */
    public long[] bestRunBetween(int fromDay, int toDay) {
        if (!isEnabled()) {
            return new long[]{0, 0};
        }
        synchronized (lock) {
            if (days == null) {
                requestLoad();
                return null;
            }
            long bestDialog = 0;
            int best = 0;
            for (java.util.Map.Entry<Long, SparseIntArray> entry : days.entrySet()) {
                long dialogId = entry.getKey();
                SparseIntArray map = entry.getValue();
                if (map == null || !isStreakDialog(dialogId)) {
                    continue;
                }
                int run = 0, lastBoth = Integer.MIN_VALUE;
                for (int i = 0; i < map.size(); i++) { // keys of a SparseIntArray are in ascending order
                    int day = map.keyAt(i);
                    if (day < fromDay || day > toDay) {
                        continue;
                    }
                    if ((map.valueAt(i) & BOTH) != BOTH) {
                        lastBoth = Integer.MIN_VALUE;
                        run = 0;
                        continue;
                    }
                    run = lastBoth != Integer.MIN_VALUE && day == lastBoth + 1 ? run + 1 : 1;
                    lastBoth = day;
                    if (run > best) {
                        best = run;
                        bestDialog = dialogId;
                    }
                }
            }
            return new long[]{bestDialog, best};
        }
    }

    /**
     * Chats whose flame (at least {@link #MIN_VISIBLE} days) goes out at midnight unless someone writes today:
     * {dialogId, days, meWroteToday (0/1), peerWroteToday (0/1)}. Reads the data first when the app was just
     * started for this (the reminder alarm). Calls back on the UI thread.
     */
    public void collectAtRisk(org.telegram.messenger.Utilities.Callback<ArrayList<long[]>> callback) {
        queue.postRunnable(() -> {
            loadIfNeeded();
            ArrayList<long[]> out = new ArrayList<>();
            int today = today();
            synchronized (lock) {
                if (days != null) {
                    for (Long did : days.keySet()) {
                        if (did == null || did <= 0) {
                            continue;
                        }
                        Info info = computeLocked(did, today);
                        if (info.state == STATE_AT_RISK && info.count >= MIN_VISIBLE) {
                            out.add(new long[]{did, info.count, info.meToday ? 1 : 0, info.peerToday ? 1 : 0});
                        }
                    }
                }
            }
            out.sort((a, b) -> Long.compare(b[1], a[1])); // longest flames first
            AndroidUtilities.runOnUIThread(() -> callback.run(out));
        });
    }

    private int secondsLeft() {
        int t = now() + MSK_OFFSET;
        return 86400 - (int) Math.floorMod((long) t, 86400L);
    }

    private Info computeLocked(long dialogId, int today) {
        Info info = new Info();
        SparseIntArray map = days.get(dialogId);
        int[] m = meta.get(dialogId);
        int storedBest = m != null ? m[1] : 0;
        info.secondsLeft = secondsLeft();
        if (map == null || map.size() == 0) {
            info.state = storedBest >= MIN_VISIBLE ? STATE_BURNED : STATE_NONE;
            info.best = storedBest;
            return info;
        }
        int t = map.get(today, 0);
        info.meToday = (t & BIT_ME) != 0;
        info.peerToday = (t & BIT_PEER) != 0;
        int end;
        if (t == BOTH) {
            end = today;
            info.state = STATE_ACTIVE;
        } else if (map.get(today - 1, 0) == BOTH) {
            end = today - 1;
            info.state = STATE_AT_RISK;
        } else {
            end = Integer.MIN_VALUE;
        }
        if (end != Integer.MIN_VALUE) {
            int count = 0;
            for (int d = end; map.get(d, 0) == BOTH; d--) {
                count++;
            }
            info.count = count;
        }
        // the best run ever seen (also older runs, e.g. after a backfill)
        int best = Math.max(storedBest, info.count);
        int run = 0, prev = Integer.MIN_VALUE;
        for (int i = 0; i < map.size(); i++) {
            int d = map.keyAt(i);
            if (map.valueAt(i) != BOTH) {
                run = 0;
                prev = Integer.MIN_VALUE;
                continue;
            }
            run = (prev == d - 1) ? run + 1 : 1;
            prev = d;
            best = Math.max(best, run);
        }
        info.best = best;
        if (info.count == 0) {
            // "burned" only once there was a real flame (3+ days); shorter tries just start over
            info.state = best >= MIN_VISIBLE ? STATE_BURNED : STATE_NONE;
        }
        return info;
    }

    private void storeBestLocked(long dialogId, int best) {
        int[] m = meta.get(dialogId);
        if (m == null) {
            meta.put(dialogId, m = new int[3]);
        }
        if (best > m[1]) {
            m[1] = best;
            final int[] copy = m.clone();
            queue.postRunnable(() -> saveMeta(dialogId, copy));
        }
    }

    /** The highest milestone reached that was not celebrated yet (0 if none); marks it celebrated. UI thread. */
    public int takeNewMilestone(long dialogId) {
        Info info = get(dialogId);
        if (info == null || info.count < MILESTONES[0]) {
            return 0;
        }
        int reached = 0;
        for (int ms : MILESTONES) {
            if (info.count >= ms) {
                reached = ms;
            }
        }
        synchronized (lock) {
            int[] m = meta.get(dialogId);
            if (m == null) {
                meta.put(dialogId, m = new int[3]);
            }
            if (m[2] >= reached) {
                return 0;
            }
            m[2] = reached;
            final int[] copy = m.clone();
            queue.postRunnable(() -> saveMeta(dialogId, copy));
        }
        return reached;
    }

    /** Milestone reached but not celebrated yet, without marking it. */
    public int peekNewMilestone(long dialogId) {
        Info info = get(dialogId);
        if (info == null || info.count < MILESTONES[0]) {
            return 0;
        }
        int reached = 0;
        for (int ms : MILESTONES) {
            if (info.count >= ms) {
                reached = ms;
            }
        }
        synchronized (lock) {
            int[] m = meta.get(dialogId);
            return m != null && m[2] >= reached ? 0 : reached;
        }
    }

    private void scheduleMidnightRefresh() {
        if (midnightScheduled) {
            return;
        }
        midnightScheduled = true;
        AndroidUtilities.runOnUIThread(() -> {
            midnightScheduled = false;
            synchronized (lock) {
                cache.clear();
            }
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.vibeStreaksChanged);
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_NAME);
        }, (secondsLeft() + 2) * 1000L);
    }

    // ------------------------------------------------------------------ storage

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context, int account) {
            super(context, "vibe_streaks_" + account + ".db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE days(dialog INTEGER, day INTEGER, mask INTEGER, PRIMARY KEY(dialog, day))");
            db.execSQL("CREATE TABLE meta(dialog INTEGER PRIMARY KEY, backfilled INTEGER, best INTEGER, shown INTEGER)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }

    private SQLiteDatabase db() {
        synchronized (this) {
            if (helper == null) {
                helper = new Helper(ApplicationLoader.applicationContext, account);
            }
            return helper.getWritableDatabase();
        }
    }

    /** For the encrypted backup: closes the file (call on {@link #getQueue()}); it is read again on the next use. */
    public static void closeAll() {
        for (StreakController c : instances) {
            if (c == null) {
                continue;
            }
            synchronized (c) {
                if (c.helper != null) {
                    try {
                        c.helper.close();
                    } catch (Throwable t) {
                        FileLog.e(t);
                    }
                    c.helper = null;
                }
            }
            synchronized (c.lock) {
                c.days = null;
                c.loading = false;
                c.meta.clear();
                c.cache.clear();
            }
        }
    }

    private void requestLoad() {
        if (loading) {
            return;
        }
        loading = true;
        ensureObserving();
        queue.postRunnable(() -> {
            loadIfNeeded();
            notifyChanged();
        });
    }

    /** Runs on the queue. */
    private void loadIfNeeded() {
        synchronized (lock) {
            if (days != null) {
                return;
            }
        }
        HashMap<Long, SparseIntArray> map = new HashMap<>();
        HashMap<Long, int[]> metaMap = new HashMap<>();
        try {
            SQLiteDatabase db = db();
            try (Cursor c = db.rawQuery("SELECT dialog, day, mask FROM days ORDER BY dialog, day", null)) {
                long lastDialog = Long.MIN_VALUE;
                SparseIntArray cur = null;
                while (c.moveToNext()) {
                    long did = c.getLong(0);
                    if (did != lastDialog || cur == null) {
                        cur = map.get(did);
                        if (cur == null) {
                            map.put(did, cur = new SparseIntArray());
                        }
                        lastDialog = did;
                    }
                    cur.append(c.getInt(1), c.getInt(2));
                }
            }
            try (Cursor c = db.rawQuery("SELECT dialog, backfilled, best, shown FROM meta", null)) {
                while (c.moveToNext()) {
                    metaMap.put(c.getLong(0), new int[]{c.getInt(1), c.getInt(2), c.getInt(3)});
                }
            }
        } catch (Throwable t) {
            FileLog.e(t);
        }
        synchronized (lock) {
            if (days == null) {
                days = map;
                for (HashMap.Entry<Long, int[]> e : metaMap.entrySet()) {
                    int[] mem = meta.get(e.getKey());
                    if (mem == null) {
                        meta.put(e.getKey(), e.getValue());
                    } else {
                        for (int i = 0; i < 3; i++) {
                            mem[i] = Math.max(mem[i], e.getValue()[i]);
                        }
                    }
                }
                cache.clear();
            }
            loading = false;
        }
    }

    private void saveMeta(long dialogId, int[] m) {
        try {
            ContentValues values = new ContentValues();
            values.put("dialog", dialogId);
            values.put("backfilled", m[0]);
            values.put("best", m[1]);
            values.put("shown", m[2]);
            db().insertWithOnConflict("meta", null, values, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    // ------------------------------------------------------------------ server confirmations of your messages

    private void ensureObserving() {
        if (observing) {
            return;
        }
        observing = true;
        AndroidUtilities.runOnUIThread(() -> NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.messageReceivedByServer));
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id != NotificationCenter.messageReceivedByServer || !isEnabled()) {
            return;
        }
        try {
            boolean scheduled = args.length > 6 && args[6] instanceof Boolean && (Boolean) args[6];
            if (scheduled) {
                return;
            }
            Object msg = args.length > 2 ? args[2] : null;
            long did = args.length > 3 && args[3] instanceof Long ? (Long) args[3] : 0;
            int date;
            if (msg instanceof TLRPC.Message) {
                TLRPC.Message m = (TLRPC.Message) msg;
                if (!(m instanceof TLRPC.TL_message)) {
                    return;
                }
                if (did == 0) {
                    did = MessageObject.getDialogId(m);
                }
                date = m.date > 0 ? m.date : now();
            } else {
                date = now();
            }
            if (!isStreakDialog(did)) {
                return;
            }
            ArrayList<long[]> rows = new ArrayList<>();
            rows.add(new long[]{did, dayOf(date), BIT_ME});
            apply(rows);
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    // ------------------------------------------------------------------ backfill

    /** Looks back through a chat's history once, so a streak that started before VibeGram counts. UI thread. */
    public void backfill(long dialogId) {
        if (!isEnabled() || !isStreakDialog(dialogId)) {
            return;
        }
        synchronized (lock) {
            int[] m = meta.get(dialogId);
            if (m != null && m[0] != 0) {
                return;
            }
        }
        enqueue(dialogId, true);
    }

    /** Once per app start: the private chats with recent messages get their backfill in the background. UI thread. */
    public void warmUp() {
        if (warmedUp || !isEnabled()) {
            return;
        }
        MessagesController mc = MessagesController.getInstance(account);
        if (!mc.dialogsLoaded) {
            return;
        }
        warmedUp = true;
        queue.postRunnable(() -> {
            loadIfNeeded();
            AndroidUtilities.runOnUIThread(() -> {
                int since = now() - 3 * 86400;
                ArrayList<TLRPC.Dialog> all = new ArrayList<>(mc.getAllDialogs());
                int added = 0;
                for (TLRPC.Dialog d : all) {
                    if (d == null || d.id <= 0 || d.last_message_date < since || !isStreakDialog(d.id)) {
                        continue;
                    }
                    synchronized (lock) {
                        int[] m = meta.get(d.id);
                        if (m != null && m[0] != 0) {
                            continue;
                        }
                    }
                    enqueue(d.id, false);
                    if (++added >= 40) {
                        break;
                    }
                }
            });
        });
    }

    private void enqueue(long dialogId, boolean first) {
        if (backfillStopped || backfillQueued.contains(dialogId)) {
            if (first && backfillQueue.remove(dialogId)) {
                backfillQueue.add(0, dialogId);
            }
            return;
        }
        backfillQueued.add(dialogId);
        if (first) {
            backfillQueue.add(0, dialogId);
        } else {
            backfillQueue.add(dialogId);
        }
        runNextBackfill();
    }

    private void runNextBackfill() {
        if (backfillRunning || backfillStopped || backfillQueue.isEmpty()) {
            return;
        }
        backfillRunning = true;
        long dialogId = backfillQueue.remove(0);
        loadPage(dialogId, 0, 0, 0, new SparseIntArray());
    }

    private void finishBackfill(long dialogId, boolean complete) {
        if (complete) {
            synchronized (lock) {
                int[] m = meta.get(dialogId);
                if (m == null) {
                    meta.put(dialogId, m = new int[3]);
                }
                m[0] = 1;
                final int[] copy = m.clone();
                queue.postRunnable(() -> saveMeta(dialogId, copy));
            }
        } else {
            backfillQueued.remove(dialogId);
        }
        backfillRunning = false;
        AndroidUtilities.runOnUIThread(this::runNextBackfill, 1200);
    }

    /**
     * One request of the look back. The request asks either for messages before a date (jumping a whole day once
     * both of you are found in it) or, inside a busy day, for the next older page. It stops at the first day where
     * one of you did not write: older history cannot change the current streak.
     */
    private void loadPage(long dialogId, int offsetDate, int offsetId, int page, SparseIntArray seen) {
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty) {
            finishBackfill(dialogId, false);
            return;
        }
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.offset_date = offsetDate;
        req.offset_id = offsetId;
        req.limit = BACKFILL_PAGE;
        ConnectionsManager.getInstance(account).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (err != null || !(res instanceof TLRPC.messages_Messages)) {
                if (err != null && err.text != null && err.text.startsWith("FLOOD_WAIT")) {
                    backfillStopped = true; // try again on the next app start
                }
                finishBackfill(dialogId, false);
                return;
            }
            TLRPC.messages_Messages msgs = (TLRPC.messages_Messages) res;
            MessagesController.getInstance(account).putUsers(msgs.users, false);
            recordRaw(msgs.messages);
            int oldestId = Integer.MAX_VALUE, oldestDate = Integer.MAX_VALUE;
            for (TLRPC.Message m : msgs.messages) {
                if (m == null) {
                    continue;
                }
                if (m.id > 0 && m.id < oldestId) {
                    oldestId = m.id;
                }
                if (m.date > 0 && m.date < oldestDate) {
                    oldestDate = m.date;
                }
                if (counts(m)) {
                    int d = dayOf(m.date);
                    seen.put(d, seen.get(d, 0) | (m.out ? BIT_ME : BIT_PEER));
                }
            }
            final boolean end = msgs.messages.size() < BACKFILL_PAGE || oldestId == Integer.MAX_VALUE || oldestDate == Integer.MAX_VALUE;
            final int today = today();
            final int oldestDay = oldestDate == Integer.MAX_VALUE ? today : dayOf(oldestDate);
            // walk down from today over the days this page fully covers
            boolean broken = false;
            int top = mask(dialogId, seen, today) == BOTH ? today : today - 1;
            for (int d = top; d > oldestDay; d--) {
                if (mask(dialogId, seen, d) != BOTH) {
                    broken = true;
                    break;
                }
            }
            if (broken || end || page + 1 >= BACKFILL_MAX_PAGES || oldestDay < today - 3 * 366) {
                finishBackfill(dialogId, true);
                return;
            }
            final int nextDate, nextId;
            if (mask(dialogId, seen, oldestDay) == BOTH) {
                nextDate = oldestDay * 86400 - MSK_OFFSET; // that day is fine: jump to the end of the day before
                nextId = 0;
            } else {
                nextDate = 0;                             // a busy day: keep paging inside it
                nextId = oldestId;
            }
            AndroidUtilities.runOnUIThread(() -> loadPage(dialogId, nextDate, nextId, page + 1, seen), 350);
        }));
    }

    private int mask(long dialogId, SparseIntArray seen, int day) {
        int m = seen.get(day, 0);
        synchronized (lock) {
            if (days != null) {
                SparseIntArray stored = days.get(dialogId);
                if (stored != null) {
                    m |= stored.get(day, 0);
                }
            }
        }
        return m;
    }
}
