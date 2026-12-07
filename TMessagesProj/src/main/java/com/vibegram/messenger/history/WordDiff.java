/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.history;

import java.util.ArrayList;
import java.util.List;

/**
 * What changed between two versions of a message, word by word: the new text as pieces that were kept or added, with
 * the removed words placed where they stood. Pure Java, so it is tested off the device.
 */
public final class WordDiff {

    public static final int SAME = 0, ADDED = 1, REMOVED = 2;

    public static final class Piece {
        public final int kind;
        public final String text;

        Piece(int kind, String text) {
            this.kind = kind;
            this.text = text;
        }

        @Override
        public String toString() {
            return (kind == ADDED ? "+" : kind == REMOVED ? "-" : "=") + "[" + text + "]";
        }
    }

    /** Longer texts are shown without highlighting: the table would be too large for a phone. */
    private static final int MAX_CELLS = 4_000_000;

    private WordDiff() {
    }

    /** Words and the spaces after them stay together, so highlights do not cut words apart. */
    static List<String> tokens(String s) {
        ArrayList<String> out = new ArrayList<>();
        if (s == null || s.isEmpty()) {
            return out;
        }
        int i = 0, n = s.length();
        while (i < n) {
            int start = i;
            if (Character.isWhitespace(s.charAt(i))) {
                while (i < n && Character.isWhitespace(s.charAt(i))) {
                    i++;
                }
            } else if (Character.isLetterOrDigit(s.charAt(i))) {
                while (i < n && Character.isLetterOrDigit(s.charAt(i))) {
                    i++;
                }
            } else {
                i += Character.charCount(s.codePointAt(i)); // punctuation and emoji one by one
            }
            out.add(s.substring(start, i));
        }
        return out;
    }

    /** Pieces that, read in order without the REMOVED ones, give {@code after}; with only the REMOVED and SAME ones, {@code before}. */
    public static List<Piece> diff(String before, String after) {
        List<String> a = tokens(before), b = tokens(after);
        ArrayList<Piece> out = new ArrayList<>();
        int n = a.size(), m = b.size();
        if ((long) (n + 1) * (m + 1) > MAX_CELLS) {
            out.add(new Piece(SAME, after == null ? "" : after));
            return out;
        }
        // longest common subsequence, filled from the end
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        int i = 0, j = 0;
        StringBuilder run = new StringBuilder();
        int runKind = -1;
        while (i < n || j < m) {
            int kind;
            String token;
            if (i < n && j < m && a.get(i).equals(b.get(j))) {
                kind = SAME;
                token = b.get(j);
                i++;
                j++;
            } else if (i < n && (j >= m || lcs[i + 1][j] >= lcs[i][j + 1])) {
                kind = REMOVED; // removed words first, then what replaced them
                token = a.get(i++);
            } else {
                kind = ADDED;
                token = b.get(j++);
            }
            if (kind != runKind && run.length() > 0) {
                out.add(new Piece(runKind, run.toString()));
                run.setLength(0);
            }
            runKind = kind;
            run.append(token);
        }
        if (run.length() > 0) {
            out.add(new Piece(runKind, run.toString()));
        }
        return out;
    }
}
