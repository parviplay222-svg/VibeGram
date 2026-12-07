/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.yearreview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the newest messages of one private chat say about the two people: when they write, who starts a
 * conversation, who answers faster, the emoji they use most. Pure Java, so it is tested off the device.
 */
public final class PairStats {

    public static final int KIND_TEXT = 0, KIND_VOICE = 1, KIND_STICKER = 2, KIND_PHOTO = 3, KIND_VIDEO = 4, KIND_ROUND = 5, KIND_OTHER = 6;

    /** A conversation starts after this much silence. */
    static final int NEW_CONVERSATION_GAP = 4 * 3600;
    /** A switch of author within this time counts as an answer. */
    static final int ANSWER_WINDOW = 6 * 3600;
    static final int MIN_ANSWERS = 5;
    private static final int MSK_OFFSET = 3 * 3600;

    public static final class Msg {
        public final int date;
        public final boolean out;
        public final String text;
        public final int kind;

        public Msg(int date, boolean out, String text, int kind) {
            this.date = date;
            this.out = out;
            this.text = text;
            this.kind = kind;
        }
    }

    public final int[] hours = new int[24];
    public int sample;
    public int startsMine, startsPeer;
    /** Median answer time in seconds, -1 when there were too few answers. */
    public int answerMine = -1, answerPeer = -1;
    public final ArrayList<String> topEmoji = new ArrayList<>();
    public final ArrayList<Integer> topEmojiCount = new ArrayList<>();
    public int voice, stickers, photos, rounds;
    /** The Moscow day (days since 1970) with the most messages in the sample, and how many; -1 when empty. */
    public int busiestDay = -1, busiestDayCount;

    public static PairStats of(List<Msg> messages) {
        PairStats s = new PairStats();
        if (messages == null || messages.isEmpty()) {
            return s;
        }
        ArrayList<Msg> sorted = new ArrayList<>(messages);
        sorted.sort((a, b) -> Integer.compare(a.date, b.date));
        s.sample = sorted.size();
        HashMap<String, Integer> emoji = new HashMap<>();
        HashMap<Integer, Integer> perDay = new HashMap<>();
        ArrayList<Integer> answersMine = new ArrayList<>(), answersPeer = new ArrayList<>();
        Msg prev = null;
        for (Msg m : sorted) {
            long local = (long) m.date + MSK_OFFSET;
            s.hours[(int) Math.floorMod(local / 3600, 24L)]++;
            int day = (int) Math.floorDiv(local, 86400L);
            perDay.merge(day, 1, Integer::sum);
            switch (m.kind) {
                case KIND_VOICE:
                    s.voice++;
                    break;
                case KIND_STICKER:
                    s.stickers++;
                    break;
                case KIND_PHOTO:
                    s.photos++;
                    break;
                case KIND_ROUND:
                    s.rounds++;
                    break;
                default:
                    break;
            }
            if (m.text != null) {
                for (String e : emojis(m.text)) {
                    emoji.merge(e, 1, Integer::sum);
                }
            }
            if (prev == null || m.date - prev.date >= NEW_CONVERSATION_GAP) {
                if (prev != null) { // the very first message of the sample may be mid-conversation
                    if (m.out) {
                        s.startsMine++;
                    } else {
                        s.startsPeer++;
                    }
                }
            } else if (prev.out != m.out && m.date - prev.date <= ANSWER_WINDOW) {
                (m.out ? answersMine : answersPeer).add(Math.max(0, m.date - prev.date));
            }
            prev = m;
        }
        s.answerMine = median(answersMine);
        s.answerPeer = median(answersPeer);
        for (Map.Entry<Integer, Integer> e : perDay.entrySet()) {
            if (e.getValue() > s.busiestDayCount || e.getValue() == s.busiestDayCount && e.getKey() > s.busiestDay) {
                s.busiestDay = e.getKey();
                s.busiestDayCount = e.getValue();
            }
        }
        ArrayList<Map.Entry<String, Integer>> list = new ArrayList<>(emoji.entrySet());
        list.sort((a, b) -> b.getValue() != a.getValue().intValue() ? Integer.compare(b.getValue(), a.getValue()) : a.getKey().compareTo(b.getKey()));
        for (int i = 0; i < Math.min(3, list.size()); i++) {
            s.topEmoji.add(display(list.get(i).getKey()));
            s.topEmojiCount.add(list.get(i).getValue());
        }
        return s;
    }

