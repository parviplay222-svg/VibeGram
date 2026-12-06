"""
Loads plugins the way VibeGram does, on this computer, with a Java stand-in that knows the app's real classes.

For every plugin: metadata and validation (same rules as PythonPluginsEngine.validatePluginFromFile), import of the
module, finding the BasePlugin subclass, on_plugin_load, create_settings, the hooks the plugin declares with
stand-in arguments, settings get/set, on_plugin_unload, then a second enable (update / re-enable path).
Prints one line per plugin and the error, if any. Exit code = number of failed plugins (corpus/15_broken_syntax.plugin is broken on purpose).

Usage (Python 3.11, the version the app embeds):
    python3.11 classindex.py
    python3.11 run.py [plugin files...]
"""
import importlib, os, re, shutil, sys, tempfile, traceback

HERE = os.path.dirname(os.path.abspath(__file__))
SDK = os.path.abspath(os.path.join(HERE, "..", "..", "src"))
PLUGINS = sys.argv[1:] or sorted(os.path.join(HERE, "corpus", f) for f in os.listdir(os.path.join(HERE, "corpus")))
sys.path.insert(0, os.path.join(HERE, "fakejava"))
import java  # noqa: E402  (installs the Java import)
sys.path.insert(0, SDK)
import fake_classes  # noqa: E402
import vibe_utils  # noqa: E402
sys.modules["vibe_utils.classes"] = fake_classes
vibe_utils.classes = fake_classes

APP_VERSION = "1.1.5"
VERSION_RE = re.compile(r"^(>=|<=|==|>|<)(.+)$")


def cmp(a, b):
    def part(p):
        m = re.match(r"\d{1,9}", p.strip())
        return int(m.group(0)) if m else 0
    pa, pb = a.split("."), b.split(".")
    for i in range(max(len(pa), len(pb))):
        x = part(pa[i]) if i < len(pa) else 0
        y = part(pb[i]) if i < len(pb) else 0
        if x != y:
            return (x > y) - (x < y)
    return 0


def ok_version(op, have, want):
    c = cmp(have, want)
    return {"==": c == 0, ">": c > 0, "<": c < 0, ">=": c >= 0, "<=": c <= 0}[op]


def major(v):
    m = re.match(r"\s*(\d+)", v or "")
    return int(m.group(1)) if m else 0


def validate(path, sdk_version):
    from vibe_utils.metadata_parser import get_metadata
    md = get_metadata(path)
    pid, name = md.get("id"), md.get("name")
    if not pid or not name:
        raise Exception("Plugin metadata must contain non-empty '__id__' and '__name__'.")
    if not re.match(r"^[a-zA-Z][a-zA-Z0-9_-]{1,31}$", pid):
        raise Exception("bad __id__")
    av = md.get("app_version")
    if av is not None:
        m = VERSION_RE.match(av)
        if not m:
            raise Exception(f"Invalid appVersion: {av}")
        op, target = m.group(1), m.group(2).strip()
        foreign = major(target) >= 10 and major(APP_VERSION) < 10
        if not (foreign or op.startswith("<")) and not ok_version(op, APP_VERSION, target):
            raise Exception(f"Plugin requires app version {av}, but current is {APP_VERSION}")
    sv = md.get("sdk_version")
    if sv is not None:
        m = VERSION_RE.match(sv)
        if not m:
            raise Exception(f"Invalid sdkVersion: {sv}")
    return md


def main():
    import _sdk_version
    started = _sdk_version.__start__()
    print("SDK", _sdk_version.__version__, "start:", started)
    if not started:
        return 99
    import base_plugin
    BasePlugin = base_plugin.BasePlugin
    plugins_dir = tempfile.mkdtemp(prefix="plugins")
    # on the phone the files sit in a folder named plugins
    plugins_dir = os.path.join(plugins_dir, "plugins")
    os.makedirs(plugins_dir)
    sys.path.append(plugins_dir)
    failed = 0
    for path in PLUGINS:
        label = os.path.basename(path)
        step = "metadata"
        try:
            md = validate(path, _sdk_version.__version__)
            pid = md["id"]
            step = "copy"
            target = os.path.join(plugins_dir, pid + ".py")
            shutil.copyfile(path, target)
            importlib.invalidate_caches()
            for rnd in (1, 2):  # install, then enable again (update / app restart)
                sys.modules.pop(pid, None)
                step = f"import#{rnd}"
                BasePlugin._begin_lifecycle(pid)
                module = importlib.import_module(pid)
                step = "find class"
                cls = BasePlugin._findPluginClass(module)
                if cls is None:
                    raise Exception("Could not find a class inheriting from BasePlugin")
                step = "init"
                inst = cls()
                for k in ("id", "name", "description", "author", "version", "icon", "app_version", "sdk_version"):
                    setattr(inst, k, md.get(k, pid if k == "id" else None))
                inst.requirements = []
                step = "on_plugin_load"
                inst.on_plugin_load()
                inst.initialized = inst.enabled = True
                step = "create_settings"
                settings = inst.create_settings() or []
                step = "settings to java"
                import plugin_settings  # noqa
                step = "get/set setting"
                inst.set_setting("vg_test_key", True)
                inst.get_setting("vg_test_key", False)
                step = "hooks"
                J = java.JObject
                for meth, args in (("on_send_message_hook", (0, J("params"))),
                                   ("pre_request_hook", ("TL_test", 0, J("req"))),
                                   ("post_request_hook", ("TL_test", 0, J("res"), None)),
                                   ("on_update_hook", ("TL_updateNewMessage", 0, J("upd"))),
                                   ("on_updates_hook", ("TL_updates", 0, J("upds")))):
                    if meth in type(inst).__dict__:
                        getattr(inst, meth)(*args)
                if "on_app_event" in type(inst).__dict__:
                    inst.on_app_event(base_plugin.AppEvent.START)
                step = "on_plugin_unload"
                inst._invoke_plugin_unload()
                BasePlugin._stop_lifecycle(pid)
                BasePlugin._cleanup(pid)
            print(f"OK    {label}  ({pid}, settings: {len(settings)})")
        except BaseException as e:  # noqa
            failed += 1
            tb = traceback.format_exc().strip().splitlines()
            print(f"FAIL  {label}  at {step}: {type(e).__name__}: {e}")
            for line in tb[-8:]:
                print("        " + line)
    _sdk_version.__stop__()
    return failed


sys.exit(main())
