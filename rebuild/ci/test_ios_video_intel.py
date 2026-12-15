"""Host-only same-attempt provenance and unchanged classifier guards."""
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


if __name__ == "__main__":
    unittest.main()
