"""Opt-in one-launch continuity test. Not the editorial screenshot gate.

Only a fresh GitHub-hosted iOS 18.5 Simulator, synthetic media and a temporary
Debug instrumented copy. No next-track command, calibration, image classifier,
audible-output, touch, physical-device or release claims.
"""
from contextlib import ExitStack
import json
import math
import os
from pathlib import Path
import platform
import re
import secrets
import shutil
import signal
import sys
import tempfile
import time

QA = Path(__file__).resolve().parent
sys.path.insert(0, str(QA.parent / "ios-queue-order"))
import run_queue_taps as queue
from run_queue_taps import ROOT, arm, git, intel, mark, phone, require

APP_TREE = "a48158c246a2b6a244da3b7f8f528797b3284fca"
PROBE_SHA = "a671c6e9ebc3708fe416aa897919c651c1eca20aaf7d5f3ca34ad6c93ed2e7b8"
MARKER = "[ios-eof-clock-18]"
WORKFLOW = ".github/workflows/rebuild-ios-eof-clock-18.yml"
NATIVE = "eh-ios-eof-clock-18"
STAGES = ("cold", "import", "film-start", "midpoint", "tail", "film-end", "wav-selection",
          "wav-identity", "wav-start", "wav-advance", "wav-pause", "wav-hold", "wav-route", "done")
FIELDS = {"duration", "filmStart", "midpoint", "midpointWall", "tail", "tailWall", "eofWall",
          "wavDuration", "wavFirst", "wavFirstWall", "wavAdvanced", "wavAdvancedWall",
          "paused", "pausedWall", "held", "heldWall"}


def checkout():
    paths = ("rebuild/ios", "rebuild/ci", "rebuild/qa", ".github/qa", WORKFLOW)
    require(git(ROOT, "rev-parse", "HEAD").decode().strip() == intel.identify_run()["sha"] and
            git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE and
            not git(ROOT, "status", "--porcelain", "--untracked-files=all", "--", *paths) and
            not git(ROOT, "ls-files", "--others", "--", *paths), "unbound app or harness")
    require(phone.sha(intel.checked_file(QA / "EOFClock.swift", 24 << 10)) == PROBE_SHA, "changed probe")


def hosted(mode):
    job, host, arch, system, cpu = {
        "prepare": ("fixtures", "Linux", "X64", "linux", "x86_64"),
        "native": ("clock", "macOS", "ARM64", "darwin", "arm64")
    }[mode]
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": host,
                "RUNNER_ARCH": arch, "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
                "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": job}
    require(all(os.environ.get(k) == v for k, v in expected.items()) and sys.platform == system and
            platform.machine() == cpu and ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve(),
            "wrong runner")
    event = json.loads(intel.checked_file(Path(os.environ["GITHUB_EVENT_PATH"]), 1 << 20),
                       object_pairs_hook=intel.unique_pairs)
    require(event["after"] == event["head_commit"]["id"] == intel.identify_run()["sha"] and
            re.findall(r"\[(?:ios|android|ipad)-[^\]\n]+\]", event["head_commit"]["message"], re.I) == [MARKER],
            "expected isolated clock opt-in")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents and temp not in ROOT.parents, "isolated scratch required")
    return temp


def instrument(work):
    # Only observe route appearances; all transport decisions stay with Playback.
    project = work / "ios"
    require(ROOT != work.resolve() and ROOT not in work.resolve().parents, "not disposable")
    shutil.copytree(ROOT / "rebuild/ios", project)
    folder = project / "EarHaven"
    room = folder / "ListeningRoom.swift"
    text = room.read_text(encoding="utf-8")
    guard = "#if DEBUG && targetEnvironment(simulator) && arch(arm64)"
    anchor = "        .onChange(of: playback.canEditLibrary) { allowed in"
    require(text.count(anchor) == 1, "changed root")
    text = text.replace(anchor, "        " + guard + """
        .task { await playback.qaEOFClock { page = .playing } }
        #endif
""" + anchor)
    for route in ("movie", "audio"):
        line = route + "Player(for: current)"
        require(text.count(line) == 1, "changed route")
        slot = "EOFClock." + route + "Page"
        text = text.replace(line, line + "\n                " + guard +
                            "\n                .onAppear { " + slot + " = current }" +
                            "\n                .onDisappear { if " + slot + " == current { " + slot + " = nil } }" +
                            "\n                #endif")
    room.write_text(text, encoding="utf-8")
    probe = intel.checked_file(QA / "EOFClock.swift", 24 << 10)
    require(phone.sha(probe) == PROBE_SHA, "unbound Swift probe")
    with (folder / "Playback.swift").open("ab") as handle:
        handle.write(b"\n" + probe)
    return project


