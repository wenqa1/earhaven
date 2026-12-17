"""Offline diagnostics fixtures. None are Apple, playback or accepted evidence."""
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
import zlib

import ios_video_18 as eof
import test_ios_video_18 as setup
import test_ios_video_current as generic

lane, visual, intel = eof.lane, eof.lane.visual, eof.intel
FORMAT, TITLE = visual.FORMAT_ROLE, "player.immersiveTitle"


def request(tmp, lines, role=FORMAT):
    geometry = generic.geometry("a" * 32)
    (tmp / "qa-editorial-qa-audio.json").write_text(json.dumps(geometry))
    dims, rects = visual.geometry(tmp, "qa-audio", geometry["ticket"])
    exact = {"text": "QA-Audio" if role == FORMAT else "WAV", "confidence": .85, "edges": [6, 6, 50, 29]}
    reply = {"dimensions": list(dims), "lines": {role: lines, (TITLE if role == FORMAT else FORMAT): [exact]}}
    with patch.object(visual.subprocess, "check_output", return_value=json.dumps(reply).encode()):
        return visual.text_areas("stub-Vision", tmp / "sample.png", dims, rects, tmp, calibration_ocr={})


def fake_frame(roles, *, stray_title_pixel=False):
    # A valid tiny-on-disk PNG with known bright cores, NOT a device rendering.
    width, height = lane.DIMS
    pixels = bytearray((width * 3 + 1) * height)
    boxes = {}
    for key in (TITLE, FORMAT):
        x, y, w, h = (round(roles[key][k] * 3) for k in ("x", "y", "width", "height"))
        left, top, right, bottom = x + 6, y + 6, x + w - 6, y + h // 2
        boxes[key] = ([left, top, right, bottom], (right - left) * (bottom - top))
        for row in range(top, bottom):
            offset = row * (width * 3 + 1) + 1 + left * 3
            pixels[offset:offset + (right - left) * 3] = bytes([195]) * (right - left) * 3
        if key == TITLE and stray_title_pixel:
            # In the newly admitted vertical context, not the old crop.
            offset = (y - 10) * (width * 3 + 1) + 1 + (x + 10) * 3
            pixels[offset:offset + 3] = bytes([195]) * 3
    def chunk(kind, value):
        return struct.pack(">I", len(value)) + kind + value + struct.pack(">I", zlib.crc32(kind + value))
    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) +
            chunk(b"IDAT", zlib.compress(pixels)) + chunk(b"IEND", b"")), boxes


