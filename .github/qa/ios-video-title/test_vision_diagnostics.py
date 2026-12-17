"""Offline Vision receipt diagnostics; no Apple APIs or screenshots."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

import native


def row(text="LOCAL_SECRET_WORDS", *, x=36, y=1, confidence=.91, edges=None):
    return {"text": text, "edges": [x, y, x+180, y+18] if edges is None else edges, "confidence": confidence}


def report(*lines):
    return {"dimensions": [1320, 2868], "lines": {"movie.header": list(lines)}}


class IndependentLocaleProbeTest(unittest.TestCase):
    def test_negative_first_locale_cannot_seal_and_other_locale_continues(self):
        verified, english, traditional = {}, {}, {}
        with patch("native.verify_frames", side_effect=[
                native.UnverifiedTitlePixels("unverified"), {"zh-Hant-top.png": b"native"}]) as verify:
            for checks in (english, traditional):
                native.record_pixels(True, verified, checks, verify)
        self.assertEqual(verify.call_count, 2)
        self.assertEqual(english, {"pixels_passed": False})
        self.assertEqual(traditional, {"pixels_passed": True})
        self.assertEqual(verified, {"zh-Hant-top.png": b"native"})

    def test_damaged_inputs_original_export_and_uninstrumented_still_stop(self):
        for scene, err in ((False, native.UnverifiedTitlePixels("unverified")),
                           (True, RuntimeError("bad attachment")),
                           (True, OSError("export failed"))):
            with self.subTest(scene=scene, err=err):
                checked, originals = {}, {}
                with self.assertRaises(type(err)):
                    native.record_pixels(scene, originals, checked, Mock(side_effect=err))
                self.assertEqual(originals, {})
                self.assertEqual(checked.get("pixels_passed"), False if not scene else None)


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
                pointless = row("LOCAL_SECRET_WORDS", y=1, confidence=.399)
                receipt = {}
                self.assertEqual(native.ocr_lines(report(*observations, pointless), 400, 240, lang, ending, receipt),
                                 (5, True))
                self.assertEqual(receipt, {"status": "valid", "observations": 6,
                                           "visible_rows": 5, "exact_ending": True})
                self.assertEqual(native.ocr_lines(report(*observations[:-1]), 400, 240, lang, ending), (4, False))
                observations[-1]["text"] += "超" if lang == "zh-Hant" else " Extra"
                self.assertEqual(native.ocr_lines(report(*observations), 400, 240, lang, ending), (5, False))

    def frames(self, observations, *, diagnostics, ending="FINAL END", locale="en-US", tails=(), retry=None):
        # Replace only image acquisition and Vision. Keep the real manifest,
        # frame ordering, bounds, original PNG bytes and retry decisions.
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            case = "MovieTitleUITests/" + next(method for lang, method, *_ in native.CASES if lang == locale)
            entries, frames = [], {}
            for i, value in enumerate((observations, *tails)):
                stem = locale + ("-top" if not i else f"-tail-{i}")
                png, crop = work / (stem + ".png"), work / (stem + "-crop.json")
                png.write_bytes(b"unit-only, not an image")
                crop.write_text(json.dumps({"movie.header": [250, 300, 388, 240]}))
                entries.extend([
                    {"suggestedHumanReadableName": stem, "exportedFileName": png.name},
                    {"suggestedHumanReadableName": stem + "-crop", "exportedFileName": crop.name,
                     "isAssociatedWithFailure": False},
                ])
                frames[stem] = value
            manifest = {"testIdentifier": case, "attachments": entries}
            (work / "manifest.json").write_text(json.dumps([manifest]))

            def output(_binary, png, coords, vis_locale, *flags, timeout):
                self.assertEqual(vis_locale, locale)
                self.assertEqual(Path(png), Path(coords).with_suffix(".png"))
                self.assertEqual(json.loads(Path(coords).read_bytes()), {"movie.header": [244, 300, 400, 240]})
                value = frames[Path(coords).stem]
                if flags:
                    self.assertEqual(flags, ("--left-guard",))
                    self.assertIsNotNone(retry, "unexpected guarded retry")
                    value = retry.pop(Path(coords).stem)
                if callable(value):
                    value = value(png, coords)
                if isinstance(value, Exception):
                    raise value
                return value if isinstance(value, str) else json.dumps(value)

            def allowed_png(_work, _case, name, _device):
                return work / (name + ".png"), {}

            with patch.object(native.phone, "allowed_png", side_effect=allowed_png), \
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

    def test_only_guarded_boxes_count_for_both_locales(self):
        for lang, _, _, ending in native.CASES:
            # Native failure shape: 14 observations, 6 subpixel left
            # overflows, all high confidence; no captured text is used.
            initial = [row(x=-.999 if i < 6 else 12, y=i*24) for i in range(7)]
            initial += [row(x=205, y=i*24) for i in range(7)]
            guarded = [row(x=native.LEFT_GUARD-.125, y=i*30, confidence=.4) for i in range(4)]
            guarded.append(row(ending, x=native.LEFT_GUARD+8, y=150))
            for response, rows, exact in (
                (report(*guarded), 5, True),
                (report(*guarded[1:]), 4, True),
                (report(*guarded[:-1], row(x=30, y=150)), 5, False),
            ):
                with self.subTest(locale=lang, rows=rows, exact=exact):
                    receipt = {}
                    stem = lang + "-top"
                    retry = {stem: response}

                    def run():
                        return self.frames(report(*initial), diagnostics=receipt, locale=lang, ending=ending, retry=retry)

                    if rows == 5 and exact:
                        self.assertEqual(run(), {stem + ".png": b"unit-only, not an image"})
                    else:
                        with self.assertRaisesRegex(RuntimeError, "title ending or five visible rows"):
                            run()
                    self.assertEqual(retry, {})
                    self.assertEqual(receipt["top"]["visible_rows"], rows)
                    self.assertIs(receipt["top"]["exact_ending"], exact)
                    self.assertEqual(receipt["top"]["left_guard_retry"],
                                     {"status": "out-of-crop", "observations": 14, "outside_count": 6,
                                      "outside_high_confidence": 6, "outside_sides": {"left": 6},
                                      "largest_spill": "lt-1px"})
                    self.assertNotIn("LOCAL_SECRET_WORDS", json.dumps(receipt))

    def test_no_retry_for_unsupported_or_mixed_spills(self):
        for bad in (row(x=-1), row(x=-.126, confidence=.399), row(edges=[-.4, 2, 6, 3]),
                    row(edges=[-.3, -1, 14, 15]), row(edges=[1, 2, 400.126, 18]),
                    row(edges=[1, 2, 300, 240.126]), row(y=-.126)):
            with self.subTest(edges=bad["edges"]):
                with self.assertRaisesRegex(RuntimeError, "out-of-crop"):
                    self.frames(report(bad), diagnostics={})
                with self.assertRaisesRegex(RuntimeError, "out-of-crop"):
                    self.frames(report(row(x=-.5), bad), diagnostics={})

    def test_never_count_guard_pixels_or_retry_twice(self):
        pad = native.LEFT_GUARD
        for box, status in [
            ([pad-.126, 1, pad+60, 22], "out-of-crop"),
            ([pad+10, 1, pad+400.126, 22], "out-of-crop"),
            ([pad+10, -.126, pad+90, 22], "out-of-crop"),
            ([pad+10, 1, pad+90, 240.126], "out-of-crop"),
            ([0, 1, pad, 22], "offscreen"),
            ([pad-.12, 1, pad-.1, 22], "offscreen"),
            ([pad+400, 1, pad+400.1, 22], "offscreen"),
            ([pad+10, -.12, pad+120, 0], "offscreen"),
            ([pad+10, 240, pad+90, 240.1], "offscreen"),
        ]:
            with self.subTest(box=box):
                diagnostics = {}
                with self.assertRaisesRegex(RuntimeError, status):
                    self.frames(report(row(x=-.126)), diagnostics=diagnostics,
                                retry={"en-US-top": report(row("FINAL END", edges=box))})
                self.assertEqual(diagnostics["top"]["status"], status)
                self.assertNotIn("visible_rows", diagnostics["top"])
                self.assertNotIn("exact_ending", diagnostics["top"])

    def test_terminal_frame_only_unique_and_unambiguous(self):
        for lang, _, _, ending in native.CASES:
            scroll = report(*[row(y=i*30) for i in range(4)], row(ending, y=130))
            head, tail = ("FINAL HARBOR", "WORDS") if lang == "en-US" else ("最後一盞", "歸航燈光")
            a, b = row(head, y=30), row(tail, y=90)
            good = report(a, b)
            for bad in (report(row(ending + "2")), report(row(ending + "別")), report(row(ending + "…")),
                        report(row(ending + "...")), report(row(ending), row(ending, y=80)), report(a),
                        report(a, row(y=55, confidence=.399), b), report(a, b, row(y=120, confidence=.1)),
                        report(a, b, row(x=215, y=90, confidence=.1))):
                with self.subTest(lang=lang, end=bad):
                    with self.assertRaisesRegex(RuntimeError, "title ending or five visible rows"):
                        self.frames(scroll, locale=lang, ending=ending, diagnostics={}, tails=(good, bad))
            if lang == "en-US":
                with self.assertRaisesRegex(RuntimeError, "title ending or five visible rows"):
                    self.frames(scroll, locale=lang, ending=ending, diagnostics={}, tails=(report(row("PRE" + ending)),))
            self.assertEqual(len(self.frames(scroll, locale=lang, ending=ending, diagnostics={}, tails=(good,))), 2)
            self.assertEqual(len(self.frames(scroll, locale=lang, ending=ending, diagnostics={}, tails=(good, good))), 3)
            # No combining partial frames to reach the five-row minimum.
            with self.assertRaisesRegex(RuntimeError, "title ending or five visible rows"):
                self.frames(good, locale=lang, ending=ending, diagnostics={}, tails=(good, good))

    def test_guard_cannot_substitute_image_or_coordinates(self):
        guarded = report(*[row(y=i*30) for i in range(4)], row("FINAL END", y=130))
        for which in (0, 1):
            with self.subTest(which=which):
                def change(png, coords):
                    Path((png, coords)[which]).write_bytes(b"replaced")
                    return guarded

                with self.assertRaisesRegex(RuntimeError, "title input changed"):
                    self.frames(report(row(x=-.5)), diagnostics={}, retry={"en-US-top": change})

    def test_no_row_from_context_sliver_or_nonletters(self):
        for box in ([.2, 8, 6, 30], [395, 1, 399, 25], [2, -.12, 200, .05], [53, 33, 53.1, 65]):
            with self.subTest(box=box):
                self.observe(report(row(edges=box)), "no-visible-pixel")
        for empty in (" ", "…", "---"):
            with self.subTest(text=empty):
                first = [row(y=i*30) for i in range(3)]
                with self.assertRaisesRegex(RuntimeError, "title ending or five visible rows"):
                    self.frames(report(*first, row(empty, y=110), row("FINAL END", y=135)), diagnostics={})

    def test_guarded_template_uses_native_crop_not_neighbor_pixels(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(native.phone, "output"):
            work = Path(tmp)
            native.vision(work)
            source = (work / "TitleVision.swift").read_text()
            self.assertEqual(source.count("image.cropping(to: rect)"), 1)
            self.assertIn("let pad = " + str(native.LEFT_GUARD), source)
            self.assertIn("canvas.setFillColor(red: 0, green: 0, blue: 0, alpha: 1)", source)
            self.assertIn("canvas.draw(visible, in: CGRect(x: CGFloat(pad), y: 0,", source)
            self.assertIn("padded.width == visible.width + pad, padded.height == visible.height", source)
            self.assertIn("observations.count <= 24", source)
            self.assertNotIn(".prefix(", source)
            self.assertIn("request.usesLanguageCorrection = false", source)


if __name__ == "__main__":
    unittest.main()
