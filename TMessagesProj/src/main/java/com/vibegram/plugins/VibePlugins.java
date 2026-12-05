/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins;

import com.vibegram.plugins.VibeRuleException.Reason;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Installed rule packs and the fast lookup used when text is copied or sent.
 * Storage keys stay compatible with VibeGram 1.1: "file:&lt;id&gt;" (the file text) and "on:&lt;id&gt;".
 */
public final class VibePlugins {

    public static final int MAX_PACKS = 64;
    /** Telegram's limit for one text message. */
    public static final int MAX_MESSAGE = 4096;

    /** Persistent key-value storage; SharedPreferences in the app. */
    public interface Store {
        Map<String, ?> all();

        void write(Map<String, Object> put, List<String> remove);
    }

    public static final class Entry {
        public final VibeRulePack pack;
        public final boolean enabled;
        public final String manifest;
        public final int uses;

        Entry(VibeRulePack pack, boolean enabled, String manifest, int uses) {
            this.pack = pack;
            this.enabled = enabled;
            this.manifest = manifest;
            this.uses = uses;
        }

        public String id() {
            return pack.id;
        }

        boolean sameState(Entry other) {
            return other != null && manifest.equals(other.manifest) && enabled == other.enabled;
        }
    }

    /** Immutable lookup over the enabled rules of one scope. */
    private static final class Index {
        final HashMap<String, Hit> exact = new HashMap<>();
        final ArrayList<Hit> prefix = new ArrayList<>();
        int shortest = Integer.MAX_VALUE;
        int longest = 0;

        void add(Hit hit) {
            if (hit.rule.mode == VibeRule.Mode.EXACT) {
                exact.putIfAbsent(hit.rule.match, hit);
            } else {
                prefix.add(hit);
            }
            shortest = Math.min(shortest, hit.rule.match.length());
            longest = Math.max(longest, hit.rule.match.length());
        }

        void seal() {
            // Longest shortcut first, so "/sig2" wins over "/sig".
            prefix.sort(Comparator.comparingInt((Hit h) -> -h.rule.match.length()));
        }
    }

    private static final class Hit {
        final String packId;
        final VibeRule rule;

        Hit(String packId, VibeRule rule) {
            this.packId = packId;
            this.rule = rule;
        }
    }

    private static final Object lock = new Object();
    private static Store store;
    private static List<Entry> entries;
    private static volatile Index clipboardIndex;
    private static volatile Index messageIndex;
    private static volatile Clock clock = System::currentTimeMillis;

    interface Clock {
        long now();
    }

    private VibePlugins() {
    }

    /** For tests: replaces the storage and forgets cached state. */
    public static void setStore(Store value) {
        synchronized (lock) {
            store = value;
            invalidate();
        }
    }

    static void setClock(Clock value) {
        clock = value;
    }

    private static Store store() {
        if (store == null) store = PrefsStore.create();
        return store;
    }

    private static void invalidate() {
        entries = null;
        clipboardIndex = null;
        messageIndex = null;
    }

    // region queries

    public static List<Entry> entries() {
        synchronized (lock) {
            if (entries == null) entries = load();
            return entries;
        }
    }

    public static Entry find(String id) {
        for (Entry entry : entries()) {
            if (entry.pack.id.equals(id)) return entry;
        }
        return null;
    }

    private static List<Entry> load() {
        Map<String, ?> all = store().all();
        ArrayList<Entry> result = new ArrayList<>();
        for (Map.Entry<String, ?> item : all.entrySet()) {
            if (!item.getKey().startsWith("file:") || !(item.getValue() instanceof String)) continue;
            String manifest = (String) item.getValue();
            VibeRulePack pack;
            try {
                pack = VibeRulePack.parse(manifest);
            } catch (RuntimeException e) {
                continue;
            }
            Object on = all.get("on:" + pack.id);
            Object uses = all.get("uses:" + pack.id);
            result.add(new Entry(pack, Boolean.TRUE.equals(on), manifest, uses instanceof Integer ? (Integer) uses : 0));
        }
        result.sort(Comparator.comparing((Entry e) -> e.pack.name.toLowerCase(Locale.ROOT)).thenComparing(e -> e.pack.id));
        return Collections.unmodifiableList(result);
    }

    /** Shortcuts of enabled packs (other than {@code except}) that clash with the rules of {@code pack}. */
    public static List<String> conflicts(VibeRulePack pack, String except) {
        ArrayList<String> result = new ArrayList<>();
        for (Entry other : entries()) {
            if (!other.enabled || other.pack.id.equals(pack.id) || other.pack.id.equals(except)) continue;
            for (VibeRule mine : pack.rules) {
                for (VibeRule theirs : other.pack.rules) {
                    if (mine.conflictsWith(theirs) && !result.contains(mine.match)) result.add(mine.match);
                }
            }
        }
        return result;
    }

    // endregion

    // region changes

