/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;

import java.util.ArrayList;
import java.util.Locale;

/**
 * "Мы с тобой": the same winter postcards as the year review, about one chat — the two of you hanging side by side
 * as ornaments, how much you wrote, who writes more and who starts, who answers faster, your time of day, your emoji,
 * your longest flame and a summary card to send to that person.
 */
final class PairCards {

    private PairCards() {
    }

    static ArrayList<YearCards.Card> build(PairData p, int now, YearCards.Avatars avatars) {
        YearReviewData d = new YearReviewData(YearReviewData.currentReviewYear());
        ArrayList<YearCards.Card> cards = new ArrayList<>();
        cards.add(new IntroCard(d, p, now, avatars));
        if (p.isEmpty()) {
            return cards;
        }
        cards.add(new MessagesCard(d, p, now));
        if (p.mineShare() >= 0) {
            cards.add(new BalanceCard(d, p));
        }
        if (p.stats.answerMine >= 0 && p.stats.answerPeer >= 0) {
            cards.add(new AnswerCard(d, p, avatars));
        }
        if (p.stats.persona() >= 0) {
            YearReviewData hours = new YearReviewData(d.year);
            System.arraycopy(p.stats.hours, 0, hours.hours, 0, 24);
            hours.hoursSampled = p.stats.sample;
            cards.add(new TimeCard(hours, p));
        }
        if (!p.stats.topEmoji.isEmpty()) {
            cards.add(new EmojiCard(d, p));
        }
        if (p.streakBest >= 3) {
            YearReviewData s = new YearReviewData(d.year);
            s.streakDays = p.streakBest;
            s.streakUser = p.peer;
            s.streakDialog = p.dialogId;
            cards.add(new FlameCard(s, p, avatars));
        }
        cards.add(new SummaryCard(d, p, now, avatars));
        return cards;
    }

    static String pairFooter() {
        return LocaleController.getString(R.string.VgPairFooter);
    }

    static YearReviewData.Person person(PairData p, boolean me) {
        YearReviewData.Person person = new YearReviewData.Person();
        person.user = me ? p.me : p.peer;
        person.dialogId = person.user != null ? person.user.id : 0;
        return person;
    }

    static String peerName(PairData p) {
        return YearCards.Card.firstName(p.peer);
    }

    /** "12 марта 2021" */
    static String dateText(int unix) {
        Locale locale = LocaleController.getInstance().getCurrentLocale();
        if (locale == null) {
            locale = Locale.getDefault();
        }
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMMM yyyy", locale);
        f.setTimeZone(YearReviewData.MSK);
        return f.format(new java.util.Date(unix * 1000L));
    }

    /** "40 сек", "3 мин", "1 ч 20 мин" */
    static String duration(int seconds) {
        if (seconds < 60) {
            return LocaleController.formatString(R.string.VgPairSeconds, Math.max(1, seconds));
        }
        int minutes = seconds / 60;
        if (minutes < 60) {
            return LocaleController.formatString(R.string.VgPairMinutes, minutes);
        }
        int h = minutes / 60, m = minutes % 60;
        return m == 0 ? LocaleController.formatString(R.string.VgPairHours, h) : LocaleController.formatString(R.string.VgPairHoursMinutes, h, m);
    }

    // ================================================================== cards

    /** The two of you hanging side by side under the garland. */
    static final class IntroCard extends YearCards.Card {
        private final PairData p;
        private final int now;
        private final YearCards.Avatars avatars;

