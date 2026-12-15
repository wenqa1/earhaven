"""Mock the already-booted iOS 18.5 clean-slot check, not native playback."""
from contextlib import redirect_stdout
import io
from pathlib import Path
import plistlib
import subprocess
import tempfile
import unittest
from unittest.mock import call, patch

import ios_locale_smoke as ios

SERIAL = "12345678-0000-0000-0000-000000000018"
LISTAPPS = ["xcrun", "simctl", "listapps", SERIAL]
VERIFY = "verify-clean-simulator-container"
OTHER_FAILURE = "fail-ios-18-5-clean-preflight"


class CleanBaselineSlotTests(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.output = Path(scratch.name)
        ios.mark(self.output, VERIFY)
        quiet = redirect_stdout(io.StringIO())
        quiet.__enter__()
        self.addCleanup(quiet.__exit__, None, None, None)

    def stage(self):
        return (self.output / "stage.txt").read_text(encoding="utf-8").strip()

    def test_initial_success_uses_only_the_30_second_list(self):
        with patch.object(ios, "sim", return_value="apps") as sim, \
                patch.object(ios.subprocess, "check_output", return_value=plistlib.dumps({"com.apple.Preferences": {}})) as parse:
            ios.require_clean_baseline_app(SERIAL, self.output)
        sim.assert_called_once_with("listapps", SERIAL, timeout=30)
        parse.assert_called_once_with(["plutil", "-convert", "xml1", "-o", "-", "-"], input=b"apps", timeout=10)
        self.assertEqual(self.stage(), VERIFY)

    def test_first_timeout_retries_same_ready_device_once_before_validating(self):
        def listing(action, device, *, timeout):
            self.assertEqual((action, device), ("listapps", SERIAL))
            if timeout == 30:
                raise subprocess.TimeoutExpired(LISTAPPS, 30)
            self.assertEqual(timeout, 60)
            self.assertEqual(self.stage(), "retry-listapps-timeout")
            return "apps"

        with patch.object(ios, "sim", side_effect=listing) as sim, \
                patch.object(ios.subprocess, "check_output", return_value=plistlib.dumps({})) as parse:
            ios.require_clean_baseline_app(SERIAL, self.output)
        self.assertEqual(sim.call_args_list, [call("listapps", SERIAL, timeout=30), call("listapps", SERIAL, timeout=60)])
        parse.assert_called_once()

    def test_both_timeouts_preserve_exact_stage_and_second_error(self):
        first = subprocess.TimeoutExpired(LISTAPPS, 30)
        second = subprocess.TimeoutExpired(LISTAPPS, 60)
        with patch.object(ios, "sim", side_effect=[first, second]) as sim, \
                patch.object(ios.subprocess, "check_output") as parse, \
                self.assertRaises(subprocess.TimeoutExpired) as reported:
            ios.require_clean_baseline_app(SERIAL, self.output)
        self.assertIs(reported.exception, second)
        self.assertEqual(sim.call_args_list, [call("listapps", SERIAL, timeout=30), call("listapps", SERIAL, timeout=60)])
        parse.assert_not_called()
        self.assertEqual(self.stage(), "fail-listapps-timeout")

    def test_existing_app_and_malformed_or_non_dict_plist_are_never_retried(self):
        for payload, error in ((plistlib.dumps({ios.BUNDLE: {}}), RuntimeError),
                               (b"not a property list", plistlib.InvalidFileException),
                               (plistlib.dumps(["not a dictionary"]), RuntimeError)):
            with self.subTest(error=error, payload=payload[:10]), \
                    patch.object(ios, "sim", return_value="apps") as sim, \
                    patch.object(ios.subprocess, "check_output", return_value=payload) as parse, \
                    self.assertRaises(error):
                ios.require_clean_baseline_app(SERIAL, self.output)
            sim.assert_called_once_with("listapps", SERIAL, timeout=30)
            parse.assert_called_once()
            self.assertEqual(self.stage(), OTHER_FAILURE)

    def test_plutil_timeout_is_terminal_and_not_listapps_timeout(self):
        error = subprocess.TimeoutExpired(["plutil"], 10)
        with patch.object(ios, "sim", return_value="apps") as sim, \
                patch.object(ios.subprocess, "check_output", side_effect=error) as parse, \
                self.assertRaises(subprocess.TimeoutExpired) as reported:
            ios.require_clean_baseline_app(SERIAL, self.output)
        self.assertIs(reported.exception, error)
        sim.assert_called_once_with("listapps", SERIAL, timeout=30)
        parse.assert_called_once()
        self.assertEqual(self.stage(), OTHER_FAILURE)

    def test_non_timeout_list_failure_is_not_retried(self):
        failure = subprocess.CalledProcessError(1, LISTAPPS)
        with patch.object(ios, "sim", side_effect=failure) as sim, \
                patch.object(ios.subprocess, "check_output") as parse, \
                self.assertRaises(subprocess.CalledProcessError) as reported:
            ios.require_clean_baseline_app(SERIAL, self.output)
        self.assertIs(reported.exception, failure)
        sim.assert_called_once_with("listapps", SERIAL, timeout=30)
        parse.assert_not_called()
        self.assertEqual(self.stage(), OTHER_FAILURE)

    def test_standard_nonbaseline_check_does_not_retry(self):
        with patch.object(ios, "sim", side_effect=subprocess.TimeoutExpired(LISTAPPS, 20)) as sim, \
                self.assertRaises(subprocess.TimeoutExpired):
            ios.require_clean_app(SERIAL)
        sim.assert_called_once_with("listapps", SERIAL, timeout=20)
        self.assertEqual(self.stage(), VERIFY)


if __name__ == "__main__":
    unittest.main()
