"""Hosted, disposable iOS Simulator only. No document, grant or Apple account."""
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import signal
import subprocess
import tempfile
import uuid

from prepare_picker_cancel_pilot import BASE, SCHEME, SOURCE, git, stage

APP_TREE = "deaf07d3ac6fe285ae7f0d431df60a55b227e2b9"
TEST_SHA256 = "a850239a9564ce0fb16fe59a84e1f801186f5c0e0001e6aefc2c438f5c9440ec"
# Byte-exact, independently reviewed scratch output; the app's Info.plist stays original.
REVIEWED = {
    "EarHaven.xcodeproj/project.pbxproj": "bb60d11053b62e79ecbe083f3c1a81cd0e7c8ca6f4cec12f9dd0a6563a21d1e3",
    "EarHaven.xcodeproj/xcshareddata/xcschemes/EarHavenBackupPickerQA.xcscheme":
        "9afb1cd84e4cc3d32ccb67e9d62ed7324741d076b71d0bcf23bc08e0dfe1280a",
    "EarHaven/Info.plist": "19a56d7f57bae5e28135b7235c5eee6203df2fecb76e2011b4c967205a43be5b",
    f"QA/{SOURCE}": TEST_SHA256,
}
TEST = "BackupPickerCancelUITests/testCancelSystemBackupPicker"
RUNTIME = "com.apple.CoreSimulator.SimRuntime.iOS-26-5"
MODEL = "com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro-Max"
REPO = Path(__file__).resolve().parents[3]


def require(condition):
    if not condition:
        raise ValueError("pilot invariant failed")