        IntroCard(YearReviewData d, PairData p, int now, YearCards.Avatars avatars) {
            super(d, YearCards.NIGHT_TOP, YearCards.NIGHT_BOTTOM, true);
            this.p = p;
            this.now = now;
            this.avatars = avatars;
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            float cx = w / 2;
            kicker(c, LocaleController.getString(R.string.VgPairKicker), cx, 76 * u, u, YearCards.GOLD, Paint.Align.CENTER);
            float r = 58 * u;
            float cy = (206 - (1 - t) * 36) * u;
            paint.setShader(new RadialGradient(cx, cy, 150 * u, 0x44F2C14E, 0x00F2C14E, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, 150 * u, paint);
            paint.setShader(null);
            float swingA = (float) Math.sin(time * 1.2f) * 3 * u, swingB = (float) Math.sin(time * 1.2f + 1.7f) * 3 * u;
            bauble(c, avatars, person(p, true), cx - 66 * u + swingA, cy, r, 30 * u, u, YearCards.RED);
            bauble(c, avatars, person(p, false), cx + 66 * u + swingB, cy + 16 * u, r, 30 * u, u, YearCards.GREEN);
            // a little heart between them
            float beat = 1f + 0.08f * (float) Math.sin(time * 4);
            line(c, "❤️", cx, cy + 74 * u, 24 * beat, u, YearCards.SNOW, Typeface.DEFAULT, Paint.Align.CENTER);
            sparkle(c, cx - 128 * u, cy - 52 * u, 6 * u * (0.7f + 0.3f * (float) Math.sin(time * 3)), YearCards.GOLD_LIGHT);
            sparkle(c, cx + 132 * u, cy - 40 * u, 7 * u * (0.7f + 0.3f * (float) Math.cos(time * 2.4f)), YearCards.GOLD_LIGHT);
            float y = cy + r + 70 * u;
            String title = LocaleController.formatString(R.string.VgPairTitle, peerName(p));
            float size = fitSize(title, YearCards.serif(), 34, 20, u, w - 48 * u);
            display(c, fit(title, YearCards.serif(), size, u, w - 48 * u), cx, y, size, u, true, 0, Paint.Align.CENTER);
            y += 18 * u;
            divider(c, cx, y, 80 * u, u, YearCards.GOLD);
            y += 18 * u;
            int days = p.daysTogether(now);
            String sub = days > 0
                    ? LocaleController.formatString(R.string.VgPairSince, dateText(p.firstDate), LocaleController.formatPluralString("Days", days))
                    : LocaleController.getString(R.string.VgPairIntroText);
            if (p.isEmpty()) {
                sub = LocaleController.getString(R.string.VgPairEmpty);
            }
            block(c, sub, 36 * u, y, w - 72 * u, 15, u, 0xC8FFFFFF, YearCards.regular(), Layout.Alignment.ALIGN_CENTER);
        }
    }

    /** All messages ever, with gift tags: per day, yours, theirs. */
    static final class MessagesCard extends YearCards.Card {
        private final PairData p;
        private final int now;

        MessagesCard(YearReviewData d, PairData p, int now) {
            super(d, YearCards.PINE_TOP, YearCards.PINE_BOTTOM, true);
            this.p = p;
            this.now = now;
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            kicker(c, LocaleController.getString(R.string.VgPairMessagesKicker), 28 * u, 104 * u, u, YearCards.GOLD, Paint.Align.LEFT);
            float size = fitSize(number(p.total), YearCards.serif(), 76, 40, u, w - 56 * u);
            display(c, number(counted(p.total, t)), 26 * u, 104 * u + (size + 8) * u, size, u, true, 0, Paint.Align.LEFT);
            float y = 104 * u + (size + 8) * u + 34 * u;
            line(c, plural("VgStatsMessages", p.total), 28 * u, y, 24, u, YearCards.SNOW, YearCards.serifItalic(), Paint.Align.LEFT);
            y += 30 * u;
            ArrayList<String> tags = new ArrayList<>();
            int perDay = p.perDay(now);
            if (perDay > 0) {
                tags.add(LocaleController.formatString(R.string.VgYearPerDay, number(perDay)));
            }
            if (p.mine >= 0) {
                tags.add(LocaleController.formatString(R.string.VgPairYouSent, number(p.mine)));
                tags.add(LocaleController.formatString(R.string.VgPairTheySent, peerName(p), number(p.theirs())));
            }
            int[] strings = {YearCards.RED, YearCards.GOLD, YearCards.ICE};
            for (int i = 0; i < tags.size(); i++) {
                float k = Math.max(0, Math.min(1, t * 1.6f - 0.2f - i * 0.15f));
                if (k <= 0) {
                    continue;
                }
                float top = y + i * 54 * u;
                tag(c, 28 * u, top, w - 60 * u - i * 18 * u, top + 42 * u, u, tags.get(i), strings[i % 3], YearCards.ease(k));
            }
        }
    }

