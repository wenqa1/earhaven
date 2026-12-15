import json
import unittest
from pathlib import Path

from validate_theme import LIMIT, validate

SAMPLE = Path(__file__).with_name("moonlit-cove.json").read_bytes()


class ThemeTest(unittest.TestCase):
    def check_field(self, path, *values):
        for value in values:
            with self.subTest(path=path, value=value):
                doc = json.loads(SAMPLE)
                target = doc
                for key in path[:-1]:
                    target = target[key]
                target[path[-1]] = value
                with self.assertRaises(ValueError):
                    validate(json.dumps(doc).encode())

    def test_sample_and_styles(self):
        doc = validate(SAMPLE)
        self.assertEqual(doc["name"]["zh-Hans"], "月光湾")
        for style in ("mist", "recordRoom", "minimal"):
            doc["style"] = style
            self.assertEqual(validate(json.dumps(doc).encode()), doc)

    def test_input_boundary(self):
        validate(SAMPLE.ljust(LIMIT))
        for raw in (b"", b"\xff", b"\xef\xbb\xbf" + SAMPLE, SAMPLE + b"{}",
                    SAMPLE.ljust(LIMIT + 1), b"[" * 1700 + b"]" * 1700):
            with self.assertRaises(ValueError):
                validate(raw)

    def test_duplicate_even_if_escaped(self):
        forged = SAMPLE.replace(b'"accent":', br'"\u0061ccent":"#000000","accent":', 1)
        with self.assertRaisesRegex(ValueError, "duplicate key"):
            validate(forged)

    def test_no_extras_or_missing_modes(self):
        for key in ("permissions", "script", "url", "language", "glass", "media"):
            self.check_field([key], None)
        self.check_field(["dark", "asset"], "cover.png")
        self.check_field(["name", "en-US"], "Other")
        doc = json.loads(SAMPLE)
        del doc["dark"]
        with self.assertRaises(ValueError):
            validate(json.dumps(doc).encode())

    def test_types_and_identity(self):
        self.check_field(["schemaVersion"], True, 1.0, 2, "1", None)
        self.check_field(["kind"], "source", {})
        self.check_field(["style"], "custom", [])
        self.check_field(["id"], "pine", "theme.foo../bar", "https://example.invalid")
        self.check_field(["name", "en"], "", "x" * 33, "a\u202eb", "<style>", " trailing ")

    def test_opaque_colors_and_contrast(self):
        self.check_field(["light", "foreground"], "#fff", "#FF000000", 0, "#F1F7F7")
        self.check_field(["dark", "accent"], "#0C202A")
        self.check_field(["dark", "onAccent"], "#80D5D4")
        self.check_field(["dark"], json.loads(SAMPLE)["light"])

    def test_contrast_is_not_rounded_up(self):
        doc = json.loads(SAMPLE)
        doc["light"].update(background="#FFFFFF", accent="#767676")
        validate(json.dumps(doc).encode())
        doc["light"]["accent"] = "#777777"
        with self.assertRaisesRegex(ValueError, "low contrast"):
            validate(json.dumps(doc).encode())
