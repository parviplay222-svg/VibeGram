"""Compiles the .vgplugin rule engine with a tiny Android stub and runs tests/rules/RuleChecks.java."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess

root = Path(__file__).resolve().parents[1]
engine = root / "TMessagesProj/src/main/java/com/vibegram/plugins"
stubs = {
    "android/content/Context.java": "package android.content; public class Context { public static final int MODE_PRIVATE = 0; public SharedPreferences getSharedPreferences(String n, int m) { throw new UnsupportedOperationException(); } }",
    "android/content/SharedPreferences.java": "package android.content; public interface SharedPreferences { java.util.Map<String, ?> getAll(); Editor edit(); interface Editor { Editor remove(String k); Editor putBoolean(String k, boolean v); Editor putInt(String k, int v); Editor putString(String k, String v); void apply(); } }",
    "org/telegram/messenger/ApplicationLoader.java": "package org.telegram.messenger; public class ApplicationLoader { public static android.content.Context applicationContext; }",
}

with TemporaryDirectory() as temporary:
    base = Path(temporary)
    for name, content in stubs.items():
        target = base / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
    sources = [str(p) for p in base.rglob("*.java")]
    sources += [str(p) for p in engine.glob("*.java")]
    sources.append(str(root / "tests/rules/RuleChecks.java"))
    subprocess.run(["java", "com.sun.tools.javac.Main", "-encoding", "UTF-8", "-Xlint:all", "-d", str(base / "classes"), *sources], check=True)
    subprocess.run(["java", "-ea", "-Dfile.encoding=UTF-8", f"-Droot={root}", "-cp", str(base / "classes"), "RuleChecks"], check=True)