    /** Who writes more, and who starts the conversation. */
    static final class BalanceCard extends YearCards.Card {
        private final PairData p;

        BalanceCard(YearReviewData d, PairData p) {
            super(d, YearCards.BERRY_TOP, YearCards.BERRY_BOTTOM, true);
            this.p = p;
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            float share = Math.max(0, p.mineShare());
            String name = peerName(p);
            String title = share >= 0.57f ? LocaleController.getString(R.string.VgPairMoreYou)
                    : share <= 0.43f ? LocaleController.formatString(R.string.VgPairMoreThem, name)
                    : LocaleController.getString(R.string.VgPairEven);
            kicker(c, LocaleController.getString(R.string.VgPairBalanceKicker), 28 * u, 92 * u, u, YearCards.GOLD, Paint.Align.LEFT);
            float y = 92 * u + 16 * u;
            y += block(c, title, 26 * u, y, w - 52 * u, 34, u, YearCards.SNOW, YearCards.serif(), Layout.Alignment.ALIGN_NORMAL);
            y += 40 * u;
            int mine = Math.round(share * 100);
            display(c, Math.round(mine * YearCards.ease(t)) + "%", 26 * u, y + 40 * u, 52, u, true, 0, Paint.Align.LEFT);
            display(c, Math.round((100 - mine) * YearCards.ease(t)) + "%", w - 26 * u, y + 40 * u, 52, u, false, 0xFFBFF0D6, Paint.Align.RIGHT);
            y += 58 * u;
            line(c, LocaleController.getString(R.string.VgYearBalanceYouLabel), 28 * u, y, 14, u, YearCards.SNOW, YearCards.medium(), Paint.Align.LEFT);
            line(c, fit(name, YearCards.medium(), 14, u, w / 2 - 40 * u), w - 28 * u, y, 14, u, YearCards.SNOW, YearCards.medium(), Paint.Align.RIGHT);
            y += 14 * u;
            candyBar(c, 26 * u, y, w - 26 * u, y + 26 * u, share * YearCards.ease(t), u, time);
            y += 64 * u;
            float starts = p.stats.startShareMine();
            if (starts >= 0) {
                divider(c, w / 2, y, 90 * u, u, YearCards.GOLD);
                y += 30 * u;
                int pct = Math.round(Math.max(starts, 1 - starts) * 100);
                String who = starts > 0.55f ? LocaleController.formatString(R.string.VgPairStartsYou, pct)
                        : starts < 0.45f ? LocaleController.formatString(R.string.VgPairStartsThem, name, pct)
                        : LocaleController.getString(R.string.VgPairStartsEven);
                block(c, who, 28 * u, y, w - 56 * u, 17, u, YearCards.SNOW, YearCards.medium(), Layout.Alignment.ALIGN_CENTER);
            }
        }
    }

    /** Who answers faster: two rows with the median answer time. */
    static final class AnswerCard extends YearCards.Card {
        private final PairData p;
        private final YearCards.Avatars avatars;

