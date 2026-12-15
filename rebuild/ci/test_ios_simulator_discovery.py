"""Mock only simulator discovery; no commands are sent to a simulator."""
from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import call, patch

import ios_locale_smoke as locale

BASE = "com.apple.CoreSimulator.SimRuntime.iOS-"
PINNED = "12345678-0000-0000-0000-000000000018"
NEWEST = "12345678-0000-0000-0000-000000000026"
ENUM = ["xcrun", "simctl", "list", "devices", "available", "-j"]
GROUPS = {
    BASE + "26-2": [dict(udid=NEWEST, name="iPhone 17 Pro Max", isAvailable=True, state="Shutdown")],
    BASE + "18-5": [dict(udid=PINNED, name="iPhone 16 Pro Max", isAvailable=True, state="Shutdown")],
}


class DiscoveryTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.output = Path(tmp.name)
        quiet = redirect_stdout(io.StringIO())
        quiet.__enter__()
        self.addCleanup(quiet.__exit__, None, None, None)

    def stage(self):
        return (self.output / "stage.txt").read_text(encoding="utf-8").strip()

    def test_initial_success_keeps_default_and_pinned_selection(self):
        for runtime, chosen in ((None, NEWEST), ("18-5", PINNED)):
            with self.subTest(runtime=runtime), patch.object(locale, "available_phones", return_value=GROUPS) as listed, \
                    patch.object(locale.subprocess, "run") as boot:
                self.assertEqual(locale.boot_phone(self.output, exact_runtime=runtime), chosen)
                listed.assert_called_once_with(timeout=30)
                self.assertEqual(self.stage(), "boot-simulator-1")
                boot.assert_called_once()
                self.assertEqual(boot.call_args.args[0], ["xcrun", "simctl", "bootstatus", chosen, "-b"])

    def test_timeout_retries_discovery_once_before_pinned_boot(self):
        def list_once(*, timeout):
            if timeout == 30:
                self.assertEqual(self.stage(), "select-ios-18-5-baseline")
                raise subprocess.TimeoutExpired(ENUM, timeout)
            self.assertEqual(timeout, 75)
            self.assertEqual(self.stage(), "retry-enumerate-simulators")
            return GROUPS

        with patch.object(locale, "available_phones", side_effect=list_once) as listed, \
                patch.object(locale.subprocess, "run") as boot:
            self.assertEqual(locale.boot_phone(self.output, exact_runtime="18-5"), PINNED)
            self.assertEqual(listed.call_args_list, [call(timeout=30), call(timeout=75)])
            boot.assert_called_once()
            self.assertEqual(boot.call_args.args[0], ["xcrun", "simctl", "bootstatus", PINNED, "-b"])

    def test_repeated_timeout_is_terminal_and_does_not_boot(self):
        first = subprocess.TimeoutExpired(ENUM, 30)
        second = subprocess.TimeoutExpired(ENUM, 75)
        with patch.object(locale, "available_phones", side_effect=[first, second]) as listed, \
                patch.object(locale.subprocess, "run") as boot:
            with self.assertRaises(subprocess.TimeoutExpired) as original:
                locale.boot_phone(self.output, exact_runtime="18-5")
            self.assertIs(original.exception, second)
            self.assertEqual(listed.call_args_list, [call(timeout=30), call(timeout=75)])
            boot.assert_not_called()
            self.assertEqual(self.stage(), "fail-enumerate-simulators")

    def test_non_timeout_error_is_terminal_with_no_retry(self):
        for error in (subprocess.CalledProcessError(1, ENUM), json.JSONDecodeError("invalid list", "", 0)):
            with self.subTest(error=type(error).__name__), \
                    patch.object(locale, "available_phones", side_effect=error) as listed, \
                    patch.object(locale.subprocess, "run") as boot:
                with self.assertRaises(type(error)) as original:
                    locale.boot_phone(self.output)
                self.assertIs(original.exception, error)
                listed.assert_called_once_with(timeout=30)
                boot.assert_not_called()
                self.assertEqual(self.stage(), "fail-enumerate-simulators")


if __name__ == "__main__":
    unittest.main()
