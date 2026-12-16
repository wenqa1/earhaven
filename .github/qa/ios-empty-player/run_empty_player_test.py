"""Opt-in XCUITest evidence for the ordinary player tab on a new hosted simulator."""
import hashlib
import io
import json
import os
from pathlib import Path
import platform
import re
import shutil
import signal
import struct
import subprocess
import sys
import tempfile
import uuid
import wave

QA = Path(__file__).resolve().parent
ROOT = QA.parents[2]
# Reuse only the existing PBX/scheme renderer and bounded screenshot reader.
sys.path[:0] = [str(QA.parent / "ios-files-cancel"), str(ROOT / "rebuild/ci")]
import prepare_picker_cancel_pilot as template
from ios_home_glass_smoke import stop_build_group
from ios_player_layout_smoke import WIDTH, has_content, thumbnail

APP_TREE = "1028ab457bd38c9d2095b7dcc5b01cb461117b88"
DEVELOPER = "/Applications/Xcode_16.4.app/Contents/Developer"
MODEL = "com.apple.CoreSimulator.SimDeviceType.iPhone-16-Pro-Max"
RUNTIME = "com.apple.CoreSimulator.SimRuntime.iOS-18-5"
BUNDLE = "com.earhaven.rebuild"
SUITE = "EarHavenEmptyPlayerQA"
SOURCE = "EmptyPlayerUITests.swift"
PROJECT_SHA256 = "cac58859147240552ab5751b2372000ae13ae78aa3873dbfb8808bce96af0610"
SCHEME_SHA256 = "9d5d02eca67c5b8198c73c9c068541be9cf25d8725b0f5cc053ebf2e7fc70bce"
TEST_SHA256 = "141c386cba9fdf97551bb612a1efe3c90464103281c49c9e3d3fd4c4f6cf5224"
FIXTURE = "QA Empty Player Local Sample.wav"
FIXTURE_SHA256 = "cfc6b206e99b298a229480f020e61d2b22a791e08a840fdd40ef62d8bd78b155"
MARKER = "[ios-empty-player-18]"
CASES = (
    ("EmptyPlayerUITests/testEmptyLibrary", "EarHaven-Empty-Library", "01-empty-library.png"),
    ("EmptyPlayerUITests/testPopulatedUnselectedLibrary", "EarHaven-Unselected-Library",
     "02-populated-unselected.png"),
)
CHECKPOINTS = {"empty-home", "empty-tab", "return-listen", "fixture-home", "fixture-tab", "open-library"}
UUID = r"[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}"


def require(condition):
    if not condition:
        raise ValueError("empty player evidence invariant")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def output(*command, timeout=30):
    return subprocess.check_output(command, timeout=timeout, stderr=subprocess.PIPE, text=True).strip()


def sim(*args, timeout=30):
    return output("xcrun", "simctl", *args, timeout=timeout)


def hosted():
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
        "RUNNER_ARCH": "X64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REF": "refs/heads/6.3achonggou", "DEVELOPER_DIR": DEVELOPER, "GITHUB_JOB": "empty-player",
    }
    require(all(os.environ.get(key) == value for key, value in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == "x86_64")
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    head = os.environ["GITHUB_SHA"]
    require(re.fullmatch(r"[a-f0-9]{40}", head) and head == event["after"] == event["head_commit"]["id"])
    require(MARKER in event["head_commit"]["message"] and ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve())
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents)
    return temp


def source_checks():
    require(template.git(ROOT, "rev-parse", "HEAD").decode().strip() == os.environ["GITHUB_SHA"])
    require(template.git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE)
    require(not template.git(ROOT, "status", "--porcelain", "--untracked-files=all", "--",
                             "rebuild/ios", "rebuild/ci", ".github/qa/ios-files-cancel",
                             ".github/qa/ios-empty-player", ".github/workflows/rebuild-ios-empty-player.yml"))