        AnswerCard(YearReviewData d, PairData p, YearCards.Avatars avatars) {
            super(d, YearCards.PAPER_TOP, YearCards.PAPER_BOTTOM, false);
            this.p = p;
            this.avatars = avatars;
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            holly(c, w - 46 * u, 84 * u, 18 * u);
            kicker(c, LocaleController.getString(R.string.VgPairAnswerKicker), 28 * u, 84 * u, u, YearCards.RED, Paint.Align.LEFT);
            float y = 84 * u + 14 * u;
            int mine = p.stats.answerMine, theirs = p.stats.answerPeer;
            String name = peerName(p);
            float ratio = Math.max(mine, theirs) / (float) Math.max(1, Math.min(mine, theirs));
            String verdict;
            if (ratio < 1.3f) {
                verdict = LocaleController.getString(R.string.VgPairAnswerEven);
            } else {
                String times = ratio >= 10 ? "10+" : String.format(Locale.US, ratio < 3 ? "%.1f" : "%.0f", ratio).replace('.', ',');
                verdict = mine < theirs ? LocaleController.formatString(R.string.VgPairAnswerYou, times)
                        : LocaleController.formatString(R.string.VgPairAnswerThem, name, times);
            }
            y += block(c, verdict, 26 * u, y, w - 90 * u, 28, u, YearCards.INK, YearCards.serif(), Layout.Alignment.ALIGN_NORMAL);
            y += 34 * u;
            int max = Math.max(1, Math.max(mine, theirs));
            for (int i = 0; i < 2; i++) {
                boolean me = i == 0;
                int value = me ? mine : theirs;
                float k = Math.max(0, Math.min(1, t * 1.5f - i * 0.15f));
                float rowTop = y + i * 96 * u;
                paint.setColor(0xFFFFFFFF);
                c.drawCircle(52 * u, rowTop + 28 * u, 25 * u, paint);
                YearReviewData.Person person = person(p, me);
                avatar(c, paint, avatars, person.dialogId, person.user, 52 * u, rowTop + 28 * u, 23 * u);
                String who = me ? LocaleController.getString(R.string.VgYearBalanceYouLabel) : name;
                line(c, fit(who, YearCards.medium(), 16, u, w - 200 * u), 90 * u, rowTop + 20 * u, 16, u, YearCards.INK, YearCards.medium(), Paint.Align.LEFT);
                display(c, duration(value), w - 28 * u, rowTop + 24 * u, 24, u, false, me ? YearCards.RED : YearCards.GREEN, Paint.Align.RIGHT);
                // faster = longer cane: the bar shows speed, not time
                float speed = Math.min(1f, (float) Math.min(mine, theirs) / Math.max(1, value));
                candyBar(c, 90 * u, rowTop + 34 * u, w - 28 * u, rowTop + 46 * u, Math.max(0.08f, speed) * YearCards.ease(k), u, time);
            }
            y += 2 * 96 * u + 6 * u;
            block(c, LocaleController.getString(R.string.VgPairAnswerNote), 28 * u, y, w - 56 * u, 12, u, YearCards.INK_SOFT, YearCards.regular(), Layout.Alignment.ALIGN_NORMAL);
        }
    }

    /** Your time of day together: the year review's wreath of hours with words about the two of you. */
    static final class TimeCard extends YearCards.PersonaCard {
        private final PairData p;

        TimeCard(YearReviewData hours, PairData p) {
            super(hours);
            this.p = p;
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        String kickerText() {
            return LocaleController.getString(R.string.VgPairTimeKicker);
        }

        @Override
        String titleFor(int persona, String standard) {
            switch (persona) {
                case YearReviewData.PERSONA_NIGHT:
                    return LocaleController.getString(R.string.VgPairTimeNight);
                case YearReviewData.PERSONA_MORNING:
                    return LocaleController.getString(R.string.VgPairTimeMorning);
                case YearReviewData.PERSONA_EVENING:
                    return LocaleController.getString(R.string.VgPairTimeEvening);
                default:
                    return LocaleController.getString(R.string.VgPairTimeDay);
            }
        }

        @Override
        String subFor(int persona, String standard) {
            return LocaleController.getString(R.string.VgPairTimeText);
        }
    }

    /** The three emoji you two send most, as ornaments on a shelf, and how many voice messages and stickers. */
    static final class EmojiCard extends YearCards.Card {
        private final PairData p;

