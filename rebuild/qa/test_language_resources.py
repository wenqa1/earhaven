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
        for suffix, code in (("zh", "zh-Hans"), ("b+zh+Hant", "zh-Hant"), ("ja", "ja"), ("ko", "ko")):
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
        for folder in ("values-zh", "values-b+zh+Hant", "values-en-rGB", "values-ja", "values-ko"):
            with self.subTest(folder=folder):
                translated = android_strings(read(resources / folder / "webdav_check.xml"))[0]
                self.assert_format(default, translated)
        for folder in ("values", "values-zh", "values-b+zh+Hant", "values-en-rGB", "values-ja", "values-ko"):
            with self.subTest(release_folder=folder):
                self.assertFalse(default.keys() & android(folder).keys())

    def test_android_traditional_chinese_catalog_has_separate_native_labels(self):
        simplified, traditional = android("values-zh"), android("values-b+zh+Hant")
        self.assertEqual((simplified["settings"], traditional["settings"]), ("设置", "設定"))
        self.assertEqual((simplified["system_language"], traditional["system_language"]), ("跟随系统", "跟隨系統"))
        self.assertEqual(traditional["app_name"], "靜聽")
        base = ET.fromstring(read(ANDROID / "res/values/strings.xml"))
        localized = ET.fromstring(read(ANDROID / "res/values-b+zh+Hant/strings.xml"))
        self.assertEqual({n.get("name"): n.attrib for n in base.findall("string")},
                         {n.get("name"): n.attrib for n in localized.findall("string")})

    def test_android_app_languages(self):
        manifest = ET.fromstring(read(ANDROID / "AndroidManifest.xml"))
        self.assertEqual(manifest.find("application").get(ANDROID_NS + "localeConfig"), "@xml/locale_config")
        config = ET.fromstring(read(ANDROID / "res/xml/locale_config.xml"))
        self.assertEqual(config.tag, "locale-config")
        self.assertCountEqual([node.get(ANDROID_NS + "name") for node in config.findall("locale")],
                              ["zh-Hans", "zh-Hant", "en-US", "en-GB", "ja", "ko"])

    def test_ios_project_localizations(self):
        project = read(PROJECT / "project.pbxproj")
        self.assertIn("developmentRegion = en;", project)
        for language in ("en", "en-GB", "en-US", "zh-Hans", "zh-Hant", "ja", "ko"):
            with self.subTest(locale=language):
                table = "InfoPlist.strings"
                self.assertIn("CFBundleDisplayName", ios(language, table))
                self.assertIn(f"{language}.lproj/{table}", project)
                self.assert_format(ios("en"), ios(language))
                self.assertIn(f"{language}.lproj/Localizable.strings", project)

    def assert_ios_variant(self, language, table):
        project = read(PROJECT / "project.pbxproj")
        qualifier = re.escape(language)
        filename = re.escape(table)
        resource = re.search(
            rf'([A-F0-9]{{24}})\s*=\s*\{{[^{{}}]*\bname\s*=\s*"{qualifier}";'
            rf'[^{{}}]*\bpath\s*=\s*"{qualifier}\.lproj/{filename}";', project,
        )
        self.assertIsNotNone(resource, f"{language}: {table} file reference")
        group = re.search(
            rf'\bisa\s*=\s*PBXVariantGroup;\s*children\s*=\s*\(([^)]*)\);\s*name\s*=\s*{filename};',
            project,
        )
        self.assertIsNotNone(group, f"{table} variant group")
        self.assertIn(resource[1], re.findall(r"[A-F0-9]{24}", group[1]))

    def test_ios_us_english_catalog_is_packaged_and_synced(self):
        self.assertEqual(ios("en"), ios("en-US"))
        self.assert_ios_variant("en-US", "Localizable.strings")

    def test_ios_traditional_chinese_catalog_is_packaged_separately(self):
        self.assert_ios_variant("zh-Hant", "InfoPlist.strings")
        self.assert_ios_variant("zh-Hant", "Localizable.strings")
        self.assertEqual(ios("zh-Hant", "InfoPlist.strings")["CFBundleDisplayName"], "靜聽")
        self.assertEqual(ios("zh-Hant")["settings.title"], "外觀與語言")
        self.assertEqual(ios("zh-Hans")["settings.title"], "外观与语言")
