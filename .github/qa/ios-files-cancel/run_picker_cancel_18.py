"""One real Files Cancel, ordinary Release route, on a new hosted 18.5 simulator."""
import json
import os
from pathlib import Path
import platform
import re
import signal
import stat
import subprocess
import sys
import tempfile
import uuid

from prepare_picker_cancel_pilot import git, replace_one, scratch_project, scratch_scheme
from run_picker_cancel_pilot import SCHEME, SOURCE, TEST, REVIEWED, require

QA = Path(__file__).resolve().parent
ROOT = QA.parents[2]
sys.path.insert(0, str(QA.parent / "ios-empty-player"))
# Only simulator plumbing, hashing and process cleanup. No sample, launch or UI hooks.
from run_empty_player_test import MODEL, RUNTIME, check_device, device_rows, output, sha, sim, stop_build_group

APP_TREE = "1028ab457bd38c9d2095b7dcc5b01cb461117b88"
MARKER = "[ios-files-cancel-18]"
ORIGINAL = "a850239a9564ce0fb16fe59a84e1f801186f5c0e0001e6aefc2c438f5c9440ec"
ORDINARY = "ef4e4f35c45d5821491e530f517c4172dd6ea78f6351b2786b595d522b9cce28"
PROJECT = "8c44f17c46f7b8b7e25e54e2c9401d570ae7c971d53bcdade8d8f869fc4f1364"
SCHEME_HASH = "255dc9e7ea5c0cfd282831f7d9617586ce4c90d731ffc3c47696d2021171a5d6"
BUNDLE = "com.earhaven.rebuild"


