"""Isolated 18.5 proof for the new artwork and a *natural* movie ending.

Keep the old blue-sky oracle and 26.5 manual-next lane separate. Never treat
a simulator image as physical, audible output, touch or release evidence.
"""
from contextlib import contextmanager
import json
import math
import os
from pathlib import Path
import platform
import re
import signal
import subprocess
import sys
import tempfile
import uuid

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "ios-video-current"))
import ios_video_current as lane
from ios_video_current import ROOT, intel, video, require, mark, write_new

sys.path.insert(0, str(HERE.parent / "ios-empty-player"))
import run_empty_player_test as phone
from prepare_picker_cancel_pilot import git
from ios_locale_smoke import available_phones, shutdown

APP_TREE = "0b33a8ed71e365cdaceddec2640ac5ad9a576d94"
MARKER = "[ios-video-eof-18]"
ARM_MARKER = "[ios-video-eof-18-arm64]"
FLAG = "--qa-audio-calibration-18"
# From restored ACK to audio marker: <=70 s for real EOF, then <=30 s for
# the replacement WAV to play. Receipt wait starts only after that marker.
AUDIO_STAGE_TIMEOUT = 110
RETURN_WAV_TIMEOUT = 95
KIND = "native-intel-ios18.5-editorial-eof"
FINAL = "eh-ios-video-eof-18-verified"
CANDIDATE = "eh-ios-video-eof-18-candidate"
STAGE = "iOS 18.5 Simulator: WAV control, five MP4 scenes, natural EOF to WAV; pending Linux pixels."
TOOLS = {"device": "iPhone 16 Pro Max", "runtime": "18.5", "simulator_sdk": "18.5",
         "xcode": ["Xcode 16.4", "Build version 16F6"], "locale": "zh-Hans",
         "appearance": "light", "dynamic_type": "large"}


def source_checks():
    run = intel.identify_run()
    require(git(ROOT, "rev-parse", "HEAD").decode().strip() == run["sha"] and
            git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE and
            not git(ROOT, "status", "--porcelain", "--untracked-files=all", "--",
                    "rebuild/ios", "rebuild/ci", "rebuild/qa", ".github/qa",
                    ".github/workflows/rebuild-ios-video-eof-18.yml"), "dirty or different checkout")
    require(video.SHOTS == [("cyan", video.CYAN), ("orange", video.ORANGE), ("expanded", video.ORANGE),
                            ("listen", None), ("restored", video.CYAN), ("audio", None)], "movie sequence drift")


def native_kind(arch):
    require(arch in ("arm64", "x86_64"), "unknown native architecture")
    return "native-arm64-ios18.5-editorial-eof" if arch == "arm64" else KIND


def hosted(mode):
    job, host, system = {"prepare": ("fixtures", "Linux", "linux"),
                         "capture": ("native", "macOS", "darwin"),
                         "verify": ("pixels", "Linux", "linux")}[mode]
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    markers = re.findall(r"\[(?:ios|android)-[^\]\n]+\]", event["head_commit"]["message"], re.I)
    require(event["after"] == event["head_commit"]["id"] == intel.identify_run()["sha"] and
            markers in ([MARKER], [ARM_MARKER]), "expected one exact host marker for this push")
    arch = "arm64" if markers == [ARM_MARKER] else "x86_64"
    # Never fall back from the requested Mac. Neither Linux stage runs on ARM.
    machine = arch if mode == "capture" else "x86_64"
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": host,
                "RUNNER_ARCH": "ARM64" if machine == "arm64" else "X64",
                "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
                "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": job}
    require(all(os.environ.get(k) == v for k, v in expected.items()) and sys.platform == system and
            platform.machine() == machine and ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve(),
            "wrong hosted phase")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents, "need isolated temporary directory")
    return temp, arch


