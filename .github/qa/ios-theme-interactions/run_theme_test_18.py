"""Run the unchanged appearance XCTest on the pre-iOS-26 material fallback only."""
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

import run_theme_test as theme
from run_theme_test import CASE, SUITE, require
from prepare_picker_cancel_pilot import git

ROOT = Path(__file__).resolve().parents[3]
# Only stateless helpers, not the other lane's app fixtures, test, or launch route.
sys.path.insert(0, str(ROOT / ".github/qa/ios-empty-player"))
import run_empty_player_test as intel
from ios_home_glass_smoke import stop_build_group

APP_TREE = "58ad273af64cf4158d77d5f2da423b9758070315"
TEST_HASH = "7617e47ec9e7be603558fce60531fdfb094e6b890c191718ec40e9627882a6ab"
MARKER = "[ios-theme-taps-18]"


def hosted():
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
        "RUNNER_ARCH": "X64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": "themes-18",
        "DEVELOPER_DIR": "/Applications/Xcode_16.4.app/Contents/Developer",
    }
    require(all(os.environ.get(k) == v for k, v in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == "x86_64")
    require(ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve() == theme.ROOT == intel.ROOT)
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    head = os.environ["GITHUB_SHA"]
    require(re.fullmatch("[0-9a-f]{40}", head) and event["after"] == head == event["head_commit"]["id"])
    require(re.findall(r"\[(?:ios|android)-[^\]\n]+\]", event["head_commit"]["message"], re.I) == [MARKER])
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(temp != ROOT and ROOT not in temp.parents)
    return temp


def source_checks():
    require(git(ROOT, "rev-parse", "HEAD").decode().strip() == os.environ["GITHUB_SHA"])
    require(git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE)
    require(theme.TEST_HASH == TEST_HASH and CASE == "ThemeChoiceUITests/testThemeChoicesAndGlassPersistence")
    require(not git(ROOT, "status", "--porcelain", "--untracked-files=all", "--", "rebuild/ios",
                    "rebuild/ci", ".github/qa", ".github/workflows/rebuild-ios-theme-18.yml"))


def xcode(work, project, destination, action, *options, timeout, mark):
    mark(action)
    cmd = ["xcrun", "xcodebuild", "-project", str(project), "-scheme", SUITE, "-configuration", "Debug",
           "-destination", destination, "-parallel-testing-enabled", "NO", "-jobs", "2",
           "-derivedDataPath", str(work / "derived"), "ARCHS=x86_64", "CODE_SIGNING_ALLOWED=NO",
           *options, action]
    # Keep compiler and XCTest output in disposable scratch, never in CI logs or artifacts.
    log = work / (action + ".log")
    with log.open("xb") as stream:
        process = subprocess.Popen(cmd, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            code = process.wait(timeout=timeout)
        except (subprocess.TimeoutExpired, InterruptedError, KeyboardInterrupt):
            stop_build_group(process)
            raise
    if code:
        if action == "test-without-building":
            with log.open(encoding="utf-8", errors="replace") as stream:
                points = {key for line in stream for key in re.findall(r"\[theme-check:([a-z-]{1,64})\]", line)}
            if len(points) == 1 and points <= theme.CHECKPOINTS:
                mark(points.pop())
        raise subprocess.CalledProcessError(code, cmd)


def verify_result(bundle, udid):
    # Preserve the original exact single-case, success, count and UUID gates, and
    # bind the actual xcresult to the intended 18.5 simulator as well.
    counts = theme.verify_result(bundle, udid)
    summary = json.loads(intel.output("xcrun", "xcresulttool", "get", "test-results", "summary",
                                      "--path", str(bundle)))
    only, = summary["devicesAndConfigurations"]
    device = only["device"]
    require(device["deviceId"].upper() == udid and device["platform"] == "iOS Simulator" and
            device["osVersion"] == "18.5" and device["modelName"] == "iPhone 16 Pro Max")
    require(summary["result"] == "Passed" and
            all(type(value) is int and summary[key] == value for key, value in counts.items()))
    return counts


def run(work, record, mark):
    mark("source")
    source_checks()
    archive = git(ROOT, "archive", "HEAD:rebuild/ios")
    subprocess.run(["tar", "-xf", "-", "-C", str(work)], input=archive, check=True,
                   stderr=subprocess.PIPE, timeout=30)
    project = theme.add_ui_target(work)
    mark("toolchain")
    require(intel.output("sw_vers", "-productVersion").startswith("15."))
    require(intel.output("xcrun", "xcodebuild", "-version").splitlines() == ["Xcode 16.4", "Build version 16F6"])
    require(intel.output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == "18.5")
    require(intel.MODEL == "com.apple.CoreSimulator.SimDeviceType.iPhone-16-Pro-Max")
    require(intel.RUNTIME == "com.apple.CoreSimulator.SimRuntime.iOS-18-5")
    record.update(appTree=APP_TREE, testSHA256=TEST_HASH, xcode="16.4 (16F6)")
    xcode(work, project, "generic/platform=iOS Simulator", "build-for-testing", timeout=520, mark=mark)
    mark("inventory")
    inventory = json.loads(intel.sim("list", "--json", timeout=100))
    require(any(r["identifier"] == intel.RUNTIME and r["isAvailable"] and r["version"] == "18.5"
                for r in inventory["runtimes"]))
    require(any(t["identifier"] == intel.MODEL and t["name"] == "iPhone 16 Pro Max"
                for t in inventory["devicetypes"]))
    existing = {row["udid"].upper() for rows in inventory["devices"].values() for row in rows}
    mark("create")
    name = "EarHaven-Theme18-" + uuid.uuid4().hex
    record["cleanup"] = "unconfirmed"
    udid = intel.sim("create", name, intel.MODEL, intel.RUNTIME).upper()
    require(str(uuid.UUID(udid)).upper() == udid and udid not in existing)
    intel.check_device(udid, name, "Shutdown")
    try:
        mark("boot")
        intel.sim("bootstatus", udid, "-b", timeout=325)
        intel.check_device(udid, name, "Booted")
        record.update(runtime="iOS 18.5", device="iPhone 16 Pro Max")
        mark("simulator-display")
        intel.sim("ui", udid, "appearance", "light")
        intel.sim("ui", udid, "content_size", "large")
        bundle = work / "Theme18.xcresult"
        xcode(work, project, f"platform=iOS Simulator,id={udid}", "test-without-building",
              "-resultBundlePath", str(bundle), f"-only-testing:{SUITE}/{CASE}", timeout=900, mark=mark)
        mark("verify-xcresult")
        record["xcresult"] = verify_result(bundle, udid)
        record["verifiedCase"] = CASE
        mark("cleanup")
    finally:
        try:
            intel.sim("shutdown", udid)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass
        intel.sim("delete", udid)
        require(udid not in intel.device_rows())
        record["cleanup"] = "deleted"
    mark("checkout-integrity")
    source_checks()


def main():
    temp = hosted()
    proof = temp / "earhaven-theme-taps-18"
    proof.mkdir(mode=0o700)
    record = {"scope": "ios-18.5-fallback-theme-pairs-glass-and-relaunch", "head": os.environ["GITHUB_SHA"],
              "result": "not-passed", "cleanup": "not-created", "simulatorOnly": True, "iOS26Proof": False}

    def mark(stage):
        record["stage"] = stage
        pending = proof / "stage.tmp"
        pending.write_text(json.dumps(record, sort_keys=True) + "\n", encoding="utf-8")
        pending.replace(proof / "stage.json")
        print("Theme 18 proof:", stage, flush=True)

    def interrupt(*_):
        raise InterruptedError

    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGINT, interrupt)
    try:
        with tempfile.TemporaryDirectory(dir=temp, prefix="earhaven-theme18-") as work:
            run(Path(work), record, mark)
    except Exception as error:
        record["error"] = type(error).__name__
        mark(record.get("stage", "preflight"))
        return 1
    record["result"] = "passed"
    mark("complete")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
