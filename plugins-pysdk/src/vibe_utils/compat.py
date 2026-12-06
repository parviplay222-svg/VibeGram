# This is the source code of the VibeGram plugins SDK.
#
# Licensed under the GNU GPL v. 3 or later, with the additional terms
# in ADDITIONAL_TERMS.md at the root of the repository.

"""
Plugins written for exteraGram keep working in VibeGram.

VibeGram moved the app's own Java classes from ``com.exteragram.messenger`` to ``com.vibegram.messenger`` and renamed
the few classes whose names carried the brand (``ExteraConfig`` is ``VibeConfig`` now, and so on). A plugin that says
``from com.exteragram.messenger import ExteraConfig`` or ``find_class("com.exteragram.messenger.plugins.PluginsController")``
would fail to import. This module translates those names on the fly:

* ``from com.exteragram.messenger[.sub] import Name`` imports the same class from ``com.vibegram.messenger[.sub]``,
  under the name the plugin asked for;
* ``jclass("com.exteragram.messenger....")`` (and so ``hook_utils.find_class``) looks the class up under its new name.

``com.exteragram.hook`` is not touched: that library is shipped under its original name.
"""

import builtins
import sys

OLD_ROOT = "com.exteragram.messenger"
NEW_ROOT = "com.vibegram.messenger"

# classes renamed together with the package
CLASS_RENAMES = {
    "ExteraConfig": "VibeConfig",
    "ExteraDatabase": "VibeDatabase",
    "ExteraFileHandler": "VibeFileHandler",
    "ExteraHttpClient": "VibeHttpClient",
    "ExteraResources": "VibeResources",
    "ExteraServices": "VibeServices",
}

_TAG = "__vibe_compat_import__"
_original_import = None
_original_jclass = None


def translate_module(name):
    """com.exteragram.messenger.x -> com.vibegram.messenger.x; anything else unchanged."""
    if isinstance(name, str) and (name == OLD_ROOT or name.startswith(OLD_ROOT + ".")):
        return NEW_ROOT + name[len(OLD_ROOT):]
    return name


def translate_class_name(name):
    """A full class name, as given to jclass / Class.forName: package and renamed class both translated."""
    if not isinstance(name, str):
        return name
    new = translate_module(name)
    if new is name:
        return name
    head, dot, tail = new.rpartition(".")
    outer, dollar, inner = tail.partition("$")
    outer = CLASS_RENAMES.get(outer, outer)
    return head + dot + outer + dollar + inner


def _compat_import(name, globals=None, locals=None, fromlist=(), level=0):
    if level == 0 and isinstance(name, str) and (name == OLD_ROOT or name.startswith(OLD_ROOT + ".")):
        new_name = translate_module(name)
        if fromlist:
            asked = list(fromlist)
            mapped = tuple(CLASS_RENAMES.get(n, n) if isinstance(n, str) else n for n in asked)
            module = _original_import(new_name, globals, locals, mapped, level)
            for old, new in zip(asked, mapped):
                if old != new and isinstance(old, str):
                    try:
                        if not hasattr(module, old):
                            setattr(module, old, getattr(module, new))
                    except Exception:
                        pass
            return module
        return _original_import(new_name, globals, locals, fromlist, level)
    return _original_import(name, globals, locals, fromlist, level)


setattr(_compat_import, _TAG, True)


def _compat_jclass(name, *args, **kwargs):
    return _original_jclass(translate_class_name(name), *args, **kwargs)


setattr(_compat_jclass, _TAG, True)


def install():
    """Idempotent: puts the translating import and jclass in place."""
    global _original_import, _original_jclass
    current = builtins.__import__
    if not getattr(current, _TAG, False):
        _original_import = current
        builtins.__import__ = _compat_import
    try:
        import java
        jc = getattr(java, "jclass", None)
        if jc is not None and not getattr(jc, _TAG, False):
            _original_jclass = jc
            java.jclass = _compat_jclass
    except Exception:
        pass
    # SDK modules imported before this point hold the original jclass: point them at the translating one
    for mod_name in ("hook_utils", "android_utils", "client_utils"):
        mod = sys.modules.get(mod_name)
        if mod is not None and _original_jclass is not None and getattr(mod, "jclass", None) is _original_jclass:
            mod.jclass = _compat_jclass


def uninstall():
    global _original_import, _original_jclass
    if getattr(builtins.__import__, _TAG, False) and _original_import is not None:
        builtins.__import__ = _original_import
    _original_import = None
    try:
        import java
        if getattr(getattr(java, "jclass", None), _TAG, False) and _original_jclass is not None:
            java.jclass = _original_jclass
            for mod_name in ("hook_utils", "android_utils", "client_utils"):
                mod = sys.modules.get(mod_name)
                if mod is not None and getattr(mod, "jclass", None) is _compat_jclass:
                    mod.jclass = _original_jclass
    except Exception:
        pass
    _original_jclass = None
