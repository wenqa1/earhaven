"""Offline Xcode test failure diagnostic, no simulator and no raw logs."""
from pathlib import Path
import tempfile
import unittest

import native


class FailureStepTest(unittest.TestCase):
    def test_bound_and_anchored_to_known_case_and_source(self):
        case = "MovieTitleUITests/testTraditionalAX5"
        valid = b"/PRIVATE/EmptyPlayerUITests.swift:63: error: -[MyModule.MovieTitleUITests testTraditionalAX5] : PRIVATE CONTENT"
        fixtures = [
            (valid, True, "title-height"),
            (valid.replace(b":63:", b":153:").replace(b"PRIVATE CONTENT", b"failed - EH-TITLE-STEP:playback-pause:timeout"),
             True, "playback-pause:timeout"),
            (valid.replace(b":63:", b":152:").replace(b"PRIVATE CONTENT", b"failed - EH-TITLE-STEP:header-top-frame:geometry"),
             False, "header-top-frame:geometry"),
            (valid.replace(b":63:", b":152:").replace(b"PRIVATE CONTENT", b"failed - EH-TITLE-STEP:personal-path:timeout"),
             False, "unclassified"),
            (valid.replace(b":63:", b":152:").replace(b"PRIVATE CONTENT", b"failed - EH-TITLE-STEP:header-top-frame:timeout PAYLOAD"),
             False, "unclassified"),
            (valid.replace(b":63:", b":152:").replace(b"PRIVATE CONTENT", b"failed - EH-TITLE-STEP:header-top-frame:timeout"),
             True, "unclassified"),
            (valid.replace(b":63:", b":62:"), False, "title-height"),
            (valid.replace(b":63:", b":99:"), True, "unclassified"),
            (valid.replace(b"EmptyPlayer", b"Other"), True, "unclassified"),
            (valid.replace(b"testTraditionalAX5", b"testEnglishAX5"), True, "unclassified"),
            (valid + b"\n" + valid.replace(b":63:", b":59:"), True, "unclassified"),
            (valid + b"\n" + b"x" * (1 << 20), True, "unclassified"),
            (valid + b"\n" + valid, True, "title-height"),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "run.log"
            self.assertEqual(native.test_failure_step(path, case, scene=True), "unclassified")
            for payload, scene, expected in fixtures:
                path.write_bytes(payload)
                self.assertEqual(native.test_failure_step(path, case, scene=scene), expected)
            alias = Path(tmp) / "linked.log"
            alias.symlink_to(path)
            self.assertEqual(native.test_failure_step(alias, case, scene=True), "unclassified")
