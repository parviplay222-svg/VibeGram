/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.stats;

import android.util.LruCache;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;

/**
 * Counts messages of a chat with as few and as fast requests as possible. Shared by the chat statistics and by
 * "Итоги года".
 *
 * <p>The count of a period is the difference of two positions: a history request from a date says how many messages
 * are newer than it ({@code offset_id_offset}). Positions of many dates are asked in parallel (at most
 * {@link #MAX_PARALLEL} requests at a time for the whole app, so Telegram does not answer with FLOOD_WAIT), a short
 * flood wait is waited out and retried once, and counts of past days are remembered: they do not change, so reopening
 * the statistics needs only the requests for today.
 *
 * <p>Everything is called and answered on the UI thread.
 */
public final class HistoryCounter {

    public interface Result {
        /** {@code n} is -1 when it could not be found out. */
        void done(int n);
    }

    public interface Results {
        /** One value per asked date; -1 for the ones that could not be found out. */
        void done(int[] values);
    }

    public interface Split {
        /**
         * @param total  messages seen in the period, -1 on error
         * @param mine   of them sent by you
         * @param hours  messages by Moscow hour of day (24 values), for the "who you are" cards
         * @param sample true when only the newest part of a very busy period was read
         */
        void done(int total, int mine, int[] hours, boolean sample);
    }

    private static final int MAX_PARALLEL = 4;
    private static final int MAX_FLOOD_WAIT = 8;           // seconds worth waiting for; longer means "try later"
    private static final int PAGE = 100;

    private static final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
    private static int running;

    /** "account:dialog:dayStart" -> messages that day. Only finished days (before today) are kept. */
    private static final LruCache<String, Integer> pastDays = new LruCache<>(4000);

    private HistoryCounter() {
    }

    // ------------------------------------------------------------------ the request queue

    private interface Done {
        void done(TLObject response, TLRPC.TL_error error);
    }

    private static void enqueue(Runnable r) {
        waiting.add(r);
        pump();
    }

    private static void pump() {
        while (running < MAX_PARALLEL && !waiting.isEmpty()) {
            running++;
            waiting.poll().run();
        }
    }

    private static void finished() {
        running = Math.max(0, running - 1);
        pump();
    }

    /** Sends a request through the shared queue; the answer comes on the UI thread. A short FLOOD_WAIT is retried. */
    private static void send(int account, TLObject req, Done callback) {
        send(account, req, callback, true);
    }

