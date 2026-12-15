"""Catalog and packaging contracts; device selection and audio need native tests."""
import re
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

    def test_english_catalogs_and_spelling(self):
        default, british = android("values"), android("values-en-rGB")
        self.assert_format(default, british)
        # Resource attributes (formatted, translatable, etc.) must not drift.
        base_xml = ET.fromstring(read(ANDROID / "res/values/strings.xml"))
        uk_xml = ET.fromstring(read(ANDROID / "res/values-en-rGB/strings.xml"))
        self.assertEqual({n.get("name"): n.attrib for n in base_xml.findall("string")},
                         {n.get("name"): n.attrib for n in uk_xml.findall("string")})
        self.assertEqual((default["palette"], british["palette"]), ("Color palette", "Colour palette"))
        self.assertEqual((default["favorites"], british["favorites"]), ("Favorites", "Favourites"))
        self.assertEqual(default["system_language"], british["system_language"])
        base, uk = ios("en"), ios("en-GB")
        self.assert_format(base, uk)
        self.assertEqual((base["settings.palette"], uk["settings.palette"]), ("Color", "Colour"))
        self.assertEqual((base["library.favorites"], uk["library.favorites"]), ("Favorites", "Favourites"))

    def test_android_debug_webdav_catalogs(self):
        resources = ANDROID.with_name("debug") / "res"
        default = android_strings(read(resources / "values/webdav_check.xml"))[0]
        for folder in ("values-zh", "values-en-rGB", "values-ja", "values-ko"):
            with self.subTest(folder=folder):
                translated = android_strings(read(resources / folder / "webdav_check.xml"))[0]
                self.assert_format(default, translated)
        for folder in ("values", "values-zh", "values-en-rGB", "values-ja", "values-ko"):
            with self.subTest(release_folder=folder):
                self.assertFalse(default.keys() & android(folder).keys())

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
                self.assert_format(ios("en"), ios(language))
                self.assertIn(f"{language}.lproj/Localizable.strings", project)

    def test_ios_us_english_catalog_is_packaged_and_synced(self):
        self.assertEqual(ios("en"), ios("en-US"))
        project = read(PROJECT / "project.pbxproj")
        us_reference = re.search(
            r'([A-F0-9]{24})\s*=\s*\{[^{}]*\bname\s*=\s*"en-US";'
            r'[^{}]*\bpath\s*=\s*"en-US\.lproj/Localizable\.strings";', project,
        )
        self.assertIsNotNone(us_reference)
        catalog_group = re.search(
            r'\bisa\s*=\s*PBXVariantGroup;\s*children\s*=\s*\(([^)]*)\);\s*name\s*=\s*Localizable\.strings;',
            project,
        )
        self.assertIsNotNone(catalog_group)
        self.assertIn(us_reference[1], re.findall(r"[A-F0-9]{24}", catalog_group[1]))
