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
        event = self.work / "event.json"
        sha = "0" * 40
        env = dict(GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted", RUNNER_OS="macOS",
                   RUNNER_ARCH="ARM64", GITHUB_REPOSITORY="wenqa1/earhaven", GITHUB_EVENT_NAME="push",
                   GITHUB_REF="refs/heads/6.3achonggou", GITHUB_JOB="queue-taps-18",
                   DEVELOPER_DIR=queue.phone.DEVELOPER, GITHUB_WORKSPACE=str(queue.ROOT), RUNNER_TEMP=str(self.work),
                   GITHUB_EVENT_PATH=str(event), GITHUB_SHA=sha, GITHUB_RUN_ID="11", GITHUB_RUN_ATTEMPT="1")
        with patch.dict(os.environ, env), patch.object(queue.sys, "platform", "darwin"), \
                patch.object(queue.platform, "machine", return_value="arm64"):
            for tag in ("", "[ios-video-title-18-arm64]", "[android-api29-background]", queue.MARKER):
                event.write_text(json.dumps(dict(after=sha, head_commit=dict(id=sha, message=queue.MARKER + tag))))
                if tag:
                    with self.assertRaises(RuntimeError):
                        queue.hosted()
                else:
                    self.assertEqual(queue.hosted(), self.work)
