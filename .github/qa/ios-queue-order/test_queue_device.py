"""Exercise the queue-specific simulator guard without launching an app or a Mac."""
from pathlib import Path
from unittest.mock import patch
import json
import subprocess
import unittest
import uuid

import run_queue_taps as queue

arm, phone = queue.arm, queue.phone
UDID = "C0000000-0000-4000-8000-000000000001"
NAME = "EarHaven-Video18-" + "a" * 32


def listing(**edits):
    item = dict(udid=UDID, name=NAME, deviceTypeIdentifier=phone.MODEL, isAvailable=True, state="Booted")
    item.update(edits)
    return {"devices": {phone.RUNTIME: [item], "other-empty-runtime": []}}


class QueueConfirm(unittest.TestCase):
    def test_filtered_name_does_not_replace_full_identity(self):
        with patch.object(phone, "sim", return_value=json.dumps(listing())) as call:
            arm.confirm_named_boot(UDID, NAME)
            call.assert_called_once_with("list", "--json", "devices", NAME, timeout=80)
            wrong_runtime = listing()
            wrong_runtime["devices"]["wrong"] = wrong_runtime["devices"].pop(phone.RUNTIME)
            duplicate = listing()
            duplicate["devices"][phone.RUNTIME] *= 2
            for wrong in (listing(udid="different"), listing(name=NAME + "-old"), listing(isAvailable=1),
                          listing(isAvailable=False), listing(state="Shutdown"), listing(state="Booting"),
                          listing(deviceTypeIdentifier="other"), wrong_runtime, duplicate,
                          {"devices": {}}, {"devices": {phone.RUNTIME: []}}):
                with self.subTest(wrong=wrong), self.assertRaises(RuntimeError):
                    call.return_value = json.dumps(wrong)
                    arm.confirm_named_boot(UDID, NAME)
            call.return_value = '{"devices":{},"devices":' + json.dumps(listing()["devices"]) + '}'
            with self.assertRaises(RuntimeError):
                arm.confirm_named_boot(UDID, NAME)

    def setUp(self):
        self.record = {"cleanup": "unconfirmed"}
        self.calls = []
        self.marks = []
        self.failure = {}
        self.inventory = {"devices": {}, "runtimes": [{"identifier": phone.RUNTIME, "version": "18.5",
                                                       "isAvailable": True}],
                          "devicetypes": [{"identifier": phone.MODEL, "name": arm.TOOLS["device"]}]}

    def mock_sim(self, *args, timeout=30):
        self.calls.append((args, timeout))
        if args in self.failure:
            raise self.failure[args]
        if args == ("list", "--json"):
            return json.dumps(self.inventory)
        if args == ("create", NAME, phone.MODEL, phone.RUNTIME):
            return UDID
        if args == ("list", "devices", "--json"):
            created = [cmd for cmd, _ in self.calls if cmd[0] == "delete"]
            if created:
                if "confirm-delete" in self.failure:
                    raise self.failure["confirm-delete"]
                return json.dumps({"devices": {phone.RUNTIME: []}})
            return json.dumps(listing(state="Shutdown"))
        if args == ("list", "--json", "devices", NAME):
            return json.dumps(listing())
        self.assertIn(args, [("bootstatus", UDID, "-b"), ("ui", UDID, "appearance", "light"),
                             ("ui", UDID, "content_size", "large"), ("shutdown", UDID), ("delete", UDID)])
        return ""

    def run_context(self, task_error=None):
        with patch.object(arm, "mark", side_effect=lambda _, stage: self.marks.append(stage)), \
                patch.object(phone, "sim", side_effect=self.mock_sim), \
                patch.object(arm.uuid, "uuid4", return_value=uuid.UUID(hex="a" * 32)):
            with arm.fresh_phone(Path("."), queue_receipt=self.record) as value:
                self.assertEqual(value, UDID)
                self.marks.append("entered")
                if task_error is not None:
                    raise task_error

    def test_only_one_scoped_query_no_retry_and_full_deletion_check(self):
        self.run_context()
        self.assertEqual(self.record, {"cleanup": "deleted"})
        self.assertEqual(self.calls, [
            (("list", "--json"), 100), (("create", NAME, phone.MODEL, phone.RUNTIME), 30),
            (("list", "devices", "--json"), 80), (("bootstatus", UDID, "-b"), 325),
            (("list", "--json", "devices", NAME), 80), (("ui", UDID, "appearance", "light"), 30),
            (("ui", UDID, "content_size", "large"), 30), (("shutdown", UDID), 30),
            (("delete", UDID), 30), (("list", "devices", "--json"), 80)])

    def test_borrowed_device_never_touched(self):
        self.inventory["devices"] = listing()["devices"]
        with self.assertRaisesRegex(RuntimeError, "not a new"):
            self.run_context()
        self.assertEqual([cmd[0] for cmd, _ in self.calls], ["list", "create"])

    def test_confirm_timeout_cleanup_success(self):
        self.failure[("list", "--json", "devices", NAME)] = subprocess.TimeoutExpired("query", 80)
        with self.assertRaises(subprocess.TimeoutExpired):
            self.run_context()
        self.assertEqual(self.marks[-1], "confirm-boot-state")
        self.assertEqual(self.record, {"cleanup": "deleted"})
        self.assertNotIn("entered", self.marks)

    def test_secondary_delete_failure_keeps_primary(self):
        primary = subprocess.TimeoutExpired("query", 80)
        self.failure[("list", "--json", "devices", NAME)] = primary
        self.failure[("delete", UDID)] = subprocess.CalledProcessError(1, "never-export")
        with self.assertRaises(subprocess.TimeoutExpired) as result:
            self.run_context()
        self.assertIs(result.exception, primary)
        self.assertEqual(self.marks[-1], "confirm-boot-state")
        self.assertEqual(self.record, {"cleanup": "unconfirmed", "cleanupStage": "delete",
                                       "cleanupError": "CalledProcessError"})

    def test_cleanup_only_timeout_remains_failure(self):
        self.failure["confirm-delete"] = subprocess.TimeoutExpired("private-command", 80)
        with self.assertRaises(subprocess.TimeoutExpired):
            self.run_context()
        self.assertEqual(self.marks[-1], "cleanup")
        self.assertEqual(self.record, {"cleanup": "unconfirmed", "cleanupStage": "confirm-delete",
                                       "cleanupError": "TimeoutExpired"})

    def test_unrelated_test_failure_not_replaced_by_cleanup_timeout(self):
        self.failure["confirm-delete"] = subprocess.TimeoutExpired("private-command", 80)
        with self.assertRaisesRegex(ValueError, "original"):
            self.run_context(ValueError("original"))
        self.assertEqual(self.marks[-1], "entered")
        self.assertEqual(self.record, {"cleanup": "unconfirmed", "cleanupStage": "confirm-delete",
                                       "cleanupError": "TimeoutExpired"})

    def test_shutdown_timeout_still_verifies_absence(self):
        self.failure[("shutdown", UDID)] = subprocess.TimeoutExpired("shutdown", 30)
        self.run_context()
        self.assertEqual(self.record, {"cleanup": "deleted"})
        self.assertEqual(self.calls[-1], (("list", "devices", "--json"), 80))
