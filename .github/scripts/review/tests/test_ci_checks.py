from pathlib import Path
import plistlib
import tempfile
import unittest

from ci_checks import empty_files, ios_minimum, job_gate, lint_report, plan


class NativeCITests(unittest.TestCase):
    def test_regular_docs_skip_platforms_and_dependencies(self):
        self.assertEqual(plan(["README.md"], full=False, android_exists=True, ios_exists=True,
                              review_enabled=True, is_pr=True),
                         {"android": False, "ios": False, "dependencies": False})

    def test_android_dependency_change_requests_build_and_dependency_diff(self):
        self.assertEqual(plan(["native/android/gradle/libs.versions.toml"], full=False, android_exists=True,
                              ios_exists=True, review_enabled=True, is_pr=True),
                         {"android": True, "ios": False, "dependencies": True})

    def test_failed_or_skipped_required_jobs_block_gate(self):
        required = {"scope": "success", "secret-scan": "success"}
        self.assertEqual(job_gate(required, {"android": (True, "failure"), "ios": (False, "skipped")}), ["android"])
        self.assertEqual(job_gate(required, {"android": (True, "skipped")}), ["android"])
        self.assertEqual(job_gate({"scope": "failure"}, {}), ["scope"])
        self.assertEqual(job_gate(required, {"android": (False, "skipped")}), [])

    def test_minimum_version_and_lint_security_are_checked_using_real_reports(self):
        with tempfile.TemporaryDirectory() as directory:
            plist = Path(directory) / "Info.plist"
            plist.write_bytes(plistlib.dumps({"MinimumOSVersion": "16.2"}))
            ios_minimum(plist)
            plist.write_bytes(plistlib.dumps({"MinimumOSVersion": "16.4"}))
            with self.assertRaises(ValueError):
                ios_minimum(plist)
            report = Path(directory) / "lint.xml"
            report.write_text('<issues><issue severity="Error" category="Correctness"/></issues>', encoding="utf-8")
            lint_report(report)
            report.write_text('<issues><issue severity="Error" category="Security"/></issues>', encoding="utf-8")
            with self.assertRaises(ValueError):
                lint_report(report)

    def test_empty_tracked_files_are_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            empty = Path(directory) / "empty.txt"
            empty.touch()
            filled = Path(directory) / "filled.txt"
            filled.write_text("content", encoding="utf-8")
            self.assertEqual(empty_files([str(empty), str(filled)]), [str(empty)])
            self.assertEqual(empty_files([str(filled)]), [])