def hosted():
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
        "RUNNER_ARCH": "X64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": "files-cancel-18",
        "DEVELOPER_DIR": "/Applications/Xcode_16.4.app/Contents/Developer",
    }
    require(all(os.environ.get(k) == v for k, v in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == "x86_64")
    require(ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve())
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    head = os.environ["GITHUB_SHA"]
    require(re.fullmatch("[0-9a-f]{40}", head) and head == event["after"] == event["head_commit"]["id"])
    require(re.findall(r"\[(?:ios|android)-[^\]\n]+\]", event["head_commit"]["message"], re.I) == [MARKER])
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(temp != ROOT and ROOT not in temp.parents)
    return temp


def source_checks():
    require(git(ROOT, "rev-parse", "HEAD").decode().strip() == os.environ["GITHUB_SHA"])
    require(git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE)
    require(TEST == "BackupPickerCancelUITests/testCancelSystemBackupPicker" and SCHEME == "EarHavenBackupPickerQA")
    require(not git(ROOT, "status", "--porcelain", "--untracked-files=all", "--", "rebuild/ios",
                    "rebuild/ci", ".github/qa", ".github/workflows/rebuild-ios-files-cancel-18.yml"))


def ordinary_route(test):
    # No direct-to-Settings launch flag. Keep the original picker predicates,
    # system Cancel, blank-state assertions, Done and reopen sequence verbatim.
    require(sha(test) == ORIGINAL)
    text = replace_one(test.decode(),
        '''        app.launchArguments = ["--earhaven-screenshot-settings", "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()''',
        '''        app.launchArguments = ["-AppleLanguages", "(en-US)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }
        let settings = app.buttons["Appearance & language"]
        let primary = app.buttons["home.primaryAction"]
        let style = app.buttons["appearance.style.mist"]
        let homeReady = try await waitUntil(.seconds(18)) {
            app.state == .runningForeground && app.tabBars.buttons["Listen"].isSelected &&
            settings.exists && settings.isEnabled && settings.isHittable && !style.exists &&
            primary.exists && primary.isEnabled && primary.label == "Import audio or MP4"
        }
        guard homeReady else { XCTFail("app-home: ordinary empty library unavailable"); return }
        settings.tap()
        let sheet = try await waitUntil(.seconds(12)) { style.exists && style.isHittable }
        guard sheet else { XCTFail("app-settings: real sheet unavailable"); return }''')
    text = replace_one(text, "app.scrollViews.firstMatch",
                       'app.scrollViews.containing(.button, identifier: "Reset glass settings").firstMatch')
    # Do not collect the pilot's explicit failure screenshot of Files.
    text = replace_one(text, '''            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.name = "Picker accessibility host diagnostic (not a pass)"
            shot.lifetime = .keepAlways
            add(shot)
''', "")
    return text.encode()


def stage(work):
    archive = git(ROOT, "archive", "HEAD:rebuild/ios")
    subprocess.run(["tar", "-xf", "-", "-C", str(work)], input=archive, check=True,
                   stderr=subprocess.PIPE, timeout=30)
    project = work / "EarHaven.xcodeproj"
    pbx = project / "project.pbxproj"
    sheets = project / "xcshareddata/xcschemes"
    scheme = sheets / (SCHEME + ".xcscheme")
    (work / "QA").mkdir()
    test = work / "QA" / SOURCE
    test.write_bytes((QA / SOURCE).read_bytes())
    pbx.write_text(scratch_project(pbx.read_text(encoding="utf-8")), encoding="utf-8")
    scheme.write_text(scratch_scheme((sheets / "EarHaven.xcscheme").read_text(encoding="utf-8")), encoding="utf-8")
    for path, digest in REVIEWED.items():
        require(sha((work / path).read_bytes()) == digest)

    # Only the temporary UI-test target and its TestAction change configuration.
    body = replace_one(pbx.read_text(encoding="utf-8"), "TEST_TARGET_NAME = EarHaven; }; name = Debug;",
                       "TEST_TARGET_NAME = EarHaven; }; name = Release;")
    body = replace_one(body, "defaultConfigurationName = Debug;", "defaultConfigurationName = Release;")
    action = replace_one(scheme.read_text(encoding="utf-8"), '<TestAction buildConfiguration="Debug"',
                         '<TestAction buildConfiguration="Release"')
    pbx.write_text(body, encoding="utf-8")
    scheme.write_text(action, encoding="utf-8")
    test.write_bytes(ordinary_route(test.read_bytes()))
    require(sha(pbx.read_bytes()) == PROJECT and sha(scheme.read_bytes()) == SCHEME_HASH)
    require(sha(test.read_bytes()) == ORDINARY)
    return project


def xcode(work, project, destination, action, *options, timeout, mark):
    mark(action)
    cmd = ["xcrun", "xcodebuild", "-project", str(project), "-scheme", SCHEME, "-configuration", "Release",
           "-destination", destination, "-parallel-testing-enabled", "NO", "-jobs", "2",
           "-derivedDataPath", str(work / "derived"), "ARCHS=x86_64", "CODE_SIGNING_ALLOWED=NO",
           *options, action]
    # Never upload the log, result bundle, accessibility hierarchy or attachments.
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
            with log.open("rb") as stream:
                stream.seek(max(0, log.stat().st_size - 65536))
                tail = stream.read()
            points = [s for s in ("app-home", "app-settings", "app-route", "picker-ax-host")
                      if (s + ":").encode() in tail]
            if len(points) == 1:
                mark(points[0])
        raise subprocess.CalledProcessError(code, cmd)


def verify_result(bundle, udid):
    def read(section):
        return json.loads(output("xcrun", "xcresulttool", "get", "test-results", section, "--path", str(bundle)))

    summary = read("summary")
    require(summary["result"] == "Passed")
    counts = {"totalTestCount": 1, "passedTests": 1, "failedTests": 0, "skippedTests": 0, "expectedFailures": 0}
    require(all(type(summary[k]) is int and summary[k] == v for k, v in counts.items()))
    only, = summary["devicesAndConfigurations"]
    device = only["device"]
    require(device["deviceId"].upper() == udid and device["platform"] == "iOS Simulator" and
            device["osVersion"] == "18.5" and device["modelName"] == "iPhone 16 Pro Max")
    nodes, cases = read("tests")["testNodes"], []
    while nodes:
        node = nodes.pop()
        if node["nodeType"] == "Test Case":
            cases.append(node)
        nodes.extend(node.get("children", []))
    case, = cases
    identifier = case["nodeIdentifier"].removesuffix("()")
    require(case["result"] == "Passed" and identifier in (TEST, SCHEME + "." + TEST, SCHEME + "/" + TEST))
    return counts


def empty_library(udid):
    # This disposable app creates its own empty catalog on first launch. Check
    # only the expected final state, not the Files provider or any selected URL.
    data = Path(sim("get_app_container", udid, BUNDLE, "data", timeout=75))
    root = Path.home() / "Library/Developer/CoreSimulator/Devices" / udid / "data/Containers/Data/Application"
    require(data.parent == root and data.resolve(strict=True) == data and str(uuid.UUID(data.name)).upper() == data.name)
    support = data / "Library/Application Support"
    audio = support / "Audio"
    require(audio.resolve(strict=True) == audio and audio.is_dir() and not any(audio.iterdir()))
    catalog = support / "MediaCatalog.v1.json"
    info = catalog.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= 128)
    item = json.loads(catalog.read_bytes())
    require(item == {"version": 1, "entries": [], "favorites": []} and type(item["version"]) is int)
    require(not any(p.name in ("LocalPlayback", "Lyrics") or p.name.startswith(catalog.name + ".")
                    for p in support.iterdir()))


