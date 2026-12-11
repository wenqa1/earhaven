from pathlib import Path
import tempfile
import unittest

from resource_checks import check_resources, duplicate_keys, resource_keys


BASE = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">EarHaven</string>
    <string name="nav_feed">Feed</string>
    <plurals name="count_songs">
        <item quantity="one">%d song</item>
    </plurals>
</resources>
"""


def write(directory, name, text):
    path = Path(directory) / name
    path.write_text(text, encoding="utf-8")
    return path


class ResourceCheckTests(unittest.TestCase):
    def build(self, root, zh=BASE):
        values = Path(root) / "values"
        values.mkdir()
        write(values, "strings.xml", BASE)
        write(values, "colors.xml", """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="accent">#FFFFFF</color>
</resources>
""")
        zh_directory = Path(root) / "values-zh"
        zh_directory.mkdir()
        write(zh_directory, "strings.xml", zh)
        return Path(root)

    def test_matching_locale_has_no_problems(self):
        with tempfile.TemporaryDirectory() as directory:
            res = self.build(directory)
            self.assertEqual(check_resources(res), [])

    def test_missing_translation_is_reported(self):
        with tempfile.TemporaryDirectory() as directory:
            res = self.build(directory, zh=BASE.replace('    <string name="nav_feed">Feed</string>\n', ""))
            problems = check_resources(res)
            self.assertTrue(any("missing nav_feed" in problem for problem in problems), problems)

    def test_unknown_key_is_reported(self):
        with tempfile.TemporaryDirectory() as directory:
            res = self.build(directory, zh=BASE.replace("</resources>",
                                                       '    <string name="stray">多余</string>\n</resources>'))
            problems = check_resources(res)
            self.assertTrue(any("unknown stray" in problem for problem in problems), problems)

    def test_shadowing_locale_is_reported(self):
        with tempfile.TemporaryDirectory() as directory:
            res = self.build(directory)
            shadow = res / "values-zh-rCN"
            shadow.mkdir()
            write(shadow, "strings.xml", BASE)
            problems = check_resources(res)
            self.assertTrue(any("values-zh-rCN shadows" in problem for problem in problems), problems)

    def test_duplicate_key_in_one_locale_is_reported(self):
        with tempfile.TemporaryDirectory() as directory:
            res = self.build(directory)
            write(res / "values-zh", "extra.xml", """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="nav_feed">另一个值</string>
</resources>
""")
            problems = check_resources(res)
            self.assertTrue(any("duplicate resource nav_feed" in problem for problem in problems), problems)

    def test_colours_are_not_expected_in_every_locale(self):
        with tempfile.TemporaryDirectory() as directory:
            res = self.build(directory)
            self.assertNotIn("accent", resource_keys(res / "values-zh"))

    def test_plural_and_array_keys_count_as_translatable(self):
        with tempfile.TemporaryDirectory() as directory:
            res = self.build(directory)
            keys = resource_keys(res / "values")
            self.assertIn("count_songs", keys)
            self.assertIn("app_name", keys)


if __name__ == "__main__":
    unittest.main()
