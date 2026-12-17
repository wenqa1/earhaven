"""Synthetic Android 10 dump shapes and a virtual clock. Never contacts a device."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import background as b
import probe as p
from test_probe import screen

PID = b"4567"
SVC = b"""Active services:
  * ServiceRecord{2b3a u0 com.earhaven.rebuild/.BackgroundPlaybackService}
    app=ProcessRecord{fb1 4567:com.earhaven.rebuild/u0a127}
    isForeground=true foregroundId=101 foregroundNoti=Notification(channel=playback private)
    dataDir=/private/path
"""
BASE = {"commit": "a"*40, "run": "1"*20, "attempt": "2"*20, "api": 29, "abi": "x86_64",
        "apk_sha256": p.sha(b"abc"), "batch_added": 2, "idle_at_report_and_cold_library": True,
        "process_changed": True, "wav_sha256": ["c"*64, "d"*64], "played_duration_s": 90,
        "playing_s": [0, 3], "paused_s": 4, "paused_reread_s": 4,
        "library_png_sha256": "e"*64, "paused_png_sha256": "f"*64}
ENV = {"EH29_BACKGROUND": "true", "GITHUB_ACTIONS": "true", "RUNNER_OS": "Linux"}


class Guest:
    def __init__(self, fault=""):
        self.fault = fault
        self.now = 100000
        self.wake, self.sleep = 4000, 0
        self.playing = self.home = self.dark = False
        self.pos, self.updated = 4350, 97500
        self.events = []

    def advance(self, seconds):
        step = round(1000 * seconds)
        self.now += step
        if self.playing:
            if not self.dark or self.fault != "stall":
                self.pos += step
            if not self.dark or self.fault != "stale":
                self.updated = self.now
            if self.dark and self.fault == "brief-wake":
                self.wake, self.sleep = self.now - 20, self.now

    def power(self):
        return f"""Power Manager State:
  mWakefulness={'Asleep' if self.dark else 'Awake'}
  mWakefulnessChanging=false
  mLastWakeTime={self.wake} (20 ms ago)
  mLastSleepTime={self.sleep} (now)
  mDisplayReady=true
Display Power: state={'OFF' if self.dark else 'ON'}
""".encode()

    def activities(self):
        pkg = "com.android.launcher3" if self.home else p.APP
        front = "" if self.dark else f"mResumedActivity: ActivityRecord{{ab u0 {pkg}/.MainActivity t3}}"
        return f"""    * Hist #0: ActivityRecord{{457a u0 {p.APP}/.MainActivity t3}}
        state={'STOPPED stopped=true' if self.home else 'RESUMED stopped=false'} delayedResume=false finishing=false
        keysPaused=false inHistory=true visible={'false' if self.home else 'true'} sleeping=false idle=true
    * Hist #1: ActivityRecord{{abc u0 another/.Activity t2}}
        state=STOPPED stopped=true delayedResume=false finishing=false
{front}
""".encode()

    def media(self):
        if self.fault == "no-paused-session" and not self.playing and "play" not in self.events:
            return b"Media button session is null\nSessions Stack - have 0 sessions:\n"
        state = (f"state={3 if self.playing else 2}, position={self.pos}, buffered position=0, "
                 f"speed={1.0 if self.playing else 0.0}, updated={self.updated}, actions={515 if self.playing else 517}, "
                 "custom actions=[], active item id=-1, error=null")
        return f"""Media button session is {p.APP}/EarHaven (userId=0)
Sessions Stack - have 1 sessions:
  EarHaven {p.APP}/EarHaven (userId=0)
    ownerPid=4567, ownerUid=10127, userId=0
    package={p.APP}
    active=true
    launchIntent=URI-with-private-name
    state=PlaybackState {{{state}}}
    metadata: size=2, description=Local audio, null, null
    queueTitle=null, size=0

