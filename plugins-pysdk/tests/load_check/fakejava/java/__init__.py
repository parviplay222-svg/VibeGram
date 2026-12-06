"""A small stand-in for Chaquopy's `java` module, strict about the app's own classes.

Classes of the app (com.vibegram.*, org.telegram.*, com.exteragram.hook.*) resolve only if they exist in the
app's sources (classes.json), the same way they would on a phone; com.exteragram.messenger.* does not exist in
VibeGram, so it fails like it does there. Everything else (android, androidx, java.*, kotlin, ...) resolves to a
permissive stand-in.
"""
import builtins, json, os, sys, types

_IDX = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "classes.json")))
STRICT = ("com.vibegram.", "org.telegram.", "com.exteragram.")
VALUES = {
    "org.telegram.messenger.BuildVars": {"BUILD_VERSION": 12, "BUILD_VERSION_STRING": "1.1.5", "DEBUG_VERSION": False,
                                          "IS_LITE_VERSION": False, "LOGS_ENABLED": False},
    "com.vibegram.messenger.VibeConfig": {"pluginsSafeMode": False},
}
CALLS = []  # (class, member) of everything called, for the report


class JavaException(Exception):
    pass


class NoClassDefFoundError(JavaException):
    pass


class JObject:
    """An instance or a value coming back from Java: any member is there, calling anything works."""
    def __init__(self, name="obj"):
        object.__setattr__(self, "_n", name)

    def __getattr__(self, name):
        if name in ("__name__", "__qualname__"):
            return self._n.rsplit(".", 1)[-1].replace("()", "")
        if name.startswith("__") and name.endswith("__"):
            raise AttributeError(name)
        return JMember(f"{self._n}.{name}")

    def __setattr__(self, k, v):
        object.__setattr__(self, k, v)

    def __call__(self, *a, **k):
        return JObject(f"{self._n}()")

    def __bool__(self):
        return False

    def __iter__(self):
        return iter(())

    def __len__(self):
        return 0

    def __getitem__(self, k):
        return JObject(f"{self._n}[]")

    def __int__(self):
        return 0

    def __float__(self):
        return 0.0

    def __eq__(self, o):
        return self is o

    def __hash__(self):
        return id(self)

    def __str__(self):
        return ""

    def __repr__(self):
        return f"<J {self._n}>"

    def toString(self):
        return ""

    def _num(self, *a):
        return 0

    __or__ = __ror__ = __and__ = __rand__ = __add__ = __radd__ = __sub__ = __rsub__ = _num
    __mul__ = __rmul__ = __xor__ = __lshift__ = __rshift__ = __neg__ = __invert__ = _num

    def __lt__(self, o):
        return False

    __gt__ = __le__ = __ge__ = __lt__

    def __contains__(self, o):
        return False

    def __fspath__(self):
        return "/nonexistent/java"

    def __index__(self):
        return 0

    def hashCode(self):
        return id(self) & 0x7fffffff

    def equals(self, o):
        return self is o


class JMember(JObject):
    def __call__(self, *a, **k):
        CALLS.append(self._n)
        return JObject(f"{self._n}()")


class JClassBase(JObject):
    pass


class JClassObject(JObject):
    """java.lang.Class of a class."""
    def getName(self):
        return self._n

    def getSimpleName(self):
        return self._n.rpartition(".")[2]

    def __str__(self):
        return "class " + self._n

    def __bool__(self):
        return True

    def __eq__(self, o):
        return isinstance(o, JClassObject) and o._n == self._n

    def __hash__(self):
        return hash(self._n)


_classes = {}


def _exists(name):
    pkg, _, cls = name.rpartition(".")
    outer, _, inner = cls.partition("$")
    if outer == "R" and pkg == "org.telegram.messenger":
        return True
    names = _IDX.get(pkg)
    if names is None:
        # maybe nested written with a dot: pkg.Outer.Inner
        ppkg, _, pouter = pkg.rpartition(".")
        if ppkg in _IDX and pouter in _IDX[ppkg] and (outer in _IDX[ppkg][pouter] or True):
            return True
        return False
    if outer not in names:
        return False
    return True


