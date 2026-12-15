"""Host-only same-attempt provenance and unchanged classifier guards."""
import json
import os
from pathlib import Path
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



if __name__ == "__main__":
    unittest.main()
