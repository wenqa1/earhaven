"""Mock the hosted runner boundary; no Xcode, device, audio or native playback proof."""
from contextlib import redirect_stdout
import hashlib
import io
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import ios_local_video_smoke as video
import ios_locale_smoke as locale

PINNED = "12345678-0000-0000-0000-000000000018"
NEWER = "12345678-0000-0000-0000-000000000026"
PLATFORM = "com.apple.CoreSimulator.SimRuntime.iOS-"


def record(device, name="iPhone 16 Pro Max", state="Shutdown", available=True):
    return dict(udid=device, name=name, state=state, isAvailable=available)


class IOSVideoBaselineTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)
        self.output = self.work / "output"
        self.output.mkdir()
        self.events = []
        self.quiet = redirect_stdout(io.StringIO())
        self.addCleanup(self.quiet.__exit__, None, None, None)
        self.quiet.__enter__()

    def test_pinned_runtime_preflights_and_reuses_same_phone(self):
        phones = {
            PLATFORM + "26-2": [record(NEWER, name="iPhone 17 Pro Max")],
            PLATFORM + "18-5": [
                record(NEWER, state="Booted"),
                record(NEWER, available=False),
                record(NEWER, name="iPhone 16"),
                record(PINNED),
            ],
        }

        def start(args, **options):
            self.assertEqual(args, ["xcrun", "simctl", "bootstatus", PINNED, "-b"])
            self.assertEqual(options["timeout"], 240)
            self.assertTrue(options["check"])
            self.events.append("boot")

        def clean(device, output):
            self.assertEqual((device, output), (PINNED, self.output))
            self.events.append("clean")

        hashes = {"staged": "digest"}

        def prepare(scratch, output):
            self.assertEqual((scratch, output), (self.work, self.output))
            self.events.append("fixtures")
            return hashes

        def prove(scratch, output, *, hashes, existing_phone):
            self.assertEqual((scratch, output, existing_phone), (self.work, self.output, PINNED))
            self.assertEqual(hashes, {"staged": "digest"})
            self.events.append("prove")

        with patch.object(video, "prepare_fixtures", side_effect=prepare), \
                patch.object(locale, "available_phones", return_value=phones), \
                patch.object(locale.subprocess, "run", side_effect=start), \
                patch.object(video, "require_clean_baseline_app", side_effect=clean), \
                patch.object(video, "prove", side_effect=prove), \
                patch.object(video, "shutdown", side_effect=lambda device: self.events.append(device) or True):
            video.run(self.work, self.output, ios_18_baseline=True)
        self.assertEqual(self.events, ["fixtures", "boot", "clean", "prove", PINNED])

    def test_fixture_failure_does_not_touch_simulator_or_build(self):
        for stage in ("make_video_fixtures", "check_inputs"):
            with self.subTest(stage=stage), patch.object(video, "boot_phone") as boot, \
                    patch.object(video, "prove") as prove, patch.object(video, "shutdown") as shutdown, \
                    patch.object(video, "make_video_fixtures", return_value={}), \
                    patch.object(video, stage, side_effect=RuntimeError("bad synthetic fixture")), \
                    self.assertRaisesRegex(RuntimeError, "bad synthetic fixture"):
                video.run(self.work, self.output, ios_18_baseline=True)
            boot.assert_not_called()
            prove.assert_not_called()
            shutdown.assert_not_called()
            self.assertEqual((self.output / "stage.txt").read_text(), "verify-synthetic-inputs\n")

    def test_newer_available_phone_does_not_fallback(self):
        phones = {PLATFORM + "26-2": [record(NEWER)], PLATFORM + "18-5": [record(PINNED, state="Booted")]}
        with patch.object(video, "prepare_fixtures"), \
                patch.object(locale, "available_phones", return_value=phones), \
                patch.object(locale.subprocess, "run") as boot, patch.object(video, "prove") as prove, \
                self.assertRaisesRegex(RuntimeError, "missing shutdown"):
            video.run(self.work, self.output, ios_18_baseline=True)
        boot.assert_not_called()
        prove.assert_not_called()
        self.assertEqual((self.output / "stage.txt").read_text(), "fail-no-idle-ios-18-5-phone\n")

    def test_dirty_phone_is_not_built_or_modified(self):
        with patch.object(video, "prepare_fixtures"), patch.object(video, "boot_phone", return_value=PINNED) as boot, \
                patch.object(locale, "sim", side_effect=RuntimeError("not empty")), \
                patch.object(video, "shutdown", return_value=True) as shutdown, \
                patch.object(video, "prove") as prove, self.assertRaisesRegex(RuntimeError, "not empty"):
            video.run(self.work, self.output, ios_18_baseline=True)
        boot.assert_called_once_with(self.output, exact_runtime="18-5")
        prove.assert_not_called()
        shutdown.assert_called_once_with(PINNED)
        self.assertEqual((self.output / "stage.txt").read_text(), "fail-ios-18-5-clean-preflight\n")

    def test_capture_error_survives_unconfirmed_shutdown(self):
        with patch.object(video, "prepare_fixtures"), patch.object(video, "boot_phone", return_value=PINNED), \
                patch.object(video, "require_clean_baseline_app"), patch.object(video, "shutdown", return_value=False), \
                patch.object(video, "prove", side_effect=RuntimeError("visible frame did not match marker")), \
                self.assertRaisesRegex(RuntimeError, "visible frame did not match marker"):
            video.run(self.work, self.output, ios_18_baseline=True)

    def test_existing_default_receives_no_preselected_device(self):
        hashes = {"staged": "digest"}
        with patch.object(video, "prepare_fixtures", return_value=hashes) as prepare, \
                patch.object(video, "prove") as prove, patch.object(video, "boot_phone") as preflight:
            video.run(self.work, self.output)
        preflight.assert_not_called()
        prepare.assert_called_once_with(self.work, self.output)
        prove.assert_called_once_with(self.work, self.output, hashes=hashes)

    def test_video_container_guards_remain_active_on_pinned_device(self):
        # Keep the real staging, source/copy verification and cleanup; substitute only
        # the raw media and runner calls. This is not native or fixture-decode evidence.
        for defect, message in (("source", "source changed"), ("copy", "copy changed"),
                                ("silent", "silent control retained"), ("none", None)):
            with self.subTest(defect=defect), tempfile.TemporaryDirectory(dir=self.work) as sub:
                scratch = Path(sub)
                data = scratch / "data"
                source = data / "tmp"
                library = data / "Library/Application Support/Audio"
                source.mkdir(parents=True)
                library.mkdir(parents=True)
                calls = []

                def fixtures(folder):
                    hashes = {}
                    for name in ("QA-Film.mp4", "QA-Mute.mp4"):
                        (folder / name).write_bytes(name.encode())
                        hashes[name] = hashlib.sha256(name.encode()).hexdigest()
                    return hashes

                def sim(action, device, *args, **kwargs):
                    self.assertEqual(device, PINNED)
                    calls.append(action)
                    if action == "get_app_container":
                        self.assertEqual(args, (video.APP_ID, "data"))
                        return str(data)
                    if action == "launch":
                        self.assertEqual(args[:2], (video.APP_ID, "--qa-local-video"))
                    return ""

                def observe(device, observed, output, actual_scratch):
                    self.assertEqual((device, observed, output, actual_scratch), (PINNED, data, self.output, scratch))
                    for name in ("QA-Film.mp4", "QA-Audio.wav"):
                        (library / name).write_bytes((source / name).read_bytes())
                    if defect == "source":
                        (source / "QA-Film.mp4").write_bytes(b"updated")
                    elif defect == "copy":
                        (library / "QA-Film.mp4").write_bytes(b"updated")
                    elif defect == "silent":
                        (library / "QA-Mute.mp4").write_bytes((source / "QA-Mute.mp4").read_bytes())

                make = SimpleNamespace(tone=lambda target, *_: target.write_bytes(b"wav-stub"))
                with patch.dict(sys.modules, {"make_fixtures": make}), patch.object(video, "make_video_fixtures", fixtures), \
                        patch.object(video, "check_inputs") as check, patch.object(video.shutil, "copytree"), \
                        patch.object(video, "instrument"), patch.object(video.subprocess, "run") as build, \
                        patch.object(video, "phone") as create, patch.object(video, "sim", side_effect=sim), \
                        patch.object(video, "observe", side_effect=observe):
                    hashes = video.prepare_fixtures(scratch, self.output)
                    if message is None:
                        video.prove(scratch, self.output, hashes=hashes, existing_phone=PINNED)
                        self.assertIn("pass: iOS 18.5 baseline", (self.output / "stage.txt").read_text())
                    else:
                        with self.assertRaisesRegex(RuntimeError, message):
                            video.prove(scratch, self.output, hashes=hashes, existing_phone=PINNED)
                    create.assert_not_called()
                    check.assert_called_once_with(scratch)
                    build.assert_called_once()
                self.assertEqual(calls, ["install", "get_app_container", "launch", "uninstall"])

    def test_blank_or_wrong_color_cannot_satisfy_video_capture(self):
        frame = bytearray(160*3*348)
        for row in range(45, 92):
            frame[row*480:(row+1)*480] = bytes(video.CYAN)*160
        with patch.object(video, "decode", return_value=bytes(frame)):
            self.assertTrue(video.screen_matches(Path("stub.png"), video.CYAN, "cyan"))
            self.assertFalse(video.screen_matches(Path("stub.png"), video.ORANGE, "orange"))
            self.assertFalse(video.screen_matches(Path("stub.png"), None, "listen"))
        with patch.object(video, "decode", return_value=bytes(len(frame))):
            self.assertFalse(video.screen_matches(Path("stub.png"), video.CYAN, "cyan"))
            self.assertFalse(video.screen_matches(Path("stub.png"), None, "listen"))
            self.assertFalse(video.screen_matches(Path("stub.png"), None, "audio"))


if __name__ == "__main__":
    unittest.main()
