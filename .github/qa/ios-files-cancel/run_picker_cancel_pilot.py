"""Hosted, disposable iOS Simulator only. No document, grant or Apple account."""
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
import time
import uuid

from prepare_picker_cancel_pilot import BASE, INTEL_BASE, SCHEME, SOURCE, git, stage

APP_TREE = "deaf07d3ac6fe285ae7f0d431df60a55b227e2b9"
INTEL_TREE = "ae335e8bdc795121dfc3d8372cad6b3e60af7951"
INTEL_IMAGE = "20261208.0923.1"
ARM_MARK = "[ios-files-cancel-pilot-26]"
INTEL_MARK = "[ios-files-cancel-intel-26]"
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


def hosted_runner(*, intel=False):
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
        "RUNNER_OS": "macOS", "RUNNER_ARCH": "X64" if intel else "ARM64", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_REF": "refs/heads/6.3achonggou",
        "DEVELOPER_DIR": "/Applications/Xcode_26.6.app/Contents/Developer",
    }
    require(all(os.environ.get(k) == v for k, v in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == ("x86_64" if intel else "arm64"))
    if intel:
        require(os.environ.get("GITHUB_JOB") == "files-cancel-intel")
    require(Path(os.environ["GITHUB_WORKSPACE"]).resolve() == REPO)
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    message = event["head_commit"]["message"]
    marker, forbidden = (INTEL_MARK, ARM_MARK) if intel else (ARM_MARK, INTEL_MARK)
    require(marker in message and forbidden not in message.lower())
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


def prove_cancel(project, scratch, udid, mark, *, deadline=None):
    result = scratch / "Cancel.xcresult"
    # Reserve time for xcresult reads, shutdown, deletion and the final integrity check.
    budget = 720 if deadline is None else min(720, int(deadline - time.monotonic()))
    if budget <= 0:
        mark("test-budget")
        raise TimeoutError("test budget exhausted")
    mark("xcodebuild-test")
    try:
        output("xcrun", "xcodebuild", "test", "-project", str(project), "-scheme", SCHEME,
               "-configuration", "Debug", "-destination", f"platform=iOS Simulator,id={udid}",
               "-parallel-testing-enabled", "NO", "-derivedDataPath", str(scratch / "derived"),
               "-resultBundlePath", str(result), f"-only-testing:{SCHEME}/{TEST}", timeout=budget)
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


def run(temp, receipt, mark, *, intel=False):
    base, tree = (INTEL_BASE, INTEL_TREE) if intel else (BASE, APP_TREE)
    deadline = time.monotonic() + 22 * 60 if intel else None
    if intel:
        mark("image")
        require(os.environ.get("ImageVersion") == INTEL_IMAGE)
        require(output("sw_vers", "-productVersion") == "26.7.3")
        require(output("sw_vers", "-buildVersion") == "25G342")
        receipt.update(image=INTEL_IMAGE, runner="macos-26-intel", architecture="x86_64", macOS="26.7.3 (25G342)")
    mark("source")
    head = os.environ["GITHUB_SHA"]
    require(git(REPO, "rev-parse", "HEAD").decode().strip() == head)
    git(REPO, "merge-base", "--is-ancestor", base, head)
    for ref in (base, head):
        require(git(REPO, "rev-parse", ref + ":rebuild/ios").decode().strip() == tree)
    require(not git(REPO, "status", "--porcelain", "--", "rebuild/ios", ".github/qa/ios-files-cancel"))
    with tempfile.TemporaryDirectory(prefix="earhaven-picker-", dir=temp) as work:
        scratch = Path(work) / "stage"
        mark("archive")
        project = stage(REPO, scratch, base=base)
        for relative, digest in REVIEWED.items():
            require(hashlib.sha256((project.parent / relative).read_bytes()).hexdigest() == digest)
        receipt.update(appCommit=base, appTree=tree, testSHA256=TEST_SHA256)
        mark("toolchain")
        if not intel:
            require(output("sw_vers", "-productVersion").startswith("26."))
        require(output("xcrun", "xcodebuild", "-version").splitlines() == ["Xcode 26.6", "Build version 17F113"])
        require(output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == "26.5")
        receipt.update(xcode="26.6 (17F113)", simulatorSDK="26.5")
        mark("runtime")
        inventory = json.loads(sim("list", "--json", timeout=105 if intel else 30))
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
            receipt["xcresult"] = prove_cancel(project, scratch, udid, mark, deadline=deadline)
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


def main(*, intel=False):
    temp = hosted_runner(intel=intel)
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
        run(temp, receipt, mark, intel=intel)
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
    require(sys.argv[1:] in ([], ["--intel"]))
    raise SystemExit(main(intel=sys.argv[1:] == ["--intel"]))