        EmojiCard(YearReviewData d, PairData p) {
            super(d, YearCards.PAPER_TOP, YearCards.PAPER_BOTTOM, false);
            this.p = p;
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            float cx = w / 2;
            kicker(c, LocaleController.getString(R.string.VgPairEmojiKicker), cx, 84 * u, u, YearCards.RED, Paint.Align.CENTER);
            float y = 84 * u + 14 * u;
            y += block(c, LocaleController.getString(R.string.VgPairEmojiTitle), 30 * u, y, w - 60 * u, 28, u, YearCards.INK, YearCards.serif(), Layout.Alignment.ALIGN_CENTER);
            int n = p.stats.topEmoji.size();
            // podium: the first in the middle and highest
            float[] xs = n == 1 ? new float[]{cx} : n == 2 ? new float[]{cx - 62 * u, cx + 62 * u} : new float[]{cx, cx - 104 * u, cx + 104 * u};
            float[] lift = {0, 26 * u, 40 * u};
            float base = y + 170 * u;
            for (int i = 0; i < n; i++) {
                float k = Math.max(0, Math.min(1, t * 1.6f - i * 0.18f));
                float size = (i == 0 ? 74 : 54) * (0.6f + 0.4f * YearCards.ease(k));
                float bob = (float) Math.sin(time * 1.6f + i) * 3 * u;
                float ey = base - (n == 1 ? 0 : lift[i]) + bob;
                paint.setShader(new RadialGradient(xs[i], ey - size * 0.35f * u, size * 0.9f * u, 0x55F2C14E, 0x00F2C14E, Shader.TileMode.CLAMP));
                c.drawCircle(xs[i], ey - size * 0.35f * u, size * 0.9f * u, paint);
                paint.setShader(null);
                line(c, p.stats.topEmoji.get(i), xs[i], ey, size, u, YearCards.INK, Typeface.DEFAULT, Paint.Align.CENTER);
                line(c, "×" + number(p.stats.topEmojiCount.get(i)), xs[i], ey + 30 * u, 15, u, YearCards.INK_SOFT, YearCards.condensed(), Paint.Align.CENTER);
            }
            y = base + 70 * u;
            ArrayList<String> facts = new ArrayList<>();
            if (p.stats.voice > 0) {
                facts.add("🎤 " + LocaleController.formatPluralString("VgPairVoice", p.stats.voice));
            }
            if (p.stats.rounds > 0) {
                facts.add("📹 " + LocaleController.formatPluralString("VgPairRounds", p.stats.rounds));
            }
            if (p.stats.stickers > 0) {
                facts.add("🧸 " + LocaleController.formatPluralString("VgPairStickers", p.stats.stickers));
            }
            if (p.stats.photos > 0) {
                facts.add("🖼 " + LocaleController.formatPluralString("VgPairPhotos", p.stats.photos));
            }
            for (int i = 0; i < Math.min(3, facts.size()); i++) {
                line(c, fit(facts.get(i), YearCards.medium(), 16, u, w - 60 * u), cx, y + i * 26 * u, 16, u, YearCards.INK, YearCards.medium(), Paint.Align.CENTER);
            }
            if (!p.sampleIsAll) {
                y += Math.min(3, facts.size()) * 26 * u + 6 * u;
                line(c, LocaleController.formatString(R.string.VgPairSampleNote, number(p.stats.sample)), cx, y, 11.5f, u, YearCards.INK_SOFT, YearCards.regular(), Paint.Align.CENTER);
            }
        }
    }

    /** The longest flame of this chat: the year review's candle. */
    static final class FlameCard extends YearCards.StreakCard {
        FlameCard(YearReviewData s, PairData p, YearCards.Avatars avatars) {
            super(s, avatars);
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        String kickerText() {
            return LocaleController.getString(R.string.VgPairFlameKicker);
        }
    }

    /** The card to send to that person: both of you, four numbers, a gold frame. */
    static final class SummaryCard extends YearCards.Card {
        private final PairData p;
        private final int now;
        private final YearCards.Avatars avatars;

        SummaryCard(YearReviewData d, PairData p, int now, YearCards.Avatars avatars) {
            super(d, YearCards.PINE_TOP, YearCards.PINE_BOTTOM, true);
            this.p = p;
            this.now = now;
            this.avatars = avatars;
        }

        @Override
        String footerText() {
            return pairFooter();
        }

