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


def lint_report(path):
    report = ElementTree.parse(path).getroot()
    if report.tag != "issues":
        raise ValueError("Android Lint did not provide a valid diagnostics report")
    errors = [issue for issue in report.findall("issue") if issue.attrib.get("severity") in {"Error", "Fatal"}]
    security = [issue for issue in errors if issue.attrib.get("category", "").split(":")[0] == "Security"]
    print(f"Android Lint error-level findings: {len(errors)}; security findings: {len(security)}")
    if security:
        raise ValueError("Android Lint reported error-level security findings")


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
