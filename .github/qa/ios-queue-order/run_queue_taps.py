"""One normal-launch queue XCTest; a clean slot on the exact hosted iOS 18.5 phone only."""
from contextlib import contextmanager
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
sys.path[:0] = [str(QA.parent / "ios-video-eof-18"), str(ROOT / "rebuild/qa")]
# Reuse the clean-install gates, not the video instrumentation or its launch.
import ios_video_18 as arm
from ios_video_18 import git, intel, mark, phone, require
from ios_locale_smoke import available_phones, shutdown
from make_fixtures import tone

APP_TREE = "ac3f14dd46d7836aadec1a695c6487e157f7747e"
TEST_SHA = "13da5cc39ca0c95f4984b7d9f86e72bf22812476e751ae9a4f01a681b2782128"
CASE = "QueueOrderUITests/testMoveUpcomingFromLibrary"
MARKER = "[ios-queue-taps-18]"
STAGES = {"home", "library-tags", "playing", "paused", "stable-pause", "queue-tags",
          "queue-before", "queue-after", "returned", "still-paused", "next-ready",
          "next-playing", "next-advancing", "next-paused", "next-still-paused",
          "sleep-library", "sleep-nonzero", "sleep-paused", "sleep-favorited", "sleep-favorites",
          "sleep-original-sheet", "sleep-original-enabled", "sleep-original-armed", "sleep-old-canceled",
          "sleep-retained-position", "sleep-favorite-sheet", "sleep-favorite-enabled", "sleep-favorite-armed"}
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
            set(p.name for p in folder.iterdir()) == set(FILES) and
            all((folder / name).lstat().st_nlink == 1 for name in FILES), "unexpected media set")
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


def pick(groups):
    # This workflow only runs on a fresh github-hosted ARM64 VM. Refuse
    # ambiguity, another runtime, a running phone or a provisioned app slot.
    rows = [d for d in groups.get(phone.RUNTIME, ()) if d.get("state") == "Shutdown"
            and d.get("isAvailable") is True and d.get("deviceTypeIdentifier") == phone.MODEL
            and d.get("name") == "iPhone 16 Pro Max"]
    require(len(rows) == 1 and re.fullmatch(phone.UUID, rows[0]["udid"]), "missing unique exact idle device")
    device = str(uuid.UUID(rows[0]["udid"])).upper()
    require(sum(d.get("udid", "").upper() == device for group in groups.values() for d in group) == 1,
            "ambiguous simulator identity")
    return device


@contextmanager
def queue_phone(work, record):
    mark(work, "select-simulator")
    device = pick(available_phones(timeout=30))
    record["cleanup"] = "unconfirmed"
    try:
        mark(work, "boot-simulator")
        phone.sim("bootstatus", device, "-b", timeout=240)
        yield device
        mark(work, "shutdown")
    finally:
        # Never delete the preinstalled device. Leave its display and settings alone.
        record["cleanup"] = "confirmed-shutdown" if shutdown(device) else "unconfirmed"
        require(record["cleanup"] == "confirmed-shutdown", "could not confirm shutdown")


def verify_media(data, current, held, expected):
    # XCTest may rename the container. Hold its original directory open across
    # test-without-building: even a fresh copy with identical bytes cannot pass.
    require(current.parent == data.parent and re.fullmatch(phone.UUID, current.name) and
            current.resolve(strict=True) == current and current.is_dir() and
            os.path.samestat(os.fstat(held), current.lstat()), "app container was replaced")
    if current != data:
        try:
            data.lstat()
        except FileNotFoundError:
            pass
        else:
            raise RuntimeError("stale app container")
    require(snapshot(current / "Library/Application Support/Audio") == expected, "queue changed fixture bytes")


