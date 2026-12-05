import com.vibegram.plugins.*;
import java.util.*;

/** Checks for .vgplugin parsing, the rule registry and expansion. Run: python3 tests/test_rules.py */
public class RuleChecks {
    static int checks;
    static void yes(boolean v, String what) { checks++; if (!v) throw new AssertionError(what); }
    static void same(Object a, Object b) { checks++; if (!Objects.equals(a, b)) throw new AssertionError(a + " != " + b); }
    static VibeRuleException.Reason fails(Runnable r) {
        try { r.run(); } catch (VibeRuleException e) { checks++; return e.reason; }
        throw new AssertionError("expected failure");
    }

    static final class MemoryStore implements VibePlugins.Store {
        final Map<String, Object> data = new HashMap<>();
        public Map<String, ?> all() { return new HashMap<>(data); }
        public void write(Map<String, Object> put, List<String> remove) { remove.forEach(data::remove); data.putAll(put); }
    }

    static String v1(String id, String out, String key) { return "vibegram=1\nid=" + id + "\nname=Test\nmatch=" + key + "\nreplace=" + out; }
    static VibePlugins.Entry row(String id) { return VibePlugins.find(id); }

    public static void main(String[] args) {
        VibePlugins.setStore(new MemoryStore());

        // --- lifecycle from 1.1 (clipboard rules) ---
        String a = v1("aa", "one", "/x");
        VibePlugins.install(a, null); yes(VibePlugins.expand("/x") == null, "installed disabled");
        VibePlugins.Entry preview = row("aa");
        VibePlugins.install(v1("cc", "three", "/y"), null);
        VibePlugins.install(v1("aa", "updated", "/x"), preview);
        VibePlugins.toggle(row("aa")); same(VibePlugins.expand("/x"), "updated");
        VibePlugins.install(v1("bb", "two", "/x"), null);
        same(fails(() -> VibePlugins.toggle(row("bb"))), VibeRuleException.Reason.SHORTCUT_TAKEN);
        VibePlugins.Entry active = row("aa");
        VibePlugins.install(a, active); yes(VibePlugins.expand("/x") == null, "update disables");
        same(fails(() -> VibePlugins.toggle(active)), VibeRuleException.Reason.STALE);
        same(fails(() -> VibePlugins.remove(active)), VibeRuleException.Reason.STALE);
        same(fails(() -> VibePlugins.install(a, active)), VibeRuleException.Reason.STALE);
        VibePlugins.toggle(row("bb")); same(VibePlugins.expand("/x"), "two");
        VibePlugins.remove(row("bb")); yes(VibePlugins.expand("/x") == null, "removed");
        yes(VibePlugins.expandMessage("/y") == null, "v1 rules do not touch messages");
        VibePlugins.toggle(row("cc")); same(VibePlugins.expandClipboard("/y"), "three");
        yes(VibePlugins.expandMessage("/y") == null, "v1 still clipboard only");
        VibePlugins.install(v1("br", "{date} {{x}}", "/b"), null); VibePlugins.toggle(row("br"));
        same(VibePlugins.expand("/b"), "{date} {{x}}");

        // --- v2 format ---
        String pack = "﻿# comment\nvibegram=2\nid=team.replies\nname=Ответы\ndescription=Шаблоны\nauthor=me\nversion=2.0\n\n"
            + "[rule]\nmatch=/hi\nreplace=Привет!{n}Как дела?\n\n"
            + "[rule]\nmatch=/s\nreplace=Ищу: «{text}»\nmode=prefix\nscope=message\n\n"
            + "[rule]\nmatch=/sig\nreplace=— {weekday}\nscope=clipboard\nx-note=ignored\n";
        VibeRulePack parsed = VibeRulePack.parse(pack);
        same(parsed.rules.size(), 3); same(parsed.author, "me"); same(parsed.formatVersion, 2);
        same(VibeRulePack.parse(parsed.toManifest()).toManifest(), parsed.toManifest());
        VibePlugins.install(pack, null); VibePlugins.toggle(row("team.replies"));
        same(VibePlugins.expandMessage("/hi"), "Привет!\nКак дела?");
        same(VibePlugins.expandClipboard("/hi"), "Привет!\nКак дела?");
        same(VibePlugins.expandMessage("/s котики и собаки"), "Ищу: «котики и собаки»");
        yes(VibePlugins.expandMessage("/sx") == null, "prefix needs a space");
        yes(VibePlugins.expandClipboard("/s a") == null, "scope message only");
        yes(VibePlugins.expandMessage("/sig") == null, "scope clipboard only");
        yes(VibePlugins.expandMessage("hello") == null, "plain text untouched");
        same(row("team.replies").uses, 3);

        // longest prefix wins
        VibePlugins.install("vibegram=2\nid=p2\nname=P\n[rule]\nmatch=/s2\nreplace=two {text}\nmode=prefix\n", null);
        VibePlugins.toggle(row("p2"));
        same(VibePlugins.expandMessage("/s2 x"), "two x");
        same(VibePlugins.expandMessage("/s x"), "Ищу: «x»");

        // conflicts across packs, keepEnabled on edit
        VibePlugins.install("vibegram=2\nid=dup\nname=D\n[rule]\nmatch=/hi\nreplace=x\nscope=message\n", null);
        same(fails(() -> VibePlugins.toggle(row("dup"))), VibeRuleException.Reason.SHORTCUT_TAKEN);
        VibePlugins.install("vibegram=2\nid=dup\nname=D\n[rule]\nmatch=/hi\nreplace=x\nscope=message\n", row("dup"), true);
        yes(!row("dup").enabled, "disabled pack stays disabled");
        VibePlugins.Entry p2 = row("p2");
        VibePlugins.install("vibegram=2\nid=p2\nname=P\n[rule]\nmatch=/s2\nreplace=TWO {text}\nmode=prefix\n", p2, true);
        yes(row("p2").enabled, "edit keeps enabled"); same(VibePlugins.expandMessage("/s2 y"), "TWO y");

        // message length limit
        StringBuilder big = new StringBuilder(); for (int i = 0; i < 4000; i++) big.append('a');
        VibePlugins.install("vibegram=2\nid=big\nname=B\n[rule]\nmatch=/big\nreplace=" + big + "{text}\nmode=prefix\n", null);
        VibePlugins.toggle(row("big"));
        yes(VibePlugins.expandMessage("/big " + big) == null, "too long for a message");
        same(VibePlugins.expandMessage("/big").length(), 4000);

        // validation
        same(fails(() -> VibeRulePack.parse("vibegram=3\nid=aa\nname=x")), VibeRuleException.Reason.UNSUPPORTED_VERSION);
        same(fails(() -> VibeRulePack.parse("vibegram=2\nid=aa\nname=x\n")), VibeRuleException.Reason.NO_RULES);
        same(fails(() -> VibeRulePack.parse("vibegram=2\nid=A\nname=x\n[rule]\nmatch=a\nreplace=b")), VibeRuleException.Reason.BAD_ID);
        same(fails(() -> VibeRulePack.parse("vibegram=2\nid=aa\nname=x\ncolor=red\n[rule]\nmatch=a\nreplace=b")), VibeRuleException.Reason.UNKNOWN_FIELD);
        same(fails(() -> VibeRulePack.parse("vibegram=2\nid=aa\nname=x\n[rule]\nmatch= a\nreplace=b")), VibeRuleException.Reason.BAD_MATCH);
        same(fails(() -> VibeRulePack.parse("vibegram=2\nid=aa\nname=x\n[rule]\nmatch=a\nreplace=b\nmode=regex")), VibeRuleException.Reason.BAD_MODE);
        same(fails(() -> VibeRulePack.parse("vibegram=2\nid=aa\nname=x\n[rule]\nmatch=a\nreplace=b\n[rule]\nmatch=a\nreplace=c")), VibeRuleException.Reason.DUPLICATE_MATCH);
        same(fails(() -> VibeRulePack.parse("vibegram=2\nid=aa\nname=x\n[rule]\nmatch=a\nmatch=b\nreplace=c")), VibeRuleException.Reason.DUPLICATE_FIELD);
        VibeRuleException line = null;
        try { VibeRulePack.parse("vibegram=2\nid=aa\nname=x\n[rule]\nmatch=a\nreplace=b\nscope=nowhere"); } catch (VibeRuleException e) { line = e; }
        same(line.line, 7);
        same(VibeTemplates.render("{x} {{text}} {text}", "t", 0, Locale.ROOT), "{x} {text} t");

        // persistence: a fresh load reads the same state
        VibePlugins.Store kept = new MemoryStore();
        VibePlugins.setStore(kept);
        VibePlugins.install(v1("zz", "z", "/z"), null); VibePlugins.toggle(row("zz"));
        VibePlugins.setStore(kept);
        same(VibePlugins.expand("/z"), "z");

        // bundled examples stay valid
        for (String name : new String[]{"examples/signature.vgplugin", "examples/replies.vgplugin"}) {
            try {
                String text = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(System.getProperty("root"), name)), java.nio.charset.StandardCharsets.UTF_8);
                yes(!VibeRulePack.parse(text).rules.isEmpty(), name);
            } catch (java.io.IOException e) { throw new AssertionError(e); }
        }

        System.out.println(checks + " rule checks passed");
    }
}