class FailureReasons(unittest.TestCase):
    def test_title_line_context_keeps_strict_continuous_bounds(self):
        # Geometric replay of the 18.5 calibration, not a native OCR result.
        rects = {TITLE: (84, 1821, 565, 1943), FORMAT: (145, 1719, 220, 1760)}
        crops = visual.calibration_crops(rects, lane.DIMS)
        old = (78, 1815, 571, 1949)
        self.assertEqual(crops[FORMAT], (139, 1713, 226, 1766))
        self.assertEqual(crops[TITLE], (72, 1809, 577, 1955))
        edges = [-0.1040685, 27.4844134, 491.1081151, 128.5155871]
        with self.assertRaises(visual.OCRProofError):
            visual.half_open_ink(edges, old, lane.DIMS, TITLE, 1)
        # The same absolute line fits a fresh, wider crop without clipping.
        dx = old[0] - crops[TITLE][0]
        dy = old[1] - crops[TITLE][1]
        shifted = [edges[0] + dx, edges[1] + dy, edges[2] + dx, edges[3] + dy]

        def project(box):
            return visual.half_open_ink(box, crops[TITLE], lane.DIMS, TITLE, 1)

        self.assertEqual(project(shifted), (77, 1842, 570, 1944))
        # Replay crop-local proposal from exact run 49950793479. Rebase it
        # to a real larger crop; never clamp. This does not replay Vision.
        exact = [6.4563602, 18.1553003, 492.5554942, 135.8447]
        with self.assertRaises(visual.OCRProofError):
            visual.half_open_ink(exact, (72, 1815, 577, 1949), lane.DIMS, TITLE, 1)
        self.assertEqual(project([exact[0], exact[1] + 6, exact[2], exact[3] + 6]), (78, 1833, 565, 1951))
        self.assertEqual(project([-0.00001, 0, 505.00001, 146]), crops[TITLE])
        for bad in (edges, [-0.02, 0, 505, 146], [0, 0, 505.02, 146],
                    [0, -1, 505, 146], [0, 0, 505, 146.02], [1, 0, 1, 2],
                    [float("nan"), 0, 1, 2], [0, 0, float("inf"), 2]):
            with self.subTest(edges=bad), self.assertRaises(RuntimeError):
                project(bad)
        with self.assertRaisesRegex(RuntimeError, "clipped WAV recognition"):
            visual.calibration_crops(rects | {TITLE: (11, 1821, 565, 1943)}, lane.DIMS)
        with self.assertRaisesRegex(RuntimeError, "clipped WAV recognition"):
            visual.calibration_crops(rects | {TITLE: (84, 11, 565, 1943)}, lane.DIMS)
        with self.assertRaisesRegex(RuntimeError, "overlapping WAV recognition"):
            visual.calibration_crops(rects | {FORMAT: (145, 1719, 220, 1805)}, lane.DIMS)

    def test_added_context_cannot_validate_incomplete_title(self):
        exact_box = {"text": "QA", "confidence": .99, "edges": [12, 24, 49, 37]}
        with tempfile.TemporaryDirectory() as tmp, self.assertRaises(visual.OCRProofError) as err:
            request(Path(tmp), [exact_box], role=TITLE)
        self.assertEqual(err.exception.diagnostic["reason"], "vision-wrong-label")

    def test_new_context_cannot_supply_title_ink(self):
        geometry = generic.geometry("a" * 32)
        frame, _ = fake_frame(geometry["roles"], stray_title_pixel=True)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            (path / "qa-editorial-qa-audio.json").write_text(json.dumps(geometry))
            dims, rects = visual.geometry(path, "qa-audio", geometry["ticket"])
            png = path / "mock.png"
            png.write_bytes(frame)
            rows = {role: {"vision_crop": crop, "vision_box": rects[role]}
                    for role, crop in visual.calibration_crops(rects, dims).items()}
            with self.assertRaises(visual.OCRProofError) as err:
                visual.calibration_pixels(png, dims, rects, rows)
            self.assertEqual(err.exception.diagnostic["failed"], ["ink-containment"])
            self.assertEqual(err.exception.diagnostic["role"], TITLE)

    def test_match_gate_unchanged_and_known_reasons_do_not_contain_text(self):
        exact = {"text": "WAV", "confidence": .40, "edges": [6, 6, 50, 29]}
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            request(path, [exact])
            for lines, reason in (
                ([], "vision-no-lines"),
                ([exact | {"confidence": .39}], "vision-below-confidence"),
                ([exact | {"text": "\u9759\u542c"}], "vision-no-latin-token"),
                ([exact, exact], "vision-ambiguous-label"),
                ([exact | {"text": "UNEXPECTED_PRIVATE_TEXT"}], "vision-wrong-label"),
                ([exact | {"edges": [-0.02, 6, 50, 29]}], "vision-box-outside-crop"),
            ):
                with self.subTest(reason=reason), self.assertRaises(visual.OCRProofError) as err:
                    request(path, lines)
                result = err.exception.diagnostic
                self.assertEqual(result["reason"], reason)
                self.assertEqual(result["role"], FORMAT)
                self.assertNotIn("UNEXPECTED", json.dumps(result))

    def test_core_ink_gate_rejects_blank_or_mismatch_with_geometry(self):
        dimensions = lane.DIMS
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            geometry = generic.geometry("a" * 32)
            frame, _ = fake_frame(geometry["roles"])
            sample = folder / "mock.png"
            sample.write_bytes(frame)
            (folder / "qa-editorial-qa-audio.json").write_text(json.dumps(geometry))
            _, rects = visual.geometry(folder, "qa-audio", geometry["ticket"])
            # The positive brightness geometry is separate from this negative
            # detection. Put Vision in a corner well away from the true core.
            crops = visual.calibration_crops(rects, dimensions)
            rows = {role: {"vision_crop": crop,
                           "vision_box": (crop[0], crop[1], crop[0] + 3, crop[1] + 3)}
                    for role, crop in crops.items()}
            with self.assertRaises(visual.OCRProofError) as bad:
                visual.calibration_pixels(sample, dimensions, rects, rows)
            self.assertEqual(bad.exception.diagnostic["reason"], "native-ink-rejected")
            self.assertEqual(bad.exception.diagnostic["failed"], ["ink-overlap"])


