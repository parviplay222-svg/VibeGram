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
        self.assertEqual(self.seen[-1], ("com.vibegram.messenger", ("VibeConfig", "VibeServices")))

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