def build(work, out):
    project = instrument(work)
    derived = work / "derived"
    arm.lane.visual.run_build_command(
        ["xcodebuild", "-hideShellScriptEnvironment", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
         "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator", "-jobs", "2",
         "-derivedDataPath", str(derived), "ARCHS=arm64", "CODE_SIGNING_ALLOWED=NO", "build"],
        project, work / "build.log", out, "build-clock", "xcodebuild", 540)
    app = derived / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    digests = arm.binaries(app)
    arm.require_arm_slices(app, digests)
    return app, digests


def validate(row, ticket, pid):
    require(set(row) == {"ticket", "pid", "items", "ends", "clock"} and row["ticket"] == ticket and
            type(row["pid"]) is int and row["pid"] == pid and type(row["ends"]) is int and row["ends"] == 1 and
            type(row["items"]) is int and row["items"] == 2, "wrong launch, item or event count")
    c = row["clock"]
    require(set(c) == FIELDS and all(type(v) in (int, float) and math.isfinite(v) for v in c.values()),
            "invalid clock fields")
    require(abs(c["duration"] - 48) <= .1 and .25 <= c["filmStart"] <= 5 and
            23.5 <= c["midpoint"] <= 25.5 and 46 <= c["tail"] <= 48 and c["tail"] < c["duration"] and
            c["midpoint"] - .2 <= c["midpointWall"] < c["tailWall"] < c["eofWall"] and
            c["tailWall"] - c["midpointWall"] >= c["tail"] - c["midpoint"] - .2 and
            c["eofWall"] - c["tailWall"] >= c["duration"] - c["tail"] - .2 and
            47.8 <= c["eofWall"] <= 70, "invalid natural film ending")
    a, b, at, bt = (c[k] for k in ("wavFirst", "wavAdvanced", "wavFirstWall", "wavAdvancedWall"))
    require(abs(c["wavDuration"] - 12) <= .1 and .25 <= a <= 2.5 and 0 < at - c["eofWall"] <= 7 and
            at - c["eofWall"] >= a - .2 and b >= a + 1 and 0 < bt - at <= 2.5 and abs((b - a) - (bt - at)) <= .3 and
            0 <= c["pausedWall"] - bt <= 2 and abs(c["paused"] - b) <= .25 and
            1.25 <= c["heldWall"] - c["pausedWall"] <= 3 and
            abs(c["held"] - c["paused"]) <= .05, "WAV did not advance and hold a nonzero pause")
    return {k: row[k] for k in ("items", "ends", "clock")}


def wait_for(tmp, out, ticket, pid, deadline):
    stage = tmp / "qa-clock-stage"
    index = -1
    while time.monotonic() < deadline:
        if stage.exists() or stage.is_symlink():
            token, name = intel.checked_file(stage, 96).decode("ascii").split(":")
            point = name.removeprefix("fail-")
            require(token == ticket and point in STAGES and STAGES.index(point) >= index,
                    "unknown or stale native milestone")
            index = STAGES.index(point)
            mark(out, name)
            require(name == point, "native continuity assertion failed")
            if name == "done":
                mark(out, "verify-clock")
                raw = intel.checked_file(tmp / "qa-clock.json", 4096)
                clock = validate(json.loads(raw, object_pairs_hook=intel.unique_pairs), ticket, pid)
                require(time.monotonic() < deadline, "late receipt")
                return clock
        time.sleep(.2)
    mark(out, "timeout-" + (STAGES[index] if index >= 0 else "launch"))
    raise TimeoutError("no on-time native clock")


def installed(device, built):
    path = Path(phone.sim("get_app_container", device, arm.lane.BUNDLE, "app", timeout=45))
    require(path.is_absolute() and path.resolve(strict=True) == path and path.name == "EarHaven.app" and
            any(p.upper() == device for p in path.parts) and arm.binaries(path) == built, "changed executable")
    return path


