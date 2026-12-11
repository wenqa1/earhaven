"""Regenerate or extend the Android Lint error baseline.

The baseline lists the error level lint findings that the repository has
already accepted. The CI check in ci_checks.py blocks any error level
finding whose fingerprint is not listed there, and blocks a fingerprint that
shows up more often than the baseline allows, so this script is the tool
that keeps the baseline honest.

A fingerprint is "rule id + message + file path"; the line number is not
part of it, so moving code around does not invalidate an entry. Every
entry also records how many findings of that fingerprint are accepted,
because one file can hold many findings of the same rule and message.

Both this script and the CI check compute fingerprints with the very same
functions from ci_checks, so the two can never drift apart.

Usage (run from the repository root, with the script path and not with -m,
so that the sibling ci_checks module is importable):

    python .github/scripts/review/lint_baseline.py \
        --report native/android/app/build/reports/lint-results-debug.xml

The script never rewrites the baseline file unless --write is given. Even
then, entries that are new get a placeholder reason; a human has to write
down why each finding is temporarily accepted before the baseline is
committed, because ci_checks.py refuses a baseline entry without a reason.
"""

import argparse
from pathlib import Path
import sys
import xml.etree.ElementTree as ElementTree

sys.path.insert(0, str(Path(__file__).resolve().parent))

from ci_checks import (  # noqa: E402  - the path has to be set up before the import
    LINT_BASELINE,
    LINT_ERROR_SEVERITIES,
    lint_findings,
    parse_lint_baseline,
)

REASON_PLACEHOLDER = "TODO: 写明这条为什么暂时豁免"
FINGERPRINT_COUNT_MARKER = "# 指纹数:"
ERROR_COUNT_MARKER = "# 错误级诊断条数:"


def read_findings(report_path):
    report = ElementTree.parse(report_path).getroot()
    if report.tag != "issues":
        raise ValueError("Android Lint did not provide a valid diagnostics report")
    issues = [issue for issue in report.findall("issue") if issue.attrib.get("severity") in LINT_ERROR_SEVERITIES]
    return lint_findings(issues)


def collect(report_path, baseline_path):
    """Return the reported findings and the comparison against the baseline."""
    findings = read_findings(report_path)
    reported = {}
    for finding in findings:
        entry = reported.setdefault(finding["fingerprint"], {
            "rule": finding["rule"],
            "message": finding["message"],
            "file": finding["file"],
            "line": finding["line"],
            "count": 0,
        })
        entry["count"] += 1
        if int(finding["line"] or 0) < int(entry["line"] or 0):
            entry["line"] = finding["line"]
    baseline = parse_lint_baseline(baseline_path)
    new = sorted(set(reported) - set(baseline))
    resolved = sorted(set(baseline) - set(reported))
    unchanged = sorted(set(reported) & set(baseline))
    return reported, baseline, new, resolved, unchanged


def read_header(baseline_path):
    """Keep the comment header of the existing baseline file."""
    path = Path(baseline_path)
    if path.is_file():
        header = []
        for line in path.read_text(encoding="utf-8").splitlines():
            if not line.startswith("#"):
                break
            header.append(line)
        if header:
            return header
    return ["# Android Lint 已知错误基线"]


def render_header(header, fingerprint_count, error_count):
    """Refresh the counts in the header, keep every other line."""
    rendered = []
    replaced = set()
    for line in header:
        if line.startswith(FINGERPRINT_COUNT_MARKER):
            rendered.append(f"{FINGERPRINT_COUNT_MARKER} {fingerprint_count}")
            replaced.add("fingerprints")
        elif line.startswith(ERROR_COUNT_MARKER):
            rendered.append(f"{ERROR_COUNT_MARKER} {error_count}")
            replaced.add("errors")
        else:
            rendered.append(line)
    if "fingerprints" not in replaced:
        rendered.append(f"{FINGERPRINT_COUNT_MARKER} {fingerprint_count}")
    if "errors" not in replaced:
        rendered.append(f"{ERROR_COUNT_MARKER} {error_count}")
    return rendered


def render_baseline(report_path, baseline_path):
    """Render the whole baseline file for a report, keeping the known reasons."""
    reported, baseline, new, resolved, _ = collect(report_path, baseline_path)
    error_count = sum(finding["count"] for finding in reported.values())
    header = render_header(read_header(baseline_path), len(reported), error_count)
    lines = list(header)
    lines.append("")
    for fingerprint in sorted(reported):
        finding = reported[fingerprint]
        reason = baseline.get(fingerprint, {}).get("reason") or REASON_PLACEHOLDER
        lines.append(f"{fingerprint}\t{finding['count']}\t{reason}  "
                     f"# 首次出现于第 {finding['line']} 行")
    return "\n".join(lines) + "\n", new, resolved, reported


def main():
    parser = argparse.ArgumentParser(description="Regenerate the Android Lint error baseline")
    parser.add_argument("--report", default="native/android/app/build/reports/lint-results-debug.xml",
                        help="path of the lint XML report")
    parser.add_argument("--baseline", default=str(LINT_BASELINE), help="path of the baseline file")
    parser.add_argument("--write", action="store_true",
                        help="write the regenerated baseline back to the baseline file")
    args = parser.parse_args()

    report_path = Path(args.report)
    baseline_path = Path(args.baseline)
    if not report_path.is_file():
        raise SystemExit(f"Lint report not found: {report_path}")

    reported, baseline, new, resolved, unchanged = collect(report_path, baseline_path)
    error_count = sum(finding["count"] for finding in reported.values())
    print(f"报告: {report_path}")
    print(f"错误级诊断: {error_count} 条")
    print(f"去重指纹: {len(reported)} 条")
    print(f"基线已有: {len(unchanged)} 条")
    print(f"新增指纹: {len(new)} 条")
    print(f"基线中已消失: {len(resolved)} 条")
    if resolved:
        print("\n基线中已不再出现的指纹（应从基线文件中删除）:")
        for fingerprint in resolved:
            print(f"  - {fingerprint}")
    if new:
        print("\n新增指纹（需要逐条写明豁免理由后才能进入基线）:")
        for fingerprint in new:
            finding = reported[fingerprint]
            print(f"  + {finding['rule']} | {finding['file']}:{finding['line']} | {finding['message']}")
            print(f"      {fingerprint}  共 {finding['count']} 处")
    else:
        print("\n没有新增指纹，基线与报告一致。")

    if args.write:
        content, _, _, _ = render_baseline(report_path, baseline_path)
        baseline_path.write_text(content, encoding="utf-8")
        print(f"\n已写入 {baseline_path}")
        if new:
            print("新增条目目前是占位理由，必须逐条补全后才能提交。")
    elif new:
        print("\n加 --write 可以把上表写入基线文件（新增条目的理由会先留成占位符，需要人工补全）。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
