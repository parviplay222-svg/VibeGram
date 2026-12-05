from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess

root = Path(__file__).resolve().parents[1]
sources = root / "TMessagesProj/src/main/java/com/vibegram/messenger/utils/clipboard"
stubs = {
    "android/content/ClipDescription.java": """package android.content; import android.os.PersistableBundle; public class ClipDescription { public static final String EXTRA_IS_SENSITIVE="android.content.extra.IS_SENSITIVE"; private final CharSequence label; private PersistableBundle extras; public ClipDescription(CharSequence value) { label=value; } public CharSequence getLabel() { return label; } public void setExtras(PersistableBundle value) { extras=value; } public PersistableBundle getExtras() { return extras; } }""",
    "android/content/ClipData.java": """package android.content; public class ClipData { private final ClipDescription description; private final CharSequence text; private final String html; private ClipData(String label,CharSequence value,String htmlValue) { description=new ClipDescription(label); text=value; html=htmlValue; } public static ClipData newPlainText(String label,CharSequence value) { return new ClipData(label,value,null); } public static ClipData newHtmlText(String label,CharSequence value,String html) { return new ClipData(label,value,html); } public int getItemCount() { return 1; } public ClipDescription getDescription() { return description; } public Item getItemAt(int index) { return new Item(text); } public String getHtml() { return html; } public static class Item { private final CharSequence text; public Item(CharSequence value) { text=value; } public CharSequence getText() { return text; } } }""",
    "android/content/ClipboardManager.java": """package android.content; public class ClipboardManager { private ClipData clip; public boolean hasPrimaryClip() { return clip!=null; } public ClipData getPrimaryClip() { return clip; } public void setPrimaryClip(ClipData value) { clip=value; } public void clearPrimaryClip() { clip=null; } }""",
    "android/os/Looper.java": """package android.os; public class Looper { public static Looper getMainLooper() { return new Looper(); } }""",
    "android/os/Handler.java": """package android.os; public class Handler { public static Runnable task; public Handler(Looper looper) {} public void removeCallbacks(Runnable runnable) { if (task==runnable) task=null; } public boolean postDelayed(Runnable runnable,long delay) { task=runnable; return true; } public static void runPending() { Runnable current=task; task=null; if (current!=null) current.run(); } }""",
    "android/os/Build.java": """package android.os; public class Build { public static class VERSION { public static int SDK_INT=33; } public static class VERSION_CODES { public static final int P=28, TIRAMISU=33; } }""",
    "android/os/PersistableBundle.java": """package android.os; import java.util.HashMap; public class PersistableBundle { private final HashMap<String,Boolean> data=new HashMap<>(); public void putBoolean(String key,boolean value) { data.put(key,value); } public boolean getBoolean(String key) { return Boolean.TRUE.equals(data.get(key)); } }""",
    "com/vibegram/messenger/VibeConfig.java": """package com.vibegram.messenger; public class VibeConfig { public static boolean clean=false, plain=false, hide=false; public static int seconds=0; public static boolean getCleanCopiedLinks() { return clean; } public static boolean getCopyPlainText() { return plain; } public static boolean getHideClipboardPreview() { return hide; } public static int getClipboardClearSeconds() { return seconds; } }""",
    "ClipboardChecks.java": """import android.content.*; import android.os.Handler; import com.vibegram.messenger.VibeConfig; import com.vibegram.messenger.utils.clipboard.*;
public class ClipboardChecks {
    static int checks;
    static void same(String actual,String expected) { checks++; if (!expected.equals(actual)) throw new AssertionError(actual+" != "+expected); }
    static void yes(boolean value) { checks++; if (!value) throw new AssertionError("check "+checks); }
    public static void main(String[] args) {
        same(LinkCleaner.clean("https://youtu.be/abc?si=one&utm_source=chat&v=2#t=3"),"https://youtu.be/abc?v=2#t=3");
        same(LinkCleaner.clean("https://www.youtube.com/watch?v=7&feature=shared"),"https://www.youtube.com/watch?v=7");
        same(LinkCleaner.clean("https://example.org/a?%75tm_source=x&item=1&fbclid=y"),"https://example.org/a?item=1");
        same(LinkCleaner.clean("https://t.me/a?utm_source=x&start=1"),"https://t.me/a?utm_source=x&start=1");
        same(LinkCleaner.clean("Open https://site.test/?utm_source=a"),"Open https://site.test/?utm_source=a");
        same(LinkCleaner.clean("https://site.test/?a=%25x&b=2"),"https://site.test/?a=%25x&b=2");
        same(LinkCleaner.clean("https://site.test/?utm_medium=x#chapter"),"https://site.test/#chapter");
        ClipboardManager clipboard=new ClipboardManager();
        ClipboardPrivacy.copy(clipboard,"hello","<b>hello</b>");
        same(clipboard.getPrimaryClip().getHtml(),"<b>hello</b>");
        VibeConfig.plain=true;
        ClipboardPrivacy.copy(clipboard,"hello","<b>hello</b>");
        yes(clipboard.getPrimaryClip().getHtml()==null);
        VibeConfig.plain=false;
        VibeConfig.clean=true;
        ClipboardPrivacy.copy(clipboard,"https://site.test/?v=1&utm_source=x","<a>link</a>");
        same(clipboard.getPrimaryClip().getItemAt(0).getText().toString(),"https://site.test/?v=1");
        yes(clipboard.getPrimaryClip().getHtml()==null);
        VibeConfig.hide=true;
        ClipboardPrivacy.copy(clipboard,"private",null);
        yes(clipboard.getPrimaryClip().getDescription().getExtras().getBoolean(ClipDescription.EXTRA_IS_SENSITIVE));
        android.os.Build.VERSION.SDK_INT=32;
        ClipboardPrivacy.copy(clipboard,"older",null);
        yes(clipboard.getPrimaryClip().getDescription().getExtras()==null);
        android.os.Build.VERSION.SDK_INT=33;
        VibeConfig.hide=false;
        VibeConfig.seconds=60;
        ClipboardPrivacy.copy(clipboard,"first",null);
        clipboard.setPrimaryClip(ClipData.newPlainText("other","second"));
        Handler.runPending();
        same(clipboard.getPrimaryClip().getItemAt(0).getText().toString(),"second");
        ClipboardPrivacy.copy(clipboard,"third",null);
        Handler.runPending();
        yes(!clipboard.hasPrimaryClip());
        ClipboardPrivacy.copy(clipboard,"fourth",null);
        VibeConfig.seconds=0;
        Handler.runPending();
        yes(clipboard.hasPrimaryClip());
        VibeConfig.seconds=180;
        ClipboardPrivacy.copy(clipboard,"fifth",null);
        ClipboardPrivacy.copy(clipboard,"sixth",null);
        Handler.runPending();
        yes(!clipboard.hasPrimaryClip());
        System.out.println(checks+" clipboard checks passed");
    }
}""",
}

with TemporaryDirectory() as temporary:
    base = Path(temporary)
    for name, content in stubs.items():
        target = base / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
    java_files = [str(path) for path in base.rglob("*.java")]
    java_files += [str(sources / "LinkCleaner.java"), str(sources / "ClipboardPrivacy.java")]
    subprocess.run(["java", "com.sun.tools.javac.Main", "-d", str(base / "classes"), *java_files], check=True)
    subprocess.run(["java", "-cp", str(base / "classes"), "ClipboardChecks"], check=True)
