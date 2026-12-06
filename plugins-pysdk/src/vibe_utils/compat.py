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
import types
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

# classes that VibeGram keeps in another package (path under the root, same API)
CLASS_MOVES = {
    "utils.chats.MainMenuHelper": "drawer.MainMenuHelper",
}

_TAG = "__vibe_compat_import__"
_original_import = None
_original_jclass = None


def translate_module(name):
    """com.exteragram.messenger.x -> com.vibegram.messenger.x; anything else unchanged."""
    if isinstance(name, str) and (name == OLD_ROOT or name.startswith(OLD_ROOT + ".")):
        return NEW_ROOT + name[len(OLD_ROOT):]
    return name


def renamed(simple_name):
    """ExteraConfig -> VibeConfig. Known renames first; any other class whose name starts with "Extera" gets the
    "Vibe" prefix the same way. Nested classes (A$B) are renamed part by part."""
    def one(part):
        if part in CLASS_RENAMES:
            return CLASS_RENAMES[part]
        if part.startswith("Extera") and len(part) > len("Extera"):
            return "Vibe" + part[len("Extera"):]
        return part
    return "$".join(one(part) for part in simple_name.split("$"))


def candidate_names(simple_name):
    """Names to try for a class asked for by its exteraGram name. A known rename is tried first; for any other
    Extera* name the name as written comes first (the class may have kept it), then the Vibe* one."""
    new = renamed(simple_name)
    if new == simple_name:
        return [simple_name]
    if simple_name.split("$")[0] in CLASS_RENAMES:
        return [new, simple_name]
    return [simple_name, new]


def translate_class_name(name):
    """A full class name, as given to jclass / Class.forName: package and renamed class both translated."""
    names = translate_class_names(name)
    return names[0] if names else name


def translate_class_names(name):
    """All full names to try for a class name, best first (see candidate_names)."""
    if not isinstance(name, str):
        return [name]
    new = translate_module(name)
    if new is name:
        return [name]
    head, dot, tail = new.rpartition(".")
    head, tail = _moved(head, tail)
    return [head + "." + candidate for candidate in candidate_names(tail)]


def _moved(package, simple_name):
    """(new package, class) for a class VibeGram keeps elsewhere; unchanged otherwise."""
    outer, dollar, inner = simple_name.partition("$")
    relative = package[len(NEW_ROOT) + 1:] + "." + outer if package.startswith(NEW_ROOT + ".") else outer
    target = CLASS_MOVES.get(relative)
    if target is None:
        return package, simple_name
    target_package, _, target_class = target.rpartition(".")
    return NEW_ROOT + "." + target_package, target_class + dollar + inner


def _resolve(new_package, item, old_package, globals=None, locals=None):
    """Imports one name from the translated package, trying each candidate name."""
    last_error = None
    new_package, item_name = _moved(new_package, item)
    for candidate in candidate_names(item_name):
        try:
            module = _original_import(new_package, globals, locals, (candidate,), 0)
            return getattr(module, candidate)
        except (ImportError, AttributeError) as error:
            last_error = error
    error = ImportError(f"cannot import name '{item}' from '{old_package}' (looked in '{new_package}')", name=old_package)
    raise error from last_error


def _compat_import(name, globals=None, locals=None, fromlist=(), level=0):
    if level == 0 and isinstance(name, str) and (name == OLD_ROOT or name.startswith(OLD_ROOT + ".")):
        new_name = translate_module(name)
        if not fromlist:
            # "import com.exteragram.messenger.x" binds the top-level "com" package, the same object for the new name
            return _original_import(new_name, globals, locals, fromlist, level)
        # Answer with a module of our own holding exactly what was asked for, under the names the plugin used:
        # nothing is written into the app's Java package, and a class that is missing names the plugin's import.
        result = types.ModuleType(name)
        result.__package__ = name
        for item in fromlist:
            if not isinstance(item, str) or item == "*":
                return _original_import(new_name, globals, locals, fromlist, level)
            result.__dict__[item] = _resolve(new_name, item, name, globals, locals)
        return result
    return _original_import(name, globals, locals, fromlist, level)


setattr(_compat_import, _TAG, True)


def _compat_jclass(name, *args, **kwargs):
    names = translate_class_names(name)
    for candidate in names[:-1]:
        try:
            return _original_jclass(candidate, *args, **kwargs)
        except Exception:
            pass
    return _original_jclass(names[-1], *args, **kwargs)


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