def instrument(root):
    lane.instrument(root)
    room = root / "ListeningRoom.swift"
    body = room.read_text(encoding="utf-8")
    changes = [
        ("--qa-audio-calibration-26", FLAG),
        ("        await EditorialVisualProbe.runCurrentLane(playback, host: host)", """        #if arch(arm64)
        guard EditorialVisualProbe.acceptEOFScene(light: scheme == .light, large: textSize == .large)
        else { return }
        #endif
        await EditorialVisualProbe.runCurrentLane(playback, host: host)"""),
        ('let runtime = calibration ? "26.5" : "18.5"', 'let runtime = "18.5"'),
        ('UIDevice.current.systemVersion == "26.5"', 'UIDevice.current.systemVersion == "18.5"'),
        ('''            step = "audio-control"
            playback.step(1)''', '''            step = "natural-end"
            try await playToEnd(playback, item: item) { same() && visible() }
            step = "wav-start-and-progress"'''),
        ('''            playback.pause()
            guard let wav = player.currentItem, wav !== item,''', '''            playback.pause()
            step = "wav-item-identity"
            guard let wav = player.currentItem, wav !== item,'''),
        ('''            try require(pausedAudio())
            try stage("audio")''', '''            step = "wav-paused-before-ack"
            try require(pausedAudio())
            step = "wav-render-or-ack"
            try stage("audio")'''),
        ('''            try require(pausedAudio() && playback.hasPausedLyricPosition(6))''', '''            step = "wav-paused-after-ack"
            try require(pausedAudio() && playback.hasPausedLyricPosition(6))'''),
        ("has stepped from the movie", "observed the movie reach natural EOF"),
    ]
    for anchor, replacement in changes:
        require(body.count(anchor) == 1, "video 18.5 integration anchor drift")
        body = body.replace(anchor, replacement)
    room.write_text(body + "\n" + (HERE / "ios_video_18_eof.swift").read_text(encoding="utf-8"),
                    encoding="utf-8")


def require_tools():
    require(os.environ.get("DEVELOPER_DIR") == "/Applications/Xcode_16.4.app/Contents/Developer" and
            phone.output("sw_vers", "-productVersion").startswith("15.") and
            phone.output("xcrun", "xcodebuild", "-version").splitlines() == TOOLS["xcode"] and
            phone.output("xcrun", "--sdk", "iphonesimulator", "--show-sdk-version") == TOOLS["simulator_sdk"] and
            phone.RUNTIME == "com.apple.CoreSimulator.SimRuntime.iOS-18-5" and
            phone.MODEL == "com.apple.CoreSimulator.SimDeviceType.iPhone-16-Pro-Max",
            "requires Xcode 16.4 (16F6) and iOS 18.5 on macOS 15")


def confirm_named_boot(udid, name):
    # The search term limits the response, not the identity check. Never
    # trust a substring match or pick the first of multiple candidates.
    raw = phone.sim("list", "--json", "devices", name, timeout=80)
    devices = json.loads(raw, object_pairs_hook=intel.unique_pairs)["devices"]
    require(isinstance(devices, dict) and all(isinstance(rows, list) for rows in devices.values()),
            "invalid simulator inventory")
    records = [(runtime, row) for runtime, rows in devices.items() for row in rows]
    require(len(records) == 1, "missing or ambiguous named simulator")
    runtime, row = records[0]
    require(runtime == phone.RUNTIME and row["udid"].upper() == udid and row["name"] == name and
            row["state"] == "Booted" and row["deviceTypeIdentifier"] == phone.MODEL and
            row["isAvailable"] is True, "simulator identity or state changed")


