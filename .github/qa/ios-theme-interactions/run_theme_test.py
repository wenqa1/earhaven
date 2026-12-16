"""Opt-in GitHub-hosted XCUITest. Operate only on a newly-created simulator."""
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import signal
import subprocess
import sys
import tempfile
import uuid

QA = Path(__file__).resolve().parent
ROOT = QA.parents[2]
# Reuse only the existing stateless PBX renderer and simulator utilities.
# Never run the Files pilot, mutate its configuration, or bundle its tests.
sys.path.insert(0, str(QA.parent / "ios-files-cancel"))
import prepare_picker_cancel_pilot as template
from run_picker_cancel_pilot import MODEL, RUNTIME, check_created, devices, output, sim

APP_TREE = "1028ab457bd38c9d2095b7dcc5b01cb461117b88"
IMAGE = "20261208.0923.1"
PREFIX = "EarHavenTheme26:"
TRACED_HASH = "5afdd7eadbc18043e1ffa28412e0e3d574cca7d20048084328592dcb4a6d2479"
SUITE = "EarHavenThemeQA"
SOURCE = "ThemeChoiceUITests.swift"
CASE = "ThemeChoiceUITests/testThemeChoicesAndGlassPersistence"
TEST_HASH = "7617e47ec9e7be603558fce60531fdfb094e6b890c191718ec40e9627882a6ab"
PROJECT_HASH = "353659a27ffd1ba4bb92707d5c48ddbcf95da8f96cc78c285baf5cb341e09949"
SCHEME_HASH = "44e359675765583ce99f071d9250e7df886357094f704bec7ba07c17e653b572"
CHECKPOINTS = {"home", "settings", "choice", "switch", "scroll", "control", "tap", "dismiss", "terminate"} | {
    f"glass-{phase}-{field}"
    for phase in ("initial", "after-grid", "after-frost", "after-edge", "after-off", "restored-off",
                  "after-on", "before-reset", "after-reset", "restored-defaults")
    for field in ("switch-presence", "frost-presence", "edge-presence", "switch-enabled", "switch-value",
                  "frost-enabled", "edge-enabled", "frost-value", "edge-value")
}


def require(ok):
    if not ok:
        raise ValueError("theme acceptance invariant")


def hosted():
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
        "RUNNER_ARCH": "X64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": "themes",
        "DEVELOPER_DIR": "/Applications/Xcode_26.6.app/Contents/Developer",
    }
    require(all(os.environ.get(k) == v for k, v in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == "x86_64")
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    require(event["after"] == event["head_commit"]["id"] == os.environ["GITHUB_SHA"])
    require(re.fullmatch("[0-9a-f]{40}", event["after"]))
    require(re.findall(r"\[(?:ios|android)-[^\]\n]+\]", event["head_commit"]["message"], re.I) ==
            ["[ios-theme-taps-26]"])
    require(ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve())
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents)
    return temp


def source_checks():
    require(template.git(ROOT, "rev-parse", "HEAD").decode().strip() == os.environ["GITHUB_SHA"])
    require(template.git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE)
    require(not template.git(ROOT, "status", "--porcelain", "--untracked-files=all", "--", "rebuild/ios",
                             "rebuild/ci", ".github/qa", ".github/workflows/rebuild-ios-theme-interactions.yml"))
    require(hashlib.sha256((QA / "run_theme_test_18.py").read_bytes()).hexdigest() ==
            "dab46a170c0506bd252fc2f508e3cc87499ce8d1f07fabefeff04e48408e8426")


def add_ui_target(ios):
    project = ios / "EarHaven.xcodeproj"
    pbx = project / "project.pbxproj"
    schemes = project / "xcshareddata/xcschemes"
    body = template.scratch_project(pbx.read_text()).replace(template.SCHEME, SUITE)
    body = body.replace(template.SOURCE, SOURCE).replace("backuppicker.qa", "theme.qa")
    scheme = template.scratch_scheme((schemes / "EarHaven.xcscheme").read_text()).replace(template.SCHEME, SUITE)
    test = (QA / SOURCE).read_bytes()
    require(hashlib.sha256(body.encode()).hexdigest() == PROJECT_HASH)
    require(hashlib.sha256(scheme.encode()).hexdigest() == SCHEME_HASH)
    require(hashlib.sha256(test).hexdigest() == TEST_HASH)
    (ios / "QA").mkdir()
    (ios / "QA" / SOURCE).write_bytes(test)
    pbx.write_text(body)
    (schemes / (SUITE + ".xcscheme")).write_text(scheme)
    return project