    private static void send(int account, TLObject req, Done callback, boolean mayRetry) {
        enqueue(() -> ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            finished();
            int wait = floodWait(error);
            if (wait > 0 && mayRetry && wait <= MAX_FLOOD_WAIT) {
                AndroidUtilities.runOnUIThread(() -> send(account, req, callback, false), wait * 1000L + 200);
                return;
            }
            try {
                callback.done(response, error);
            } catch (Throwable t) {
                FileLog.e(t);
            }
        })));
    }

    public interface Answer {
        void done(TLObject response, TLRPC.TL_error error);
    }

    /** Any request through the shared queue (at most 4 at a time, short FLOOD_WAIT retried); answer on the UI thread. */
    public static void request(int account, TLObject req, Answer callback) {
        send(account, req, callback::done);
    }

    private static int floodWait(TLRPC.TL_error error) {
        if (error == null || error.text == null || !error.text.contains("FLOOD")) {
            return 0;
        }
        try {
            String digits = error.text.replaceAll("\\D+", "");
            return digits.isEmpty() ? 1 : Math.max(1, Integer.parseInt(digits));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    // ------------------------------------------------------------------ positions

    /** How many messages of the chat were sent at {@code date} or later. */
    public static void newerThan(int account, long dialogId, int date, Result callback) {
        int now = ConnectionsManager.getInstance(account).getCurrentTime();
        if (now > 0 && date > now + 60) {
            // nothing can be newer than a moment that has not come yet; Telegram may not even send a position for it
            AndroidUtilities.runOnUIThread(() -> callback.done(0));
            return;
        }
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null) {
            callback.done(-1);
            return;
        }
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.offset_date = date;
        req.limit = 1;
        send(account, req, (response, error) -> {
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
        });
    }

    /** Positions of several dates at once (in parallel). */
    public static void newerThan(int account, long dialogId, int[] dates, Results callback) {
        int[] out = new int[dates.length];
        if (dates.length == 0) {
            callback.done(out);
            return;
        }
        int[] left = {dates.length};
        for (int i = 0; i < dates.length; i++) {
            final int index = i;
            newerThan(account, dialogId, dates[i], n -> {
                out[index] = n;
                if (--left[0] == 0) {
                    callback.done(out);
                }
            });
        }
    }

    /** Messages sent in [from, to). */
    public static void count(int account, long dialogId, int from, int to, Result callback) {
        newerThan(account, dialogId, new int[]{from, to}, p -> {
            if (p[0] >= 0 && p[1] >= 0) {
                callback.done(Math.max(0, p[0] - p[1]));
            } else {
                split(account, dialogId, from, to, Integer.MAX_VALUE, (total, mine, hours, sample) -> callback.done(sample ? -1 : total));
            }
        });
    }

    /**
     * Messages for each day: {@code starts} are day starts, oldest first; {@code end} is the start of the day after
     * the last one. Finished days are taken from memory when counted before.
     */
    public static void days(int account, long dialogId, int[] starts, int end, int todayStart, Results callback) {
        int n = starts.length;
        int[] values = new int[n];
        for (int i = 0; i < n; i++) {
            Integer cached = starts[i] < todayStart ? pastDays.get(key(account, dialogId, starts[i])) : null;
            values[i] = cached != null ? cached : -1;
        }
        // the boundaries we still need: every start whose day is unknown, plus the next boundary
        ArrayList<Integer> needed = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (values[i] < 0) {
                addOnce(needed, starts[i]);
                addOnce(needed, i + 1 < n ? starts[i + 1] : end);
            }
        }
        if (needed.isEmpty()) {
            callback.done(values);
            return;
        }
        int[] dates = new int[needed.size()];
        for (int i = 0; i < dates.length; i++) {
            dates[i] = needed.get(i);
        }
        newerThan(account, dialogId, dates, positions -> {
            for (int i = 0; i < n; i++) {
                if (values[i] >= 0 && starts[i] < todayStart) {
                    continue;
                }
                int a = positionOf(dates, positions, starts[i]);
                int b = positionOf(dates, positions, i + 1 < n ? starts[i + 1] : end);
                if (a >= 0 && b >= 0) {
                    values[i] = Math.max(0, a - b);
                    if (starts[i] < todayStart) {
                        pastDays.put(key(account, dialogId, starts[i]), values[i]);
                    }
                }
            }
            callback.done(values);
        });
    }

    private static void addOnce(ArrayList<Integer> list, int value) {
        if (!list.contains(value)) {
            list.add(value);
        }
    }

    private static int positionOf(int[] dates, int[] positions, int date) {
        for (int i = 0; i < dates.length; i++) {
            if (dates[i] == date) {
                return positions[i];
            }
        }
        return -1;
    }

    private static String key(int account, long dialogId, int dayStart) {
        return account + ":" + dialogId + ":" + dayStart;
    }

    // ------------------------------------------------------------------ reading the messages themselves

    /**
     * Reads the messages of [from, to) (at most {@code cap} of them, newest first) in parallel pages and counts the
     * ones sent by you and the hours they were sent at.
     *
     * @param expected the count if already known (from positions), or {@link Integer#MAX_VALUE}
     */
    public static void split(int account, long dialogId, int from, int to, int expected, Split callback) {
        split(account, dialogId, from, to, expected, 3000, callback);
    }

    public static void split(int account, long dialogId, int from, int to, int expected, int cap, Split callback) {
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null) {
            callback.done(-1, 0, new int[24], false);
            return;
        }
        if (expected == 0) {
            callback.done(0, 0, new int[24], false);
            return;
        }
        if (expected != Integer.MAX_VALUE) {
            int toRead = Math.min(expected, cap);
            int pages = Math.max(1, (toRead + PAGE - 1) / PAGE);
            readParallel(account, peer, from, to, pages, expected > cap, callback);
        } else {
            readSequential(account, peer, from, to, 0, 0, Math.max(1, cap / PAGE), new Acc(), callback);
        }
    }

    private static final class Acc {
        final HashSet<Integer> ids = new HashSet<>();
        int total, mine;
        final int[] hours = new int[24];
        boolean failed;

        void add(TLRPC.Message m) {
            if (!ids.add(m.id)) {
                return;
            }
            total++;
            if (m.out) {
                mine++;
            }
            int h = (int) Math.floorMod(((long) m.date + 3 * 3600) / 3600, 24L);
            hours[h]++;
        }
    }

    private static TLRPC.TL_messages_getHistory page(TLRPC.InputPeer peer, int to, int offsetId, int addOffset) {
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        if (offsetId != 0) {
            req.offset_id = offsetId;
        } else {
            req.offset_date = to;
        }
        req.add_offset = addOffset;
        req.limit = PAGE;
        return req;
    }

    /** Pages are independent (offset by position), so they are all asked at once. */
    private static void readParallel(int account, TLRPC.InputPeer peer, int from, int to, int pages, boolean sample, Split callback) {
        Acc acc = new Acc();
        int[] left = {pages};
        for (int p = 0; p < pages; p++) {
            send(account, page(peer, to, 0, p * PAGE), (response, error) -> {
                if (response instanceof TLRPC.messages_Messages && !(response instanceof TLRPC.TL_messages_messagesNotModified)) {
                    for (TLRPC.Message m : ((TLRPC.messages_Messages) response).messages) {
                        if (m.date >= from && m.date < to) {
                            acc.add(m);
                        }
                    }
                } else {
                    acc.failed = true;
                }
                if (--left[0] == 0) {
                    if (acc.failed && acc.total == 0) {
                        callback.done(-1, 0, acc.hours, false);
                    } else {
                        callback.done(acc.total, acc.mine, acc.hours, sample || acc.failed);
                    }
                }
            });
        }
    }

    /** When the count is unknown (tiny chats without positions): page after page until the start of the period. */
    private static void readSequential(int account, TLRPC.InputPeer peer, int from, int to, int offsetId, int page, int maxPages, Acc acc, Split callback) {
        if (page >= maxPages) {
            callback.done(acc.total, acc.mine, acc.hours, true);
            return;
        }
        send(account, page(peer, to, offsetId, 0), (response, error) -> {
            if (!(response instanceof TLRPC.messages_Messages) || response instanceof TLRPC.TL_messages_messagesNotModified) {
                callback.done(acc.total > 0 ? acc.total : -1, acc.mine, acc.hours, acc.total > 0);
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
                acc.add(m);
            }
            if (reachedStart || list.size() < PAGE || lastId == 0) {
                callback.done(acc.total, acc.mine, acc.hours, false);
            } else {
                readSequential(account, peer, from, to, lastId, page + 1, maxPages, acc, callback);
            }
        });
    }
}
