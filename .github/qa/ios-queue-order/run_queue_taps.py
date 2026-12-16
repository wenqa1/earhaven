"""One normal-launch queue XCTest; synthetic files and a disposable hosted phone only."""
import json
import os
from pathlib import Path
import platform
import re
import signal
import subprocess
import sys
import tempfile

QA = Path(__file__).resolve().parent
ROOT = QA.parents[2]
sys.path[:0] = [str(QA.parent / "ios-video-eof-18"), str(ROOT / "rebuild/qa")]
# Reuse the clean-phone lifecycle, not the video instrumentation or its launch.
import ios_video_18 as arm
from ios_video_18 import git, intel, mark, phone, require
from make_fixtures import tone

APP_TREE = "3ef514f4430751f979d22aee10ca7eed41f45ad1"
TEST_SHA = "fd4b98b22277440eacb4567a446f40a71b93b56144854d3125f727c894da6d93"
CASE = "QueueOrderUITests/testMoveUpcomingFromLibrary"
MARKER = "[ios-queue-taps-18]"
STAGES = {"home", "library-tags", "playing", "paused", "stable-pause", "queue-tags",
          "queue-before", "queue-after", "returned", "still-paused"}
FILES = ("01-encoded.m4a", "02-encoded.m4a", "03-untagged.wav")


def hosted():
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
                "RUNNER_ARCH": "ARM64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
                "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": "queue-taps-18",
                "DEVELOPER_DIR": phone.DEVELOPER}
    require(all(os.environ.get(k) == v for k, v in expected.items()) and
            sys.platform == "darwin" and platform.machine() == "arm64" and
            ROOT == arm.ROOT == phone.ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve(), "wrong host")
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    require(event["after"] == event["head_commit"]["id"] == intel.identify_run()["sha"] and
            re.findall(r"\[(?:ios|android)-[^\]\n]+\]", event["head_commit"]["message"], re.I) == [MARKER],
            "wrong push")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents, "need separate scratch")
    return temp


def check_source():
    require(git(ROOT, "rev-parse", "HEAD").decode().strip() == intel.identify_run()["sha"] and
            git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE and
            not git(ROOT, "status", "--porcelain", "--untracked-files=all", "--",
                    "rebuild/ios", "rebuild/ci", "rebuild/qa", ".github/qa",
                    ".github/workflows/rebuild-ios-queue-taps-18.yml"), "unexpected checkout")


def stage(work):
    # Reuse the proven temporary XCUITest host unchanged. Only the new class is
    # selected below; the shipping app and its project in the checkout are untouched.
    project = phone.stage_target(work)
    test = (QA / "QueueOrderUITests.swift").read_bytes()
    require(phone.sha(test) == TEST_SHA, "unexpected queue test")
    with (work / "QA" / phone.SOURCE).open("ab") as handle:
        handle.write(b"\n" + test)
    return project


def xcode(work, project, action, destination, *options):
    mark(work, action)
    cmd = ["xcrun", "xcodebuild", "-project", str(project), "-scheme", phone.SUITE, "-configuration", "Debug",
           "-destination", destination, "-parallel-testing-enabled", "NO", "-jobs", "2",
           "-derivedDataPath", str(work / "derived"), "ARCHS=arm64", "CODE_SIGNING_ALLOWED=NO",
           *options, action]
    # Neither the accessibility hierarchy nor the result bundle may leave scratch.
    with (work / (action + ".log")).open("xb+") as log:
        proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            code = proc.wait(timeout=540 if action == "build-for-testing" else 420)
        except (subprocess.TimeoutExpired, InterruptedError, KeyboardInterrupt):
            phone.stop_build_group(proc)
            raise
        if code:
            log.seek(max(0, log.tell() - 65536))
            tags = set(re.findall(r"\[queue-tap:([a-z-]+)\]", log.read().decode(errors="replace")))
            if len(tags) == 1 and tags <= STAGES:
                mark(work, tags.pop())
            raise subprocess.CalledProcessError(code, cmd)


def snapshot(folder):
    require(folder.is_dir() and folder.resolve(strict=True) == folder and
            set(p.name for p in folder.iterdir()) == set(FILES), "unexpected media set")
    return {name: phone.sha(intel.checked_file(folder / name, 1 << 20)) for name in FILES}


def prepare(work):
    # Same encoder and UTF-8 tags as the ordinary metadata sanity check. Twenty
    # seconds allows a real nonzero pause, safely under tag_probe_audio's 256 KiB cap.
    raw = work / "samples"
    raw.mkdir()
    tone(raw / FILES[2], 370, 20)
    phone.output("/usr/bin/afconvert", "-f", "m4af", "-d", "aac", "-b", "64000",
                 str(raw / FILES[2]), str(raw / "plain.m4a"))
    phone.output(sys.executable, "-B", str(ROOT / "rebuild/ci/tag_probe_audio.py"), str(raw))
    return {name: intel.checked_file(raw / name, 1 << 20) for name in FILES}