def stage_target(work):
    # Nothing is copied from a working iOS tree or edited inside the app source.
    archive = template.git(ROOT, "archive", "HEAD:rebuild/ios")
    subprocess.run(["tar", "-xf", "-", "-C", str(work)], input=archive, check=True, timeout=30)
    project = work / "EarHaven.xcodeproj"
    pbx = project / "project.pbxproj"
    schemes = project / "xcshareddata/xcschemes"
    body = template.scratch_project(pbx.read_text(encoding="utf-8")).replace(template.SCHEME, SUITE)
    body = body.replace(template.SOURCE, SOURCE).replace("backuppicker.qa", "emptyplayer.qa")
    scheme = template.scratch_scheme((schemes / "EarHaven.xcscheme").read_text(encoding="utf-8"))
    scheme = scheme.replace(template.SCHEME, SUITE)
    test = (QA / SOURCE).read_bytes()
    require(sha(body.encode()) == PROJECT_SHA256 and sha(scheme.encode()) == SCHEME_SHA256)
    require(sha(test) == TEST_SHA256)
    (work / "QA").mkdir()
    (work / "QA" / SOURCE).write_bytes(test)
    pbx.write_text(body, encoding="utf-8")
    (schemes / (SUITE + ".xcscheme")).write_text(scheme, encoding="utf-8")
    return project


