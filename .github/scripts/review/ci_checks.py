"""Deterministic repository checks. This module needs no credentials."""

import json
import os
from pathlib import Path
import plistlib
import re
import subprocess
import sys
import xml.etree.ElementTree as ElementTree

from review_paths import affects_core, affects_dependencies, platform_requested, private_path, risk_level, valid_path


SHA = re.compile(r"[0-9a-f]{40}\Z")

LINT_BASELINE = Path(__file__).resolve().parent / "lint_baseline.txt"
LINT_ERROR_SEVERITIES = frozenset({"Error", "Fatal"})

# A lint fingerprint is "rule id + message + file path". The line number is
# deliberately excluded so that adding or removing a line above a finding does
# not invalidate the baseline. The normalisation below only strips text that
# Lint itself varies between builds of the same underlying defect; everything
# else (rule name, offending API, group id, locale) is kept verbatim so that a
# genuinely new finding can never hide behind an existing baseline entry.
LINT_MESSAGE_NORMALISERS = (
    # "Call requires API level 30 (current min is 29): `pkg.Class#member`" - both
    # numbers move when the app retargets an API level, but the offending API
    # after the colon stays the same.
    (re.compile(r"Call requires API level \d+ \(current min is \d+\)"), "Call requires a newer API level"),
    # "For locale \"ru\" (Russian) the following quantities should also be
    # defined: `few` (e.g. \"...\")" - the example rendering is locale data that
    # changes with the translations, the quantity names are the actual defect.
    (re.compile(r"\(e\.g\. \"[^\"]*\"\)"), "(e.g. \"...\")"),
)

# Top level directories of this repository. A lint location is reported with an
# absolute path on CI, so the path is reduced to its repository relative tail by
# looking for the first of these markers.
LINT_PATH_ROOTS = (
    "native/", "lib/", "test/", "tool/", "docs/", "android/", "ios/",
    "integration_test/", "drift_schemas/", ".github/",
)

# A baseline entry without a real reason is not allowed into the repository.
LINT_REASON_PLACEHOLDER = "TODO"


def git_paths(*arguments):
    output = subprocess.check_output(["git", *arguments, "-z"])
    paths = [path for path in output.decode("utf-8").split("\0") if path]
    if not all(valid_path(path) for path in paths):
        raise ValueError("Invalid repository path returned by Git")
    return paths


def changed_paths(event, event_name):
    if event_name == "pull_request":
        base = event["pull_request"]["base"]["sha"]
    elif event_name == "push":
        base = event.get("before", "0" * 40)
    else:
        return [], True
    if base == "0" * 40 and event_name == "push":
        return [], True
    if not SHA.fullmatch(base):
        raise ValueError("Expected a full GitHub base SHA")
    return git_paths("diff", "--name-only", "--no-renames", base, "HEAD"), False


def plan(paths, *, full, android_exists, ios_exists, review_enabled, is_pr):
    return {
        "android": platform_requested("android", paths, android_exists, full=full),
        "ios": platform_requested("ios", paths, ios_exists, full=full),
        "dependencies": is_pr and review_enabled and any(affects_dependencies(path) for path in paths),
    }


def job_gate(required, optional):
    failures = [name for name, state in required.items() if state != "success"]
    for name, (requested, state) in optional.items():
        if state != ("success" if requested else "skipped"):
            failures.append(name)
    return failures


def ios_minimum(path):
    with open(path, "rb") as stream:
        minimum = plistlib.load(stream).get("MinimumOSVersion")
    if minimum != "16.2":
        raise ValueError("The built iOS application must target iOS 16.2")
    print("Built iOS minimum deployment target verified: 16.2")