def verify_result(bundle, udid):
    def read(section):
        return json.loads(output("xcrun", "xcresulttool", "get", "test-results", section, "--path", str(bundle)))
    summary = read("summary")
    require(summary["result"] == "Passed" and summary["totalTestCount"] == summary["passedTests"] == 1)
    require(summary["failedTests"] == summary["skippedTests"] == summary["expectedFailures"] == 0)
    device, = summary["devicesAndConfigurations"]
    require(device["device"]["deviceId"].upper() == udid)
    nodes = read("tests")["testNodes"]
    cases = []
    while nodes:
        node = nodes.pop()
        if node["nodeType"] == "Test Case":
            cases.append(node)
        nodes.extend(node.get("children", []))
    case, = cases
    require(case["result"] == "Passed" and case["nodeIdentifier"].removesuffix("()") in
            (CASE, SUITE + "/" + CASE, SUITE + "." + CASE))
    return {k: summary[k] for k in ("passedTests", "totalTestCount", "failedTests", "skippedTests", "expectedFailures")}


def read_result(bundle, section, *args):
    return json.loads(output("xcrun", "xcresulttool", "get", "test-results", section,
                             "--path", str(bundle), *args, timeout=15))


def native_summary(bundle, udid):
    summary = read_result(bundle, "summary")
    only, = summary["devicesAndConfigurations"]
    device = only["device"]
    require(device["deviceId"].upper() == udid and device["platform"] == "iOS Simulator" and
            device["osVersion"] == "26.5" and device["modelName"] == "iPhone 17 Pro Max")
    require(all(type(summary[key]) is int for key in
                ("totalTestCount", "failedTests", "passedTests", "skippedTests", "expectedFailures")))
    return summary


def failure_stage(bundle, udid, progress):
    # Read only the exact failed case's structured activities, never console text,
    # failure descriptions or attachments. A checkpoint is not a pass or a cause.
    def activities(rows):
        for row in rows:
            title = row.get("title", "")
            if title.startswith(PREFIX):
                yield title[len(PREFIX):]
            for key in ("activities", "childActivities"):
                yield from activities(row.get(key, []))

    fallback = "test-without-building"
    try:
        summary = native_summary(bundle, udid)
        require(summary["result"] == "Failed")
        counts = [summary[key] for key in ("totalTestCount", "failedTests", "passedTests",
                                           "skippedTests", "expectedFailures")]
        nodes, cases = read_result(bundle, "tests")["testNodes"], []
        while nodes:
            node = nodes.pop()
            if node["nodeType"] == "Test Case":
                cases.append(node)
            nodes.extend(node.get("children", []))
        if not cases and counts == [0, 0, 0, 0, 0]:
            return "xcresult-no-recorded-case"
        case, = cases
        test_id = case["nodeIdentifier"]
        identifiers = (CASE, SUITE + "/" + CASE, SUITE + "." + CASE)
        require(counts == [1, 1, 0, 0, 0] and case["result"] == "Failed" and
                test_id.removesuffix("()") in identifiers)
        fallback = "case-failed-no-trace"
        result = read_result(bundle, "activities", "--test-id", test_id)
        run, = result if isinstance(result, list) else [result]
        require(run.get("testId", test_id).removesuffix("()") in identifiers)
        trace = list(activities(run["activities"]))
        if trace:
            fallback = "case-failed-ambiguous"
            return progress(trace)
    except (ValueError, TypeError, AttributeError, KeyError, RecursionError, subprocess.SubprocessError, OSError):
        pass
    return fallback


