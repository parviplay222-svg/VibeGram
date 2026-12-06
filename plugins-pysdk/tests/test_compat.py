# This is the source code of the VibeGram plugins SDK.
#
# Licensed under the GNU GPL v. 3 or later, with the additional terms
# in ADDITIONAL_TERMS.md at the root of the repository.

from __future__ import annotations

import builtins
import os
import sys
import tempfile
import textwrap
import types
import unittest

import stubs

stubs.install()

from vibe_utils import compat  # noqa: E402
from vibe_utils import metadata_parser  # noqa: E402


class CompatNamesTest(unittest.TestCase):
    def test_module_names(self):
        self.assertEqual(compat.translate_module("com.exteragram.messenger.plugins"), "com.vibegram.messenger.plugins")
        self.assertEqual(compat.translate_module("com.exteragram.messenger"), "com.vibegram.messenger")
        self.assertEqual(compat.translate_module("com.exteragram.hook"), "com.exteragram.hook")
        self.assertEqual(compat.translate_module("org.telegram.messenger"), "org.telegram.messenger")

    def test_moved_class(self):
        self.assertEqual(compat.translate_class_names("com.exteragram.messenger.utils.chats.MainMenuHelper$MenuItemInfo"),
                         ["com.vibegram.messenger.drawer.MainMenuHelper$MenuItemInfo"])

    def test_class_names_any_extera_prefix(self):
        self.assertEqual(compat.translate_class_names("com.exteragram.messenger.utils.ExteraLinkHelper"),
                         ["com.vibegram.messenger.utils.ExteraLinkHelper", "com.vibegram.messenger.utils.VibeLinkHelper"])
        self.assertEqual(compat.translate_class_names("com.exteragram.messenger.ExteraConfig$Mode"),
                         ["com.vibegram.messenger.VibeConfig$Mode", "com.vibegram.messenger.ExteraConfig$Mode"])
        self.assertEqual(compat.translate_class_names("com.exteragram.hook.Hook"), ["com.exteragram.hook.Hook"])

    def test_class_names(self):
        self.assertEqual(compat.translate_class_name("com.exteragram.messenger.ExteraConfig"), "com.vibegram.messenger.VibeConfig")
        self.assertEqual(compat.translate_class_name("com.exteragram.messenger.plugins.PluginsController$PluginsEngine"),
                         "com.vibegram.messenger.plugins.PluginsController$PluginsEngine")
        self.assertEqual(compat.translate_class_name("org.telegram.ui.ChatActivity"), "org.telegram.ui.ChatActivity")


class CompatImportTest(unittest.TestCase):
    def setUp(self):
        self.seen = []
        self.saved = builtins.__import__

        def fake_import(name, globals=None, locals=None, fromlist=(), level=0):
            if name.startswith("com.vibegram"):
                self.seen.append((name, tuple(fromlist or ())))
                module = types.ModuleType(name)
                for n in fromlist or ():
                    setattr(module, n, f"<{name}.{n}>")
                return module
            return self.saved(name, globals, locals, fromlist, level)

        builtins.__import__ = fake_import
        compat.install()

    def tearDown(self):
        compat.uninstall()
        builtins.__import__ = self.saved

    def test_old_package_and_renamed_class(self):
        ns = {}
        exec("from com.exteragram.messenger import ExteraConfig, VibeServices", ns)
        self.assertEqual(ns["ExteraConfig"], "<com.vibegram.messenger.VibeConfig>")
        self.assertEqual(ns["VibeServices"], "<com.vibegram.messenger.VibeServices>")
        self.assertIn(("com.vibegram.messenger", ("VibeConfig",)), self.seen)
        self.assertIn(("com.vibegram.messenger", ("VibeServices",)), self.seen)

    def test_any_extera_class_falls_back_to_vibe_name(self):
        # a class missing under its exteraGram name is looked up with the Vibe prefix
        def only_vibe(name, globals=None, locals=None, fromlist=(), level=0):
            if name.startswith("com.vibegram"):
                module = types.ModuleType(name)
                for n in fromlist or ():
                    if n.startswith("Extera"):
                        raise ImportError(n)
                    setattr(module, n, f"<{name}.{n}>")
                return module
            return self.saved(name, globals, locals, fromlist, level)
        compat.uninstall()
        builtins.__import__ = only_vibe
        compat.install()
        ns = {}
        exec("from com.exteragram.messenger.utils import ExteraLinkHelper", ns)
        self.assertEqual(ns["ExteraLinkHelper"], "<com.vibegram.messenger.utils.VibeLinkHelper>")

    def test_unrenamed_extera_name_kept_when_it_exists(self):
        ns = {}
        exec("from com.exteragram.messenger.utils import ExteraSomething", ns)
        self.assertEqual(ns["ExteraSomething"], "<com.vibegram.messenger.utils.ExteraSomething>")

    def test_missing_class_names_the_plugin_import(self):
        def nothing(name, globals=None, locals=None, fromlist=(), level=0):
            if name.startswith("com.vibegram"):
                raise ImportError(name)
            return self.saved(name, globals, locals, fromlist, level)
        compat.uninstall()
        builtins.__import__ = nothing
        compat.install()
        with self.assertRaises(ImportError) as ctx:
            exec("from com.exteragram.messenger import NoSuchThing", {})
        self.assertIn("com.exteragram.messenger", str(ctx.exception))
        self.assertIn("NoSuchThing", str(ctx.exception))

    def test_moved_class_import(self):
        ns = {}
        exec("from com.exteragram.messenger.utils.chats import MainMenuHelper", ns)
        self.assertEqual(ns["MainMenuHelper"], "<com.vibegram.messenger.drawer.MainMenuHelper>")

    def test_other_imports_untouched(self):
        ns = {}
        exec("import json\nfrom os import path", ns)
        self.assertTrue(hasattr(ns["json"], "dumps"))

    def test_sub_package(self):
        ns = {}
        exec("from com.exteragram.messenger.plugins import PluginsController", ns)
        self.assertEqual(ns["PluginsController"], "<com.vibegram.messenger.plugins.PluginsController>")

    def test_install_twice_and_uninstall(self):
        compat.install()
        self.assertTrue(getattr(builtins.__import__, "__vibe_compat_import__", False))
        compat.uninstall()
        self.assertFalse(getattr(builtins.__import__, "__vibe_compat_import__", False))


class MetadataVersionsTest(unittest.TestCase):
    def parse(self, source):
        fd, path = tempfile.mkstemp(suffix=".plugin")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write(textwrap.dedent(source))
        try:
            return metadata_parser.get_metadata(path)
        finally:
            os.remove(path)

    def test_bare_versions_get_an_operator(self):
        md = self.parse('''
            __id__ = "a"
            __name__ = "A"
            __app_version__ = "12.0.0"
            __sdk_version__ = "1.4.6"
        ''')
        self.assertEqual(md["app_version"], ">=12.0.0")
        self.assertEqual(md["sdk_version"], ">=1.4.6")

    def test_min_version_and_numbers(self):
        md = self.parse('''
            __id__ = "b"
            __name__ = "B"
            __version__ = 2
            __min_version__ = 11.12
        ''')
        self.assertEqual(md["app_version"], ">=11.12")
        self.assertEqual(md["version"], "2")

    def test_operator_kept(self):
        md = self.parse('''
            __id__ = "c"
            __name__ = "C"
            __app_version__ = "<= 13.0"
        ''')
        self.assertEqual(md["app_version"], "<=13.0")


if __name__ == "__main__":
    unittest.main()