def launch(device, data, inputs, media, built, out):
    tmp = data / "tmp"
    mark(out, "bind-clean-install")
    app = installed(device, built)
    with ExitStack() as stack:
        held = {}
        for name, digest in media.items():
            raw = intel.checked_file(inputs / name, intel.INPUTS[name])
            require(phone.sha(raw) == digest, "changed fixture")
            arm.write_new(tmp / name, raw)
        for path in [app, data, tmp, *(tmp / name for name in media)]:
            held[path] = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
            stack.callback(os.close, held[path])
        stamps = {name: (tmp / name).lstat().st_mtime_ns for name in media}
        mark(out, "launch")
        ticket = secrets.token_hex(16)
        started = time.monotonic()
        line = phone.sim("launch", device, arm.lane.BUNDLE, "--qa-eof-clock", ticket, "-AppleLanguages",
                         '("zh-Hans")', "-AppleLocale", "zh_CN", "-appearance.language", "simplifiedChinese",
                         timeout=75)
        match = re.fullmatch(re.escape(arm.lane.BUNDLE) + r": ([1-9][0-9]*)", line)
        require(match is not None, "missing unique launch PID")
        clocks = wait_for(tmp, out, ticket, int(match[1]), started + 185)
        mark(out, "verify-host-time")
        require(time.monotonic() - started >= clocks["clock"]["heldWall"] - .2, "short host observation")
        mark(out, "verify-container")
        require(installed(device, built) == app and
                Path(phone.sim("get_app_container", device, arm.lane.BUNDLE, "data", timeout=45)) == data and
                all(os.path.samestat(os.fstat(fd), path.lstat()) for path, fd in held.items()), "replaced session")
        mark(out, "verify-private-copies")
        folder = data / "Library/Application Support/Audio"
        require(folder.resolve(strict=True) == folder and
                all((tmp / n).lstat().st_nlink == 1 and (tmp / n).lstat().st_mtime_ns == stamps[n]
                    for n in media), "replaced, modified or linked media")
        arm.lane.check_copies(data, media)
        return clocks


def native(temp):
    out = temp / NATIVE
    out.mkdir(exist_ok=False)
    mark(out, "toolchain")
    arm.require_tools()
    require(arm.lane.BUNDLE == "com.earhaven.rebuild", "changed bundle")
    inputs = temp / "eh-ios-video-intel-inputs"
    fixture = os.environ["EXPECTED_FIXTURE_MANIFEST"]
    media = intel.verify(inputs, "verified-synthetic-fixtures", intel.INPUTS, fixture)
    record = {"run": intel.identify_run(), "tree": APP_TREE, "probe": PROBE_SHA, "fixture": fixture,
              "media": media, "platform": "iPhone 16 Pro Max | iOS 18.5 Simulator | arm64 | Xcode 16.4 16F6"}
    with tempfile.TemporaryDirectory(prefix="clock-", dir=temp) as work:
        app, built = build(Path(work), out)
        record["binaries"] = built
        with queue.queue_phone(out, record) as device:
            with arm.lane.clean_install(device, app, out, None) as data:
                record["continuity"] = launch(device, data, inputs, media, built, out)
                mark(out, "uninstall")
    mark(out, "recheck-source")
    require(record["cleanup"] == "confirmed-shutdown", "unverified cleanup")
    require(intel.verify(inputs, "verified-synthetic-fixtures", intel.INPUTS, fixture) == media, "source drift")
    checkout()
    arm.write_new(out / "clock.json", json.dumps(record, sort_keys=True, allow_nan=False).encode("ascii"))
    mark(out, "verified-simulator-clock-only")


def main(mode):
    temp = hosted(mode)
    checkout()
    if mode == "prepare":
        intel.prepare(temp)
        checkout()
    else:
        native(temp)


if __name__ == "__main__":
    def interrupt(*_):
        raise InterruptedError()
    signal.signal(signal.SIGTERM, interrupt)
    try:
        main(sys.argv[1])
    except Exception as error:
        print("Continuity not verified:", type(error).__name__, flush=True)
        sys.exit(1)
