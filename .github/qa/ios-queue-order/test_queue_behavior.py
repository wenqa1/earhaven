"""Offline checks for the normal-launch queue evidence. Never boot a simulator here."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import run_queue_taps as queue

UDID = "C0000000-0000-4000-8000-000000000001"
OLD = "C0000000-0000-4000-8000-000000000002"
NEW = "C0000000-0000-4000-8000-000000000003"
PHONE = dict(udid=UDID, name="iPhone 16 Pro Max", state="Shutdown", isAvailable=True,
             deviceTypeIdentifier=queue.phone.MODEL)
RUNTIME = queue.phone.RUNTIME


class Behavior(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name).resolve()

    def test_one_exact_idle_phone(self):
        self.assertEqual(queue.pick({RUNTIME: [PHONE]}), UDID)
        for groups in ({}, {RUNTIME: [PHONE, PHONE]}, {"other": [PHONE]},
                       {RUNTIME: [PHONE], "other": [PHONE]},
                       *({RUNTIME: [dict(PHONE, **change)]} for change in
                         (dict(name="different"), dict(deviceTypeIdentifier="other"),
                          dict(isAvailable=1), dict(udid="unowned"), dict(state="Booted")))):
            with self.subTest(groups=groups), self.assertRaises(RuntimeError):
                queue.pick(groups)

    def test_only_boot_and_confirm_shutdown(self):
        for fail, closed in ((False, True), (True, True), (False, False)):
            record = {}
            with patch.object(queue, "available_phones", return_value={RUNTIME: [PHONE]}), \
                    patch.object(queue.phone, "sim") as sim, patch.object(queue, "shutdown", return_value=closed) as stop:
                if fail:
                    sim.side_effect = subprocess.TimeoutExpired("boot", 240)

                def boot():
                    with queue.queue_phone(self.work, record) as device:
                        self.assertEqual(device, UDID)

                if fail or not closed:
                    with self.assertRaises(subprocess.TimeoutExpired if fail else RuntimeError):
                        boot()
                else:
                    boot()
                sim.assert_called_once_with("bootstatus", UDID, "-b", timeout=240)
                stop.assert_called_once_with(UDID)
                self.assertEqual(record["cleanup"], "confirmed-shutdown" if closed else "unconfirmed")

    def test_no_device_if_ambiguous(self):
        with patch.object(queue, "available_phones", return_value={RUNTIME: [PHONE, PHONE]}), \
                patch.object(queue.phone, "sim") as sim, patch.object(queue, "shutdown") as stop:
            with self.assertRaises(RuntimeError), queue.queue_phone(self.work, {}):
                self.fail("unexpected entry")
            sim.assert_not_called()
            stop.assert_not_called()

    def media(self):
        home = self.work / "Library/Developer/CoreSimulator/Devices" / UDID / "data/Containers/Data/Application" / OLD
        home.mkdir(parents=True)
        files = {n: n.encode() for n in queue.FILES}
        with patch.object(Path, "home", return_value=self.work):
            queue.seed(home, UDID, files)
        held = os.open(home, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        self.addCleanup(os.close, held)
        return home, home.with_name(NEW), held, {n: queue.phone.sha(body) for n, body in files.items()}

    def test_same_inode_rename_accepted_but_stale_path_rejected(self):
        old, new, held, expected = self.media()
        queue.verify_media(old, old, held, expected)
        old.rename(new)
        queue.verify_media(old, new, held, expected)
        old.symlink_to(self.work / "absent")
        with self.assertRaisesRegex(RuntimeError, "stale"):
            queue.verify_media(old, new, held, expected)

    def test_identical_copy_even_back_at_old_name_rejected(self):
        old, new, held, expected = self.media()
        old.rename(new)
        shutil.copytree(new, old)
        with self.assertRaisesRegex(RuntimeError, "replaced"):
            queue.verify_media(old, old, held, expected)

    def test_different_device_parent_rejected(self):
        old, new, held, expected = self.media()
        moved = self.work / NEW
        old.rename(moved)
        with self.assertRaisesRegex(RuntimeError, "replaced"):
            queue.verify_media(old, moved, held, expected)

    def test_mismatched_bytes_or_extra_files_rejected(self):
        old, new, held, expected = self.media()
        old.rename(new)
        lib = new / "Library/Application Support/Audio"
        file = lib / queue.FILES[-1]
        file.write_bytes(b"changed")
        with self.assertRaisesRegex(RuntimeError, "fixture"):
            queue.verify_media(old, new, held, expected)
        file.write_bytes(file.name.encode())
        (lib / "unexpected").write_bytes(b"extra")
        with self.assertRaisesRegex(RuntimeError, "media set"):
            queue.verify_media(old, new, held, expected)

    def test_hardlinks_and_symlinks_rejected(self):
        old, new, held, expected = self.media()
        old.rename(new)
        file = new / "Library/Application Support/Audio" / queue.FILES[0]
        ref = self.work / "link"
        os.link(file, ref)
        with self.assertRaises(RuntimeError):
            queue.verify_media(old, new, held, expected)
        file.unlink()
        file.symlink_to(ref)
        with self.assertRaises(RuntimeError):
            queue.verify_media(old, new, held, expected)

    def receipt(self, **edits):
        item = dict(suggestedHumanReadableName=f"Queue-Clock_3_{NEW}.json", exportedFileName="clock.json",
                    isAssociatedWithFailure=False, deviceId=UDID)
        item.update(edits)
        record = dict(testIdentifier=queue.CASE, attachments=[item, {}, {}])
        (self.work / "manifest.json").write_text(json.dumps([record]))
        values = dict(paused=2, returned=2, nextFirst=1, nextAdvanced=2, nextPaused=3, nextSettled=3)
        (self.work / "clock.json").write_text(json.dumps(values))
        return values

    def test_paused_and_advancing_seconds(self):
        values = self.receipt()
        self.assertEqual(queue.clock_receipt(self.work, UDID), values)
        for edit in (dict(paused=0), dict(returned=3), dict(nextFirst=True), dict(nextAdvanced=1),
                     dict(nextAdvanced=4), dict(nextSettled=2), dict(nextPaused=20, nextSettled=20), dict(extra=1)):
            (self.work / "clock.json").write_text(json.dumps(dict(values, **edit)))
            with self.subTest(edit=edit), self.assertRaises(RuntimeError):
                queue.clock_receipt(self.work, UDID)

    def test_reject_failure_foreign_device_and_nonlocal_payload(self):
        for edit in (dict(isAssociatedWithFailure=True), dict(deviceId=NEW), dict(exportedFileName="../clock.json")):
            self.receipt(**edit)
            with self.subTest(edit=edit), self.assertRaises(RuntimeError):
                queue.clock_receipt(self.work, UDID)

    def test_pinned_test_and_sole_marker(self):
        src = queue.QA / "QueueOrderUITests.swift"
        self.assertEqual(queue.phone.sha(src.read_bytes()), queue.TEST_SHA)
        self.assertEqual(queue.phone.sha((queue.QA / "QueueSleepUITests.swift").read_bytes()), queue.SLEEP_SHA)
        event = self.work / "event.json"
        sha = "0" * 40
        env = dict(GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted", RUNNER_OS="macOS",
                   RUNNER_ARCH="ARM64", GITHUB_REPOSITORY="wenqa1/earhaven", GITHUB_EVENT_NAME="push",
                   GITHUB_REF="refs/heads/6.3achonggou", GITHUB_JOB="queue-taps-18",
                   DEVELOPER_DIR=queue.phone.DEVELOPER, GITHUB_WORKSPACE=str(queue.ROOT), RUNNER_TEMP=str(self.work),
                   GITHUB_EVENT_PATH=str(event), GITHUB_SHA=sha, GITHUB_RUN_ID="11", GITHUB_RUN_ATTEMPT="1")
        with patch.dict(os.environ, env), patch.object(queue.sys, "platform", "darwin"), \
                patch.object(queue.platform, "machine", return_value="arm64"):
            for sleep, job, marker in ((False, "queue-taps-18", queue.MARKER),
                                       (True, queue.SLEEP_JOB, queue.SLEEP_MARKER)):
                for tag in (queue.MARKER, queue.SLEEP_MARKER, marker + marker,
                            marker + "[ios-video-title-18-arm64]", marker + "[android-api29-background]"):
                    event.write_text(json.dumps(dict(after=sha, head_commit=dict(id=sha, message=tag))))
                    with self.subTest(job=job, tag=tag), patch.dict(os.environ, GITHUB_JOB=job):
                        if tag == marker:
                            self.assertEqual(queue.hosted(sleep=sleep), self.work)
                        else:
                            with self.assertRaises(RuntimeError):
                                queue.hosted(sleep=sleep)

    def test_timer_has_its_own_clock_and_no_frames(self):
        item = dict(suggestedHumanReadableName=f"Sleep-Clock_1_{NEW}.json", exportedFileName="clock.json",
                    isAssociatedWithFailure=False, deviceId=UDID)
        record = dict(testIdentifier=queue.SLEEP_CASE, attachments=[item])
        manifest = self.work / "manifest.json"
        manifest.write_text(json.dumps([record]))
        clock = self.work / "clock.json"
        good = dict(before=7, after=8, wallSeconds=2, originalSheetArmed=True, favoriteSheetArmed=True)
        for edit in (dict(before=5), dict(after=6), dict(after=11), dict(wallSeconds=True),
                     dict(after=20), dict(wallSeconds=-1), dict(wallSeconds=8), dict(extra=1),
                     dict(originalSheetArmed=False), dict(originalSheetArmed=1), dict(favoriteSheetArmed=False),
                     dict(favoriteSheetArmed=1), dict(favoriteSheetArmed=None)):
            clock.write_text(json.dumps(dict(good, **edit)))
            with self.subTest(edit=edit), self.assertRaises(RuntimeError):
                queue.clock_receipt(self.work, UDID, sleep=True)
        for missing in ("originalSheetArmed", "favoriteSheetArmed"):
            clock.write_text(json.dumps({key: value for key, value in good.items() if key != missing}))
            with self.subTest(missing=missing), self.assertRaises(RuntimeError):
                queue.clock_receipt(self.work, UDID, sleep=True)
        clock.write_text(json.dumps(good))
        self.assertEqual(queue.clock_receipt(self.work, UDID, sleep=True), good)
        with self.assertRaises(RuntimeError):
            queue.clock_receipt(self.work, UDID)
        for edit in (dict(testIdentifier=queue.CASE), dict(attachments=[item, {}]),
                     dict(attachments=[dict(item, deviceId=NEW)]),
                     dict(attachments=[dict(item, isAssociatedWithFailure=True)])):
            manifest.write_text(json.dumps([dict(record, **edit)]))
            with self.subTest(edit=edit), self.assertRaises(RuntimeError):
                queue.clock_receipt(self.work, UDID, sleep=True)

    def test_timer_selector_requires_a_single_passing_case(self):
        device = dict(deviceId=UDID, platform="iOS Simulator", osVersion="18.5", modelName="iPhone 16 Pro Max")
        summary = dict(result="Passed", totalTestCount=1, passedTests=1, failedTests=0, skippedTests=0,
                       expectedFailures=0, devicesAndConfigurations=[dict(device=device)])
        node = dict(nodeType="Test Case", result="Passed", nodeIdentifier=queue.SLEEP_CASE)
        for count, case in ((0, queue.SLEEP_CASE), (2, queue.SLEEP_CASE), (1, queue.CASE), (1, queue.SLEEP_CASE)):
            data = [json.dumps(dict(summary, totalTestCount=count, passedTests=count)),
                    json.dumps(dict(testNodes=[dict(node, nodeIdentifier=case)] * count))]
            with self.subTest(count=count, case=case), patch.object(queue.phone, "output", side_effect=data):
                if count == 1 and case == queue.SLEEP_CASE:
                    self.assertEqual(queue.phone.verify_result(self.work, queue.SLEEP_CASE, UDID), case)
                else:
                    with self.assertRaises(ValueError):
                        queue.phone.verify_result(self.work, queue.SLEEP_CASE, UDID)

    def test_only_allowlisted_checkpoints_and_exception_classes_leave_scratch(self):
        log = self.work / "test-without-building.log"
        self.assertEqual(queue.sleep_diagnosis(self.work)[0], "no-marker")
        for text, expected in (("[queue-progress:sleep-home]" + "x" * 65536, "no-marker"),
                               ("[queue-progress:private-data]", "no-marker"),
                               ("[queue-tap:sleep-paused][queue-tap:sleep-favorites]", "unconfirmed"),
                               ("[queue-progress:sleep-launch][queue-progress:sleep-home]", "sleep-home"),
                               ("[queue-tap:sleep-favorite-enabled][queue-progress:sleep-teardown]",
                                "sleep-favorite-enabled"),
                               ("[queue-progress:sleep-original-tap-choice][queue-tap:sleep-original-sheet-committed]",
                                "sleep-original-sheet-committed"),
                               ("[queue-progress:sleep-favorite-raise-from-chrome]", "sleep-favorite-raise-from-chrome"),
                               ("[queue-tap:sleep-favorite-expanded-after-drag]", "sleep-favorite-expanded-after-drag"),
                               ("[queue-tap:sleep-original-sheet-viewport-lost]", "sleep-original-sheet-viewport-lost"),
                               ("[queue-progress:sleep-favorite-tap-done][queue-tap:sleep-favorite-value-still-off]",
                                "sleep-favorite-value-still-off")):
            log.write_text(text)
            self.assertEqual(queue.sleep_diagnosis(self.work)[0], expected)
        log.write_text("[queue-witness:private-token][queue-witness:sleep-original-sheet]"
                       "[queue-tap:sleep-original-value-still-off][queue-progress:sleep-original-diagnose-reopen]"
                       "[queue-witness:sleep-original-reopened]")
        self.assertEqual(queue.sleep_diagnosis(self.work),
                         ("sleep-original-value-still-off", ["sleep-original-reopened", "sleep-original-sheet"], True))
        log.write_text("[queue-progress:sleep-original-value-missing]")
        self.assertEqual(queue.sleep_diagnosis(self.work), ("sleep-original-value-missing", [], False))
        cleanup = RuntimeError("uninstall details")
        cleanup.__context__ = subprocess.TimeoutExpired("private command", 420)
        self.assertEqual(queue.failure_kinds(cleanup), ["TimeoutExpired", "RuntimeError"])