def run(work, record, mark):
    mark("source")
    source_checks()
    mark("archive")
    project = stage(work)
    record.update(appTree=APP_TREE, baseTestSHA256=ORIGINAL, testSHA256=ORDINARY)
    mark("toolchain")
    require(output("sw_vers", "-productVersion").startswith("15."))
    require(output("xcrun", "xcodebuild", "-version").splitlines() == ["Xcode 16.4", "Build version 16F6"])
    require(output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == "18.5")
    require(MODEL == "com.apple.CoreSimulator.SimDeviceType.iPhone-16-Pro-Max")
    require(RUNTIME == "com.apple.CoreSimulator.SimRuntime.iOS-18-5")
    record.update(xcode="16.4 (16F6)", simulatorSDK="18.5", configuration="Release")
    xcode(work, project, "generic/platform=iOS Simulator", "build-for-testing", timeout=620, mark=mark)

    mark("inventory")
    inventory = json.loads(sim("list", "--json", timeout=100))
    require(any(r["identifier"] == RUNTIME and r["isAvailable"] is True and r["version"] == "18.5"
                for r in inventory["runtimes"]))
    require(any(t["identifier"] == MODEL and t["name"] == "iPhone 16 Pro Max" for t in inventory["devicetypes"]))
    existing = {row["udid"].upper() for rows in inventory["devices"].values() for row in rows}
    mark("create")
    name = "EarHaven-Cancel18-" + uuid.uuid4().hex
    record["cleanup"] = "unconfirmed"
    udid = sim("create", name, MODEL, RUNTIME).upper()
    require(str(uuid.UUID(udid)).upper() == udid and udid not in existing)
    check_device(udid, name, "Shutdown")
    try:
        mark("boot")
        sim("bootstatus", udid, "-b", timeout=325)
        check_device(udid, name, "Booted")
        record.update(runtime="iOS 18.5", device="iPhone 16 Pro Max")
        bundle = work / "Cancel18.xcresult"
        xcode(work, project, f"platform=iOS Simulator,id={udid}", "test-without-building",
              "-resultBundlePath", str(bundle), f"-only-testing:{SCHEME}/{TEST}", timeout=395, mark=mark)
        mark("verify-xcresult")
        record["xcresult"] = verify_result(bundle, udid)
        record["verifiedCase"] = TEST
        mark("post-cancel-library")
        check_device(udid, name, "Booted")
        empty_library(udid)
        record["emptyLibraryAfterCancel"] = True
        mark("cleanup")
    finally:
        try:
            sim("shutdown", udid)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass
        sim("delete", udid)
        require(udid not in device_rows())
        record["cleanup"] = "deleted"
    mark("checkout-integrity")
    source_checks()


def main():
    temp = hosted()
    proof = temp / "earhaven-files-cancel-18"
    proof.mkdir(mode=0o700)
    record = {"scope": "ios-18.5-system-files-cancel-only", "head": os.environ["GITHUB_SHA"],
              "result": "not-passed", "cleanup": "not-created", "simulatorOnly": True,
              "iOS26Proof": False, "documentSelectionProof": False}

    def mark(step):
        record["stage"] = step
        pending = proof / "stage.tmp"
        pending.write_text(json.dumps(record, sort_keys=True) + "\n", encoding="utf-8")
        pending.replace(proof / "stage.json")
        print("Files cancel 18:", step, flush=True)

    def interrupt(*_):
        raise InterruptedError

    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGINT, interrupt)
    try:
        with tempfile.TemporaryDirectory(dir=temp, prefix="earhaven-cancel18-") as work:
            run(Path(work), record, mark)
    except Exception as error:
        record["error"] = type(error).__name__
        mark(record.get("stage", "preflight"))
        return 1
    record["result"] = "passed"
    mark("complete")
    return 0


if __name__ == "__main__":
    require(not sys.argv[1:])
    raise SystemExit(main())