@contextmanager
def fresh_phone(out, *, queue_receipt=None):
    mark(out, "inventory")
    inventory = json.loads(phone.sim("list", "--json", timeout=100))
    require(any(r["identifier"] == phone.RUNTIME and r["isAvailable"] and r["version"] == TOOLS["runtime"]
                for r in inventory["runtimes"]) and
            any(t["identifier"] == phone.MODEL and t["name"] == TOOLS["device"]
                for t in inventory["devicetypes"]), "missing exact runtime or model")
    existing = {row["udid"].upper() for rows in inventory["devices"].values() for row in rows}
    mark(out, "create")
    name = "EarHaven-Video18-" + uuid.uuid4().hex
    udid = phone.sim("create", name, phone.MODEL, phone.RUNTIME).upper()
    require(str(uuid.UUID(udid)).upper() == udid and udid not in existing, "not a new simulator")
    phone.check_device(udid, name, "Shutdown")
    primary_pending = True
    try:
        mark(out, "boot")
        phone.sim("bootstatus", udid, "-b", timeout=325)
        mark(out, "confirm-boot-state")
        if queue_receipt is None:
            phone.check_device(udid, name, "Booted")
        else:
            confirm_named_boot(udid, name)
        mark(out, "simulator-display")
        phone.sim("ui", udid, "appearance", "light")
        phone.sim("ui", udid, "content_size", "large")
        yield udid
        mark(out, "cleanup")
        primary_pending = False
    finally:
        # Only the owned UDID is touched; use the full inventory to verify removal.
        phase = "shutdown"
        try:
            try:
                phone.sim("shutdown", udid)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                pass
            phase = "delete"
            phone.sim("delete", udid)
            phase = "confirm-delete"
            require(udid not in phone.device_rows(), "unconfirmed simulator deletion")
        except Exception as error:
            if queue_receipt is None:
                raise
            queue_receipt.update(cleanup="unconfirmed", cleanupStage=phase, cleanupError=type(error).__name__)
            # A cleanup-only failure must fail the run. Otherwise let the
            # original exception propagate with its original stage intact.
            if not primary_pending:
                raise
        else:
            if queue_receipt is not None:
                queue_receipt["cleanup"] = "deleted"


def end_receipt(row, ticket):
    fields = {"duration", "midpoint", "tail", "wallSeconds"}
    require(set(row) == fields | {"ticket", "endEvents"} and row["ticket"] == ticket and
            type(row["endEvents"]) is int and row["endEvents"] == 1 and
            all(type(row[key]) in (float, int) for key in fields) and
            abs(row["duration"] - 48) <= .1 and 23.5 <= row["midpoint"] <= 25.5 and
            46 <= row["tail"] < row["duration"] and 45.8 <= row["wallSeconds"] <= 70,
            "missing or inconsistent real-time natural end")
    return row


def pick_idle_arm(groups):
    # Match the previously passing hosted ARM64 queue lane. A foreign,
    # ambiguous or already running simulator is never booted or shut down.
    rows = [d for d in groups.get(phone.RUNTIME, ()) if d.get("state") == "Shutdown"
            and d.get("isAvailable") is True and d.get("deviceTypeIdentifier") == phone.MODEL
            and d.get("name") == TOOLS["device"]]
    require(len(rows) == 1 and re.fullmatch(phone.UUID, rows[0]["udid"]), "missing unique exact idle device")
    device = str(uuid.UUID(rows[0]["udid"])).upper()
    require(sum(d.get("udid", "").upper() == device for group in groups.values() for d in group) == 1,
            "ambiguous simulator identity")
    return device


@contextmanager
def idle_arm_phone(out):
    mark(out, "select-idle-arm")
    device = pick_idle_arm(available_phones(timeout=30))
    successful = False
    try:
        mark(out, "boot-idle-arm")
        phone.sim("bootstatus", device, "-b", timeout=240)
        # Both actual SwiftUI scenes must observe light/large before any
        # playback; never set or infer appearance preferences on this path.
        mark(out, "idle-arm-booted")
        yield device
        mark(out, "shutdown-idle-arm")
        successful = True
    finally:
        # Both installs own/uninstall only a verified clean EarHaven slot.
        # Do not delete, erase or shut down a different simulator.
        confirmed = shutdown(device)
        if successful:
            require(confirmed, "could not confirm shutdown")