    /**
     * Installs or updates a pack. {@code expected} is the entry the user was shown (null for a new pack);
     * if the stored state differs, nothing changes. A new or updated pack is disabled unless
     * {@code keepEnabled} is set and the pack was enabled and has no conflicts.
     */
    public static Entry install(String text, Entry expected, boolean keepEnabled) {
        VibeRulePack pack = VibeRulePack.parse(text);
        synchronized (lock) {
            List<Entry> installed = entries();
            Entry previous = find(pack.id);
            if (previous == null ? expected != null : !previous.sameState(expected)) {
                throw new VibeRuleException(Reason.STALE);
            }
            if (previous == null && installed.size() >= MAX_PACKS) throw new VibeRuleException(Reason.LIMIT_REACHED);
            boolean enable = keepEnabled && previous != null && previous.enabled && conflicts(pack, null).isEmpty();
            HashMap<String, Object> put = new HashMap<>();
            put.put("file:" + pack.id, text);
            put.put("on:" + pack.id, enable);
            store().write(put, Collections.emptyList());
            invalidate();
            return find(pack.id);
        }
    }

    public static Entry install(String text, Entry expected) {
        return install(text, expected, false);
    }

    public static void setEnabled(Entry entry, boolean enabled) {
        synchronized (lock) {
            Entry current = checkCurrent(entry);
            if (current.enabled == enabled) return;
            if (enabled) {
                List<String> taken = conflicts(current.pack, null);
                if (!taken.isEmpty()) throw new VibeRuleException(Reason.SHORTCUT_TAKEN, 0, taken.get(0));
            }
            HashMap<String, Object> put = new HashMap<>();
            put.put("on:" + current.pack.id, enabled);
            store().write(put, Collections.emptyList());
            invalidate();
        }
    }

    public static void toggle(Entry entry) {
        setEnabled(entry, !entry.enabled);
    }

    public static void remove(Entry entry) {
        synchronized (lock) {
            Entry current = checkCurrent(entry);
            String id = current.pack.id;
            ArrayList<String> remove = new ArrayList<>();
            remove.add("file:" + id);
            remove.add("on:" + id);
            remove.add("uses:" + id);
            store().write(Collections.emptyMap(), remove);
            invalidate();
        }
    }

    private static Entry checkCurrent(Entry entry) {
        Entry current = find(entry.pack.id);
        if (current == null || !current.sameState(entry)) throw new VibeRuleException(Reason.STALE);
        return current;
    }

    // endregion

    // region expansion

    private static Index index(int scope) {
        Index cached = scope == VibeRule.SCOPE_MESSAGE ? messageIndex : clipboardIndex;
        if (cached != null) return cached;
        synchronized (lock) {
            Index built = new Index();
            for (Entry entry : entries()) {
                if (!entry.enabled) continue;
                for (VibeRule rule : entry.pack.rules) {
                    if (rule.appliesTo(scope)) built.add(new Hit(entry.pack.id, rule));
                }
            }
            built.seal();
            if (scope == VibeRule.SCOPE_MESSAGE) {
                messageIndex = built;
            } else {
                clipboardIndex = built;
            }
            return built;
        }
    }

    private static String expand(String text, int scope, int limit) {
        if (text == null || text.isEmpty()) return null;
        Index index = index(scope);
        if (index.longest == 0 || text.length() < index.shortest) return null;
        Hit hit = text.length() <= index.longest ? index.exact.get(text) : null;
        String argument = hit != null ? "" : null;
        if (hit == null) {
            for (Hit candidate : index.prefix) {
                argument = candidate.rule.argumentFor(text);
                if (argument != null) {
                    hit = candidate;
                    break;
                }
            }
        }
        if (hit == null) return null;
        String result = VibeTemplates.render(hit.rule.replace, argument, clock.now(), Locale.getDefault());
        if (result.isEmpty() || result.length() > limit) return null;
        countUse(hit.packId);
        return result;
    }

    private static void countUse(String packId) {
        try {
            synchronized (lock) {
                Entry current = find(packId);
                if (current == null) return;
                HashMap<String, Object> put = new HashMap<>();
                put.put("uses:" + packId, current.uses + 1);
                store().write(put, Collections.emptyList());
                // Keep indexes: only the counter changed.
                ArrayList<Entry> updated = new ArrayList<>(entries);
                updated.set(updated.indexOf(current), new Entry(current.pack, current.enabled, current.manifest, current.uses + 1));
                entries = Collections.unmodifiableList(updated);
            }
        } catch (RuntimeException ignore) {
        }
    }

    /** Text to put on the clipboard instead of {@code text}, or null. */
    public static String expandClipboard(CharSequence text) {
        return text == null || text.length() > VibeRule.MAX_MATCH + 1024 ? null : expand(text.toString(), VibeRule.SCOPE_CLIPBOARD, 64 * 1024);
    }

    /** Text to send instead of {@code text}, or null. The result fits in one message. */
    public static String expandMessage(String text) {
        return text == null || text.length() > MAX_MESSAGE ? null : expand(text, VibeRule.SCOPE_MESSAGE, MAX_MESSAGE);
    }

    /** Kept for callers from 1.1. */
    public static String expand(CharSequence text) {
        return expandClipboard(text);
    }

    // endregion
}