def lint_report(path, baseline_path=None):
    report = ElementTree.parse(path).getroot()
    if report.tag != "issues":
        raise ValueError("Android Lint did not provide a valid diagnostics report")
    errors = [issue for issue in report.findall("issue") if issue.attrib.get("severity") in LINT_ERROR_SEVERITIES]
    findings = lint_findings(errors)
    counts = {}
    for finding in findings:
        counts[finding["fingerprint"]] = counts.get(finding["fingerprint"], 0) + 1
    baseline = read_lint_baseline(LINT_BASELINE if baseline_path is None else Path(baseline_path))
    security = [finding for finding in findings if finding["category"].split(":")[0] == "Security"]
    new = sorted(set(counts) - set(baseline))
    grown = sorted(fingerprint for fingerprint in set(counts) & set(baseline)
                   if counts[fingerprint] > baseline[fingerprint]["count"])
    shrunk = sorted(fingerprint for fingerprint in set(counts) & set(baseline)
                    if counts[fingerprint] < baseline[fingerprint]["count"])
    resolved = sorted(set(baseline) - set(counts))
    print(f"Android Lint error-level findings: {len(errors)}; distinct fingerprints: {len(counts)}")
    print(f"Lint baseline fingerprints: {len(baseline)}; new fingerprints: {len(new)}; "
          f"increased fingerprints: {len(grown)}; decreased fingerprints: {len(shrunk)}; "
          f"resolved fingerprints: {len(resolved)}")
    if security:
        for finding in security:
            print(f"  [Security] {finding['rule']} | {finding['file']}:{finding['line']} | {finding['message']}")
        raise ValueError("Android Lint reported error-level security findings")
    if new:
        print("Android Lint reported error-level findings that are not in the baseline:")
        for finding in findings:
            if finding["fingerprint"] in new:
                print(f"  + {finding['rule']} | {finding['file']}:{finding['line']} | {finding['message']}")
        raise ValueError(
            f"Android Lint reported {len(new)} new error-level fingerprint(s) that are not in the baseline; "
            "fix them or, if they are pre-existing, record them in the lint baseline with a reason"
        )
    if grown:
        print("Android Lint reported more findings than the baseline allows for these fingerprints:")
        for fingerprint in grown:
            finding = next(item for item in findings if item["fingerprint"] == fingerprint)
            print(f"  + {finding['rule']} | {finding['file']}:{finding['line']} | {finding['message']}")
            print(f"      expected {baseline[fingerprint]['count']}, found {counts[fingerprint]}")
        raise ValueError(
            f"Android Lint reported {len(grown)} error-level fingerprint(s) with more findings than the "
            "baseline allows; fix the new findings or update the baseline count with a reason"
        )
    if shrunk or resolved:
        print("Lint baseline entries that shrank or disappeared; the baseline can be tightened:")
        for fingerprint in shrunk:
            print(f"  - {fingerprint} (expected {baseline[fingerprint]['count']}, found {counts[fingerprint]})")
        for fingerprint in resolved:
            print(f"  - {fingerprint} (expected {baseline[fingerprint]['count']}, found 0)")


def normalise_lint_message(message):
    """Strip the parts of a Lint message that change between builds of the same defect."""
    normalised = message
    for pattern, replacement in LINT_MESSAGE_NORMALISERS:
        normalised = pattern.sub(replacement, normalised)
    return normalised.strip()


def normalise_lint_file(path):
    """Reduce a Lint location path to a repository relative path.

    CI reports absolute paths such as
    "/home/runner/work/earhaven/earhaven/native/android/app/...". The baseline is
    keyed on the repository relative tail so that the checkout directory does
    not leak into the comparison.
    """
    text = path.replace("\\", "/")
    for root in LINT_PATH_ROOTS:
        index = text.find(root)
        if index >= 0:
            return text[index:]
    return text.lstrip("/")


def lint_fingerprint(rule, message, path):
    """Build the stable identity of a Lint finding.

    The fingerprint deliberately excludes the line number so that moving code
    does not invalidate the baseline.
    """
    return f"{rule}|{normalise_lint_message(message)}|{normalise_lint_file(path)}"


def lint_findings(issues):
    """Turn Lint issue elements into comparable findings.

    A finding without a <location> is kept with an empty file path instead of
    being dropped: an error level issue must always reach the baseline
    comparison and the security check, even when Lint could not say where it
    is. Such a finding gets the fingerprint "<rule>|<message>|" and has to be
    recorded in the baseline like any other, so it can never pass silently.
    """
    findings = []
    for issue in issues:
        locations = issue.findall("location")
        location = locations[0] if locations else None
        path = location.attrib.get("file", "") if location is not None else ""
        message = issue.attrib.get("message", "")
        rule = issue.attrib.get("id", "")
        findings.append({
            "rule": rule,
            "message": message,
            "file": normalise_lint_file(path),
            "line": location.attrib.get("line", "0") if location is not None else "0",
            "category": issue.attrib.get("category", ""),
            "fingerprint": lint_fingerprint(rule, message, path),
        })
    return findings


