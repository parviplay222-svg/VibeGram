/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Placeholders in a replacement:
 * {text} — what follows the shortcut (prefix rules), {date}, {time}, {datetime}, {weekday},
 * {n} — line break. "{{" and "}}" give literal braces. Unknown placeholders stay as they are.
 */
public final class VibeTemplates {

    public static final String[] PLACEHOLDERS = {"{text}", "{date}", "{time}", "{datetime}", "{weekday}", "{n}"};

    private VibeTemplates() {
    }

    public static String render(String template, String text, long now, Locale locale) {
        if (template.indexOf('{') < 0 && template.indexOf('}') < 0) return template;
        StringBuilder out = new StringBuilder(template.length() + 16);
        Date date = null;
        int i = 0;
        int length = template.length();
        while (i < length) {
            char c = template.charAt(i);
            if ((c == '{' || c == '}') && i + 1 < length && template.charAt(i + 1) == c) {
                out.append(c);
                i += 2;
                continue;
            }
            if (c == '{') {
                int end = template.indexOf('}', i + 1);
                if (end > i) {
                    String name = template.substring(i + 1, end);
                    String value;
                    switch (name) {
                        case "text":
                            value = text == null ? "" : text;
                            break;
                        case "n":
                            value = "\n";
                            break;
                        case "date":
                            if (date == null) date = new Date(now);
                            value = DateFormat.getDateInstance(DateFormat.SHORT, locale).format(date);
                            break;
                        case "time":
                            if (date == null) date = new Date(now);
                            value = DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(date);
                            break;
                        case "datetime":
                            if (date == null) date = new Date(now);
                            value = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(date);
                            break;
                        case "weekday":
                            if (date == null) date = new Date(now);
                            value = new SimpleDateFormat("EEEE", locale).format(date);
                            break;
                        default:
                            value = null;
                    }
                    if (value != null) {
                        out.append(value);
                        i = end + 1;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /** Real line breaks typed in the editor are stored as {n}, since a rule file keeps one value per line. */
    public static String encodeLineBreaks(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "{n}");
    }

    public static String decodeLineBreaks(String value) {
        return value.replace("{n}", "\n");
    }
}