def jclass(name):
    if not isinstance(name, str):
        raise TypeError("jclass needs a str")
    name = name.replace("/", ".")
    if name in _classes:
        return _classes[name]
    if name.startswith(STRICT) and not _exists(name):
        raise NoClassDefFoundError(name)
    values = VALUES.get(name, {})
    cls = type(name.rpartition(".")[2], (JClassBase,), dict(values))
    inst_cls = cls
    # the class object is a Python class so that `class X(SomeJavaClass)` and isinstance work
    meta_inst = cls
    _classes[name] = meta_inst
    meta_inst.__java_name__ = name
    return meta_inst


def _class_getattr(cls, name):
    if name.startswith("__") and name.endswith("__"):
        raise AttributeError(name)
    return JMember(f"{cls.__name__}.{name}")


class _Meta(type):
    def __getattr__(cls, name):
        if name.startswith("__") and name.endswith("__"):
            raise AttributeError(name)
        jn = cls.__dict__.get("__java_name__") or ""
        if name == "TYPE":
            return JClassObject({"Integer": "int", "Character": "char"}.get(cls.__name__, cls.__name__.lower()))
        if name == "class_":
            return JClassObject(jn)
        if name[:1].isupper() and jn:
            pkg, _, outer = jn.rpartition(".")
            outer0 = outer.split("$")[0]
            nested = _IDX.get(pkg, {}).get(outer0)
            if nested is not None and name in nested:
                return jclass(f"{jn}${name}")
            if not jn.startswith(STRICT) and not name.isupper():
                return jclass(f"{jn}${name}")
        return JMember(f"{cls.__name__}.{name}")

    def __call__(cls, *a, **k):
        CALLS.append(cls.__name__ + "()")
        o = JObject(cls.__name__)
        return o

    def __bool__(cls):
        return True

    def getClass(cls):
        return JClassObject(cls.__dict__.get("__java_name__") or cls.__name__)


# rebuild JClassBase with the metaclass
JClassBase = _Meta("JClassBase", (object,), {})


def jclass(name, _jclass_impl=jclass):  # noqa: F811
    if not isinstance(name, str):
        raise TypeError("jclass needs a str")
    name = name.replace("/", ".")
    if name in _classes:
        return _classes[name]
    if name.startswith(STRICT) and not _exists(name):
        raise NoClassDefFoundError(name)
    cls = _Meta(name.rpartition(".")[2], (JClassBase,), dict(VALUES.get(name, {})))
    cls.__java_name__ = name
    _classes[name] = cls
    return cls


def dynamic_proxy(*interfaces):
    return _Meta("DynamicProxy", (JClassBase,), {})


def static_proxy(*a, **k):
    return _Meta("StaticProxy", (JClassBase,), {})


def jarray(t):
    return lambda values=(): list(values)


def cast(t, o):
    return o


def detach():
    pass


def Override(*a, **k):
    if a and callable(a[0]) and len(a) == 1 and not k:
        return a[0]
    return lambda f: f


method = constructor = Override
jint = jlong = jboolean = jfloat = jdouble = jbyte = jshort = jchar = int
jvoid = None


# ---- Chaquopy's Java import: a `from x.y import Z` that Python cannot satisfy is looked up as the class x.y.Z
_original_import = builtins.__import__


def _import_override(name, globals=None, locals=None, fromlist=None, level=0):
    try:
        return _original_import(name, globals, locals, fromlist, level)
    except ImportError as e:
        if not fromlist or level:
            raise
        module = types.ModuleType(name)
        for n in fromlist:
            if n == "*":
                raise
            try:
                setattr(module, n, jclass(f"{name}.{n}"))
            except NoClassDefFoundError:
                raise ImportError(f"No module named '{name}'" if not _exists_pkg(name) else
                                  f"cannot import name '{n}' from '{name}'") from None
        return module


def _exists_pkg(name):
    return any(p == name or p.startswith(name + ".") for p in _IDX) or not name.startswith(STRICT)


builtins.__import__ = _import_override
