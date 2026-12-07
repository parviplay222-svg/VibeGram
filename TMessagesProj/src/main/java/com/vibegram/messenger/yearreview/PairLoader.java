/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import com.vibegram.messenger.stats.HistoryCounter;
import com.vibegram.messenger.streak.StreakController;

import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;

/**
 * Counts one private chat for "Мы с тобой": all messages, yours, the first message, and reads the newest
 * {@link #SAMPLE_MAX} messages for {@link PairStats}. Everything goes through {@link HistoryCounter}'s queue;
 * callbacks come on the UI thread.
 */
final class PairLoader {

    interface Listener {
        void onProgress(float progress);

        void onDone(PairData data);
    }

    static final int SAMPLE_MAX = 2000;
    private static final int PAGE = 100;

    private final int account;
    private final PairData data;
    private final Listener listener;
    private final ArrayList<PairStats.Msg> sample = new ArrayList<>();
    private boolean cancelled;
    private int stepsDone;
    private static final int STEPS = 3 + SAMPLE_MAX / PAGE;

    PairLoader(int account, long dialogId, Listener listener) {
        this.account = account;
        this.listener = listener;
        this.data = new PairData(dialogId);
        MessagesController mc = MessagesController.getInstance(account);
        data.peer = mc.getUser(dialogId);
        data.me = UserConfig.getInstance(account).getCurrentUser();
    }

    void cancel() {
        cancelled = true;
    }

    void start() {
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(data.dialogId);
        if (peer == null) {
            finish();
            return;
        }
        loadTotal(peer);
    }

    private void step() {
        stepsDone++;
        if (!cancelled) {
            listener.onProgress(Math.min(0.98f, stepsDone / (float) STEPS));
        }
    }

    /** A slice tells the full count; a short history comes whole, without one. */
    private static int countOf(TLRPC.messages_Messages res) {
        return Math.max(res.count, res.messages.size());
    }

    private void loadTotal(TLRPC.InputPeer peer) {
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.limit = 1;
        HistoryCounter.request(account, req, (response, error) -> {
            if (cancelled) {
                return;
            }
            step();
            if (response instanceof TLRPC.messages_Messages) {
                TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
                MessagesController.getInstance(account).putUsers(res.users, false);
                data.total = countOf(res);
            }
            if (data.total <= 0) {
                finish();
                return;
            }
            loadMine(peer);
            loadFirst(peer, true);
            loadPage(peer, 0);
        });
    }

    private int pending = 3; // mine, first, sample

    private void partDone() {
        if (--pending == 0) {
            finish();
        }
    }

    private void loadMine(TLRPC.InputPeer peer) {
        TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer;
        req.q = "";
        req.from_id = new TLRPC.TL_inputPeerSelf();
        req.flags |= 1;
        req.filter = new TLRPC.TL_inputMessagesFilterEmpty();
        req.limit = 1;
        HistoryCounter.request(account, req, (response, error) -> {
            if (cancelled) {
                return;
            }
            step();
            if (response instanceof TLRPC.messages_Messages) {
                int mine = countOf((TLRPC.messages_Messages) response);
                if (mine >= 0 && mine <= data.total) {
                    data.mine = mine;
                }
            }
            partDone();
        });
    }

    /** The oldest message: skip all but one from the newest end; if Telegram does not allow that, ask from id 1. */
    private void loadFirst(TLRPC.InputPeer peer, boolean bySkipping) {
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.limit = 1;
        if (bySkipping) {
            req.add_offset = Math.max(0, data.total - 1);
        } else {
            req.offset_id = 1;
            req.add_offset = -1;
        }
        HistoryCounter.request(account, req, (response, error) -> {
            if (cancelled) {
                return;
            }
            int date = 0;
            if (response instanceof TLRPC.messages_Messages) {
                for (TLRPC.Message m : ((TLRPC.messages_Messages) response).messages) {
                    if (m != null && m.date > 0 && (date == 0 || m.date < date)) {
                        date = m.date;
                    }
                }
            }
            if (date == 0 && bySkipping) {
                loadFirst(peer, false);
                return;
            }
            step();
            data.firstDate = date;
            partDone();
        });
    }

    private void loadPage(TLRPC.InputPeer peer, int offsetId) {
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.offset_id = offsetId;
        req.limit = PAGE;
        HistoryCounter.request(account, req, (response, error) -> {
            if (cancelled) {
                return;
            }
            step();
            int lastId = 0;
            int got = 0;
            if (response instanceof TLRPC.messages_Messages) {
                for (TLRPC.Message m : ((TLRPC.messages_Messages) response).messages) {
                    if (!(m instanceof TLRPC.TL_message) || m.date <= 0) {
                        lastId = m != null && m.id > 0 ? m.id : lastId;
                        continue;
                    }
                    sample.add(new PairStats.Msg(m.date, m.out, m.message, kindOf(m)));
                    lastId = m.id;
                    got++;
                }
            }
            if (got > 0 && lastId > 0 && sample.size() < SAMPLE_MAX && sample.size() < data.total) {
                loadPage(peer, lastId);
            } else {
                partDone();
            }
        });
    }

    private static int kindOf(TLRPC.Message m) {
        try {
            if (MessageObject.isVoiceMessage(m)) {
                return PairStats.KIND_VOICE;
            }
            if (MessageObject.isRoundVideoMessage(m)) {
                return PairStats.KIND_ROUND;
            }
            if (MessageObject.isStickerMessage(m)) {
                return PairStats.KIND_STICKER;
            }
            if (MessageObject.isPhoto(m)) {
                return PairStats.KIND_PHOTO;
            }
            if (MessageObject.isVideoMessage(m)) {
                return PairStats.KIND_VIDEO;
            }
        } catch (Throwable t) {
            FileLog.e(t);
        }
        return m.media == null || m.media instanceof TLRPC.TL_messageMediaEmpty || m.media instanceof TLRPC.TL_messageMediaWebPage
                ? PairStats.KIND_TEXT : PairStats.KIND_OTHER;
    }

    private void finish() {
        if (cancelled) {
            return;
        }
        data.stats = PairStats.of(sample);
        data.sampleIsAll = sample.size() >= data.total;
        try {
            StreakController.Info info = StreakController.getInstance(account).get(data.dialogId);
            if (info != null) {
                data.streakNow = info.count;
                data.streakBest = info.best;
            }
        } catch (Throwable t) {
            FileLog.e(t);
        }
        listener.onProgress(1f);
        listener.onDone(data);
    }
}
