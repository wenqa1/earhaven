"""Offline protocol tests only: no Simulator, Apple framework or device result."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import ios_video_current as lane

visual, video, intel = lane.visual, lane.video, lane.intel
MARKERS = [name for name, _ in video.SHOTS]
ENV = {"GITHUB_SHA": "a" * 40, "GITHUB_RUN_ID": "345", "GITHUB_RUN_ATTEMPT": "2"}


def geometry(ticket):
    roles = {
        "player.exit": [84, 210, 138, 138], "player.playPause": [516, 2208, 288, 156],
        "player.seek": [84, 1979, 1152, 132], "player.immersiveTitle": [84, 1821, 480, 123],
        "player.mediaFormat": [144, 1719, 75, 42]
    }
    return {"ticket": ticket, "frame": "qa-audio", "roles": {
        role: {"x": x / 3, "y": y / 3, "width": w / 3, "height": h / 3,
               "scale": 3, "viewWidth": 440, "viewHeight": 956}
        for role, (x, y, w, h) in roles.items()}}


class Protocol(unittest.TestCase):
    def setUp(self):
        capture_output = redirect_stdout(io.StringIO())
        capture_output.__enter__()
        self.addCleanup(capture_output.__exit__, None, None, None)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.inputs = self.root / "eh-ios-video-intel-inputs"
        self.out = self.root / lane.CANDIDATE
        self.inputs.mkdir()
        self.out.mkdir()
        self.start(patch.dict(os.environ, ENV | {"GITHUB_OUTPUT": str(self.root / "github-output")}))
        self.hashes = {}
        for name in intel.INPUTS:
            self.hashes[name] = lane.sha(name.encode())
            (self.inputs / name).write_bytes(name.encode())
        self.starts, self.acks, self.movie, self.removed = [], [], [], []
        self.fault = None
        self.platform = self.start(patch.object(lane, "sim", side_effect=self.sim))
        self.clean = self.start(patch.object(visual, "require_clean_home_app"))
        self.install = self.start(patch.object(visual, "install_home_app"))
        self.start(patch.object(visual, "read_editorial_container", side_effect=self.slot))
        self.start(patch.object(visual, "signal", side_effect=self.signal))
        self.start(patch.object(intel, "capture_with_deadline", side_effect=self.scene))
        self.start(patch.object(visual, "calibration_frame", side_effect=lambda p, d: p.read_bytes()))
        self.start(patch.object(visual, "text_areas", side_effect=self.recognize))
        self.start(patch.object(visual, "calibration_pixels", return_value={"contrast": 9.5}))
        self.start(patch.object(lane.subprocess, "check_output", return_value=b"native-pixels"))
        self.start(patch.object(lane, "check_art", return_value={"art": [1] * 6}))
        self.start(patch.object(lane, "projected_art", return_value=b"reference"))
        self.start(patch.object(lane, "decode", return_value=b"decoded"))
        self.masks = self.start(patch.object(lane, "glyphs_and_seek", return_value={"mask": "identical"}))

    def start(self, item):
        self.addCleanup(item.stop)
        return item.start()

    def slot(self, *_):
        if self.fault == "same-slot" and self.starts:
            return self.data
        self.data = self.root / ("slot-" + str(len(self.starts)))
        self.tmp = self.data / "tmp"
        self.tmp.mkdir(parents=True)
        if self.fault == "stale":
            (self.tmp / "qa-stage").write_text("audio")
        return self.data

    def sim(self, operation, device, *args, **kwargs):
        if operation == "launch":
            self.starts.append(args)
            ticket = args[args.index("--qa-editorial-visual") + 1]
            self.ticket = "wrong-ticket" if self.fault == "wrong-ticket" else ticket
            self.stage("started")
        elif operation in ("ui", "status_bar"):
            return
        elif operation == "io":
            self.assertEqual(args[0], "screenshot")
            args[1].write_bytes(b"fake-standalone" if len(self.starts) == 1 else b"fake-return")
            if self.fault == "moved":
                self.stage("pass")
        elif operation == "uninstall":
            self.removed.append(self.data)
        else:
            self.fail("unplanned simulator operation " + operation)

    def stage(self, label):
        (self.tmp / "qa-editorial-stage").write_text(self.ticket + ":" + label)

    def display_wav(self):
        self.stage("qa-audio")
        (self.tmp / "qa-editorial-qa-audio.json").write_text(json.dumps(geometry(self.ticket)))

    def signal(self, path, ticket):
        self.assertEqual(ticket, self.ticket)
        if path.name == "qa-editorial-ready":
            library = self.data / "Library/Application Support/Audio"
            library.mkdir(parents=True)
            for f in self.tmp.glob("QA-*"):
                if f.name != "QA-Mute.mp4" or self.fault == "retained-mute":
                    shutil.copyfile(f, library / f.name)
            if self.fault == "copy":
                (library / lane.WAV).write_bytes(b"broken")
            if len(self.starts) == 1:
                self.display_wav()
            else:
                (self.tmp / "qa-stage").write_text(MARKERS[0])
        else:
            self.assertEqual(path.name, "qa-editorial-ack-qa-audio")
            self.acks.append(ticket)
            self.stage("fail-post-ack" if self.fault == "post-ack" else "pass")
            if len(self.starts) == 2:
                (self.tmp / "qa-stage").write_text("pass")

    def recognize(self, vision, png, dims, rects, work, *, calibration_ocr):
        if self.fault == png.stem:
            raise visual.OCRProofError("mocked missing text")
        for role, crop in visual.calibration_crops(rects, dims).items():
            calibration_ocr[role] = {"text": visual.CAL_TEXT[role], "vision_crop": crop,
                                     "vision_box": rects[role], "confidence": .8}

    def scene(self, device, data, out, work, label, expected, **_):
        if self.fault == label:
            raise RuntimeError("movie rejected")
        self.movie.append((label, expected))
        (out / (label + ".png")).write_bytes(label.encode())
        (self.tmp / "qa-stage").write_text(MARKERS[len(self.movie)])
        if len(self.movie) == 5:
            self.display_wav()

    def drive(self):
        return lane.two_launches("phone", ("app", "reader", "vision"), self.inputs, self.hashes, self.root, self.out)

    def test_exact_product_instrumentation_no_second_import_task(self):
        src, dst = lane.CI.parent / "ios/EarHaven", self.root / "EarHaven"
        shutil.copytree(src, dst)
        lane.instrument(dst)
        text = (dst / "ListeningRoom.swift").read_text()
        self.assertNotIn(".task { await LocalVideoProbe.run", text)
        self.assertEqual(text.count("await EditorialVisualProbe.runCurrentLane("), 1)
        self.assertEqual(text.count("await LocalVideoProbe.run("), 1)
        self.assertEqual(text.count('try await capture("audio")'), 0)
        self.assertIn("playback.hasPausedLyricPosition(6)", text)
        self.assertIn("playback.hasPausedLyricPosition(4)", text)
        self.assertIn('try require(pausedAudio())\n            try stage("audio")', text)
        with self.assertRaises(RuntimeError):
            lane.instrument(src)

    def prepare_lifecycle(self, toolchain=lane.TOOLCHAIN, stopped=True):
        self.out.rename(self.root / "unused")
        fixture = intel.seal(self.inputs, "verified-synthetic-fixtures", intel.INPUTS)
        os.environ["EXPECTED_FIXTURE_MANIFEST"] = fixture
        self.start(patch.object(visual, "calibration_runner", return_value=toolchain))
        self.events = []

        def fake_build(*_):
            self.events.append("build")
            return "app", "reader", "vision"

        def fake_boot(_, *, exact_runtime, exact_model):
            self.assertEqual((exact_runtime, exact_model), ("26-5", "iPhone 17 Pro Max"))
            self.events.append("boot")
            return "phone"

        self.start(patch.object(lane, "build", side_effect=fake_build))
        self.start(patch.object(visual, "boot_phone", side_effect=fake_boot))
        self.shutdown = self.start(patch.object(visual, "shutdown", return_value=stopped))

    def test_native_protocol_build_before_boot_and_strict_seal(self):
        self.prepare_lifecycle()
        lane.capture(self.root)
        self.assertEqual(self.events, ["build", "boot"])
        self.shutdown.assert_called_once_with("phone")
        digest = (self.root / "github-output").read_text().strip().split("=")[1]
        actual = intel.verify(self.out, lane.KIND, lane.LIMITS, digest, os.environ["EXPECTED_FIXTURE_MANIFEST"])
        self.assertEqual(set(actual), set(lane.LIMITS))

    def test_wrong_sdk_never_boots(self):
        self.prepare_lifecycle(lane.TOOLCHAIN | {"simulator_sdk": "18.5"})
        with self.assertRaisesRegex(RuntimeError, "wrong Xcode"):
            lane.capture(self.root)
        self.assertFalse(self.events)

    def test_unconfirmed_shutdown_never_seals(self):
        self.prepare_lifecycle(stopped=False)
        with self.assertRaisesRegex(RuntimeError, "shutdown"):
            lane.capture(self.root)
        self.assertFalse((self.out / "manifest.json").exists())

    def test_two_fresh_runs_preserve_original_five_markers(self):
        waves = self.drive()
        self.assertEqual([s["post_ack_seconds"] for s in waves.values()], [4, 6])
        self.assertEqual(self.install.call_count, 2)
        self.assertEqual(self.clean.call_count, 2)
        self.assertEqual(len(set(self.removed)), 2)
        self.assertNotIn("--qa-local-video", self.starts[0])
        self.assertIn("--qa-local-video", self.starts[1])
        self.assertEqual(len(set(self.acks)), 2)
        self.assertEqual(self.movie, lane.MOVIE)
        self.assertEqual([call.args[-1] for call in self.masks.call_args_list], [4, 6])

    def test_dirty_slot_never_installed_or_removed(self):
        self.clean.side_effect = RuntimeError("dirty")
        with self.assertRaises(RuntimeError):
            self.drive()
        self.install.assert_not_called()
        self.assertFalse(self.removed)

    def test_bad_receipt_no_ack(self):
        self.fault = "wrong-ticket"
        with self.assertRaises(RuntimeError):
            self.drive()
        self.assertFalse(self.acks)
        self.assertEqual(len(self.starts), 1)

    def test_unconfirmed_vision_prevents_video_start(self):
        self.fault = "calibration"
        with self.assertRaises(visual.OCRProofError):
            self.drive()
        self.assertFalse(self.acks)
        self.assertEqual(len(self.starts), 1)
        self.assertFalse((self.out / "calibration.png").exists())

    def test_fresh_video_wav_cannot_reuse_calibration_confirmation(self):
        self.fault = "audio"
        with self.assertRaises(visual.OCRProofError):
            self.drive()
        self.assertEqual(len(self.acks), 1)
        self.assertEqual(self.movie, lane.MOVIE)
        self.assertFalse((self.out / "audio.png").exists())

    def test_first_five_movie_failure_is_terminal(self):
        self.fault = "listen"
        with self.assertRaisesRegex(RuntimeError, "movie rejected"):
            self.drive()
        self.assertEqual(self.movie, lane.MOVIE[:3])
        self.assertEqual(len(self.acks), 1)

    def test_other_failures_never_reach_final_artifact(self):
        for fault in ("same-slot", "stale", "copy", "moved", "post-ack", "retained-mute"):
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as tmp:
                saved = self.root, self.out
                self.root = Path(tmp)
                self.out = self.root / lane.CANDIDATE
                self.out.mkdir()
                self.starts.clear()
                self.movie.clear()
                self.fault = fault
                with self.assertRaises(RuntimeError):
                    self.drive()
                self.assertFalse((self.out / "manifest.json").exists())
                self.root, self.out = saved

    def sealed(self):
        shots = self.drive()
        proof = {"run": intel.identify_run(), "toolchain": lane.TOOLCHAIN, "media": self.hashes, "waves": shots}
        (self.out / "native.json").write_text(json.dumps(proof))
        lane.mark(self.out, lane.STAGE)
        fixture = intel.seal(self.inputs, "verified-synthetic-fixtures", intel.INPUTS)
        candidate = intel.seal(self.out, lane.KIND, lane.LIMITS, fixture)
        os.environ.update(EXPECTED_FIXTURE_MANIFEST=fixture, EXPECTED_CAPTURE_MANIFEST=candidate)
        return self.start(patch.object(video, "screen_matches", return_value=True))

    def test_same_attempt_linux_independence(self):
        oracle = self.sealed()
        lane.verify(self.root)
        self.assertEqual([(c.args[2], c.args[1]) for c in oracle.call_args_list], lane.MOVIE)
        self.assertEqual([c.args[-1] for c in self.masks.call_args_list], [4, 6, 4, 6])
        self.assertTrue((self.root / "eh-ios-video-current-verified/manifest.json").exists())

    def test_linux_detects_cross_attempt(self):
        oracle = self.sealed()
        os.environ["GITHUB_RUN_ATTEMPT"] = "3"
        with self.assertRaisesRegex(RuntimeError, "provenance"):
            lane.verify(self.root)
        oracle.assert_not_called()

    def test_linux_rejects_changed_native_frame(self):
        oracle = self.sealed()
        (self.out / "restored.png").write_bytes(b"substitution")
        with self.assertRaises(RuntimeError):
            lane.verify(self.root)
        oracle.assert_not_called()

    def test_linux_rejects_failed_movie_read(self):
        oracle = self.sealed()
        oracle.side_effect = [True, True, False]
        with self.assertRaisesRegex(RuntimeError, "expanded"):
            lane.verify(self.root)
        self.assertFalse((self.root / "eh-ios-video-current-verified").exists())

    def test_linux_rejects_wrong_glyphs(self):
        self.sealed()
        self.masks.side_effect = [{"title": "a"}, {"title": "different"}]
        with self.assertRaisesRegex(RuntimeError, "different visible title"):
            lane.verify(self.root)
        self.assertFalse((self.root / "eh-ios-video-current-verified").exists())


class PixelRules(unittest.TestCase):
    def test_no_movie_no_flat_band_and_no_missing_transport(self):
        ref = lane.projected_art()
        raw = bytearray(ref)
        raw[180 * 480:] = bytes(168 * 480)
        def fill(data, x, y, width, height, color):
            for row in range(y, y + height):
                start = row * 480 + x * 3
                data[start:start + 3 * width] = bytes(color) * width

        fill(raw, 16, 245, 15, 8, (240, 240, 240))
        with self.assertRaisesRegex(RuntimeError, "transport"):
            lane.check_art(raw, ref)
        fill(raw, 60, 270, 36, 12, (200, 176, 136))
        self.assertEqual(lane.check_art(raw, ref)["art"], [1.0] * 6)
        for band in (video.CYAN, video.ORANGE):
            stale = bytearray(raw)
            fill(stale, 20, 180, 120, 10, band)
            with self.assertRaisesRegex(RuntimeError, "movie bands"):
                lane.check_art(stale, ref)
        fill(raw, 0, 40, 52, 125, (90, 90, 190))
        with self.assertRaisesRegex(RuntimeError, "low-detail"):
            lane.check_art(raw, ref)

    def test_wrong_seek_or_reused_capture_rejected(self):
        rects = {"player.seek": (84, 1979, 1236, 2111),
                 "player.immersiveTitle": (84, 1821, 564, 1944),
                 "player.mediaFormat": (144, 1719, 219, 1761)}

        def rows(_, visit):
            for key in visual.CAL_TEXT:
                l, t, r, b = rects[key]
                row = bytearray(1320 * 3)
                end = l + (r - l) // 4
                row[l * 3:end * 3] = bytes([210]) * ((end - l) * 3)
                for y in range(t, b):
                    visit(1320, 2868, y, row, 3)
            row = bytearray(1320 * 3)
            row[center * 3 - 90:center * 3 + 90] = bytes([200]) * 180
            for y in range(2020, 2030):
                visit(1320, 2868, y, row, 3)

        with patch.object(visual, "thumbnail", side_effect=rows):
            center = 487
            first = lane.glyphs_and_seek(None, rects, 4)
            with self.assertRaisesRegex(RuntimeError, "reused"):
                lane.glyphs_and_seek(None, rects, 6)
            center = 660
            self.assertEqual(lane.glyphs_and_seek(None, rects, 6), first)
            with self.assertRaisesRegex(RuntimeError, "reused"):
                lane.glyphs_and_seek(None, rects, 4)


if __name__ == "__main__":
    unittest.main()
