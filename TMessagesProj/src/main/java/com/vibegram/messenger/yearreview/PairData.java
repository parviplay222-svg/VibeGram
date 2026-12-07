/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import org.telegram.tgnet.TLRPC;

/** What "Мы с тобой" shows about one private chat. Filled by {@link PairLoader}. */
final class PairData {

    final long dialogId;
    TLRPC.User peer, me;

    int total;          // all messages of the chat
    int mine = -1;      // of them yours; -1 when Telegram did not say
    int firstDate;      // unix time of the first message; 0 when unknown
    PairStats stats = new PairStats();
    boolean sampleIsAll;
    int streakNow, streakBest;

    PairData(long dialogId) {
        this.dialogId = dialogId;
    }

    boolean isEmpty() {
        return total <= 0;
    }

    int theirs() {
        return mine >= 0 ? Math.max(0, total - mine) : -1;
    }

    /** Days from the first message to now (at least 1), or -1 when the first message is unknown. */
    int daysTogether(int now) {
        if (firstDate <= 0 || now <= 0) {
            return -1;
        }
        return Math.max(1, (now - firstDate) / 86400 + 1);
    }

    int perDay(int now) {
        int days = daysTogether(now);
        return days > 0 ? Math.round(total / (float) days) : -1;
    }

    /** Your share of the messages, 0..1, or -1. */
    float mineShare() {
        return mine >= 0 && total > 0 ? Math.max(0, Math.min(1, mine / (float) total)) : -1;
    }
}