def binaries(app):
    # Xcode 16 can place Debug app code in a dylib rather than the executable.
    names = ["EarHaven"]
    if (app / "EarHaven.debug.dylib").exists():
        names.append("EarHaven.debug.dylib")
    return {name: lane.sha(intel.checked_file(app / name, 256 << 20)) for name in names}


def require_arm_slices(app, digests):
    # Installed copies are bound to these same bytes at both launch checkpoints.
    for name in digests:
        require(phone.output("xcrun", "lipo", "-archs", str(app / name)) == "arm64",
                "expected a thin arm64 simulator binary")


def validate(proof, hashes, arch):
    builds = proof["binaries"]
    require(proof["run"] == intel.identify_run() and proof["app_tree"] == APP_TREE and
            proof["toolchain"] == TOOLS and proof["native_arch"] == arch and
            proof["media"] == hashes and
            proof["cleanup"] == ("confirmed-shutdown" if arch == "arm64" else "deleted") and
            proof["wait_budgets"] == {"audio_marker": AUDIO_STAGE_TIMEOUT, "wav_receipt": RETURN_WAV_TIMEOUT} and
            set(builds) == {"built", "calibration", "audio"} and
            builds["built"] == builds["calibration"] == builds["audio"] and
            set(builds["built"]) in ({"EarHaven"}, {"EarHaven", "EarHaven.debug.dylib"}) and
            all(intel.DIGEST.fullmatch(digest) for digest in builds["built"].values()),
            "wrong run, toolchain, checkout, media, binary or cleanup")
    end_receipt(proof["natural_end"], proof["waves"]["audio"]["geometry"]["ticket"])


def write_ocr_rejection(temp, out, error):
    """Opt-in metadata from the exact rejected synthetic frame. Never share its PNG."""
    source = temp / "eh-ios-video-current-unconfirmed"
    require(source.is_dir() and not source.is_symlink(), "missing fresh rejection bundle")
    native = json.loads(intel.checked_file(source / "diagnostic.json", 4096), object_pairs_hook=intel.unique_pairs)
    role, digest = native["role"], native["png"]
    require(native["status"] == "unconfirmed-no-ack" and native["run"] == intel.identify_run() and
            (role, native["cue_seconds"]) in (("calibration", 4), ("audio", 6)) and
            intel.DIGEST.fullmatch(digest) and
            intel.checked_file(out / "stage.txt", 1024) == ("vision-and-real-pixels-" + role + "\n").encode(),
            "wrong run, role or stage for rejection metadata")
    path = source / (role + ".png")
    png = intel.checked_file(path, lane.LIMITS[role + ".png"])
    require(lane.sha(png) == digest and png.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR")
            and png[16:24] == b"".join(v.to_bytes(4, "big") for v in lane.DIMS), "different rejection PNG")
    visual = lane.visual
    values = error.diagnostic
    require(type(values) is dict and values.get("role") in visual.CAL_TEXT, "no classified WAV OCR error")
    geometry = native["geometry_px"]
    width, height = lane.DIMS
    labels = {key: geometry[key] for key in visual.CAL_TEXT}
    for box in labels.values():
        require(len(box) == 4 and all(type(n) is int for n in box) and
                0 <= box[0] < box[2] <= width and 0 <= box[1] < box[3] <= height, "invalid label box")

    def integers(key, length, lower, upper):
        numbers = values[key]
        return type(numbers) is list and len(numbers) == length and all(
            type(n) is int and lower <= n <= upper for n in numbers)

    reason = values["reason"]
    fields = set(values) - {"reason", "role"}
    if reason == "vision-box-outside-crop":
        require(fields == {"line", "edges", "box"} and type(values["line"]) is int and 1 <= values["line"] <= 12
                and integers("box", 4, -110000, 110000) and type(values["edges"]) is list and len(values["edges"]) == 4
                and all(type(n) in (int, float) and math.isfinite(n) and abs(n) <= 100000 for n in values["edges"]),
                "invalid Vision bounds diagnosis")
    elif reason == "native-ink-rejected":
        require(fields == {"ink", "pixels", "vision_box", "failed"}
                and integers("ink", 4, 0, height) and integers("vision_box", 4, 0, height)
                and type(values["pixels"]) is int and 0 <= values["pixels"] <= width * height
                and type(values["failed"]) is list and 1 <= len(values["failed"]) <= 4
                and all(check in ("ink-containment", "ink-density", "ink-coverage", "ink-overlap")
                        for check in values["failed"]), "invalid native ink diagnosis")
    else:
        require(reason in ("vision-no-lines", "vision-below-confidence", "vision-no-latin-token",
                           "vision-ambiguous-label", "vision-wrong-label")
                and fields == {"lines", "above_confidence", "accepted", "best_confidence_milli"}
                and all(type(values[k]) is int for k in fields)
                and 0 <= values["accepted"] <= values["above_confidence"] <= values["lines"] <= 12
                and 0 <= values["best_confidence_milli"] <= 1000, "invalid Vision label diagnosis")
    crops = visual.calibration_crops(labels, lane.DIMS)
    minimum, ink, count = visual.calibration_ink(path, lane.DIMS, crops)
    require(intel.checked_file(path, lane.LIMITS[role + ".png"]) == png, "rejected PNG changed while inspecting ink")
    diagnostic = {"status": "rejected-not-preview", "run": native["run"], "frame": role,
                  "cue_seconds": native["cue_seconds"], "png_sha256": digest,
                  "toolchain": TOOLS, "dimensions_px": lane.DIMS, "visible_roles_px": labels, "ocr": values,
                  "ink": {k: {"context_px": crops[k], "bounds_px": ink[k], "pixel_count": count[k],
                              "min_rgb": minimum[k]} for k in crops}}
    write_new(out / "wav-ocr-rejected.json", json.dumps(diagnostic, sort_keys=True, allow_nan=False).encode("ascii"))


