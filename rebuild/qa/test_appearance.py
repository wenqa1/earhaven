"""Offline appearance contracts. These guard source declarations, not rendered pixels."""
import csv
import re
import tempfile
import unittest
from pathlib import Path

from appearance_cases import COLORS, STYLES, MODES, cases, write_sheet
from check import ROOT, ANDROID, IOS, android_strings, ios_strings

RES = ROOT / ANDROID / "res"
KT = ROOT / ANDROID / "java/com/earhaven/rebuild"
THEME = KT / "Appearance.kt"
SWIFT = ROOT / IOS


def read(path):
    return path.read_text(encoding="utf-8-sig")


class NativeDeclarations(unittest.TestCase):
    def test_localized_choices(self):
        for folder, locale, index in (("values", "en", 2), ("values-zh", "zh-Hans", 3)):
            android, _ = android_strings(read(RES / folder / "strings.xml"))
            ios = ios_strings(read(SWIFT / f"{locale}.lproj/Localizable.strings"))
            controls = (
                ("glass_frost", "settings.frost", "Frost strength", "磨砂浓度"),
                ("glass_highlight", "settings.edge", "Edge highlight", "边缘高光"),
            )
            for item in COLORS + STYLES + controls:
                with self.subTest(locale=locale, choice=item[2]):
                    self.assertEqual(android[item[0]], item[index])
                    self.assertEqual(ios[item[1]], item[index])
            for reset in (android["glass_reset"], ios["settings.reset"]):
                self.assertIn("glass" if locale == "en" else "玻璃", reset.lower())

    def test_color_seeds_map_to_the_same_palette(self):
        android = re.findall(r"R\.string\.(\w+),\s*Color\(0xFF([a-fA-F0-9]{6})\)", read(THEME))
        ios = re.findall(r"case \.(\w+):\s*rgb = 0x([a-fA-F0-9]{6})", read(SWIFT / "Appearance.swift"))
        self.assertCountEqual(android, [(row[0], row[4]) for row in COLORS])
        self.assertCountEqual(ios, [(row[1].split(".")[1], row[4]) for row in COLORS])

    def test_sliders_and_opaque_overrides(self):
        screen = read(KT / "EarHaven.kt")
        model = read(KT / "MainActivity.kt")
        swift = read(SWIFT / "Appearance.swift")
        effect = screen.split("private fun EffectControl(", 1)[1].split("@Composable", 1)[0]
        self.assertIn("valueRange = 0f..1f", effect)
        # Glass still uses twenty 5% intervals; only the app-volume control opts out.
        self.assertRegex(effect, r"\bsteps:\s*Int\s*=\s*EFFECT_INTERVALS\s*-\s*1\b")
        self.assertRegex(effect, r"\bsteps\s*=\s*steps\b")
        app_volume = screen.split("private fun AppVolumeControl(", 1)[1].split("@Composable", 1)[0]
        self.assertRegex(app_volume, r"\bsteps\s*=\s*0\b")
        for key in ("glass_frost", "glass_highlight"):
            call = re.search(rf"EffectControl\(stringResource\(R\.string\.{key}\)([^)]*)\)", screen)
            self.assertIsNotNone(call, key)
            self.assertNotRegex(call[1], r"\bsteps\s*=")
        self.assertRegex(model, r"\bEFFECT_INTERVALS\s*=\s*20\b")
        self.assertIn("in: 0...1, step: 0.05", swift)
        self.assertIn("if (!enabled) return GlassFinish(1f, 0f, 0f)", read(THEME))
        self.assertIn("accessibilityReduceTransparency", swift)
        self.assertIn("enabled && !reduced", swift)
        self.assertIn(".disabled(!glass.active)", swift)

    def test_glass_reset_is_scoped(self):
        theme = read(THEME)
        self.assertRegex(theme, r"enabled:\s*Boolean\s*=\s*true")
        self.assertRegex(theme, r"frost:\s*Float\s*=\s*0?\.60?f")
        self.assertRegex(theme, r"highlight:\s*Float\s*=\s*0?\.45f")
        model = read(KT / "MainActivity.kt")
        swift = read(SWIFT / "Appearance.swift")
        # Reset must not touch the selected style, color, locale, or player.
        self.assertRegex(model, r"fun resetGlass\(\)\s*\{\s*glass = GlassTuning\(\)\s*saveGlass\(\)\s*\}")
        self.assertRegex(swift, r"func reset\(\)\s*\{\s*enabled = true\s*frost = 0\.60?\s*edge = 0\.45\s*\}")


class SheetTests(unittest.TestCase):
    def test_all_combinations_once(self):
        for platform, extras in (("Android", 7), ("iOS", 8)):
            rows = list(cases(platform))
            matrix = [r[2:5] for r in rows if r[0].startswith("V")]
            self.assertEqual(len(matrix), 36)
            self.assertEqual(set(matrix), {(c[3], s[3], m) for c in COLORS for s in STYLES for m in MODES})
            self.assertEqual(len({row[0] for row in rows}), 36 + extras)
            self.assertEqual(any(row[0] == "F08" for row in rows), platform == "iOS")

    def test_empty_sheet_never_replaces_device_results(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "device.csv"
            write_sheet(path, "Android")
            with path.open(encoding="utf-8-sig", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual(len(rows), 43)
            self.assertTrue(all(r["状态"] == "待测" and not r["证据"] and not r["实测结果"] for r in rows))
            path.write_text("recorded results", encoding="utf-8")
            with self.assertRaises(FileExistsError):
                write_sheet(path, "iOS")
            self.assertEqual(read(path), "recorded results")


if __name__ == "__main__":
    unittest.main()
