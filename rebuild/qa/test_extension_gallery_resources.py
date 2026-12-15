"""Ensure the built-in extension gallery has complete six-locale resources."""
import unittest

from check import ANDROID, ROOT, android_strings, parity


class ExtensionGalleryResources(unittest.TestCase):
    def test_six_variants_cover_same_gallery_strings(self):
        def strings(folder):
            p = ROOT / ANDROID / "res" / folder / "extension_gallery_strings.xml"
            return android_strings(p.read_text(encoding="utf-8"))[0]

        english = strings("values")
        required = {"extension_gallery_title", "extension_gallery_scope", "extension_gallery_applied",
                    "extension_gallery_not_applied", "extension_gallery_disable", "extension_gallery_preview_hint"}
        self.assertLessEqual(required, english.keys())
        self.assertTrue(all(key.startswith("extension_gallery_") for key in english))
        for folder in ("values-en-rGB", "values-ja", "values-ko", "values-zh", "values-b+zh+Hant"):
            with self.subTest(folder=folder):
                self.assertEqual(parity(english, strings(folder)), [])
        self.assertEqual(strings("values-b+zh+Hant")["extension_gallery_title"], "內建擴充功能")