    private static int median(ArrayList<Integer> values) {
        if (values.size() < MIN_ANSWERS) {
            return -1;
        }
        Integer[] a = values.toArray(new Integer[0]);
        Arrays.sort(a);
        return a[a.length / 2];
    }

    /** Share of conversations you started, 0..1, or -1 with fewer than 5 conversations. */
    public float startShareMine() {
        int all = startsMine + startsPeer;
        return all < 5 ? -1 : startsMine / (float) all;
    }

    public int peakHour() {
        if (sample < 20) {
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

    /** Same personas as the year review: night, morning, day, evening; -1 with too few messages. */
    public int persona() {
        if (sample < 20) {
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
        if (night * 4 >= sample) {
            return YearReviewData.PERSONA_NIGHT;
        }
        if (morning >= day && morning >= evening) {
            return YearReviewData.PERSONA_MORNING;
        }
        return evening >= day ? YearReviewData.PERSONA_EVENING : YearReviewData.PERSONA_DAY;
    }

    // ------------------------------------------------------------------ emoji

    /** Emoji in a text, each as written (with skin tone, variation selector and ZWJ parts). */
    static ArrayList<String> emojis(String text) {
        ArrayList<String> out = new ArrayList<>();
        int i = 0, n = text.length();
        while (i < n) {
            int cp = text.codePointAt(i);
            int len = Character.charCount(cp);
            if (isRegionalIndicator(cp) && i + len < n && isRegionalIndicator(text.codePointAt(i + len))) {
                int second = Character.charCount(text.codePointAt(i + len));
                out.add(text.substring(i, i + len + second)); // a flag
                i += len + second;
                continue;
            }
            if (!isEmojiBase(cp)) {
                i += len;
                continue;
            }
            int start = i;
            i += len;
            while (i < n) {
                int next = text.codePointAt(i);
                if (next == 0xFE0F || (next >= 0x1F3FB && next <= 0x1F3FF) || next == 0x20E3) {
                    i += Character.charCount(next); // variation selector, skin tone, keycap
                } else if (next == 0x200D && i + 1 < n && isEmojiBase(text.codePointAt(i + 1))) {
                    i += 1; // zero width joiner
                    i += Character.charCount(text.codePointAt(i));
                } else {
                    break;
                }
            }
            String e = text.substring(start, i);
            // ©, ®, ™, arrows and the like are emoji only with the variation selector; ☀ ❤ ✨ and up always are
            if (cp < 0x2600 && !e.contains("\uFE0F")) {
                continue;
            }
            out.add(e.replace("\uFE0F", "")); // "❤️" and "❤" are the same heart
        }
        return out;
    }

    /** A single symbol from the BMP (❤, ☀) needs the variation selector to be drawn as an emoji, not as text. */
    static String display(String key) {
        if (key.length() == 1 && key.charAt(0) >= 0x2000) {
            return key + "\uFE0F";
        }
        return key;
    }

    private static boolean isRegionalIndicator(int cp) {
        return cp >= 0x1F1E6 && cp <= 0x1F1FF;
    }

    static boolean isEmojiBase(int cp) {
        return cp >= 0x1F300 && cp <= 0x1FAFF   // pictographs, emoticons, transport, supplemental
                || cp >= 0x2600 && cp <= 0x27BF // misc symbols and dingbats (☀ ❤ ✨)
                || cp >= 0x2B00 && cp <= 0x2BFF // ⭐ ⬆
                || cp == 0x00A9 || cp == 0x00AE || cp == 0x203C || cp == 0x2049 || cp == 0x2122
                || cp >= 0x2190 && cp <= 0x21FF  // arrows (only with the variation selector, see emojis)
                || cp == 0x231A || cp == 0x231B || cp == 0x2328 || cp == 0x23CF || cp >= 0x23E9 && cp <= 0x23FA
                || cp == 0x24C2 || cp == 0x3030 || cp == 0x303D || cp == 0x3297 || cp == 0x3299;
    }
}