def parse_lint_baseline(path):
    """Parse the fingerprint baseline into a mapping of fingerprint to entry.

    Every entry is "fingerprint<TAB>count<TAB>reason". The count is how many
    findings of that fingerprint the repository has already accepted, so a
    new finding in a file that already has one is still caught. Comments and
    blank lines are ignored. A missing reason is kept as an empty string
    here; the strict check happens in read_lint_baseline.
    """
    entries = {}
    path = Path(path)
    if not path.is_file():
        return entries
    for line in path.read_text(encoding="utf-8").splitlines():
        entry = line.strip()
        if not entry or entry.startswith("#"):
            continue
        fingerprint, _, rest = entry.partition("\t")
        count_text, _, reason = rest.partition("\t")
        try:
            count = int(count_text.strip())
        except ValueError:
            count = 0
        entries[fingerprint.strip()] = {"count": count, "reason": reason.strip()}
    return entries


def read_lint_baseline(path):
    """Read the fingerprint baseline and reject entries without a reason.

    A baseline entry must always say why the finding is temporarily accepted.
    An entry without a reason, or with an unfilled placeholder, is a defect in
    the baseline itself and must fail the check rather than silently accept
    the finding.
    """
    entries = parse_lint_baseline(path)
    for number, (fingerprint, entry) in enumerate(entries.items(), start=1):
        if not entry["reason"]:
            raise ValueError(f"Lint baseline entry {number} has no reason: {fingerprint}")
        if LINT_REASON_PLACEHOLDER in entry["reason"]:
            raise ValueError(f"Lint baseline entry {number} still has a placeholder reason: {fingerprint}")
    return entries


def write_scope():
    with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as stream:
        event = json.load(stream)
    event_name = os.environ["GITHUB_EVENT_NAME"]
    paths, full = changed_paths(event, event_name)
    checks = plan(paths, full=full, android_exists=Path("native/android/gradlew").is_file(),
                  ios_exists=Path("native/ios/EarHaven.xcodeproj/project.pbxproj").is_file(),
                  review_enabled=os.environ.get("DEPENDENCY_REVIEW_ENABLED") == "true", is_pr=event_name == "pull_request")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        for job, requested in checks.items():
            output.write(f"{job}={str(requested).lower()}\n")
    risk = risk_level(paths)
    test_paths = sum(any(part.lower().endswith(("test", "tests")) for part in path.split("/")) for path in paths)
    core_paths = sum(affects_core(path) for path in paths)
    dependency_paths = sum(affects_dependencies(path) for path in paths)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        summary.write("## 本次检查范围\n\n")
        summary.write(f"- 风险线索 `{risk}`，涉及 {core_paths} 个核心路径和 {dependency_paths} 个依赖或构建配置路径。\n")
        summary.write(f"- 本次差异涉及 {test_paths} 个测试路径。实际覆盖范围以平台测试报告为准。\n")
        for label, key in (("原生 Android", "android"), ("原生 iOS", "ios"), ("依赖差异审查", "dependencies")):
            summary.write(f"- {label} {'执行' if checks[key] else '本次未触发'}。\n")
        if event_name == "pull_request" and len((event["pull_request"].get("body") or "").strip()) < 40:
            summary.write("- PR 说明较短，请补充修改目的和实际验证结果。\n")


def empty_files(paths):
    """Tracked files with no content. A zero-byte file is never intentional here."""
    return [path for path in paths
            if (Path(path).is_file() and Path(path).stat().st_size == 0)]


def main():
    command = sys.argv[1]
    if command == "scope":
        write_scope()
    elif command == "private-files":
        rejected = sum(private_path(path) for path in git_paths("ls-files"))
        if rejected:
            print(f"Repository contains {rejected} tracked private or generated paths")
            return 1
    elif command == "empty-files":
        empty = empty_files(git_paths("ls-files"))
        if empty:
            print("Repository contains empty tracked files: " + ", ".join(empty))
            return 1
    elif command == "gate":
        required = {"scope": os.environ["SCOPE"], "secret-scan": os.environ["SECRET_SCAN"]}
        optional = {name.lower(): (os.environ[f"RUN_{name}"] == "true", os.environ[name])
                    for name in ("ANDROID", "IOS", "DEPENDENCIES")}
        failures = job_gate(required, optional)
        if failures:
            print("Failed or unexpectedly skipped checks: " + ", ".join(failures))
            return 1
    elif command == "lint":
        lint_report(sys.argv[2])
    elif command == "ios-minimum":
        ios_minimum(sys.argv[2])
    else:
        raise ValueError("Unknown CI check command")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