def capture(temp, arch="x86_64"):
    kind = native_kind(arch)
    out = temp / CANDIDATE
    out.mkdir(exist_ok=False)
    mark(out, "toolchain")
    require_tools()
    inputs = temp / "eh-ios-video-intel-inputs"
    fixture = os.environ["EXPECTED_FIXTURE_MANIFEST"]
    media = intel.verify(inputs, "verified-synthetic-fixtures", intel.INPUTS, fixture)
    with tempfile.TemporaryDirectory(prefix="earhaven-eof18-", dir=temp) as work:
        built = lane.build(Path(work), out, instrument_app=instrument, arch=arch)
        builds = {"built": binaries(built[0])}
        if arch == "arm64":
            require_arm_slices(built[0], builds["built"])
        proof = {"run": intel.identify_run(), "app_tree": APP_TREE, "toolchain": TOOLS, "native_arch": arch,
                 "media": media, "binaries": builds,
                 "wait_budgets": {"audio_marker": AUDIO_STAGE_TIMEOUT, "wav_receipt": RETURN_WAV_TIMEOUT}}

        def inspect(device, data, ticket, movie):
            mark(out, "bind-executable-and-eof" if movie else "bind-control-executable")
            installed = Path(phone.sim("get_app_container", device, lane.BUNDLE, "app", timeout=60))
            require(installed.is_absolute() and installed.resolve(strict=True) == installed and
                    any(part.upper() == device for part in installed.parts) and installed.name == "EarHaven.app",
                    "unexpected app container")
            role = "audio" if movie else "calibration"
            builds[role] = binaries(installed)
            require(builds[role] == builds["built"], "installed executable drift")
            receipt = data / "tmp/qa-natural-end.json"
            if movie:
                row = json.loads(intel.checked_file(receipt, 1024), object_pairs_hook=intel.unique_pairs)
                proof["natural_end"] = end_receipt(row, ticket)
            else:
                require(not receipt.exists() and not receipt.is_symlink(), "movie leaked into WAV control")

        with (idle_arm_phone(out) if arch == "arm64" else fresh_phone(out)) as device:
            try:
                proof["waves"] = lane.two_launches(device, built, inputs, media, Path(work), out,
                                                   calibration_flag=FLAG, inspect_install=inspect,
                                                   audio_stage_timeout=AUDIO_STAGE_TIMEOUT,
                                                   return_wav_timeout=RETURN_WAV_TIMEOUT)
            except lane.visual.OCRProofError as error:
                try:
                    write_ocr_rejection(temp, out, error)
                except (OSError, RuntimeError, ValueError, KeyError, TypeError):
                    print("WAV rejection metadata was not eligible for export.", flush=True)
                raise
    proof["cleanup"] = "confirmed-shutdown" if arch == "arm64" else "deleted"
    validate(proof, media, arch)
    source_checks()
    write_new(out / "native.json", json.dumps(proof, sort_keys=True, allow_nan=False).encode("ascii"))
    mark(out, STAGE)
    intel.publish_digest(intel.seal(out, kind, lane.LIMITS, fixture))