def xcode(work, project, destination, operation, *options, timeout, stage, mark):
    cmd = ["xcrun", "xcodebuild", "-project", str(project), "-scheme", SUITE, "-configuration", "Debug",
           "-destination", destination, "-parallel-testing-enabled", "NO", "-jobs", "2",
           "-derivedDataPath", str(work / "derived"), "ARCHS=x86_64", "CODE_SIGNING_ALLOWED=NO",
           *options, operation]
    mark(stage)
    # Redirect diagnostics locally (never upload logs, raw hierarchy or whole xcresults).
    path = work / (stage + ".log")
    with path.open("wb") as stream:
        process = subprocess.Popen(cmd, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            code = process.wait(timeout=timeout)
        except (subprocess.TimeoutExpired, InterruptedError, KeyboardInterrupt):
            stop_build_group(process)
            raise
    if code:
        with path.open("rb") as stream:
            stream.seek(max(0, path.stat().st_size - 65536))
            tail = stream.read().decode(errors="replace")
        points = set(re.findall(r"\[empty-player-check:([a-z-]+)\]", tail))
        if len(points) == 1 and points <= CHECKPOINTS:
            mark(points.pop())
        raise subprocess.CalledProcessError(code, cmd)


def recorded_case(identifier, case):
    return identifier.removesuffix("()") in (case, SUITE + "/" + case, SUITE + "." + case)


def verify_result(bundle, case, udid):
    def read(section):
        return json.loads(output("xcrun", "xcresulttool", "get", "test-results", section, "--path", str(bundle)))

    summary = read("summary")
    require(summary["result"] == "Passed" and summary["totalTestCount"] == summary["passedTests"] == 1)
    require(summary["failedTests"] == summary["skippedTests"] == summary["expectedFailures"] == 0)
    device, = summary["devicesAndConfigurations"]
    identity = device["device"]
    require(identity["deviceId"].upper() == udid and identity["platform"] == "iOS Simulator" and
            identity["osVersion"] == "18.5" and identity["modelName"] == "iPhone 16 Pro Max")
    nodes = read("tests")["testNodes"]
    cases = []
    while nodes:
        node = nodes.pop()
        if node["nodeType"] == "Test Case":
            cases.append(node)
        nodes.extend(node.get("children", []))
    test, = cases
    require(test["result"] == "Passed" and recorded_case(test["nodeIdentifier"], case))
    return test["nodeIdentifier"]


def allowed_png(attachments, case, name, udid):
    manifest = attachments / "manifest.json"
    require(manifest.is_file() and not manifest.is_symlink() and manifest.stat().st_size <= 262144)
    record, = json.loads(manifest.read_bytes())
    require(recorded_case(record["testIdentifier"], case))
    # Xcode may add its attachment ordinal and UUID to the display name.
    display = r"(?:" + re.escape(name) + r")(?:_\d+_" + UUID + r")?(?:\.png)?"
    item, = [row for row in record["attachments"]
             if re.fullmatch(display, row.get("suggestedHumanReadableName", ""))]
    require(item["isAssociatedWithFailure"] is False)
    if item.get("deviceId"):
        require(item["deviceId"].upper() == udid)
    filename = item["exportedFileName"]
    require(re.fullmatch(r"[a-zA-Z0-9_.-]{1,160}\.png", filename))
    file = attachments / filename
    require(file.is_file() and not file.is_symlink())
    with file.open("rb") as stream:
        header = stream.read(24)
    require(header[:16] == b"\x89PNG\r\n\x1a\n\0\0\0\x0dIHDR")
    require(struct.unpack(">II", header[16:]) == (1320, 2868))
    pixels = thumbnail(file)
    require(has_content(pixels))
    return file, pixels


def test_case(work, project, udid, description, mark):
    case, name, label = description
    key = label.removesuffix(".png")
    bundle = work / (key + ".xcresult")
    xcode(work, project, f"platform=iOS Simulator,id={udid}", "test-without-building",
          "-resultBundlePath", str(bundle), f"-only-testing:{SUITE}/{case}",
          timeout=330, stage="test-" + key, mark=mark)
    mark("verify-" + key)
    identifier = verify_result(bundle, case, udid)
    attachments = work / (key + "-attachments")
    attachments.mkdir()
    output("xcrun", "xcresulttool", "export", "attachments", "--test-id", identifier,
           "--path", str(bundle), "--output-path", str(attachments), timeout=45)
    return allowed_png(attachments, case, name, udid)


def device_rows():
    return {item["udid"].upper(): (runtime, item)
            for runtime, items in json.loads(sim("list", "devices", "--json", timeout=80))["devices"].items()
            for item in items}


def check_device(udid, name, state):
    runtime, item = device_rows()[udid]
    require(runtime == RUNTIME and item["name"] == name and item["state"] == state)
    require(item["deviceTypeIdentifier"] == MODEL and item["isAvailable"] is True)


def fixture_bytes():
    buf = io.BytesIO()
    with wave.open(buf, "wb") as wav:
        wav.setparams((1, 2, 44100, 0, "NONE", "not compressed"))
        wav.writeframes(bytes(44100 * 2 * 2))
    data = buf.getvalue()
    require(sha(data) == FIXTURE_SHA256)
    return data


def stage_fixture(udid):
    # The first test finished and terminated its app. Seed only the verified,
    # empty, own data directory. No Files picker, metadata edits, or launch hooks.
    data = Path(sim("get_app_container", udid, BUNDLE, "data", timeout=75))
    container = (Path.home() / "Library/Developer/CoreSimulator/Devices" / udid /
                 "data/Containers/Data/Application").resolve(strict=True)
    require(data == data.resolve(strict=True) and data.parent == container and re.fullmatch(UUID, data.name))
    folder = data / "Library/Application Support/Audio"
    require(folder == folder.resolve(strict=True) and folder.is_dir() and not any(folder.iterdir()))
    file = folder / FIXTURE
    with file.open("xb") as stream:
        stream.write(fixture_bytes())
    require(sha(file.read_bytes()) == FIXTURE_SHA256)


def different(a, b):
    # The card states share artwork. Compare body pixels, not OS/time or tab bar.
    start, end = 44 * WIDTH, 121 * WIDTH
    return sum(abs(x - y) >= 24 for x, y in zip(a[start:end], b[start:end])) >= 60


def run(work, record, mark, proved):
    mark("source")
    source_checks()
    project = stage_target(work)
    mark("toolchain")
    require(output("sw_vers", "-productVersion").startswith("15."))
    require(output("xcrun", "xcodebuild", "-version").splitlines() == ["Xcode 16.4", "Build version 16F6"])
    require(output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == "18.5")
    record.update(appTree=APP_TREE, testSHA256=TEST_SHA256, xcode="16.4 (16F6)")
    xcode(work, project, "generic/platform=iOS Simulator", "build-for-testing", timeout=520,
          stage="build-for-testing", mark=mark)

    mark("inventory")
    inventory = json.loads(sim("list", "--json", timeout=100))
    require(any(item["identifier"] == RUNTIME and item["isAvailable"] and item["version"] == "18.5"
                for item in inventory["runtimes"]))
    require(any(item["identifier"] == MODEL and item["name"] == "iPhone 16 Pro Max"
                for item in inventory["devicetypes"]))
    existing = {item["udid"].upper() for items in inventory["devices"].values() for item in items}
    mark("create")
    name = "EarHaven-EmptyPlayer-" + uuid.uuid4().hex
    record["cleanup"] = "unconfirmed"
    udid = sim("create", name, MODEL, RUNTIME).upper()
    require(str(uuid.UUID(udid)).upper() == udid and udid not in existing)
    check_device(udid, name, "Shutdown")
    try:
        mark("boot")
        sim("bootstatus", udid, "-b", timeout=325)
        check_device(udid, name, "Booted")
        record.update(runtime="iOS 18.5", device="iPhone 16 Pro Max", appleLocale="zh_CN",
                      noProductionFixtureFlags=True, simulatorOnly=True, filesPickerProof=False)
        mark("simulator-display")
        sim("ui", udid, "appearance", "light")
        sim("ui", udid, "content_size", "large")
        sim("status_bar", udid, "override", "--time", "9:41", "--dataNetwork", "wifi")
        first, before = test_case(work, project, udid, CASES[0], mark)
        proved[CASES[0][2]] = first

        mark("seed-unselected-local-sample")
        check_device(udid, name, "Booted")
        stage_fixture(udid)
        record["syntheticWAVSHA256"] = FIXTURE_SHA256
        second, after = test_case(work, project, udid, CASES[1], mark)
        mark("distinct-frame-bodies")
        require(different(before, after))
        proved[CASES[1][2]] = second
    finally:
        # Only the new checked device may be stopped and deleted. Preserve the
        # last proof/failure stage in the receipt even when it reached cleanup.
        try:
            sim("shutdown", udid)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass
        sim("delete", udid)
        require(udid not in device_rows())
        record["cleanup"] = "deleted"


def main():
    temp = hosted()
    proof = temp / "earhaven-empty-player"
    proof.mkdir(mode=0o700)
    record = {"scope": "empty-player-native-tab-taps",
              "head": os.environ["GITHUB_SHA"], "result": "not-passed", "cleanup": "not-created",
              "images": {}}

    def mark(step):
        record["stage"] = step
        pending = proof / "stage.tmp"
        pending.write_text(json.dumps(record, sort_keys=True) + "\n", encoding="utf-8")
        pending.replace(proof / "stage.json")
        print("Empty player proof:", step, flush=True)

    def interrupt(*_):
        raise InterruptedError

    signal.signal(signal.SIGINT, interrupt)
    signal.signal(signal.SIGTERM, interrupt)
    try:
        with tempfile.TemporaryDirectory(dir=temp, prefix="earhaven-empty-player-") as directory:
            proved = {}
            try:
                run(Path(directory), record, mark, proved)
            finally:
                # It is honest to deliver only the verified first state if the
                # second failed. No image leaves scratch unless cleanup and
                # source integrity are confirmed.
                if proved and record["cleanup"] == "deleted":
                    source_checks()
                    for _, _, label in CASES:
                        if label in proved:
                            target = proof / label
                            require(not target.exists() and not target.is_symlink())
                            shutil.copyfile(proved[label], target)
                            record["images"][label] = sha(target.read_bytes())
    except Exception as error:
        record["result"] = "partial" if record["images"] else "not-passed"
        record["error"] = type(error).__name__
        mark(record.get("stage", "preflight"))
        return 1
    require(set(record["images"]) == {case[2] for case in CASES})
    record["result"] = "passed"
    mark("complete")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
