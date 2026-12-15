"""Static parity for the separately owned player layout resources."""
import unittest

from check import ANDROID, ROOT, android_strings, parity


class PlayerLayoutResources(unittest.TestCase):
    def test_every_variant_has_the_same_player_layout_strings_and_format(self):
        def strings(folder):
            path = ROOT / ANDROID / "res" / folder / "player_layout_strings.xml"
            return android_strings(path.read_text(encoding="utf-8"))[0]

        base = strings("values")
        self.assertTrue(all(key.startswith("player_layout_") for key in base))
        self.assertIn("player_layout_previewing", base)
        for folder in ("values-en-rGB", "values-ja", "values-ko", "values-zh", "values-b+zh+Hant"):
            with self.subTest(folder=folder):
                self.assertEqual(parity(base, strings(folder)), [])
