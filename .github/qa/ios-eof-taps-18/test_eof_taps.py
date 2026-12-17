import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import run_eof_taps as taps


def sample():
    def point(position, wall):
        return {"position": position, "wall": wall}
    return dict(filmFirst=point(1, 1.5), filmMid=point(23, 23.8), filmTail=point(45, 45.6),
                waveUIWall=49.1, wavFirst=point(1, 49.5), wavAdvance=point(2, 50.6), tappedWall=51.2,
                paused=point(4, 53.0), held=point(4, 55.2))


class TapReceiptTest(unittest.TestCase):
    def test_good_native_shape(self):
        self.assertEqual(taps.clocks(sample()), sample())

    def test_wrong_timeline_or_identity_shape(self):
        for change in ({"filmFirst": {"position": 0, "wall": 0.3}}, {"filmTail": {"position": 47, "wall": 38}},
                       {"filmTail": {"position": 48, "wall": 48}}, {"waveUIWall": 47.4}, {"waveUIWall": 82},
                       {"wavFirst": {"position": 1, "wall": 48}}, {"wavAdvance": {"position": 1, "wall": 53}},
                       {"wavAdvance": {"position": 10, "wall": 50.6}}, {"tappedWall": True},
                       {"paused": {"position": 3, "wall": 52}}, {"held": {"position": 4, "wall": 54}},
                       {"held": {"position": 5, "wall": 55.2}}, {"held": {"position": 4, "wall": float("inf")}},
                       {"private": "path"}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                taps.clocks(sample() | change)

    def test_launch_and_controls_are_not_instrumentation(self):
        swift = taps.intel.checked_file(taps.QA / "VideoEOFTapsUITests.swift", 12 << 10)
        self.assertEqual(taps.phone.sha(swift), taps.TEST_SHA)
        self.assertEqual(swift.count(b".tap()"), 2)
        self.assertIn(b"home.tap()", swift)
        self.assertIn(b"play.tap()", swift)
        for field in (b"--qa-", b"--earhaven-", b"simctl", b"AVPlayer", b".seek(", b".adjust(", b".swipe"):
            self.assertNotIn(field, swift)

    def test_media_and_workflow_separation(self):
        self.assertEqual(set(taps.FIXTURES), {"QA-Film.mp4", "QA-Long.wav"})
        self.assertEqual([Path(title).suffix for title, _ in taps.FIXTURES.values()], [".mp4", ".wav"])
        self.assertTrue(taps.TREE != taps.TEST_SHA)
        self.assertNotEqual(taps.OUTPUT, "eh-ios-eof-clock-18")

    def test_only_this_host_branch_and_marker(self):
        with tempfile.TemporaryDirectory() as work:
            event = Path(work) / "event.json"
            sha = "a" * 40
            policy = dict(GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted", RUNNER_OS="Linux",
                          RUNNER_ARCH="X64", GITHUB_REPOSITORY="wenqa1/earhaven", GITHUB_EVENT_NAME="push",
                          GITHUB_REF="refs/heads/6.3achonggou", GITHUB_JOB="fixtures", GITHUB_SHA=sha,
                          GITHUB_RUN_ID="1", GITHUB_RUN_ATTEMPT="1", GITHUB_WORKSPACE=str(taps.ROOT),
                          GITHUB_EVENT_PATH=str(event), RUNNER_TEMP=work)
            with patch.dict(os.environ, policy), patch.object(taps.platform, "machine", return_value="x86_64"), \
                    patch.object(taps.sys, "platform", "linux"):
                def write(marker):
                    event.write_text(json.dumps({"after": sha, "head_commit": {"id": sha, "message": marker}}))
                write(taps.MARKER)
                self.assertEqual(taps.hosted("prepare"), Path(work).resolve())
                with self.assertRaises(RuntimeError):
                    taps.hosted("native")
                for overrides in ({"GITHUB_REF": "refs/heads/main"}, {"GITHUB_SHA": "b" * 40},
                                  {"GITHUB_WORKSPACE": work}, {"RUNNER_ENVIRONMENT": "self-hosted"}):
                    with patch.dict(os.environ, overrides), self.assertRaises(RuntimeError):
                        taps.hosted("prepare")
                write("[ios-eof-clock-18] " + taps.MARKER)
                with self.assertRaises(RuntimeError):
                    taps.hosted("prepare")