def clock_receipt(export, udid):
    manifest = intel.checked_file(export / "manifest.json", 256 << 10)
    record, = json.loads(manifest, object_pairs_hook=intel.unique_pairs)
    entries = record["attachments"]
    require(phone.recorded_case(record["testIdentifier"], CASE) and len(entries) == 3,
            "unexpected case or attachments")
    pattern = r"Queue-Clock(?:_\d+_" + phone.UUID + r")?(?:\.json)?"
    item, = [row for row in entries if re.fullmatch(pattern, row.get("suggestedHumanReadableName", ""))]
    filename = item["exportedFileName"]
    require(item["isAssociatedWithFailure"] is False and
            (not item.get("deviceId") or item["deviceId"].upper() == udid) and
            re.fullmatch(r"[a-zA-Z0-9_.-]{1,160}\.json", filename), "wrong clock source")
    raw = intel.checked_file(export / filename, 512)
    row = json.loads(raw, object_pairs_hook=intel.unique_pairs)
    require(set(row) == {"paused", "returned", "nextFirst", "nextAdvanced", "nextPaused", "nextSettled"} and
            all(type(v) is int and 0 < v < 20 for v in row.values()) and row["paused"] == row["returned"] and
            row["nextFirst"] < row["nextAdvanced"] <= row["nextPaused"] == row["nextSettled"],
            "inconsistent playback clocks")
    return row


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
    hashes = {n: phone.sha(samples[n]) for n in FILES}
    with queue_phone(work, record) as udid:
        with arm.lane.clean_install(udid, app, work, None) as data:
            mark(work, "seed")
            seed(data, udid, samples)
            bundle = work / "Queue.xcresult"
            held = os.open(data, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            try:
                xcode(work, project, "test-without-building", f"platform=iOS Simulator,id={udid}",
                      "-resultBundlePath", str(bundle), f"-only-testing:{phone.SUITE}/{CASE}")
                mark(work, "verify-result")
                identifier = phone.verify_result(bundle, CASE, udid)
                mark(work, "verify-media")
                current = Path(phone.sim("get_app_container", udid, phone.BUNDLE, "data"))
                verify_media(data, current, held, hashes)
                record.update(sameContainerIdentity=True, containerRenamed=current != data)
            finally:
                os.close(held)
            mark(work, "verify-app")
            installed = Path(phone.sim("get_app_container", udid, phone.BUNDLE, "app"))
            require(udid in installed.parts and installed.name == "EarHaven.app" and
                    installed.resolve(strict=True) == installed and arm.binaries(installed) == binaries,
                    "app bytes changed")
            mark(work, "uninstall")
        record["appUninstalled"] = True
    require(record["cleanup"] == "confirmed-shutdown", "simulator shutdown not verified")
    mark(work, "attachments")
    export = work / "export"
    export.mkdir()
    phone.output("xcrun", "xcresulttool", "export", "attachments", "--test-id", identifier,
                 "--path", str(bundle), "--output-path", str(export), timeout=45)
    mark(work, "verify-clocks")
    clocks = clock_receipt(export, udid)
    mark(work, "verify-frames")
    frames = [phone.allowed_png(export, CASE, name, udid) for name in ("Queue-Before", "Queue-After")]
    # Ignore status and navigation bars. The live ordering is asserted by the test;
    # this guard rejects repeated screenshots with a different clock.
    start, end = 96 * phone.WIDTH, 135 * phone.WIDTH
    require(sum(abs(a - b) >= 24 for a, b in zip(frames[0][1][start:end], frames[1][1][start:end])) >= 12,
            "queue body did not change")
    check_source()
    record.update(binarySHA256=binaries, matchedMediaSHA256=hashes, elapsedSeconds=clocks,
                  verifiedCase=CASE, checkedQueueEndRearmAcrossFavorites=True, simulator="iPhone 16 Pro Max, iOS 18.5, arm64", xcode="16.4 (16F6)")
    return {name: frame[0].read_bytes() for name, frame in zip(("before.png", "after.png"), frames)}


def main():
    temp = hosted()
    proof = temp / "earhaven-queue-18"
    proof.mkdir(mode=0o700)
    record = dict(scope="synthetic-queue-taps-zh-Hans-simulator-only", run=intel.identify_run(),
                  appTree=APP_TREE, testSHA256=TEST_SHA, result="not-passed", cleanup="not-started")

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
