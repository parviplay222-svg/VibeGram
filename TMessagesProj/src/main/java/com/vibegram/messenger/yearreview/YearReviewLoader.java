/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import com.vibegram.messenger.stats.HistoryCounter;
import com.vibegram.messenger.streak.StreakController;

import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collections;

/**
 * Counts the year: how many messages each personal chat had (one request per chat thanks to positions), then reads a
 * sample of the closest chats for "you vs them" and the hours, then the months of the top three. Every request goes
 * through {@link HistoryCounter} (parallel, rate-limited, flood waits handled). UI thread.
 */
final class YearReviewLoader {

    interface Listener {
        void onProgress(float progress);

        void onDone(YearReviewData data);
    }

    private static final int MAX_CHATS = 200;
    private static final int SAMPLED_PEOPLE = 10;
    private static final int SAMPLE_PER_PERSON = 400;
    private static final int MONTH_PEOPLE = 3;

    private final int account;
    private final Listener listener;
    private final YearReviewData data;
    private boolean cancelled;

    private int stepsTotal = 1, stepsDone;

    YearReviewLoader(int account, Listener listener) {
        this.account = account;
        this.listener = listener;
        this.data = new YearReviewData(YearReviewData.currentReviewYear());
    }

    void cancel() {
        cancelled = true;
    }

    private void step() {
        stepsDone++;
        if (!cancelled) {
            listener.onProgress(Math.min(0.99f, stepsDone / (float) Math.max(1, stepsTotal)));
        }
    }

    private int now() {
        return ConnectionsManager.getInstance(account).getCurrentTime();
    }

    void start() {
        int now = now();
        data.daysCounted = Math.max(1, (Math.min(now, data.yearEnd) - data.yearStart) / 86400 + 1);
        StreakController.getInstance(account).bestRunBetween(0, 0); // starts reading the streak days early

        MessagesController mc = MessagesController.getInstance(account);
        long selfId = UserConfig.getInstance(account).getClientUserId();
        ArrayList<YearReviewData.Person> chats = new ArrayList<>();
        ArrayList<TLRPC.Dialog> dialogs = new ArrayList<>(mc.getAllDialogs());
        for (TLRPC.Dialog dialog : dialogs) {
            if (dialog == null || !DialogObject.isUserDialog(dialog.id) || dialog.id == selfId || dialog.id == 777000L) {
                continue;
            }
            if (dialog.last_message_date != 0 && dialog.last_message_date < data.yearStart) {
                continue; // nothing was written this year
            }
            TLRPC.User user = mc.getUser(dialog.id);
            if (user == null || user.bot || user.self || UserObject.isDeleted(user) || MessagesController.isSupportUser(user)) {
                continue;
            }
            YearReviewData.Person p = new YearReviewData.Person();
            p.dialogId = dialog.id;
            p.user = user;
            chats.add(p);
            if (chats.size() >= MAX_CHATS) {
                break;
            }
        }
        // planned requests: one per chat, sampled pages, month boundaries
        stepsTotal = chats.size() + SAMPLED_PEOPLE + MONTH_PEOPLE;
        if (chats.isEmpty()) {
            finish();
            return;
        }
        boolean yearOver = data.yearEnd <= now;
        int[] left = {chats.size()};
        for (YearReviewData.Person p : chats) {
            HistoryCounter.Result onCount = n -> {
                if (cancelled) {
                    return;
                }
                if (n < 0) {
                    data.partial = true;
                    p.count = 0;
                } else {
                    p.count = n;
                }
                step();
                if (--left[0] == 0) {
                    countsDone(chats);
                }
            };
            if (yearOver) {
                HistoryCounter.count(account, p.dialogId, data.yearStart, data.yearEnd, onCount);
            } else {
                HistoryCounter.newerThan(account, p.dialogId, data.yearStart, onCount);
            }
        }
    }

    private void countsDone(ArrayList<YearReviewData.Person> chats) {
        Collections.sort(chats, (a, b) -> Integer.compare(b.count, a.count));
        for (YearReviewData.Person p : chats) {
            if (p.count <= 0) {
                continue;
            }
            data.totalMessages += p.count;
            data.people++;
            if (data.top.size() < 12) {
                data.top.add(p);
            }
        }
        if (data.top.isEmpty()) {
            finish();
            return;
        }
        sample();
    }

    /** You vs them and the hours, read from the closest chats. */
    private void sample() {
        int n = Math.min(SAMPLED_PEOPLE, data.top.size());
        stepsTotal = stepsDone + n + MONTH_PEOPLE;
        int[] left = {n};
        for (int i = 0; i < n; i++) {
            YearReviewData.Person p = data.top.get(i);
            HistoryCounter.split(account, p.dialogId, data.yearStart, data.yearEnd, p.count, SAMPLE_PER_PERSON, (seen, mine, hours, sample) -> {
                if (cancelled) {
                    return;
                }
                if (seen > 0) {
                    p.mine = sample ? Math.round(p.count * (mine / (float) seen)) : mine;
                    for (int h = 0; h < 24; h++) {
                        data.hours[h] += hours[h];
                        data.hoursSampled += hours[h];
                    }
                }
                step();
                if (--left[0] == 0) {
                    sampleDone();
                }
            });
        }
    }

    private void sampleDone() {
        long knownCount = 0, knownMine = 0;
        for (YearReviewData.Person p : data.top) {
            if (p.mine >= 0) {
                knownCount += p.count;
                knownMine += p.mine;
            }
        }
        if (knownCount > 0) {
            // the chats not read are assumed to have the same balance as the ones read
            data.mineMessages = Math.round(data.totalMessages * (knownMine / (float) knownCount));
        }
        months();
    }

    /** Messages per month of the three closest people: 13 month boundaries each, asked at once. */
    private void months() {
        int n = Math.min(MONTH_PEOPLE, data.top.size());
        int[] bounds = new int[13];
        for (int m = 0; m < 12; m++) {
            bounds[m] = YearReviewData.startOfMonth(data.year, m);
        }
        bounds[12] = data.yearEnd;
        int[] left = {n};
        boolean[] any = {false};
        for (int i = 0; i < n; i++) {
            YearReviewData.Person p = data.top.get(i);
            HistoryCounter.newerThan(account, p.dialogId, bounds, positions -> {
                if (cancelled) {
                    return;
                }
                boolean ok = true;
                for (int position : positions) {
                    if (position < 0) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    any[0] = true;
                    for (int m = 0; m < 12; m++) {
                        data.months[m] += Math.max(0, positions[m] - positions[m + 1]);
                    }
                }
                step();
                if (--left[0] == 0) {
                    data.monthsKnown = any[0];
                    finish();
                }
            });
        }
    }

    private void finish() {
        if (cancelled) {
            return;
        }
        int now = now();
        long[] run = StreakController.getInstance(account).bestRunBetween(
                StreakController.dayOf(data.yearStart), StreakController.dayOf(Math.min(now, data.yearEnd - 1)));
        if (run != null && run[1] > 0) {
            data.streakDialog = run[0];
            data.streakDays = (int) run[1];
            data.streakUser = MessagesController.getInstance(account).getUser(run[0]);
        }
        listener.onProgress(1f);
        listener.onDone(data);
    }
}
