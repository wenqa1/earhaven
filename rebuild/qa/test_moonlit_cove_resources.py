"""Static checks for the first-party, compiled-in Android theme."""
import json
import re
import unittest

from check import ANDROID, ROOT, android_strings, parity


class MoonlitCoveResources(unittest.TestCase):
    def test_compiled_in_colors_match_canonical_first_party_theme(self):
        original = json.loads((ROOT / "plugins/theme/moonlit-cove.json").read_text(encoding="utf-8"))
        kotlin = (ROOT / ANDROID / "java/com/earhaven/rebuild/MoonlitCoveTokens.kt").read_text(encoding="utf-8")
        self.assertEqual(original["id"], "theme.example.moonlit-cove")
        for appearance in ("light", "dark"):
            with self.subTest(mode=appearance):
                values = re.search(rf"private val {appearance} = MoonlitColors\(([^)]+)\)", kotlin)
                self.assertIsNotNone(values)
                colors = [int(v.strip(), 16) for v in values[1].split(",")]
                self.assertEqual(colors, [int(original[appearance][key][1:], 16)
                                          for key in ("background", "foreground", "accent", "onAccent")])

    def test_six_locales_have_matching_theme_preview_strings(self):
        def strings(folder):
            p = ROOT / ANDROID / "res" / folder / "moonlit_cove_strings.xml"
            return android_strings(p.read_text(encoding="utf-8"))[0]

        base = strings("values")
        self.assertIn("moonlit_cove_preview_hint", base)
        self.assertIn("moonlit_cove_restore", base)
        self.assertTrue(all(key.startswith("moonlit_cove_") for key in base))
        for folder in ("values-en-rGB", "values-ja", "values-ko", "values-zh", "values-b+zh+Hant"):
            with self.subTest(folder=folder):
                self.assertEqual(parity(base, strings(folder)), [])