        @Override
        void content(Canvas c, float w, float h, float u, float t, float time) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xCCF2C14E);
            paint.setStrokeWidth(1.6f * u);
            rect.set(16 * u, 52 * u, w - 16 * u, h - 62 * u);
            c.drawRoundRect(rect, 10 * u, 10 * u, paint);
            paint.setStrokeWidth(0.8f * u);
            rect.set(21 * u, 57 * u, w - 21 * u, h - 67 * u);
            c.drawRoundRect(rect, 7 * u, 7 * u, paint);
            paint.setStyle(Paint.Style.FILL);

            float cx = w / 2;
            kicker(c, LocaleController.getString(R.string.VgPairKicker), cx, 92 * u, u, YearCards.GOLD, Paint.Align.CENTER);
            // the two avatars overlapping, gold rims
            float r = 34 * u, ay = 140 * u;
            for (int i = 0; i < 2; i++) {
                float ax = cx + (i == 0 ? -26 : 26) * u;
                paint.setColor(YearCards.GOLD);
                c.drawCircle(ax, ay, r + 2.5f * u, paint);
                YearReviewData.Person person = person(p, i == 0);
                avatar(c, paint, avatars, person.dialogId, person.user, ax, ay, r);
            }
            String title = LocaleController.formatString(R.string.VgPairTitle, peerName(p));
            float size = fitSize(title, YearCards.serif(), 26, 16, u, w - 70 * u);
            display(c, fit(title, YearCards.serif(), size, u, w - 70 * u), cx, ay + r + 34 * u, size, u, true, 0, Paint.Align.CENTER);

            int days = p.daysTogether(now);
            int peak = p.stats.peakHour();
            String[][] stats = {
                    {number(p.total), plural("VgStatsMessages", p.total)},
                    days > 0 ? new String[]{number(days), LocaleController.getString(R.string.VgPairSummaryDays)}
                            : new String[]{peak >= 0 ? String.format(Locale.US, "%02d:00", peak) : "—", LocaleController.getString(R.string.VgPairSummaryHour)},
                    {p.streakBest >= 3 ? String.valueOf(p.streakBest) : "—", LocaleController.getString(R.string.VgPairSummaryFlame)},
                    {!p.stats.topEmoji.isEmpty() ? p.stats.topEmoji.get(0) : "✨", LocaleController.getString(R.string.VgPairSummaryEmoji)},
            };
            float gridTop = ay + r + 60 * u, cellH = 74 * u, colW = (w - 56 * u) / 2;
            paint.setColor(0x55F2C14E);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(0.8f * u);
            c.drawLine(cx, gridTop + 8 * u, cx, gridTop + cellH * 2 - 8 * u, paint);
            c.drawLine(36 * u, gridTop + cellH, w - 36 * u, gridTop + cellH, paint);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 4; i++) {
                float colX = 28 * u + (i % 2) * colW + colW / 2;
                float rowY = gridTop + (i / 2) * cellH;
                boolean emoji = i == 3;
                float s = emoji ? 30 : fitSize(stats[i][0], YearCards.serif(), 28, 16, u, colW - 20 * u);
                if (emoji) {
                    line(c, stats[i][0], colX, rowY + 42 * u, s, u, YearCards.SNOW, Typeface.DEFAULT, Paint.Align.CENTER);
                } else {
                    display(c, stats[i][0], colX, rowY + 40 * u, s, u, true, 0, Paint.Align.CENTER);
                }
                line(c, fit(stats[i][1], YearCards.medium(), 12.5f, u, colW - 16 * u), colX, rowY + 60 * u, 12.5f, u, 0xC8FFFFFF, YearCards.medium(), Paint.Align.CENTER);
            }
            float y = gridTop + cellH * 2 + 36 * u;
            if (p.stats.busiestDay >= 0 && p.stats.busiestDayCount >= 10) {
                String day = dateText((int) (p.stats.busiestDay * 86400L - 3 * 3600L + 12 * 3600L));
                block(c, LocaleController.formatString(R.string.VgPairBusiestDay, day, number(p.stats.busiestDayCount)), 36 * u, y, w - 72 * u, 13.5f, u, 0xC8FFFFFF, YearCards.regular(), Layout.Alignment.ALIGN_CENTER);
            }
        }
    }
}
