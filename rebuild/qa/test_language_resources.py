"""Catalog and packaging contracts; device selection and audio need native tests."""
import unittest
import xml.etree.ElementTree as ET

from check import ANDROID, ANDROID_NS, IOS, PROJECT, ROOT, android_strings, ios_strings, signature


def read(path):
    return (ROOT / path).read_text(encoding="utf-8-sig")


def android(folder):
    return android_strings(read(ANDROID / "res" / folder / "strings.xml"))[0]


def ios(locale, table="Localizable.strings"):
    return ios_strings(read(IOS / f"{locale}.lproj" / table))


class LanguageResources(unittest.TestCase):
    def assert_format(self, original, translated):
        self.assertEqual(original.keys(), translated.keys())
        for key, value in translated.items():
            self.assertEqual(signature(original[key]), signature(value), key)

    def test_full_catalogs(self):
        for suffix, code in (("zh", "zh-Hans"), ("ja", "ja"), ("ko", "ko")):
            with self.subTest(locale=code):
                self.assert_format(android("values"), android("values-" + suffix))
                self.assert_format(ios("en"), ios(code))

    def test_english_spelling_and_fallback(self):
        default, overrides = android("values"), android("values-en-rGB")
        self.assertTrue(overrides.keys() <= default.keys())
        self.assertTrue(len(overrides) < len(default))
        british = {**default, **overrides}
        self.assert_format(default, british)
        self.assertEqual((default["palette"], british["palette"]), ("Color palette", "Colour palette"))
        self.assertEqual((default["favorites"], british["favorites"]), ("Favorites", "Favourites"))
        self.assertEqual(default["system_language"], british["system_language"])
        base, uk = ios("en"), ios("en-GB")
        self.assert_format(base, uk)
        self.assertEqual((base["settings.palette"], uk["settings.palette"]), ("Color", "Colour"))
        self.assertEqual((base["library.favorites"], uk["library.favorites"]), ("Favorites", "Favourites"))

    def test_android_app_languages(self):
        manifest = ET.fromstring(read(ANDROID / "AndroidManifest.xml"))
        self.assertEqual(manifest.find("application").get(ANDROID_NS + "localeConfig"), "@xml/locale_config")
        config = ET.fromstring(read(ANDROID / "res/xml/locale_config.xml"))
        self.assertEqual(config.tag, "locale-config")
        self.assertCountEqual([node.get(ANDROID_NS + "name") for node in config.findall("locale")],
                              ["zh-Hans", "en-US", "en-GB", "ja", "ko"])

    def test_ios_project_localizations(self):
        project = read(PROJECT / "project.pbxproj")
        self.assertIn("developmentRegion = en;", project)
        for language in ("en", "en-GB", "en-US", "zh-Hans", "ja", "ko"):
            with self.subTest(locale=language):
                table = "InfoPlist.strings"
                self.assertIn("CFBundleDisplayName", ios(language, table))
                self.assertIn(f"{language}.lproj/{table}", project)
                # US English uses the development-language table, not a stale copy.
                if language != "en-US":
                    self.assertIn(f"{language}.lproj/Localizable.strings", project)