def hosted_runner():
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
        "RUNNER_OS": "macOS", "RUNNER_ARCH": "ARM64", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_REF": "refs/heads/6.3achonggou",
        "DEVELOPER_DIR": "/Applications/Xcode_26.6.app/Contents/Developer",
    }
    require(all(os.environ.get(k) == v for k, v in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == "arm64")
    require(Path(os.environ["GITHUB_WORKSPACE"]).resolve() == REPO)
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    require("[ios-files-cancel-pilot-26]" in event["head_commit"]["message"])
    require(event["after"] == os.environ["GITHUB_SHA"] == event["head_commit"]["id"])
    require(re.fullmatch("[a-f0-9]{40}", event["after"]))
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(temp != REPO and REPO not in temp.parents)
    return temp


def output(*command, timeout=25):
    return subprocess.check_output(command, stderr=subprocess.PIPE, timeout=timeout, text=True).strip()


def sim(*args, timeout=30):
    return output("xcrun", "simctl", *args, timeout=timeout)


def devices(inventory):
    return {device["udid"].upper(): (runtime, device)
            for runtime, rows in inventory["devices"].items() for device in rows}


def check_created(udid, name, state):
    runtime, device = devices(json.loads(sim("list", "devices", "--json")))[udid]
    require(runtime == RUNTIME and device["name"] == name and device["state"] == state)
    require(device["deviceTypeIdentifier"] == MODEL and device["isAvailable"] is True)


def prove_cancel(project, scratch, udid, mark):
    result = scratch / "Cancel.xcresult"
    mark("xcodebuild-test")
    try:
        output("xcrun", "xcodebuild", "test", "-project", str(project), "-scheme", SCHEME,
               "-configuration", "Debug", "-destination", f"platform=iOS Simulator,id={udid}",
               "-parallel-testing-enabled", "NO", "-derivedDataPath", str(scratch / "derived"),
               "-resultBundlePath", str(result), f"-only-testing:{SCHEME}/{TEST}", timeout=720)
    except subprocess.CalledProcessError as failure:
        # Never publish XCTest logs or diagnostic attachments.
        trace = failure.stdout + failure.stderr
        for marker in ("picker-ax-host", "app-route"):
            if marker + ":" in trace:
                mark(marker)
                break
        raise
    mark("verify-xcresult")
    query = ("xcrun", "xcresulttool", "get", "test-results")
    summary = json.loads(output(*query, "summary", "--path", str(result)))
    require(summary["result"] == "Passed" and summary["passedTests"] == summary["totalTestCount"] == 1)
    require(summary["failedTests"] == summary["skippedTests"] == summary["expectedFailures"] == 0)
    only, = summary["devicesAndConfigurations"]
    require(only["device"]["deviceId"].upper() == udid)
    nodes = json.loads(output(*query, "tests", "--path", str(result)))["testNodes"]
    cases = []
    while nodes:
        node = nodes.pop()
        if node["nodeType"] == "Test Case":
            cases.append(node)
        nodes.extend(node.get("children", []))
    case, = cases
    identifier = case["nodeIdentifier"].removesuffix("()")
    require(case["result"] == "Passed" and identifier in (TEST, f"{SCHEME}.{TEST}", f"{SCHEME}/{TEST}"))
    return {k: summary[k] for k in ("totalTestCount", "passedTests", "failedTests", "skippedTests", "expectedFailures")}


def run(temp, receipt, mark):
    mark("source")
    head = os.environ["GITHUB_SHA"]
    require(git(REPO, "rev-parse", "HEAD").decode().strip() == head)
    git(REPO, "merge-base", "--is-ancestor", BASE, head)
    for ref in (BASE, head):
        require(git(REPO, "rev-parse", ref + ":rebuild/ios").decode().strip() == APP_TREE)
    require(not git(REPO, "status", "--porcelain", "--", "rebuild/ios", ".github/qa/ios-files-cancel"))
    with tempfile.TemporaryDirectory(prefix="earhaven-picker-", dir=temp) as work:
        scratch = Path(work) / "stage"
        mark("archive")
        project = stage(REPO, scratch)
        for relative, digest in REVIEWED.items():
            require(hashlib.sha256((project.parent / relative).read_bytes()).hexdigest() == digest)
        receipt.update(appCommit=BASE, appTree=APP_TREE, testSHA256=TEST_SHA256)
        mark("toolchain")
        require(output("sw_vers", "-productVersion").startswith("26."))
        require(output("xcrun", "xcodebuild", "-version").splitlines() == ["Xcode 26.6", "Build version 17F113"])
        require(output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == "26.5")
        receipt.update(xcode="26.6 (17F113)", simulatorSDK="26.5")
        mark("runtime")
        inventory = json.loads(sim("list", "--json"))
        require(any(r["identifier"] == RUNTIME and r["isAvailable"] and r["version"] == "26.5"
                    for r in inventory["runtimes"]))
        require(any(d["identifier"] == MODEL and d["name"] == "iPhone 17 Pro Max"
                    for d in inventory["devicetypes"]))
        existing = devices(inventory)
        name = "EarHaven-Cancel-" + uuid.uuid4().hex
        receipt["cleanup"] = "unconfirmed"
        mark("create")
        udid = sim("create", name, MODEL, RUNTIME).upper()
        require(str(uuid.UUID(udid)).upper() == udid and udid not in existing)
        # If ownership is ambiguous do not touch any device, even to clean up.
        mark("created-device")
        check_created(udid, name, "Shutdown")
        try:
            mark("boot")
            sim("boot", udid)
            sim("bootstatus", udid, timeout=300)
            check_created(udid, name, "Booted")
            receipt.update(runtime="iOS 26.5", device="iPhone 17 Pro Max")
            receipt["xcresult"] = prove_cancel(project, scratch, udid, mark)
            receipt["verifiedCase"] = TEST
            mark("cleanup")
        finally:
            # Only the strictly validated, newly returned UUID is ever targeted.
            try:
                sim("shutdown", udid)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                pass  # Already shut down or failed to boot: still try to delete our own device.
            sim("delete", udid)
            require(udid not in devices(json.loads(sim("list", "devices", "--json"))))
            receipt["cleanup"] = "deleted"
    mark("checkout-integrity")
    require(not git(REPO, "status", "--porcelain", "--", "rebuild/ios", ".github/qa/ios-files-cancel"))


def main():
    temp = hosted_runner()
    directory = temp / "earhaven-files-cancel"
    directory.mkdir(mode=0o700)
    receipt = {"scope": "system-files-cancel-only", "head": os.environ["GITHUB_SHA"],
               "result": "not-passed", "cleanup": "not-created"}

    def mark(step):
        receipt["stage"] = step
        pending = directory / "stage.tmp"
        pending.write_text(json.dumps(receipt, sort_keys=True) + "\n")
        pending.replace(directory / "stage.json")
        print("Files cancel:", step, flush=True)

    def interrupted(_number, _frame):
        raise InterruptedError

    signal.signal(signal.SIGTERM, interrupted)
    signal.signal(signal.SIGINT, interrupted)
    try:
        run(temp, receipt, mark)
    except Exception as failure:
        receipt["error"] = type(failure).__name__
        if isinstance(failure, subprocess.CalledProcessError):
            receipt["exitCode"] = failure.returncode
        mark(receipt.get("stage", "preflight"))
        return 1
    receipt["result"] = "passed"
    mark("complete")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
