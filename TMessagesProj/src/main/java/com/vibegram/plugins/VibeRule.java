/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins;

import java.util.Locale;

/** One text shortcut: when the text matches {@link #match}, it becomes {@link #replace} (a template). */
public final class VibeRule {

    public enum Mode {
        /** The whole text equals the shortcut. */
        EXACT("exact"),
        /** The text starts with the shortcut and a space; the rest is available as {text}. */
        PREFIX("prefix");

        public final String key;

        Mode(String key) {
            this.key = key;
        }

        static Mode parse(String value) {
            for (Mode mode : values()) {
                if (mode.key.equals(value)) return mode;
            }
            return null;
        }
    }

    public static final int SCOPE_CLIPBOARD = 1;
    public static final int SCOPE_MESSAGE = 2;
    public static final int SCOPE_ALL = SCOPE_CLIPBOARD | SCOPE_MESSAGE;

    public static final int MAX_MATCH = 128;
    public static final int MAX_REPLACE = 4096;

    public final String match;
    public final String replace;
    public final Mode mode;
    public final int scope;

    public VibeRule(String match, String replace, Mode mode, int scope) {
        this.match = match;
        this.replace = replace;
        this.mode = mode;
        this.scope = scope;
    }

    public boolean appliesTo(int target) {
        return (scope & target) != 0;
    }

    /** True when both rules would react to the same text in the same place. */
    public boolean conflictsWith(VibeRule other) {
        return mode == other.mode && match.equals(other.match) && (scope & other.scope) != 0;
    }

    /** The argument for {text}, or null when this rule does not match. */
    String argumentFor(String text) {
        if (mode == Mode.EXACT) {
            return text.equals(match) ? "" : null;
        }
        if (!text.startsWith(match)) return null;
        if (text.length() == match.length()) return "";
        if (!Character.isWhitespace(text.charAt(match.length()))) return null;
        return text.substring(match.length()).trim();
    }

    static String scopeKey(int scope) {
        switch (scope) {
            case SCOPE_CLIPBOARD:
                return "clipboard";
            case SCOPE_MESSAGE:
                return "message";
            default:
                return "all";
        }
    }

    static int parseScope(String value) {
        switch (value.toLowerCase(Locale.ROOT)) {
            case "clipboard":
                return SCOPE_CLIPBOARD;
            case "message":
            case "messages":
                return SCOPE_MESSAGE;
            case "all":
            case "both":
                return SCOPE_ALL;
            default:
                return 0;
        }
    }

    static boolean isValidMatch(String match) {
        if (match == null || match.isEmpty() || match.length() > MAX_MATCH) return false;
        if (!match.equals(match.trim())) return false;
        for (int i = 0; i < match.length(); i++) {
            char c = match.charAt(i);
            if (c == '\n' || c == '\r' || Character.isISOControl(c)) return false;
        }
        return true;
    }
}
