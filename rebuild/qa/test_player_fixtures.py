"""Tests for asset integrity only; no Android or Apple runtime is exercised."""
from contextlib import redirect_stderr
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

import make_player_fixtures as fixtures


class PlayerFixtures(unittest.TestCase):
    def test_no_tools_is_reported_and_creates_nothing(self):
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / "never-created"
            error = io.StringIO()
            with patch("shutil.which", return_value=None), \
                    patch.object(sys, "argv", ["fixtures", str(target)]), \
                    redirect_stderr(error), self.assertRaises(SystemExit) as exit_status:
                fixtures.main()
            self.assertNotEqual(exit_status.exception.code, 0)
            self.assertIn("Media checks NOT RUN", error.getvalue())
            self.assertFalse(target.exists())

    def test_wrong_duration_and_detached_picture_fail(self):
        info = {"streams": [{"codec_type": "audio", "codec_name": "mp3"},
                            {"codec_type": "video", "codec_name": "mjpeg",
                             "disposition": {"attached_pic": 0}, "width": 600, "height": 600}],
                "format": {"duration": "1.02", "tags": {"title": "A", "artist": "静听测试音"}}}
        with self.assertRaisesRegex(ValueError, "duration"):
            fixtures.validate(info, "mp3", 50, "A", "mjpeg")
        info["format"]["duration"] = "50.02"
        with self.assertRaisesRegex(ValueError, "embedded"):
            fixtures.validate(info, "mp3", 50, "A", "mjpeg")
        with self.assertRaisesRegex(ValueError, "pictures"):
            fixtures.validate(info, "mp3", 50, "A", None)

    def test_local_media_roundtrip(self):
        missing = fixtures.requirements()
        if missing:
            self.skipTest(missing + "; media generation and decoding NOT RUN")
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / "qa"
            with patch.object(sys, "argv", ["fixtures", str(target)]):
                fixtures.main()
                self.assertEqual({p.name for p in target.iterdir()}, {s[0] for s in fixtures.SAMPLES})
                with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as existing:
                    fixtures.main()
                self.assertNotEqual(existing.exception.code, 0)


if __name__ == "__main__":
    unittest.main()
