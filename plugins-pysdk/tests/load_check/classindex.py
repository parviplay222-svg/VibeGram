"""Index of Java/Kotlin classes (run it first; writes classes.json) in the app sources: package -> set of top-level class names (and Kt file facades)."""
import os, re, json, sys
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
SRC_DIRS = ["TMessagesProj/src/main/java", "TMessagesProj/src/full/java", "TMessagesProj_App/src/main/java"]
idx = {}
pkg_re = re.compile(r'^\s*package\s+([\w.]+)', re.M)
cls_re = re.compile(r'^(?:public\s+|internal\s+|private\s+|protected\s+|abstract\s+|final\s+|open\s+|data\s+|sealed\s+|enum\s+|annotation\s+|static\s+|inline\s+|value\s+|fun\s+(?=interface))*(?:class|interface|object|enum class|@interface)\s+(\w+)', re.M)
jvmname_re = re.compile(r'@file:JvmName\("(\w+)"\)')
nested_re = re.compile(r'^\s+(?:public\s+|private\s+|protected\s+|internal\s+|static\s+|final\s+|abstract\s+|open\s+|data\s+|sealed\s+|inner\s+|enum\s+)*(?:class|interface|object|enum class)\s+(\w+)', re.M)
HOOK_SOURCES = os.path.join(ROOT, "Tools/maven/com/exteragram/hook/hook-core/1.0.0/hook-core-1.0.0-sources.jar")


def _hook_core_dir():
    import tempfile, zipfile
    d = tempfile.mkdtemp(prefix="hookcore")
    if os.path.exists(HOOK_SOURCES):
        zipfile.ZipFile(HOOK_SOURCES).extractall(d)
    return d


for d in SRC_DIRS + [_hook_core_dir()]:
    base = os.path.join(ROOT, d)
    for dp, dn, fn in os.walk(base):
        for f in fn:
            if not f.endswith((".java", ".kt")):
                continue
            p = os.path.join(dp, f)
            try:
                s = open(p, encoding="utf-8", errors="replace").read()
            except Exception:
                continue
            m = pkg_re.search(s)
            if not m:
                continue
            pkg = m.group(1)
            names = idx.setdefault(pkg, {})
            for c in cls_re.findall(s):
                names.setdefault(c, set())
            stem = f.rsplit(".", 1)[0]
            if f.endswith(".kt"):
                jm = jvmname_re.search(s)
                names.setdefault(jm.group(1) if jm else stem + "Kt", set())
            else:
                names.setdefault(stem, set())
            # nested classes of the file's main class
            main = stem if stem in names else None
            if main:
                for n in nested_re.findall(s):
                    if n != main:
                        names[main].add(n)
out = {p: {c: sorted(v) for c, v in n.items()} for p, n in idx.items()}
json.dump(out, open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "classes.json"), "w"))
print(len(out), "packages", sum(len(v) for v in out.values()), "classes")