class CaptureRejection(unittest.TestCase):
    def setUp(self):
        # Build/boot/playback remain stand-ins. The real wrapper, archive
        # binding, PNG decoder, diagnosis and no-pass gates all execute.
        self.flow = setup.Flow()
        self.flow.setUp()
        self.addCleanup(self.flow.doCleanups)
        self.addCleanup(self.flow.mock.doCleanups)
        sample, self.boxes = fake_frame(generic.geometry("a" * 32)["roles"])
        self.sample = sample

        def sim(operation, device, *args, **kw):
            result = self.flow.mock.sim(operation, device, *args, **kw)
            if operation == "io":
                args[1].write_bytes(sample)
            return result
        self.flow.mock.platform.side_effect = sim
        self.reason = {"reason": "vision-wrong-label", "role": FORMAT, "lines": 1,
                       "above_confidence": 1, "accepted": 1, "best_confidence_milli": 800}

        def reject(*args, **kwargs):
            raise visual.OCRProofError("DO NOT EXPORT UNEXPECTED OCR STRINGS", diagnostic=self.reason)
        visual.text_areas.side_effect = reject

    def test_real_capture_failure_emits_only_same_attempt_fixed_metadata(self):
        with self.assertRaises(visual.OCRProofError):
            eof.capture(self.flow.tmp)
        out = self.flow.out
        self.assertEqual({p.name for p in out.iterdir()}, {"stage.txt", "wav-ocr-rejected.json"})
        raw = (out / "wav-ocr-rejected.json").read_bytes()
        self.assertNotIn(b"DO NOT EXPORT", raw)
        self.assertNotIn(b"QA-Audio", raw)
        report = json.loads(raw)
        self.assertEqual(report["png_sha256"], lane.sha(self.sample))
        self.assertEqual(report["run"], intel.identify_run())
        self.assertEqual(report["cue_seconds"], 4)
        self.assertEqual(report["status"], "rejected-not-preview")
        self.assertEqual(report["ocr"], self.reason)
        for role, (box, count) in self.boxes.items():
            self.assertEqual(report["ink"][role]["bounds_px"], box)
            self.assertEqual(report["ink"][role]["pixel_count"], count)
        self.assertEqual(self.flow.calls, ["build", "boot", "delete"])
        self.assertEqual(len(self.flow.mock.starts), 1)
        self.assertFalse(self.flow.mock.acks)
        self.assertFalse(self.flow.oracle.called)

    def test_unsafe_reason_fields_only_emit_stage(self):
        self.reason["actual_text"] = "UNTRUSTED OCR"
        with self.assertRaises(visual.OCRProofError):
            eof.capture(self.flow.tmp)
        self.assertEqual({p.name for p in self.flow.out.iterdir()}, {"stage.txt"})
        self.assertFalse(self.flow.mock.acks)

    def test_stale_other_attempt_never_exports_diagnosis(self):
        with self.assertRaises(visual.OCRProofError):
            eof.capture(self.flow.tmp)
        out = self.flow.out
        (out / "wav-ocr-rejected.json").rename(self.flow.tmp / "prior")
        with patch.dict(eof.os.environ, GITHUB_RUN_ATTEMPT="99"), self.assertRaisesRegex(RuntimeError, "wrong run"):
            eof.write_ocr_rejection(self.flow.tmp, out, visual.OCRProofError("test", diagnostic=self.reason))
        self.assertEqual({p.name for p in out.iterdir()}, {"stage.txt"})
