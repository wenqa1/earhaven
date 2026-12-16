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

APP_TREE = "ae335e8bdc795121dfc3d8372cad6b3e60af7951"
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


def failed_checkpoint(failure):
    # Xcode may repeat a diagnostic. Do not infer a stage from ambiguous or partial markers.
    points = {point for stream in (failure.stdout, failure.stderr)
              for point in re.findall(r"\[theme-check:([a-z-]{1,64})\]", stream or "")}
    if len(points) == 1 and points <= CHECKPOINTS:
        return points.pop()


def require(ok):
    if not ok:
        raise ValueError("theme acceptance invariant")


def hosted():
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
        "RUNNER_ARCH": "X64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REF": "refs/heads/6.3achonggou", "DEVELOPER_DIR": "/Applications/Xcode_26.6.app/Contents/Developer",
    }
    require(all(os.environ.get(k) == v for k, v in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == "x86_64")
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    require(event["after"] == event["head_commit"]["id"] == os.environ["GITHUB_SHA"])
    require("[ios-theme-taps-26]" in event["head_commit"]["message"])
    require(ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve())
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents)
    return temp


def source_checks():
    require(template.git(ROOT, "rev-parse", "HEAD").decode().strip() == os.environ["GITHUB_SHA"])
    require(template.git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE)
    require(not template.git(ROOT, "status", "--porcelain", "--", "rebuild/ios", ".github/qa"))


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


def run(work, record, mark):
    mark("source")
    source_checks()
    archive = template.git(ROOT, "archive", "HEAD:rebuild/ios")
    subprocess.run(["tar", "-xf", "-", "-C", str(work)], input=archive, check=True, timeout=20)
    project = add_ui_target(work)
    mark("toolchain")
    require(output("sw_vers", "-productVersion").startswith("26."))
    require(output("xcrun", "xcodebuild", "-version").splitlines() == ["Xcode 26.6", "Build version 17F113"])
    require(output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == "26.5")
    require(MODEL == "com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro-Max")
    require(RUNTIME == "com.apple.CoreSimulator.SimRuntime.iOS-26-5")
    record.update(appTree=APP_TREE, testSHA256=TEST_HASH, xcode="26.6 (17F113)")
    mark("inventory")
    inventory = json.loads(sim("list", "--json", timeout=105))
    require(any(r["identifier"] == RUNTIME and r["isAvailable"] and r["version"] == "26.5"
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
        mark("xcodebuild-test")
        bundle = work / "Theme.xcresult"
        try:
            output("xcrun", "xcodebuild", "test", "-project", str(project), "-scheme", SUITE,
                   "-configuration", "Debug", "-destination", f"platform=iOS Simulator,id={udid}",
                   "-parallel-testing-enabled", "NO", "-derivedDataPath", str(work / "derived"),
                   "-resultBundlePath", str(bundle), f"-only-testing:{SUITE}/{CASE}",
                   "CODE_SIGNING_ALLOWED=NO", timeout=900)
        except subprocess.CalledProcessError as failure:
            # Surface only fixed, non-sensitive checkpoints. No logs, snapshots, or attachments.
            point = failed_checkpoint(failure)
            if point:
                mark(point)
            raise
        mark("verify-xcresult")
        record["xcresult"] = verify_result(bundle, udid)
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
    receipt = {"scope": "theme-pairs-glass-and-relaunch", "head": os.environ["GITHUB_SHA"],
               "result": "not-passed", "cleanup": "not-created"}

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
