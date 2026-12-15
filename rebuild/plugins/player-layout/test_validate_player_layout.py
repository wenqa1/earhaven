import hashlib
import json
from pathlib import Path
import subprocess
import sys
import unittest

from validate_player_layout import LIMIT, REQUIRED, display_name, preview, validate

HERE = Path(__file__).parent
SAMPLE = (HERE / "immersive.json").read_bytes()


def encode(value):
    return json.dumps(value, ensure_ascii=False).encode("utf-8")


def render(layout, **settings):
    context = dict(space="wide", direction="ltr", large_text=False,
                   reduced_motion=False, reduced_transparency=False, glass_enabled=True)
    return preview(layout, **(context | settings))


class LayoutTest(unittest.TestCase):
    def rejects(self, path, values):
        for value in values:
            with self.subTest(path=path, value=value):
                candidate = json.loads(SAMPLE)
                obj = candidate
                for key in path[:-1]:
                    obj = obj[key]
                obj[path[-1]] = value
                with self.assertRaises(ValueError):
                    validate(encode(candidate))

    def test_three_presets_and_five_display_locales(self):
        expected = {
            "immersive.json": ("media", ("lyrics", "queue"), "hero"),
            "compact-controls.json": ("identity", ("queue",), "thumb"),
            "lyrics-first.json": ("identity", ("queue",), "card"),
        }
        for file, (first, side, style) in expected.items():
            with self.subTest(file=file):
                layout = validate((HERE / file).read_bytes())
                self.assertEqual(set(dict(layout.names)), {"zh-Hans", "en-GB", "en-US", "ja", "ko"})
                narrow = render(layout, space="compact")
                wide = render(layout)
                self.assertEqual(narrow.main[0], first)
                self.assertEqual(narrow.side, ())
                self.assertEqual(wide.side, side)
                self.assertEqual(wide.artwork, style)
                self.assertTrue(REQUIRED.issubset(narrow.main))
                self.assertTrue(REQUIRED.issubset(wide.main))
                self.assertFalse(set(wide.main).intersection(wide.side))
        lyrics = validate((HERE / "lyrics-first.json").read_bytes())
        self.assertLess(lyrics.compact.index("lyrics"), lyrics.compact.index("media"))
        self.assertIn("lyrics", lyrics.wide_main)
        self.assertEqual(display_name(lyrics, "ja"), "歌詞優先")
        doc = json.loads(SAMPLE)
        doc["name"] = {"en-US": "Sample Fallback"}
        self.assertEqual(display_name(validate(encode(doc)), "en-GB"), "Sample Fallback")

    def test_strict_schema_and_number_types(self):
        self.rejects(["schemaVersion"], [True, "1", 1.0, 0, 2, None, 12345678901])
        self.rejects(["revision"], [False, "2", 1.0, float("inf"), float("nan"), -1, 0, 2147483648])
        self.rejects(["kind"], ["theme", "resource", ["playerLayout"]])
        self.rejects(["id"], ["samples.immersive", "playerlayout.builtin.imposter",
                              "playerlayout.earhaven.imposter", "playerlayout.sample../x",
                              "https://example.invalid", "playerlayout.a." + "x" * 33])

    def test_packaging_boundaries(self):
        limit = SAMPLE.ljust(LIMIT)
        self.assertEqual(validate(limit).sha256, hashlib.sha256(limit).hexdigest())
        for bad in (b"", b"\xf0\x80", b"\xef\xbb\xbf" + SAMPLE, SAMPLE + b"[]",
                    SAMPLE.ljust(LIMIT + 1), SAMPLE[:-3], b"[" * 1800 + b"]" * 1800, b"null",
                    SAMPLE.replace(b"Immersive Cover", br"\ud83d", 1)):
            with self.subTest(length=len(bad), leading=bad[:8]), self.assertRaises(ValueError):
                validate(bad)

    def test_duplicate_keys_after_unescape(self):
        for bad in (SAMPLE.replace(b'"revision":', br'"\u0072evision": 8, "revision":', 1),
                    SAMPLE.replace(b'"side":', br'"s\u0069de": [], "side":', 1),
                    SAMPLE.replace(b'"en-US":', br'"\u0065n-US": "Wrong", "en-US":', 1)):
            with self.assertRaisesRegex(ValueError, "duplicate key"):
                validate(bad)

    def test_names_and_unknown_properties(self):
        self.rejects(["name"], [{"ja": "名前"}, {"en-US": "X", "en": "Y"}, ["name"]])
        self.rejects(["name", "en-US"], ["", "x" * 33, " lead", "trailing ", "a\u202eb",
                                        "blah\u0000", "<style>", "https://example.invalid"])
        for field in ("script", "permissions", "url", "files", "credential", "wallpaper", "transportActions"):
            self.rejects([field], ["external"])
        self.rejects(["style", "artwork"], ["file:///music.mp3", ["hero"], {"type": "hero"}])
        self.rejects(["style", "controls"], ["hide", "position:absolute"])
        self.rejects(["style", "opacity"], [0])
        self.rejects(["layouts", "wide", "footer"], [["transport"]])

    def test_required_slots_stay_in_main_and_cannot_repeat(self):
        self.rejects(["layouts", "compact"], [[], ["media", "identity"], ["media", "transport"],
                     ["identity", "transport"], ["identity", "transport", "media", "media"],
                     ["identity", "transport", "media", {"uri": "file"}],
                     ["identity", "transport", "media", "exit"]])
        self.rejects(["layouts", "wide", "main"], [
            ["media", "lyrics", "queue"], ["media", "identity", "transport", "lyrics"]])
        self.rejects(["layouts", "wide", "side"], [["media"], ["identity"], ["transport"],
                                                   ["lyrics", "lyrics"], ["lyric"]])
        doc = json.loads(SAMPLE)
        doc["layouts"]["wide"]["side"] = []
        self.assertEqual(validate(encode(doc)).wide_side, ())

    def test_digest_pins_the_raw_input(self):
        digest = hashlib.sha256(SAMPLE).hexdigest()
        self.assertEqual(validate(SAMPLE, expected_sha256=digest).sha256, digest)
        with self.assertRaisesRegex(ValueError, "mismatch"):
            validate(SAMPLE + b" ", expected_sha256=digest)
        for bad in ("", digest.upper(), f"{digest}\n", True):
            with self.assertRaises(ValueError):
                validate(SAMPLE, expected_sha256=bad)

    def test_host_preferences_have_priority(self):
        immersive = validate(SAMPLE)
        normal = render(immersive)
        self.assertTrue(normal.use_glass)
        self.assertTrue(normal.animate_chrome)
        self.assertFalse(render(immersive, glass_enabled=False).use_glass)
        self.assertFalse(render(immersive, reduced_transparency=True).use_glass)
        self.assertFalse(render(immersive, reduced_transparency=None).use_glass)
        self.assertFalse(render(immersive, reduced_motion=True).animate_chrome)
        self.assertFalse(render(immersive, reduced_motion=None).animate_chrome)
        compact = validate((HERE / "compact-controls.json").read_bytes())
        self.assertFalse(render(compact).use_glass)
        self.assertFalse(render(compact).animate_chrome)

    def test_default_when_screen_or_accessibility_context_is_unsupported(self):
        layout = validate(SAMPLE)
        for context in (dict(space="unknown"), dict(space=None), dict(large_text=True),
                        dict(large_text=None), dict(direction="rtl"), dict(direction=None)):
            with self.subTest(context=context):
                result = render(layout, **context)
                self.assertTrue(result.fallback)
                self.assertEqual(result.main, ("identity", "transport", "media"))
                self.assertEqual(result.side, ())
                self.assertFalse(result.use_glass)
                self.assertFalse(result.animate_chrome)

    def test_stdin_cli(self):
        cli = [sys.executable, "-B", str(HERE / "validate_player_layout.py")]
        expected = hashlib.sha256(SAMPLE).hexdigest()
        ok = subprocess.run(cli + ["--expect-sha256", expected], input=SAMPLE,
                            capture_output=True, timeout=10)
        self.assertEqual(ok.returncode, 0, ok.stderr)
        self.assertIn(expected.encode(), ok.stdout)
        self.assertIn(b"nothing installed", ok.stdout)
        bad = subprocess.run(cli, input=b'{"script":"DO NOT ECHO"}',
                             capture_output=True, timeout=10)
        self.assertEqual(bad.returncode, 1)
        self.assertEqual(bad.stdout, b"")
        self.assertNotIn(b"DO NOT ECHO", bad.stderr)


if __name__ == "__main__":
    unittest.main()