Session2Tokens:
""".encode()

    def command(self, *args):
        if args == ("cat", "/proc/uptime"):
            return f"{self.now/1000:.2f} 456.00\n".encode()
        if args == ("pidof", p.APP):
            return PID
        if args == ("settings", "get", "secure", "user_setup_complete"):
            return b"1"
        if args == ("dumpsys", "power"):
            return self.power()
        if args == ("dumpsys", "activity", "activities"):
            return self.activities()
        if args == ("dumpsys", "activity", "services", p.APP):
            if self.fault == "no-paused-session" and "play" not in self.events:
                raise AssertionError("A paused app must not require a service probe")
            return SVC
        if args == ("dumpsys", "media_session"):
            return self.media()
        if args[:2] == ("input", "keyevent"):
            self.events.append(args[2])
            if args[2] == "KEYCODE_HOME":
                self.home = True
                if self.playing and self.fault == "home-skip":
                    self.pos += 5000
            elif args[2] == "KEYCODE_SLEEP":
                self.dark, self.sleep = True, self.now
                if self.playing and self.fault == "sleep-skip":
                    self.pos += 5000
            elif args[2] == "KEYCODE_WAKEUP":
                self.dark, self.wake = False, self.now
                if self.fault == "resume" or (self.fault == "system-resume" and "pause" in self.events):
                    self.playing = True
                if self.fault == "resume-repause":
                    self.updated = self.now
            elif args[2] != "82":
                raise AssertionError(args)
        elif args[:2] == ("input", "tap"):
            self.events.append("play")
            self.playing = True
        elif args == ("media", "dispatch", "pause") and self.dark and self.home and self.playing:
            self.events.append("pause")
            if self.fault != "ignored":
                self.playing, self.updated = False, self.now
        elif args[:3] == ("am", "start", "-W") and not self.dark:
            self.events.append("return")
            self.home = False
            return b"Status: ok"
        else:
            raise AssertionError(args)
        return b""

    def tree(self):
        if self.home or self.dark:
            raise AssertionError("No background XML")
        offset = 1 if self.fault == "wrong-ui" and "pause" in self.events else 0
        return screen(self.pos // 1000 + offset, self.playing)


class Proof(unittest.TestCase):
    def exercise(self, d):
        marks = self.marks = []
        guest = self.guest
        def imported(out, mark):
            (out / "receipt.json").write_text(json.dumps(BASE))
            mark("passed")

        with patch.dict(os.environ, ENV, clear=True), patch.object(p, "run", side_effect=imported), \
                patch.object(p, "probe", side_effect=guest.command), patch.object(p, "sh", side_effect=guest.command), \
                patch.object(p, "snapshot", side_effect=guest.tree), patch.object(p, "APK") as apk, \
                patch.object(p, "crash_summary", return_value=(p.NO_CRASH, None)), patch.object(p, "check_sources") as check, \
                patch.object(b.time, "monotonic", side_effect=lambda: guest.now / 1000), \
                patch.object(b.time, "monotonic_ns", side_effect=lambda: guest.now * 1000000), \
                patch.object(b.time, "sleep", side_effect=guest.advance):
            apk.read_bytes.return_value = b"abc"
            b.run(Path(d), marks.append)
            check.assert_called_once_with(dict(zip(p.FILES, BASE["wav_sha256"])))
        self.assertEqual(marks[0], "import-passed")
        self.assertEqual(marks[-1], "passed")
        self.assertEqual(marks.count("passed"), 1)

    def test_two_dark_cycles_and_bounded_receipt(self):
        self.guest = Guest()
        with tempfile.TemporaryDirectory() as d:
            self.exercise(d)
            self.assertEqual(os.listdir(d), ["receipt.json"])
            raw = (Path(d) / "receipt.json").read_text("ascii")
            self.assertLessEqual(len(raw), 2048)
            self.assertNotRegex(raw, r"private|\.wav|Moonrise|\.xml|ownerUid|app=|pid|://|com\.|/data/|/sdcard")
            report = json.loads(raw)["background"]
            self.assertEqual(report["off_guest_delta_ms"], [0, 3200, 6400])
            self.assertEqual(report["off_update_delta_ms"], report["off_guest_delta_ms"])
            self.assertEqual(report["system_pause_ms"], report["off_play_pos_ms"][-1])
            self.assertEqual(report["returned_paused_s"], report["system_pause_ms"] // 1000)
            self.assertEqual(self.guest.events, ["KEYCODE_HOME", "KEYCODE_SLEEP", "KEYCODE_WAKEUP", "82", "return",
                                                "play", "KEYCODE_HOME", "KEYCODE_SLEEP", "pause", "KEYCODE_WAKEUP",
                                                "82", "return"])

    def test_no_trigger_or_wrong_runner_stops_before_import(self):
        with patch.object(p, "run") as imported, patch.object(p, "adb") as adb:
            for key in ENV:
                with patch.dict(os.environ, {**ENV, key: "false"}), self.assertRaises(RuntimeError):
                    b.run(None, None)
            imported.assert_not_called()
            adb.assert_not_called()

    def test_resume_transient_repause_stall_stale_wake_or_ignored_pause(self):
        for fault in ("resume", "system-resume", "resume-repause", "stall", "stale", "brief-wake",
                      "ignored", "wrong-ui", "home-skip", "sleep-skip"):
            self.guest = Guest(fault)
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as d, self.assertRaises((RuntimeError, TimeoutError)):
                self.exercise(d)

    def test_app_pause_without_service_or_session_retention_and_unrelated_sessions(self):
        self.guest = Guest("no-paused-session")
        with tempfile.TemporaryDirectory() as d:
            self.exercise(d)
        raw = self.guest.media().replace(b"have 1", b"have 2")
        raw += b"  Other other/App (userId=0)\n    package=other\n    active=false\n"
        self.assertFalse(b.session(raw, PID).playing)
        with self.assertRaises(b.Gap):
            b.session(raw.replace(b"package=other", b"package=" + b.APP)
                      .replace(b"Other other/App (userId=0)", b"EarHaven " + b.SESSION), PID)

    def test_failure_marker_cannot_include_dump_contents(self):
        self.guest = Guest()
        self.guest.media = lambda: b"private details /sdcard example"
        with tempfile.TemporaryDirectory() as d, self.assertRaises(b.Gap):
            self.exercise(d)
        self.assertEqual(self.marks[-1], "bg-app-pause-hold.missing-or-duplicate-field")
        self.assertEqual(b.Gap("/sdcard/confidential-name.wav").code, "observation")
        self.assertNotIn("passed", self.marks)
        self.assertEqual(self.guest.events, ["KEYCODE_HOME", "KEYCODE_SLEEP"])

    def test_session_identity_actions_state_metadata_and_scope(self):
        guest = Guest()
        guest.playing = True
        raw = guest.media()
        self.assertEqual(b.session(raw, PID), b.State(True, 4350, 97500))
        for find, replacement in [(b"ownerPid=4567", b"ownerPid=45678"), (b"userId=0", b"userId=1"),
                                  (b"package=com", b"package=x.com"), (b"active=true", b"active=false"),
                                  (b"state=3", b"state=2"), (b"speed=1.0", b"speed=0.0"), (b"position=4350", b"position=-1"),
                                  (b"actions=515", b"actions=517"), (b"Local audio", b"Moonrise"),
                                  (b"button session is com", b"button session is foo.com"),
                                  (b"    state=", b"  foreign\n    state="),
                                  (b"    active=true", b"    active=true\n    active=true")]:
            with self.subTest(find=find), self.assertRaises(RuntimeError):
                b.session(raw.replace(find, replacement), PID)
        with self.assertRaises(RuntimeError):
            b.session(raw + raw, PID)

    def test_display_transition_and_activity_are_real_observations(self):
        g = Guest()
        g.dark = g.home = True
        raw = g.power()
        self.assertEqual(b.display(raw), (b"OFF", 4000, 0))
        for old, new in ((b"OFF", b"ON"), (b"Asleep", b"Dozing"), (b"Changing=false", b"Changing=true"),
                         (b"Ready=true", b"Ready=false")):
            self.assertIsNone(b.display(raw.replace(old, new)))
        with self.assertRaises(RuntimeError):
            b.display(raw + b"Display Power: state=OFF")
        self.assertIsNone(b.activity(g.activities().replace(b"visible=false", b"visible=true"), True, dark=True))
        self.assertIsNone(b.activity(g.activities() + b"mResumedActivity: ActivityRecord{b u0 " + b.MAIN + b" t3}", True, dark=True))
        g.home = g.dark = False
        self.assertIsNone(b.activity(g.activities(), True))
        for raw in (SVC.replace(b"true", b"false"), SVC.replace(b"4567", b"44567"), SVC.replace(b"101", b"102")):
            with self.assertRaises(RuntimeError):
                b.service(raw, PID)

    def test_not_merely_positive_clock(self):
        a = b.Sample(b.State(True, 4100, 9810), 10000, 3020)
        c = b.Sample(b.State(True, 7200, 12910), 13200, 6230)
        b.progress(a, c)
        for bad in (c._replace(host=3020), c._replace(guest=12000),
                    c._replace(state=c.state._replace(updated=9876)), c._replace(state=c.state._replace(pos=4350)),
                    c._replace(state=c.state._replace(pos=41000)), c._replace(state=c.state._replace(playing=False))):
            with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                b.progress(a, bad)


if __name__ == "__main__":
    unittest.main()
