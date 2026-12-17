"""Receipt, provenance and sidecar tests. No simulator results are fabricated here."""
import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import run_eof_clock as gate


def example():
    return {"ticket": "b" * 32, "pid": 1742, "ends": 1, "items": 2,
            "clock": {"duration": 48, "filmStart": 0.41, "midpoint": 23.51, "midpointWall": 24.1,
                      "tail": 46.04, "tailWall": 46.7, "eofWall": 48.6, "wavDuration": 12,
                      "wavFirst": .26, "wavFirstWall": 49.1, "wavAdvanced": 1.29, "wavAdvancedWall": 50.13,
                      "paused": 1.3, "pausedWall": 50.18, "held": 1.3, "heldWall": 51.5}}


class ClockTest(unittest.TestCase):
    def test_valid_exports_no_ticket_or_pid(self):
        row = example()
        self.assertEqual(gate.validate(row, row["ticket"], row["pid"]),
                         {k: row[k] for k in ("items", "ends", "clock")})

    def test_wrong_identity_ends_and_extra_keys(self):
        for change in ({"ticket": "c" * 32}, {"pid": 1743}, {"pid": 1742.0}, {"ends": True},
                       {"ends": 2}, {"ends": 0}, {"items": 1}, {"items": 3}, {"items": 2.0}, {"path": "x"}):
            row = example()
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                gate.validate(row | change, row["ticket"], row["pid"])

    def test_reject_clock_regressions(self):
        for change in ({"duration": 8}, {"filmStart": .01}, {"midpoint": 30}, {"tail": 48},
                       {"midpointWall": 2}, {"tailWall": 24.3}, {"eofWall": 47.0}, {"eofWall": 71},
                       {"wavDuration": 48}, {"wavFirst": True}, {"wavFirst": float("nan")},
                       {"wavFirst": 0}, {"wavFirstWall": 48.5}, {"wavAdvanced": .26},
                       {"wavAdvanced": 7}, {"wavAdvancedWall": 51.24}, {"pausedWall": 49},
                       {"paused": 0, "held": 0}, {"held": 1.8}, {"heldWall": 50.24},
                       {"heldWall": 54}, {"upcoming": 1}):
            row = example()
            row["clock"].update(change)
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                gate.validate(row, row["ticket"], row["pid"])

    def test_reject_stale_incomplete_or_late_observations(self):
        row = example()
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            (folder / "qa-clock.json").write_text(json.dumps(row))
            stage = folder / "qa-clock-stage"

            def wait():
                return gate.wait_for(folder, folder, row["ticket"], row["pid"], time.monotonic() + 1)

            for marker in ("stale:done", row["ticket"] + ":fail-wav-start", row["ticket"] + ":untrusted"):
                stage.write_text(marker)
                with self.assertRaises(RuntimeError):
                    wait()
            stage.write_text(row["ticket"] + ":done")
            self.assertEqual(wait()["clock"], row["clock"])
            with self.assertRaises(TimeoutError):
                gate.wait_for(folder, folder, row["ticket"], row["pid"], time.monotonic() - 1)
            (folder / "qa-clock.json").write_text('{"pid":1742,"pid":1742}')
            with self.assertRaises(RuntimeError):
                wait()

    def test_decline_second_marker_other_branch_or_attempt(self):
        sha = "a" * 40
        with tempfile.TemporaryDirectory() as work:
            event = Path(work) / "event.json"
            env = {"GITHUB_ACTIONS": "true", "GITHUB_SHA": sha, "GITHUB_RUN_ID": "12",
                   "GITHUB_RUN_ATTEMPT": "1", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_ARCH": "X64",
                   "GITHUB_JOB": "fixtures", "RUNNER_OS": "Linux", "GITHUB_REPOSITORY": "wenqa1/earhaven",
                   "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_EVENT_NAME": "push",
                   "GITHUB_EVENT_PATH": str(event), "RUNNER_TEMP": work, "GITHUB_WORKSPACE": str(gate.ROOT)}
            with patch.dict(os.environ, env), patch.object(gate.sys, "platform", "linux"), \
                    patch.object(gate.platform, "machine", return_value="x86_64"):
                def stage(message):
                    event.write_text(json.dumps({"after": sha, "head_commit": {"id": sha, "message": message}}))
                stage(gate.MARKER)
                self.assertEqual(gate.hosted("prepare"), Path(work).resolve())
                for change in ({"GITHUB_REF": "refs/heads/main"}, {"GITHUB_SHA": "c" * 40},
                               {"GITHUB_RUN_ATTEMPT": "0"}, {"RUNNER_ENVIRONMENT": "self-hosted"}):
                    with patch.dict(os.environ, change), self.assertRaises(RuntimeError):
                        gate.hosted("prepare")
                stage(gate.MARKER + " [ios-video-eof-18-arm64]")
                with self.assertRaises(RuntimeError):
                    gate.hosted("prepare")

    def test_one_unassisted_film_in_disposable_copy_only(self):
        source = gate.ROOT / "rebuild/ios/EarHaven"
        original = (source / "Playback.swift").read_bytes()
        with self.assertRaises(RuntimeError):
            gate.instrument(gate.ROOT)
        with tempfile.TemporaryDirectory() as work:
            project = gate.instrument(Path(work))
            room = (project / "EarHaven/ListeningRoom.swift").read_text()
            self.assertEqual(room.count("await playback.qaEOFClock"), 1)
            for kind in ("movie", "audio"):
                self.assertEqual(room.count("EOFClock." + kind + "Page = current"), 1)
            probe = (gate.QA / "EOFClock.swift").read_bytes()
            self.assertEqual((project / "EarHaven/Playback.swift").read_bytes(), original + b"\n" + probe)
            self.assertEqual((source / "Playback.swift").read_bytes(), original)
            self.assertEqual(probe.count(b"play(film, in: order)"), 1)
            self.assertEqual(probe.count(b"pause()"), 1)
            for forbidden in (b"step(", b"seek(", b"AVPlayer(", b".post(", b".replaceCurrentItem(", b".toggle("):
                self.assertNotIn(forbidden, probe)
