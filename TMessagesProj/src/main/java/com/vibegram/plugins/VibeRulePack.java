/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins;

import com.vibegram.plugins.VibeRuleException.Reason;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A .vgplugin file: plain UTF-8 text, never executed.
 *
 * <pre>
 * vibegram=2
 * id=local.signature
 * name=My signature
 * description=optional
 * author=optional
 * version=optional
 *
 * [rule]
 * match=/sig
 * replace=Sent from VibeGram{n}{date}
 * mode=exact          (exact | prefix, default exact)
 * scope=all           (all | message | clipboard, default all)
 * </pre>
 *
 * Lines starting with '#' are comments. Version 1 files (one flat rule, clipboard only) are still read.
 */
public final class VibeRulePack {

    public static final int MAX_FILE_CHARS = 32 * 1024;
    public static final int MAX_RULES = 32;

    public final String id;
    public final String name;
    public final String description;
    public final String author;
    public final String version;
    public final int formatVersion;
    public final List<VibeRule> rules;

    public VibeRulePack(String id, String name, String description, String author, String version, List<VibeRule> rules) {
        this(id, name, description, author, version, 2, rules);
    }

    private VibeRulePack(String id, String name, String description, String author, String version, int formatVersion, List<VibeRule> rules) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.author = author;
        this.version = version;
        this.formatVersion = formatVersion;
        this.rules = Collections.unmodifiableList(new ArrayList<>(rules));
        validate();
    }

    public static boolean isValidId(String id) {
        return id != null && id.matches("[a-z][a-z0-9_.-]{1,47}");
    }

    private void validate() {
        if (!isValidId(id)) throw new VibeRuleException(Reason.BAD_ID);
        if (name == null || name.trim().isEmpty() || name.length() > 60) throw new VibeRuleException(Reason.BAD_NAME);
        if (description != null && description.length() > 300 || author != null && author.length() > 60
                || version != null && version.length() > 20) {
            throw new VibeRuleException(Reason.BAD_DETAILS);
        }
        if (rules.isEmpty()) throw new VibeRuleException(Reason.NO_RULES);
        if (rules.size() > MAX_RULES) throw new VibeRuleException(Reason.TOO_MANY_RULES);
        for (int i = 0; i < rules.size(); i++) {
            VibeRule rule = rules.get(i);
            if (!VibeRule.isValidMatch(rule.match)) throw new VibeRuleException(Reason.BAD_MATCH, 0, rule.match);
            if (rule.replace == null || rule.replace.isEmpty() || rule.replace.length() > VibeRule.MAX_REPLACE) {
                throw new VibeRuleException(Reason.BAD_REPLACE, 0, rule.match);
            }
            if (rule.mode == null) throw new VibeRuleException(Reason.BAD_MODE, 0, rule.match);
            if (rule.scope == 0) throw new VibeRuleException(Reason.BAD_SCOPE, 0, rule.match);
            for (int j = 0; j < i; j++) {
                if (rules.get(j).conflictsWith(rule)) throw new VibeRuleException(Reason.DUPLICATE_MATCH, 0, rule.match);
            }
        }
    }

    // region parsing

    private static final class Section {
        final int line;
        final Map<String, String> fields = new HashMap<>();
        final Map<String, Integer> lines = new HashMap<>();

        Section(int line) {
            this.line = line;
        }

        void put(String key, String value, int line) {
            if (fields.put(key, value) != null) throw new VibeRuleException(Reason.DUPLICATE_FIELD, line, key);
            lines.put(key, line);
        }

        int lineOf(String key) {
            Integer value = lines.get(key);
            return value != null ? value : line;
        }
    }

    public static VibeRulePack parse(String text) {
        if (text == null) throw new VibeRuleException(Reason.BAD_LINE);
        if (text.length() > MAX_FILE_CHARS) throw new VibeRuleException(Reason.TOO_LARGE);
        if (text.startsWith("﻿")) text = text.substring(1);

        Section header = new Section(1);
        List<Section> sections = new ArrayList<>();
        Section current = header;
        String[] lines = text.split("\r?\n", -1);
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.equals("[rule]")) {
                current = new Section(lineNo);
                sections.add(current);
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 1) throw new VibeRuleException(Reason.BAD_LINE, lineNo, null);
            current.put(line.substring(0, eq).trim(), line.substring(eq + 1), lineNo);
        }

        String format = header.fields.get("vibegram");
        if ("1".equals(format)) return parseV1(header, sections);
        if (!"2".equals(format)) throw new VibeRuleException(Reason.UNSUPPORTED_VERSION, header.lineOf("vibegram"), format);

        for (String key : header.fields.keySet()) {
            switch (key) {
                case "vibegram":
                case "id":
                case "name":
                case "description":
                case "author":
                case "version":
                    break;
                default:
                    if (!key.startsWith("x-")) throw new VibeRuleException(Reason.UNKNOWN_FIELD, header.lineOf(key), key);
            }
        }
        if (sections.isEmpty()) throw new VibeRuleException(Reason.NO_RULES);
        if (sections.size() > MAX_RULES) throw new VibeRuleException(Reason.TOO_MANY_RULES);
        List<VibeRule> rules = new ArrayList<>(sections.size());
        for (Section section : sections) {
            rules.add(parseRule(section));
        }
        return new VibeRulePack(header.fields.get("id"), trimToNull(header.fields.get("name")),
                trimToNull(header.fields.get("description")), trimToNull(header.fields.get("author")),
                trimToNull(header.fields.get("version")), 2, rules);
    }

    private static VibeRule parseRule(Section section) {
        for (String key : section.fields.keySet()) {
            switch (key) {
                case "match":
                case "replace":
                case "mode":
                case "scope":
                    break;
                default:
                    if (!key.startsWith("x-")) throw new VibeRuleException(Reason.UNKNOWN_FIELD, section.lineOf(key), key);
            }
        }
        String match = section.fields.get("match");
        if (!VibeRule.isValidMatch(match)) throw new VibeRuleException(Reason.BAD_MATCH, section.lineOf("match"), match);
        String replace = section.fields.get("replace");
        if (replace == null || replace.isEmpty() || replace.length() > VibeRule.MAX_REPLACE) {
            throw new VibeRuleException(Reason.BAD_REPLACE, section.lineOf("replace"), match);
        }
        String modeValue = section.fields.get("mode");
        VibeRule.Mode mode = modeValue == null ? VibeRule.Mode.EXACT : VibeRule.Mode.parse(modeValue.trim());
        if (mode == null) throw new VibeRuleException(Reason.BAD_MODE, section.lineOf("mode"), modeValue);
        String scopeValue = section.fields.get("scope");
        int scope = scopeValue == null ? VibeRule.SCOPE_ALL : VibeRule.parseScope(scopeValue.trim());
        if (scope == 0) throw new VibeRuleException(Reason.BAD_SCOPE, section.lineOf("scope"), scopeValue);
        return new VibeRule(match, replace, mode, scope);
    }

    /** Version 1: exactly vibegram, id, name, match, replace; one exact rule that works on copy. */
    private static VibeRulePack parseV1(Section header, List<Section> sections) {
        if (!sections.isEmpty() || header.fields.size() != 5) throw new VibeRuleException(Reason.BAD_LINE);
        String match = header.fields.get("match");
        String replace = header.fields.get("replace");
        if (match == null || match.isEmpty() || match.length() > 128) throw new VibeRuleException(Reason.BAD_MATCH);
        if (replace == null || replace.isEmpty() || replace.length() > 2048) throw new VibeRuleException(Reason.BAD_REPLACE);
        List<VibeRule> rules = new ArrayList<>(1);
        // v1 replacements were inserted literally: escape braces so placeholders are not expanded.
        rules.add(new VibeRule(match.trim(), replace.replace("{", "{{").replace("}", "}}"), VibeRule.Mode.EXACT, VibeRule.SCOPE_CLIPBOARD));
        String name = header.fields.get("name");
        return new VibeRulePack(header.fields.get("id"), name, null, null, null, 1, rules);
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    // endregion

    /** The file in format version 2. */
    public String toManifest() {
        StringBuilder out = new StringBuilder();
        out.append("vibegram=2\n");
        out.append("id=").append(id).append('\n');
        out.append("name=").append(oneLine(name)).append('\n');
        if (description != null) out.append("description=").append(oneLine(description)).append('\n');
        if (author != null) out.append("author=").append(oneLine(author)).append('\n');
        if (version != null) out.append("version=").append(oneLine(version)).append('\n');
        for (VibeRule rule : rules) {
            out.append("\n[rule]\n");
            out.append("match=").append(rule.match).append('\n');
            out.append("replace=").append(VibeTemplates.encodeLineBreaks(rule.replace)).append('\n');
            if (rule.mode != VibeRule.Mode.EXACT) out.append("mode=").append(rule.mode.key).append('\n');
            if (rule.scope != VibeRule.SCOPE_ALL) out.append("scope=").append(VibeRule.scopeKey(rule.scope)).append('\n');
        }
        return out.toString();
    }

    private static String oneLine(String value) {
        return value.replace('\r', ' ').replace('\n', ' ');
    }

    /** A fresh id for a pack created in the app. */
    public static String newLocalId(long seed) {
        return "local.r" + Long.toString(seed & Long.MAX_VALUE, 36);
    }
}