def seed(data, udid, samples):
    root = Path.home() / "Library/Developer/CoreSimulator/Devices" / udid / "data/Containers/Data/Application"
    folder = data / "Library/Application Support/Audio"
    require(data.parent == root and re.fullmatch(phone.UUID, data.name) and data.resolve(strict=True) == data and
            folder.resolve(strict=False) == folder and not folder.exists(), "not a new app library")
    folder.mkdir(parents=True)
    for name in FILES:
        with (folder / name).open("xb") as handle:
            handle.write(samples[name])
    require(snapshot(folder) == {n: phone.sha(samples[n]) for n in FILES}, "seed changed")
    return folder


def run(work, record):
    mark(work, "source")
    check_source()
    arm.require_tools()
    project = stage(work)
    mark(work, "synthetic-tags")
    samples = prepare(work)
    xcode(work, project, "build-for-testing", "generic/platform=iOS Simulator")
    app = work / "derived/Build/Products/Debug-iphonesimulator/EarHaven.app"
    binaries = arm.binaries(app)
    arm.require_arm_slices(app, binaries)
    record["cleanup"] = "unconfirmed"
    with arm.fresh_phone(work, queue_receipt=record) as udid:
        with arm.lane.clean_install(udid, app, work, None) as data:
            mark(work, "seed")
            folder = seed(data, udid, samples)
            bundle = work / "Queue.xcresult"
            xcode(work, project, "test-without-building", f"platform=iOS Simulator,id={udid}",
                  "-resultBundlePath", str(bundle), f"-only-testing:{phone.SUITE}/{CASE}")
            mark(work, "verify-result")
            identifier = phone.verify_result(bundle, CASE, udid)
            mark(work, "verify-media")
            require(Path(phone.sim("get_app_container", udid, phone.BUNDLE, "data")) == data and
                    snapshot(folder) == {n: phone.sha(samples[n]) for n in FILES}, "queue changed fixture bytes")
            installed = Path(phone.sim("get_app_container", udid, phone.BUNDLE, "app"))
            require(udid in installed.parts and installed.name == "EarHaven.app" and
                    installed.resolve(strict=True) == installed and arm.binaries(installed) == binaries,
                    "app bytes changed")
    require(record["cleanup"] == "deleted", "simulator removal not verified")
    mark(work, "attachments")
    export = work / "export"
    export.mkdir()
    phone.output("xcrun", "xcresulttool", "export", "attachments", "--test-id", identifier,
                 "--path", str(bundle), "--output-path", str(export), timeout=45)
    frames = [phone.allowed_png(export, CASE, name, udid) for name in ("Queue-Before", "Queue-After")]
    # Ignore status and navigation bars. The live ordering is asserted by the test;
    # this guard rejects repeated screenshots with a different clock.
    start, end = 96 * phone.WIDTH, 135 * phone.WIDTH
    require(sum(abs(a - b) >= 24 for a, b in zip(frames[0][1][start:end], frames[1][1][start:end])) >= 12,
            "queue body did not change")
    check_source()
    record.update(binarySHA256=binaries, matchedMediaSHA256={n: phone.sha(samples[n]) for n in FILES},
                  verifiedCase=CASE, simulator="iPhone 16 Pro Max, iOS 18.5, arm64", xcode="16.4 (16F6)")
    return {name: frame[0].read_bytes() for name, frame in zip(("before.png", "after.png"), frames)}


def main():
    temp = hosted()
    proof = temp / "earhaven-queue-18"
    proof.mkdir(mode=0o700)
    record = dict(scope="synthetic-queue-taps-zh-Hans-simulator-only", run=intel.identify_run(),
                  appTree=APP_TREE, testSHA256=TEST_SHA, result="not-passed", cleanup="not-created")

    def interrupt(*_):
        raise InterruptedError

    signal.signal(signal.SIGINT, interrupt)
    signal.signal(signal.SIGTERM, interrupt)
    with tempfile.TemporaryDirectory(dir=temp, prefix="eh-queue-") as folder:
        work = Path(folder)
        try:
            frames = run(work, record)
            pending = work / "verified"
            pending.mkdir()
            for name, body in frames.items():
                (pending / name).write_bytes(body)
            record.update(images={n: phone.sha(b) for n, b in frames.items()}, result="passed", stage="complete")
            (pending / "stage.json").write_text(json.dumps(record, sort_keys=True) + "\n")
            pending.rename(proof / "verified")
        except Exception as error:
            stage = work / "stage.txt"
            phase = stage.read_text().strip() if stage.exists() else "preflight"
            record.update(result="not-passed", error=type(error).__name__,
                          stage=phase if re.fullmatch("[a-z0-9-]{1,64}", phase) else "unknown")
            (proof / "failure.json").write_text(json.dumps(record, sort_keys=True) + "\n")
            print("Queue taps did not pass:", record["stage"], record["error"], flush=True)
            return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
