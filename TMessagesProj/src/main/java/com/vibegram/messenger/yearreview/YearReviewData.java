/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.TimeZone;

/** What "Итоги года" shows. Filled by {@link YearReviewLoader}; all counts are of personal chats. */
public final class YearReviewData {

    public static final TimeZone MSK = TimeZone.getTimeZone("Europe/Moscow");

    public static final int PERSONA_NIGHT = 0, PERSONA_MORNING = 1, PERSONA_DAY = 2, PERSONA_EVENING = 3;
    public static final int BALANCE_TALKER = 0, BALANCE_EVEN = 1, BALANCE_LISTENER = 2;

    public static final class Person {
        public long dialogId;
        public TLRPC.User user;
        public int count;
        public int mine = -1; // -1 until read
    }

    public final int year;
    public final int yearStart, yearEnd; // unix seconds, Moscow midnights; yearEnd may be in the future
    public int daysCounted;              // days of the year that have passed (at least 1)

    public int totalMessages;            // in personal chats this year
    public int mineMessages = -1;        // estimated from samples; -1 when unknown
    public boolean partial;              // some chats could not be counted
    public int people;                   // people you wrote with this year
    public final ArrayList<Person> top = new ArrayList<>(); // most messages first

    public final int[] months = new int[12]; // summed over the closest people
    public boolean monthsKnown;
    public final int[] hours = new int[24];  // when messages were sent (sampled), Moscow time
    public int hoursSampled;

    public long streakDialog;
    public TLRPC.User streakUser;
    public int streakDays;

    YearReviewData(int year) {
        this.year = year;
        this.yearStart = startOfYear(year);
        this.yearEnd = startOfYear(year + 1);
    }

    /** The year to sum up: the current one, except in January, when last year has just ended. */
    public static int currentReviewYear() {
        Calendar c = Calendar.getInstance(MSK);
        int year = c.get(Calendar.YEAR);
        return c.get(Calendar.MONTH) == Calendar.JANUARY ? year - 1 : year;
    }

    public static int startOfYear(int year) {
        return startOfMonth(year, 0);
    }

    public static int startOfMonth(int year, int month) {
        Calendar c = Calendar.getInstance(MSK);
        c.clear();
        c.set(year, month, 1, 0, 0, 0);
        return (int) (c.getTimeInMillis() / 1000);
    }

    public Person topPerson() {
        return top.isEmpty() ? null : top.get(0);
    }

    public int perDay() {
        return Math.round(totalMessages / (float) Math.max(1, daysCounted));
    }

    public int busiestMonth() {
        if (!monthsKnown) {
            return -1;
        }
        int best = -1, max = 0;
        for (int i = 0; i < 12; i++) {
            if (months[i] > max) {
                max = months[i];
                best = i;
            }
        }
        return best;
    }

    public int peakHour() {
        if (hoursSampled < 20) {
            return -1;
        }
        int best = 0;
        for (int i = 1; i < 24; i++) {
            if (hours[i] > hours[best]) {
                best = i;
            }
        }
        return best;
    }

    /** Time-of-day persona from the busiest 4-hour window, or -1 with too few messages read. */
    public int persona() {
        if (hoursSampled < 20) {
            return -1;
        }
        int night = 0, morning = 0, day = 0, evening = 0;
        for (int h = 0; h < 24; h++) {
            if (h < 5) {
                night += hours[h];
            } else if (h < 11) {
                morning += hours[h];
            } else if (h < 18) {
                day += hours[h];
            } else {
                evening += hours[h];
            }
        }
        // night is the rarest: count it as a persona once it is a real habit (a quarter of the messages)
        if (night * 4 >= hoursSampled) {
            return PERSONA_NIGHT;
        }
        if (morning >= day && morning >= evening) {
            return PERSONA_MORNING;
        }
        return evening >= day ? PERSONA_EVENING : PERSONA_DAY;
    }

    /** Share of the messages you sent, 0..1, or -1 when unknown. */
    public float mineShare() {
        if (mineMessages < 0 || totalMessages <= 0) {
            return -1;
        }
        return Math.max(0, Math.min(1, mineMessages / (float) totalMessages));
    }

    public int balance() {
        float share = mineShare();
        if (share < 0) {
            return -1;
        }
        if (share >= 0.57f) {
            return BALANCE_TALKER;
        }
        return share <= 0.43f ? BALANCE_LISTENER : BALANCE_EVEN;
    }

    public boolean isEmpty() {
        return totalMessages <= 0 || top.isEmpty();
    }
}