def verify(temp, arch="x86_64"):
    source = temp / CANDIDATE
    fixture = os.environ["EXPECTED_FIXTURE_MANIFEST"]
    media = intel.verify(temp / "eh-ios-video-intel-inputs", "verified-synthetic-fixtures", intel.INPUTS, fixture)
    hashes = intel.verify(source, native_kind(arch), lane.LIMITS, os.environ["EXPECTED_CAPTURE_MANIFEST"], fixture)
    proof = json.loads(intel.checked_file(source / "native.json", lane.LIMITS["native.json"]),
                       object_pairs_hook=intel.unique_pairs)
    validate(proof, media, arch)
    require(intel.checked_file(source / "stage.txt", 1024) == (STAGE + "\n").encode(), "wrong native stage")
    for label, expected in lane.MOVIE:
        require(video.screen_matches(source / (label + ".png"), expected, label), "FFmpeg rejected " + label)
    with tempfile.TemporaryDirectory(dir=temp) as work:
        results = lane.verify_waves(source, proof["waves"], Path(work))
    source_checks()
    final = temp / FINAL
    final.mkdir(exist_ok=False)
    for name, digest in hashes.items():
        data = intel.checked_file(source / name, lane.LIMITS[name])
        require(lane.sha(data) == digest, "original changed during independent verification")
        write_new(final / name, data)
    write_new(final / "linux.json", json.dumps(results, sort_keys=True, allow_nan=False).encode("ascii"))
    write_new(final / "verified.txt",
              b"iOS 18.5 simulator, real-time MP4 EOF to WAV, independent Linux pixels. "
              b"EditorialDusk only; light/large is scene evidence, not system settings. "
              b"Legacy sky is diagnostic. "
              b"Not iOS 26, taps, audible output, devices or release proof.\n")
    kind = "independent-ffmpeg-" + ("arm64-" if arch == "arm64" else "") + "ios18.5-editorial-eof"
    intel.publish_digest(intel.seal(final, kind,
                                    lane.LIMITS | {"linux.json": 8192, "verified.txt": 256}, fixture))


if __name__ == "__main__":
    mode, = sys.argv[1:]
    folder, arch = hosted(mode)
    source_checks()

    def interrupt(*_):
        raise InterruptedError

    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGINT, interrupt)
    try:
        if mode == "prepare":
            intel.prepare(folder)
        else:
            {"capture": capture, "verify": verify}[mode](folder, arch)
    except Exception as error:
        # Only stage.txt and the exception type are diagnostic. No private paths or rejected PNGs.
        print("18.5 proof did not pass:", type(error).__name__, flush=True)
        raise SystemExit(1)
