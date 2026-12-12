from pathlib import Path
import plistlib
import tempfile
import unittest

from ci_checks import empty_files, ios_minimum, job_gate, lint_fingerprint, lint_report, plan


class NativeCITests(unittest.TestCase):
    def test_regular_docs_skip_platforms_and_dependencies(self):
        self.assertEqual(plan(["README.md"], full=False, android_exists=True, ios_exists=True,
                              review_enabled=True, is_pr=True),
                         {"android": False, "ios": False, "dependencies": False})

    def test_android_dependency_change_requests_build_and_dependency_diff(self):
        self.assertEqual(plan(["native/android/gradle/libs.versions.toml"], full=False, android_exists=True,
                              ios_exists=True, review_enabled=True, is_pr=True),
                         {"android": True, "ios": False, "dependencies": True})

    def test_lint_baseline_only_plan_runs_android_and_skips_ios(self):
        baseline = ".github/scripts/review/lint_baseline.txt"
        self.assertEqual(plan([baseline], full=False, android_exists=True, ios_exists=True,
                              review_enabled=True, is_pr=True),
                         {"android": True, "ios": False, "dependencies": False})
        self.assertEqual(plan([baseline, "docs/lint.md"], full=False, android_exists=True, ios_exists=True,
                              review_enabled=True, is_pr=True),
                         {"android": True, "ios": False, "dependencies": False})

    def test_lint_baseline_with_ios_source_plan_runs_ios(self):
        baseline = ".github/scripts/review/lint_baseline.txt"
        swift = "native/ios/EarHaven/ContentView.swift"
        self.assertEqual(plan([baseline, swift], full=False, android_exists=True, ios_exists=True,
                              review_enabled=True, is_pr=True),
                         {"android": True, "ios": True, "dependencies": False})

    def test_failed_or_skipped_required_jobs_block_gate(self):
        required = {"scope": "success", "secret-scan": "success"}
        self.assertEqual(job_gate(required, {"android": (True, "failure"), "ios": (False, "skipped")}), ["android"])
        self.assertEqual(job_gate(required, {"android": (True, "skipped")}), ["android"])
        self.assertEqual(job_gate({"scope": "failure"}, {}), ["scope"])
        self.assertEqual(job_gate(required, {"android": (False, "skipped")}), [])

    def test_minimum_version_is_checked_using_a_real_report(self):
        with tempfile.TemporaryDirectory() as directory:
            plist = Path(directory) / "Info.plist"
            plist.write_bytes(plistlib.dumps({"MinimumOSVersion": "16.2"}))
            ios_minimum(plist)
            plist.write_bytes(plistlib.dumps({"MinimumOSVersion": "16.4"}))
            with self.assertRaises(ValueError):
                ios_minimum(plist)

    def test_empty_tracked_files_are_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            empty = Path(directory) / "empty.txt"
            empty.touch()
            filled = Path(directory) / "filled.txt"
            filled.write_text("content", encoding="utf-8")
            self.assertEqual(empty_files([str(empty), str(filled)]), [str(empty)])
            self.assertEqual(empty_files([str(filled)]), [])


