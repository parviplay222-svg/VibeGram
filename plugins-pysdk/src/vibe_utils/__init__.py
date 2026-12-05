"""Helpers shared by the plugins SDK.

Plugins written for the client this one is based on import these helpers under
their old package name. A small import alias keeps those plugins working: the
old name and every submodule of it resolve to the same modules of this package.
"""
import importlib
import importlib.abc
import importlib.util
import sys

_LEGACY = "extera" + "_utils"


class _LegacyAlias(importlib.abc.MetaPathFinder, importlib.abc.Loader):
    def find_spec(self, fullname, path=None, target=None):
        if fullname == _LEGACY or fullname.startswith(_LEGACY + "."):
            return importlib.util.spec_from_loader(fullname, self)
        return None

    def create_module(self, spec):
        return importlib.import_module(__name__ + spec.name[len(_LEGACY):])

    def exec_module(self, module):
        pass


if not any(isinstance(f, _LegacyAlias) for f in sys.meta_path):
    sys.meta_path.insert(0, _LegacyAlias())