def run(work, record, mark):
    mark("source")
    source_checks()
    # Lazy import: the fallback imports our renderer and verify_result. Use only its
    # stateless test instrumentation, stage validator and bounded xcodebuild helper.
    import run_theme_test_18 as shared
    require(shared.ROOT == ROOT and shared.CASE == CASE and shared.SUITE == SUITE)
    archive = template.git(ROOT, "archive", "HEAD:rebuild/ios")
    subprocess.run(["tar", "-xf", "-", "-C", str(work)], input=archive, check=True, stderr=subprocess.PIPE, timeout=20)
    project = add_ui_target(work)
    shared.trace_test(work)
    source = work / "QA" / SOURCE
    traced = source.read_bytes().replace(shared.PREFIX.encode(), PREFIX.encode())
    require(hashlib.sha256(traced).hexdigest() == TRACED_HASH)
    source.write_bytes(traced)
    mark("toolchain")
    require(os.environ.get("ImageVersion") == IMAGE)
    require(output("sw_vers", "-productVersion") == "26.7.3" and output("sw_vers", "-buildVersion") == "25G342")
    require(output("xcrun", "xcodebuild", "-version").splitlines() == ["Xcode 26.6", "Build version 17F113"])
    require(output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == "26.5")
    require(MODEL == "com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro-Max")
    require(RUNTIME == "com.apple.CoreSimulator.SimRuntime.iOS-26-5")
    record.update(appTree=APP_TREE, baseTestSHA256=TEST_HASH, testSHA256=TRACED_HASH, xcode="26.6 (17F113)",
                  image=IMAGE, macOS="26.7.3 (25G342)", sdk="26.5", architecture="x86_64")
    shared.xcode(work, project, "generic/platform=iOS Simulator", "build-for-testing", timeout=520, mark=mark)
    mark("inventory")
    inventory = json.loads(sim("list", "--json", timeout=105))
    require(any(r["identifier"] == RUNTIME and r["isAvailable"] is True and r["version"] == "26.5"
                for r in inventory["runtimes"]))
    require(any(t["identifier"] == MODEL and t["name"] == "iPhone 17 Pro Max" for t in inventory["devicetypes"]))
    mark("create")
    name = "EarHaven-Theme-" + uuid.uuid4().hex
    record["cleanup"] = "unconfirmed"
    udid = sim("create", name, MODEL, RUNTIME).upper()
    require(str(uuid.UUID(udid)).upper() == udid and udid not in devices(inventory))
    check_created(udid, name, "Shutdown")
    try:
        mark("boot")
        sim("bootstatus", udid, "-b", timeout=360)
        check_created(udid, name, "Booted")
        record.update(runtime="iOS 26.5", device="iPhone 17 Pro Max")
        bundle = work / "Theme.xcresult"
        try:
            shared.xcode(work, project, f"platform=iOS Simulator,id={udid}", "test-without-building",
                         "-resultBundlePath", str(bundle), f"-only-testing:{SUITE}/{CASE}", timeout=900, mark=mark)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            mark(failure_stage(bundle, udid, shared.progress))
            raise
        mark("verify-xcresult")
        counts = verify_result(bundle, udid)
        summary = native_summary(bundle, udid)
        require(summary["result"] == "Passed" and
                all(type(value) is int and summary[key] == value for key, value in counts.items()))
        record["xcresult"] = counts
        record["verifiedCase"] = CASE
        mark("cleanup")
    finally:
        try:
            sim("shutdown", udid)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass
        sim("delete", udid)
        require(udid not in devices(json.loads(sim("list", "devices", "--json"))))
        record["cleanup"] = "deleted"
    mark("checkout-integrity")
    source_checks()


def main():
    temp = hosted()
    proof = temp / "earhaven-theme-taps"
    proof.mkdir(mode=0o700)
    receipt = {"scope": "ios-26.5-theme-pairs-glass-and-relaunch", "head": os.environ["GITHUB_SHA"],
               "result": "not-passed", "cleanup": "not-created", "simulatorOnly": True}

    def mark(step):
        receipt["stage"] = step
        pending = proof / "stage.tmp"
        pending.write_text(json.dumps(receipt, sort_keys=True) + "\n")
        pending.replace(proof / "stage.json")
        print("Theme proof:", step, flush=True)

    def interrupt(*_):
        raise InterruptedError

    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGINT, interrupt)
    try:
        with tempfile.TemporaryDirectory(dir=temp, prefix="earhaven-theme-") as work:
            run(Path(work), receipt, mark)
    except Exception as error:
        receipt["error"] = type(error).__name__
        mark(receipt.get("stage", "preflight"))
        return 1
    receipt["result"] = "passed"
    mark("complete")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
