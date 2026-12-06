"""Stand-in for vibe_utils.classes: on the phone it builds real Java classes at runtime (dexmaker), which a computer
cannot do. Here a "Java subclass" is just the Python class, and its Java-side helpers do nothing."""
import java


class Base:
    @classmethod
    def new_java_instance(cls, *a, **k):
        return cls()

    @classmethod
    def new_instance(cls, *a, **k):
        return cls()

    @classmethod
    def _managed_interceptor(cls):
        class _I:
            def __getattr__(self, n):
                return lambda *a, **k: True
        return _I()

    def __init__(self, *a, **k):
        pass

    @property
    def java(self):
        return java.JObject(type(self).__name__)

    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        return java.JMember(f"{type(self).__name__}.{name}")


def java_subclass(*a, **k):
    def deco(c):
        return c
    return deco


def _passthrough(*a, **k):
    if len(a) == 1 and callable(a[0]) and not k:
        return a[0]
    return lambda f=None: f


joverride = jsetmethod = jgetmethod = _passthrough


def jfield(*a, **k):
    return None


def jmvelmethod(*a, **k):
    return lambda *x, **y: None


def jclassbuilder(*a, **k):
    def deco(c):
        return c
    return deco


class PyObj:
    pass


def release_plugin(*a, **k):
    pass


def __getattr__(name):
    return _passthrough
