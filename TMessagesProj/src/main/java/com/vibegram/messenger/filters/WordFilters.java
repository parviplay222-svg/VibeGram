/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.filters;

import android.text.TextUtils;

import com.vibegram.messenger.VibeConfig;

import org.telegram.messenger.FileLog;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Word filters: a message whose text contains one of the words (or matches a /regex/) gives no notification.
 * One rule per line; "/.../" lines are regular expressions, other lines are plain words, case ignored.
 */
public final class WordFilters {

    private static String cachedSource;
    private static ArrayList<Object> cachedRules = new ArrayList<>();

    private WordFilters() {
    }

    private static synchronized ArrayList<Object> rules() {
        String source;
        try {
            source = VibeConfig.getWordFilters();
        } catch (Throwable t) {
            source = "";
        }
        if (TextUtils.equals(source, cachedSource)) {
            return cachedRules;
        }
        ArrayList<Object> rules = new ArrayList<>();
        if (source != null) {
            for (String raw : source.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (line.length() > 2 && line.startsWith("/") && line.endsWith("/")) {
                    try {
                        rules.add(Pattern.compile(line.substring(1, line.length() - 1), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
                    } catch (Exception e) {
                        FileLog.e(e);
                    }
                } else {
                    rules.add(line.toLowerCase(Locale.ROOT));
                }
            }
        }
        cachedSource = source;
        cachedRules = rules;
        return rules;
    }

    /** Messages from others whose text matches a rule are not shown in the chat (own messages and service messages always are). */
    public static boolean hideInChat(org.telegram.messenger.MessageObject message) {
        try {
            if (message == null || message.messageOwner == null || message.isOut() || message.isSponsored() || message.messageOwner.action != null) {
                return false;
            }
            if (!VibeConfig.getWordFiltersInChats()) {
                return false;
            }
            return matches(message.messageOwner.message);
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    public static boolean matches(String text) {
        if (TextUtils.isEmpty(text)) {
            return false;
        }
        ArrayList<Object> rules = rules();
        if (rules.isEmpty()) {
            return false;
        }
        String lower = null;
        for (Object rule : rules) {
            if (rule instanceof Pattern) {
                if (((Pattern) rule).matcher(text).find()) {
                    return true;
                }
            } else {
                if (lower == null) {
                    lower = text.toLowerCase(Locale.ROOT);
                }
                if (lower.contains((String) rule)) {
                    return true;
                }
            }
        }
        return false;
    }
}
