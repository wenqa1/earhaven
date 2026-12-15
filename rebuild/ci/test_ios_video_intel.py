"""Host-only same-attempt provenance and unchanged classifier guards."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import ios_local_video_smoke as video
import ios_video_intel as split


class IntelProofTests(unittest.TestCase):
    def setUp(self):
        stage = tempfile.TemporaryDirectory()
        self.addCleanup(stage.cleanup)
        self.root = Path(stage.name)
        self.scope = patch.dict(os.environ, {"GITHUB_SHA": "a" * 40, "GITHUB_RUN_ID": "42", "GITHUB_RUN_ATTEMPT": "3"})
        self.scope.start()
        self.addCleanup(self.scope.stop)

    def inputs(self):
        self.bundle = self.root / "fixtures"
        self.bundle.mkdir()
        for name in split.INPUTS:
            (self.bundle / name).write_bytes(name.encode("ascii"))
        return split.seal(self.bundle, "verified-synthetic-fixtures", split.INPUTS)

    def test_exact_only(self):
        sha = self.inputs()
        self.assertEqual(set(split.verify(self.bundle, "verified-synthetic-fixtures", split.INPUTS, sha)), set(split.INPUTS))
        with self.assertRaisesRegex(RuntimeError, "digest mismatch"):
            split.verify(self.bundle, "verified-synthetic-fixtures", split.INPUTS, "b" * 64)

    def test_previous_run_attempt_and_different_head_never_pass(self):
        sha = self.inputs()
        for field, value in (("GITHUB_RUN_ID", "43"), ("GITHUB_RUN_ATTEMPT", "4"), ("GITHUB_SHA", "b" * 40)):
            with self.subTest(field=field), patch.dict(os.environ, {field: value}):
                with self.assertRaisesRegex(RuntimeError, "provenance"):
                    split.verify(self.bundle, "verified-synthetic-fixtures", split.INPUTS, sha)

    def test_changed_missing_additional_and_linked_members(self):
        sha = self.inputs()
        with self.assertRaisesRegex(RuntimeError, "unexpected transported"):
            (self.bundle / "unlisted.txt").touch()
            split.verify(self.bundle, "verified-synthetic-fixtures", split.INPUTS, sha)
        (self.bundle / "unlisted.txt").unlink()
        media = self.bundle / "QA-Film.mp4"
        genuine = media.read_bytes()
        with self.assertRaisesRegex(RuntimeError, "provenance"):
            media.write_bytes(b"changed")
            split.verify(self.bundle, "verified-synthetic-fixtures", split.INPUTS, sha)
        media.unlink()
        with self.assertRaisesRegex(RuntimeError, "unexpected transported"):
            split.verify(self.bundle, "verified-synthetic-fixtures", split.INPUTS, sha)
        alternative = self.root / "external.mp4"
        alternative.write_bytes(genuine)
        media.symlink_to(alternative)
        with self.assertRaisesRegex(RuntimeError, "linked"):
            split.verify(self.bundle, "verified-synthetic-fixtures", split.INPUTS, sha)

    def test_shared_thresholds_apply_with_either_rgb_reader(self):
        frame = bytearray(160 * 3 * 348)
        for row in range(45, 92):
            frame[row * 480:(row + 1) * 480] = bytes(video.CYAN) * 160
        frame = bytes(frame)
        with patch.object(video, "decode", return_value=frame) as ffmpeg:
            self.assertTrue(video.screen_matches(Path("input.png"), video.CYAN, "cyan"))
            self.assertEqual(ffmpeg.call_count, 1)
            self.assertTrue(video.screen_matches(Path("input.png"), video.CYAN, "cyan", read_rgb=lambda _: frame))
            self.assertFalse(video.screen_matches(Path("input.png"), video.ORANGE, "orange", read_rgb=lambda _: frame))
            self.assertFalse(video.screen_matches(Path("input.png"), None, "listen", read_rgb=lambda _: frame))
            self.assertEqual(ffmpeg.call_count, 1)

    def test_no_delivery_on_independent_ffmpeg_failure(self):
        candidate = self.root / "eh-ios-video-intel-candidate"
        candidate.mkdir()
        for name in split.CAPTURES:
            (candidate / name).write_bytes(name.encode("ascii") if name != "stage.txt" else b"pass: iOS 18.5 baseline; mock")
        fixture = "a" * 64
        capture = split.seal(candidate, "native-intel-ios18-samples", split.CAPTURES, fixture)
        with patch.dict(os.environ, {"EXPECTED_FIXTURE_MANIFEST": fixture, "EXPECTED_CAPTURE_MANIFEST": capture}), \
                patch.object(video, "screen_matches", return_value=False) as verify:
            with self.assertRaisesRegex(RuntimeError, "independent FFmpeg check"):
                split.verify_pixels(self.root)
        verify.assert_called_once_with(candidate / "cyan.png", video.CYAN, "cyan")
        self.assertFalse((self.root / "eh-ios-video-intel-verified").exists())


    @staticmethod
    def diagnostic_rgb(left_count):
        height = 348
        data = bytearray(height * 160 * 3)

        def fill(left, right, low, high, until, value):
            places = [(x, y) for y in range(int(low * height), int(high * height)) for x in range(left, right)]
            for x, y in places[:until]:
                index = 3 * (y * 160 + x)
                data[index:index + 3] = bytes(value)

        fill(12, 30, .21, .31, left_count, (50, 70, 120))
        fill(130, 148, .21, .31, 181, (50, 70, 120))
        fill(12, 148, .52, .94, 49, (255, 255, 255))
        return bytes(data)

    def test_legacy_audio_thresholds_report_exact_strict_bounds(self):
        for left, passed in [(180, False), (181, True)]:
            with self.subTest(left=left):
                stats = split.audio_thresholds(self.diagnostic_rgb(left))
                self.assertEqual(stats["thresholds"]["left_sky_pixels"],
                                 {"measured": left, "rule": ">", "threshold": 180, "met": passed})
                self.assertEqual(stats["thresholds"]["right_sky_pixels"]["measured"], 181)
                self.assertEqual(stats["thresholds"]["lower_bright_pixels"]["measured"], 49)
                self.assertEqual(stats["original_match"], passed)

    def test_audio_rejection_stays_a_failure_without_acknowledgment(self):
        data = self.root / "data"
        output = self.root / "out"
        (data / "tmp").mkdir(parents=True)
        output.mkdir()
        (data / "tmp" / "qa-stage").write_text("audio")
        inspected = []

        def screenshot(*args, **kwargs):
            self.assertEqual(args[0:3], ("io", "test-device", "screenshot"))
            args[3].write_bytes(b"synthetic observer stub")
            inspected.append(args[3])

        def broken_diagnostic(png):
            self.assertEqual(png, inspected[-1])
            raise RuntimeError("irrelevant diagnostic failure")

        with patch.object(video, "SHOTS", [("audio", None)]), patch.object(video, "sim", side_effect=screenshot), \
                patch.object(video.time, "sleep"), patch.object(video, "screen_matches", return_value=False), \
                self.assertRaisesRegex(RuntimeError, "visible frame did not match marker"):
            video.observe("test-device", data, output, self.root, on_rejected_audio=broken_diagnostic)
        self.assertEqual(len(inspected), 4)
        self.assertFalse((data / "tmp" / "qa-ack-audio").exists())
        self.assertFalse((output / "audio.png").exists())
        self.assertEqual((output / "stage.txt").read_text(), "fail-frame-audio\n")

    def test_report_decoder_disagreement_without_creating_pass_evidence(self):
        input_png = self.root / "stub.png"
        input_png.write_bytes(b"\x89PNG\r\n\x1a\nsynthetic test only")
        outputs = self.root / "outputs"
        fixture = "a" * 64
        with patch.dict(os.environ, {"GITHUB_OUTPUT": str(outputs), "EXPECTED_FIXTURE_MANIFEST": fixture}):
            split.preserve_rejected_audio(self.root, input_png, self.diagnostic_rgb(180), fixture)
            label, digest = outputs.read_text().strip().split("=")
            self.assertEqual(label, "rejected_manifest_sha256")
            with patch.dict(os.environ, {"EXPECTED_CAPTURE_MANIFEST": digest}), \
                    patch.object(video, "decode", return_value=self.diagnostic_rgb(181)):
                split.diagnose_pixels(self.root)
            result = json.loads((self.root / "eh-ios-video-intel-failed-audio-decoder-comparison.json").read_text())
        self.assertFalse(result["imageio"]["original_match"])
        self.assertTrue(result["ffmpeg"]["original_match"])
        self.assertEqual(result["disposition"], "failed-not-preview")
        self.assertFalse((self.root / "eh-ios-video-intel-verified").exists())



class BoundedScreenshotTests(unittest.TestCase):
    PNG = b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDRmock\x00\x00\x00\x00IEND\xaeB\x60\x82"

    def setUp(self):
        stage = tempfile.TemporaryDirectory()
        self.addCleanup(stage.cleanup)
        self.root = Path(stage.name)
        self.out, self.data, self.scratch = [self.root / part for part in ("out", "app", "scratch")]
        self.out.mkdir()
        self.scratch.mkdir()
        self.marker = self.data / "tmp" / "qa-stage"
        self.marker.parent.mkdir(parents=True)
        self.marker.write_text("cyan", encoding="ascii")
        self.clock, self.calls, self.reads, self.rejected = 0.0, [], [], []

    def elapsed(self, seconds):
        self.clock += seconds

    def sim(self, action, device, command, path, *, timeout):
        self.assertEqual((action, device, command), ("io", "pinned-device", "screenshot"))
        self.assertFalse(path.exists())
        self.calls.append((path, timeout))
        path.write_bytes(self.PNG)

    def read_rgb(self, path, *, timeout):
        self.assertIn(path, [p for p, _ in self.calls])
        self.reads.append(timeout)
        return b"native rgb unit-test placeholder"

    def capture(self, *, label="cyan", read=None, screenshot=None, accept=True):
        def check(png, expected, actual_label, *, read_rgb):
            self.assertEqual(actual_label, label)
            self.assertEqual(expected, split.video.CYAN if label == "cyan" else None)
            read_rgb(png)
            return accept

        with patch.object(split.time, "monotonic", side_effect=lambda: self.clock), \
                patch.object(split.time, "sleep", side_effect=self.elapsed), \
                patch.object(split.video, "sim", side_effect=screenshot or self.sim), \
                patch.object(split.video, "screen_matches", side_effect=check):
            split.capture_with_deadline("pinned-device", self.data, self.out, self.scratch, label,
                                        split.video.CYAN if label == "cyan" else None,
                                        read_rgb=read or self.read_rgb, on_rejected_audio=self.rejected.append)

    def rejected_with(self, stage, **kwargs):
        with self.assertRaises(RuntimeError):
            self.capture(**kwargs)
        self.assertEqual((self.out / "stage.txt").read_text(), stage + "\n")
        self.assertFalse((self.out / "cyan.png").exists())
        self.assertFalse((self.data / "tmp" / "qa-ack-cyan").exists())

    def test_budget_covers_slow_read_decode_copy_and_ack(self):
        def screenshot(*args, **kwargs):
            self.sim(*args, **kwargs)
            self.elapsed(19.0)

        def read(path, *, timeout):
            self.assertGreater(timeout, 0)
            self.assertLessEqual(timeout, 26 - self.clock)
            self.elapsed(timeout - .1)
            return self.read_rgb(path, timeout=timeout)

        self.capture(screenshot=screenshot, read=read)
        self.assertEqual([timeout for _, timeout in self.calls], [20.0])
        self.assertAlmostEqual(self.reads[0], 6.55)
        self.assertLess(self.clock, 26)
        self.assertEqual((self.out / "cyan.png").read_bytes(), self.PNG)
        self.assertTrue((self.data / "tmp" / "qa-ack-cyan").is_file())

    def test_timed_out_read_is_terminal_even_with_partial_png(self):
        def timeout(*args, **kwargs):
            self.sim(*args, **kwargs)
            args[3].write_bytes(self.PNG[:16])
            raise subprocess.TimeoutExpired("mock simctl", kwargs["timeout"])

        self.rejected_with("fail-screenshot-read-cyan", screenshot=timeout)
        self.assertEqual(len(self.calls), 1)
        self.assertFalse(self.reads)

    def test_marker_must_match_before_any_capture_and_before_ack(self):
        self.marker.write_text("restored", encoding="ascii")
        self.rejected_with("fail-screenshot-marker-cyan")
        self.assertFalse(self.calls)
        self.marker.write_text("cyan", encoding="ascii")

        def change_marker(path, *, timeout):
            self.marker.write_text("fail-audio-control", encoding="ascii")
            return self.read_rgb(path, timeout=timeout)

        self.rejected_with("fail-screenshot-marker-cyan", read=change_marker)
        self.assertEqual(len(self.calls), 1)

    def test_expiry_after_true_pixel_check_never_acknowledges(self):
        def expire(path, *, timeout):
            value = self.read_rgb(path, timeout=timeout)
            self.elapsed(26)
            return value

        self.rejected_with("fail-screenshot-deadline-cyan", read=expire)

    def test_expiry_during_candidate_copy_removes_unacknowledged_output(self):
        actual_open = Path.open
        target = self.out / "cyan.png"

        def slow_open(path, *args, **kwargs):
            stream = actual_open(path, *args, **kwargs)
            if path == target:
                self.elapsed(26)
            return stream

        with patch.object(Path, "open", slow_open):
            self.rejected_with("fail-screenshot-deadline-cyan")

    def test_changed_marker_during_candidate_copy_removes_output(self):
        actual_open = Path.open
        target = self.out / "cyan.png"

        def racing_open(path, *args, **kwargs):
            stream = actual_open(path, *args, **kwargs)
            if path == target:
                self.marker.write_text("orange", encoding="ascii")
            return stream

        with patch.object(Path, "open", racing_open):
            self.rejected_with("fail-screenshot-marker-cyan")

    def test_missing_invalid_and_stale_png_never_get_read_as_good(self):
        def absent(*args, **kwargs):
            pass

        self.rejected_with("fail-screenshot-invalid-png-cyan", screenshot=absent)

        def invalid(*args, **kwargs):
            self.sim(*args, **kwargs)
            args[3].write_bytes(self.PNG[:-2])

        self.rejected_with("fail-screenshot-invalid-png-cyan", screenshot=invalid)
        self.assertFalse(self.reads)
        (self.scratch / "cyan-read-1.png").write_bytes(self.PNG)
        self.rejected_with("fail-screenshot-stale-cyan")
        self.assertEqual(len(self.calls), 1)

    def test_audio_four_pixel_mismatches_retain_only_last_failed_original(self):
        self.marker.write_text("audio", encoding="ascii")
        with self.assertRaisesRegex(RuntimeError, "visible frame did not match marker"):
            self.capture(label="audio", accept=False)
        self.assertEqual([p.name for p, _ in self.calls], [f"audio-read-{i}.png" for i in range(1, 5)])
        self.assertEqual(self.rejected, [self.calls[-1][0]])
        self.assertEqual((self.out / "stage.txt").read_text(), "fail-frame-audio\n")
        self.assertFalse((self.out / "audio.png").exists())
        self.assertFalse((self.data / "tmp" / "qa-ack-audio").exists())


if __name__ == "__main__":
    unittest.main()
