"""Offline Vision receipt diagnostics; no Apple APIs or screenshots."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import native


def row(text="LOCAL_SECRET_WORDS", *, x=36, y=1, confidence=.91, edges=None):
    return {"text": text, "edges": [x, y, x+180, y+18] if edges is None else edges, "confidence": confidence}


def report(*lines):
    return {"dimensions": [1320, 2868], "lines": {"movie.header": list(lines)}}


class VisionDiagnosticsTest(unittest.TestCase):
    def observe(self, payload, status, *, width=400, height=240):
        diagnostic = {}
        with self.assertRaisesRegex(RuntimeError, "^Vision observation rejected: " + status + "$"):
            native.ocr_lines(payload, width, height, "en-US", "FINAL END", diagnostic)
        self.assertEqual(diagnostic["status"], status)
        self.assertNotIn("LOCAL_SECRET_WORDS", json.dumps(diagnostic))
        self.assertNotIn("exact_ending", diagnostic)
        return diagnostic

    def test_report_shapes(self):
        for payload, status in (
            ("LOCAL_SECRET_WORDS", "report-shape"),
            ({"dimensions": [100, 100], "lines": {}}, "image-dimensions"),
            ({"dimensions": [1320, 2868], "lines": {"unexpected": []}}, "crop-label"),
            ({"dimensions": [1320, 2868], "lines": {"movie.header": {"LOCAL_SECRET_WORDS": True}}}, "line-collection"),
            (report(), "line-count"),
            (report(*[row()] * 25), "line-count"),
            (report(["LOCAL_SECRET_WORDS"]), "item-shape"),
            (report({"text": "LOCAL_SECRET_WORDS", "edges": [1, 1, 20]}), "item-shape"),
            (report(row(edges=[0, 1, 2])), "edge-shape"),
            (report(row(edges=[0, True, 1, 2])), "edge-type"),
            (report(row(edges=[0, "LOCAL_SECRET_WORDS", 1, 2])), "edge-type"),
            (report(row(edges=[0, float("inf"), 1, 2])), "edge-nonfinite"),
            (report(row(edges=[0, 1, 10**313, 2])), "number-overflow"),
            (report(row(confidence=True)), "confidence-type"),
            (report(row(confidence=float("nan"))), "confidence-nonfinite"),
            (report(row(confidence=-.1)), "confidence-range"),
            (report(row(confidence=1.001)), "confidence-range"),
            (report(row(["LOCAL_SECRET_WORDS"])), "text-type"),
            (report(row("")), "text-empty"),
            (report(row("LOCAL_SECRET_WORDS" * 20)), "text-size"),
            (report(row(edges=[10, 50, 10, 60])), "horizontal-order"),
            (report(row(edges=[10, 70, 20, 60])), "vertical-order"),
        ):
            with self.subTest(status=status):
                self.observe(payload, status)

    def test_outside_buckets_and_side_counts(self):
        for spill, label in ((.126, "lt-1px"), (.999, "lt-1px"), (1, "lt-4px"), (4, "lt-16px"),
                             (16, "lt-64px"), (64, "ge-64px")):
            with self.subTest(spill=spill):
                candidate = report(row(edges=[-spill, 5, 190, 23]),
                                   row(edges=[9, -spill, 400+spill, 66], confidence=.399),
                                   row(edges=[9, 25, 189, 240+spill]))
                observed = self.observe(candidate, "out-of-crop")
                self.assertEqual(observed, {"status": "out-of-crop", "observations": 3, "outside_count": 3,
                                            "outside_sides": {"left": 1, "right": 1, "top": 1, "bottom": 1},
                                            "largest_spill": label, "outside_high_confidence": 2})

    def test_good_bounds_and_exact_termination(self):
        for lang, ending, title in [
            ("en-US", "FINAL END", ["Part one.", "two", "three", "Final", "eNd."]),
            ("zh-Hant", "歸航燈光", ["夜晚", "松樹", "山路", "歸航", "燈光。"]),
        ]:
            with self.subTest(lang=lang):
                observations = [row(text, y=i*30) for i, text in enumerate(title)]
                observations[0]["edges"] = [-.125, -.125, 400.125, 18]
                observations[-1]["edges"] = [1, 121, 400.125, 240.125]
                observations[1]["confidence"] = .4
                pointless = row("LOCAL_SECRET_WORDS", y=220, confidence=.399)
                receipt = {}
                self.assertEqual(native.ocr_lines(report(*observations, pointless), 400, 240, lang, ending, receipt),
                                 (5, True))
                self.assertEqual(receipt, {"status": "valid", "observations": 6,
                                           "visible_rows": 5, "exact_ending": True})
                self.assertEqual(native.ocr_lines(report(*observations[:-1]), 400, 240, lang, ending), (4, False))
                observations[-1]["text"] += "超" if lang == "zh-Hant" else " Extra"
                self.assertEqual(native.ocr_lines(report(*observations), 400, 240, lang, ending), (5, False))

    def frames(self, observations, *, diagnostics, ending="FINAL END"):
        # verify_frames validates the existing metadata schema; only PNG
        # acquisition and Vision are replaced. Dummy bytes never leave temp.
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            case = "MovieTitleUITests/testEnglishAX5"
            locale = "en-US"
            stem = locale + "-top"
            png, crop = work / "test.png", work / "coords.json"
            png.write_bytes(b"unit-only, not an image")
            crop.write_text(json.dumps({"movie.header": [250, 300, 388, 240]}))
            manifest = {
                "testIdentifier": case, "attachments": [
                    {"suggestedHumanReadableName": stem, "exportedFileName": png.name},
                    {"suggestedHumanReadableName": stem + "-crop", "exportedFileName": crop.name,
                     "isAssociatedWithFailure": False},
                ],
            }
            (work / "manifest.json").write_text(json.dumps([manifest]))

            def output(_binary, _png, coords, vis_locale, timeout):
                self.assertEqual(vis_locale, locale)
                self.assertEqual(json.loads(Path(coords).read_bytes()), {"movie.header": [244, 300, 400, 240]})
                if isinstance(observations, Exception):
                    raise observations
                return observations if isinstance(observations, str) else json.dumps(observations)

            with patch.object(native.phone, "allowed_png", return_value=(png, {})), \
                 patch.object(native.phone, "output", side_effect=output):
                return native.verify_frames(work, case, "DEVICE", locale, ending, work / "vision", work, diagnostics)

    def test_command_and_parser_not_geometry(self):
        for observations, code in [
            (subprocess.TimeoutExpired(["PRIVATE_TEST_PATH"], 30), "vision-command"),
            ('{"LOCAL_SECRET_WORDS":"one","LOCAL_SECRET_WORDS":"two"}', "json-invalid"),
            ("LOCAL_SECRET_WORDS" * 2048, "json-size"),
            (report(row(edges=[5, 6, 800, 80])), "out-of-crop"),
        ]:
            with self.subTest(code=code):
                diagnostics = {}
                with self.assertRaises(RuntimeError) as caught:
                    self.frames(observations, diagnostics=diagnostics)
                self.assertNotIn("PRIVATE_TEST_PATH", str(caught.exception))
                self.assertNotIn("LOCAL_SECRET_WORDS", str(caught.exception))
                self.assertTrue(caught.exception.__cause__ is None)
                self.assertEqual(set(diagnostics), {"top"})
                self.assertEqual(diagnostics["top"]["status"], code)

    def test_frames_still_require_five_visible_rows_and_exact_end(self):
        rows = [row("OTHER CONTENT", y=y) for y in (1, 30, 60, 90)]
        with self.assertRaisesRegex(RuntimeError, "title ending or five visible rows"):
            self.frames(report(*rows[:3], row("FINAL END", y=140)), diagnostics={})
        with self.assertRaisesRegex(RuntimeError, "title ending or five visible rows"):
            self.frames(report(*rows, row("FINAL END EXTRA", y=140)), diagnostics={})
        exact = report(*rows, row("FINAL END", y=140))
        self.assertEqual(set(self.frames(exact, diagnostics={})), {"en-US-top.png"})
        with self.assertRaisesRegex(RuntimeError, "out-of-crop"):
            self.frames(report(*exact["lines"]["movie.header"],
                               row("OTHER CONTENT", edges=[-.2, 30, 30, 40], confidence=.1)), diagnostics={})


if __name__ == "__main__":
    unittest.main()