class LintBaselineTests(unittest.TestCase):
    """The lint gate accepts the recorded baseline and blocks anything new."""

    FILE = "native/android/app/src/main/java/com/lastwave/app/Main.kt"
    RULE = "UnusedResource"
    MESSAGE = "The resource appears to be unused"
    REASON = "存量问题，等后续分批清理"

    def issue(self, rule=RULE, message=MESSAGE, severity="Error", category="Correctness", line=10, path=None):
        return (f'<issue id="{rule}" severity="{severity}" category="{category}" message="{message}">'
                f'<location file="{path or self.FILE}" line="{line}"/></issue>')

    def write_report(self, directory, *issues):
        path = Path(directory) / "lint.xml"
        path.write_text("<issues>" + "".join(issues) + "</issues>", encoding="utf-8")
        return path

    def write_baseline(self, directory, *entries):
        path = Path(directory) / "baseline.txt"
        path.write_text("# Android Lint baseline\n" + "".join(f"{entry}\n" for entry in entries), encoding="utf-8")
        return path

    def entry(self, count=1, reason=REASON, rule=RULE, message=MESSAGE, path=None):
        return f"{lint_fingerprint(rule, message, self.FILE if path is None else path)}\t{count}\t{reason}"

    def test_recorded_finding_passes_even_when_the_line_number_moves(self):
        with tempfile.TemporaryDirectory() as directory:
            lint_report(self.write_report(directory, self.issue(line=10)),
                        baseline_path=self.write_baseline(directory, self.entry()))

    def test_finding_that_is_not_in_the_baseline_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            baseline = self.write_baseline(directory, self.entry(rule="SomeOtherRule"))
            with self.assertRaises(ValueError):
                lint_report(self.write_report(directory, self.issue()), baseline_path=baseline)

    def test_more_findings_than_the_baseline_allows_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            baseline = self.write_baseline(directory, self.entry(count=1))
            with self.assertRaises(ValueError):
                lint_report(self.write_report(directory, self.issue(), self.issue(line=20)),
                            baseline_path=baseline)

    def test_fewer_findings_than_the_baseline_only_reports_the_baseline_can_shrink(self):
        with tempfile.TemporaryDirectory() as directory:
            lint_report(self.write_report(directory, self.issue()),
                        baseline_path=self.write_baseline(directory, self.entry(count=2)))

    def test_entry_without_a_reason_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            baseline = self.write_baseline(directory, f"{lint_fingerprint(self.RULE, self.MESSAGE, self.FILE)}\t1")
            with self.assertRaises(ValueError):
                lint_report(self.write_report(directory, self.issue()), baseline_path=baseline)

    def test_security_finding_fails_even_when_the_baseline_records_it(self):
        with tempfile.TemporaryDirectory() as directory:
            baseline = self.write_baseline(directory, self.entry(count=1))
            with self.assertRaises(ValueError):
                lint_report(self.write_report(directory, self.issue(category="Security")), baseline_path=baseline)

    def test_absolute_ci_paths_reduce_to_the_same_fingerprint(self):
        self.assertEqual(lint_fingerprint(self.RULE, self.MESSAGE,
                                         "/home/runner/work/earhaven/earhaven/" + self.FILE),
                         lint_fingerprint(self.RULE, self.MESSAGE, self.FILE))

    def test_warnings_are_ignored(self):
        with tempfile.TemporaryDirectory() as directory:
            lint_report(self.write_report(directory, self.issue(severity="Warning")),
                        baseline_path=self.write_baseline(directory))

    def test_error_level_finding_without_a_location_still_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            report = self.write_report(
                directory,
                f'<issue id="{self.RULE}" severity="Error" category="Correctness" message="{self.MESSAGE}"/>')
            with self.assertRaises(ValueError):
                lint_report(report, baseline_path=self.write_baseline(directory))

    def test_locationless_finding_uses_an_empty_path_fingerprint(self):
        with tempfile.TemporaryDirectory() as directory:
            report = self.write_report(
                directory,
                f'<issue id="{self.RULE}" severity="Error" category="Correctness" message="{self.MESSAGE}"/>')
            lint_report(report, baseline_path=self.write_baseline(
                directory, self.entry(path="")))
            with self.assertRaises(ValueError):
                lint_report(report, baseline_path=self.write_baseline(
                    directory, self.entry(path="native/android/app/src/main/java/com/lastwave/app/Main.kt")))

    def test_locationless_security_finding_fails_even_when_baselined(self):
        with tempfile.TemporaryDirectory() as directory:
            report = self.write_report(
                directory,
                f'<issue id="{self.RULE}" severity="Error" category="Security" message="{self.MESSAGE}"/>')
            with self.assertRaises(ValueError):
                lint_report(report, baseline_path=self.write_baseline(
                    directory, self.entry(path="", reason="测试：即便写进基线也要被 Security 拦下")))
