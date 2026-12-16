#!/usr/bin/env python3
"""Opt-in native smoke for a GitHub-hosted macOS runner with Xcode + FFmpeg/libx264.

    python3 -B rebuild/ci/ios_local_video_smoke.py "$RUNNER_TEMP/ios-local-video"
    python3 -B rebuild/ci/ios_local_video_smoke.py --ios-18-baseline "$RUNNER_TEMP/ios-video-18"

The opt-in baseline uses Xcode 16.4 and an idle, runner-provisioned iOS 18.5
iPhone Pro Max. It does not create or fall back to a different simulator.

Builds a temporary Debug simulator copy only, never the distribution app. UI state
transitions use SwiftUI bindings, not user taps. Does not exercise the Files picker,
physical audio output, app switcher/lock-screen privacy, interruptions or route changes.
Only the six approved synthetic views and stage.txt are evidence; never upload scratch.
"""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import uuid

from check_video_fixtures import CYAN, ORANGE, check_inputs, decode, require
from ios_locale_smoke import BASELINE_RUNTIME, boot_phone, mark, require_clean_baseline_app, shutdown
from video_fixtures import make_video_fixtures

HERE = Path(__file__).resolve().parent
APP_ID = "com.earhaven.rebuild"
SHOTS = [("cyan", CYAN), ("orange", ORANGE), ("expanded", ORANGE),
         ("listen", None), ("restored", CYAN), ("audio", None)]


def instrument(folder):
    """Expose read-only observations only in this disposable copy. Fail on anchor drift."""
    room = folder / "ListeningRoom.swift"
    player = folder / "Playback.swift"
    text = room.read_text(encoding="utf-8")
    root = "        .onChange(of: playback.canEditLibrary) { allowed in"
    pane = "        .accessibilityAction(.escape) {\n            if expanded { expanded = false } else { close() }"
    cover = "            PlayerCover(track: track)\n                .id(track)\n                .frame(width: min(height, 184)"
    wav = "                .id(current)\n            } else {\n                TabView(selection: $page)"
    require(all(text.count(key) == 1 for key in (root, pane, cover, wav)), "unknown player layout")
    for key, slot, value in ((cover, "listenCover", "track"), (wav, "audioPage", "current")):
        head, tail = key.split("\n", 1)
        text = text.replace(key, head + f"""
                #if DEBUG && targetEnvironment(simulator)
                .onAppear {{ LocalVideoProbe.{slot} = {value} }}
                .onDisappear {{ LocalVideoProbe.{slot} = nil }}
                #endif
""" + tail)
    text = text.replace(root, """        #if DEBUG && targetEnvironment(simulator)
        .task { await LocalVideoProbe.run(playback) { page = .playing } }
        #endif
""" + root).replace(pane, """        #if DEBUG && targetEnvironment(simulator)
        .onAppear { LocalVideoProbe.bind($expanded, $audioOnly) }
        #endif
""" + pane)
    room.write_text(text + "\n" + (HERE / "ios_local_video_probe.swift").read_text(encoding="utf-8"),
                    encoding="utf-8")
    with player.open("a", encoding="utf-8") as target:
        target.write("""
#if DEBUG && targetEnvironment(simulator)
extension Playback {
    var qaMoviePlayer: AVPlayer { player }
    var qaMovieLayer: AVPlayerLayer? { movieLayer }
    var qaMovieQueue: [URL] { queue.snapshot }
    var qaMovieRequested: Bool { requestedPlayback }
}
#endif
""")


def sim(*args, timeout=60):
    return subprocess.check_output(["xcrun", "simctl", *map(str, args)], timeout=timeout, text=True).strip()


def phone():
    runtimes = json.loads(sim("list", "runtimes", "-j"))["runtimes"]
    ios = [r for r in runtimes if r["isAvailable"] and ".iOS-" in r["identifier"]]
    for runtime in sorted(ios, key=lambda r: tuple(map(int, r["version"].split("."))), reverse=True):
        candidates = [d for d in runtime.get("supportedDeviceTypes", [])
                      if d["name"].startswith("iPhone") and "Pro Max" in d["name"]]
        if candidates:
            kind = max(candidates, key=lambda d: d["name"])
            return sim("create", "EarHaven-Video-" + uuid.uuid4().hex[:8], kind["identifier"],
                       runtime["identifier"])
    raise RuntimeError("No compatible iPhone Pro Max simulator runtime")


def screen_matches(png, expected, label, *, read_rgb=None):
    # A portrait screenshot must contain multiple broad rows of the marker color.
    # Scattered artwork pixels or an orange/cyan button cannot pass.
    raw = (read_rgb(png) if read_rgb is not None else
           decode(png, "-frames:v", "1", "-vf", "scale=160:-2", "-pix_fmt", "rgb24", "-f", "rawvideo"))
    stride = 160 * 3
    height, remainder = divmod(len(raw), stride)
    require(not remainder and 280 <= height <= 400, "expected portrait Pro Max capture")

    def pixel(x, y):
        start = stride * y + 3 * x
        return raw[start:start+3]

    def has(band, top=0, bottom=1, edge=24):
        matches = 0
        for y in range(int(top * height), int(bottom * height)):
            if all(max(abs(a-b) for a, b in zip(pixel(x, y), band)) <= 48
                   for x in range(edge, 161 - edge, 5)):
                matches += 1
                if matches >= 8:
                    return True
            else:
                matches = 0
        return False
    if has(CYAN) != (expected == CYAN) or has(ORANGE) != (expected == ORANGE):
        return False
    if label == "expanded":
        # The portrait, aspect-fit picture now crosses the window centre, edge to edge.
        return has(ORANGE, 0.39, 0.50, 5) and not has(ORANGE, 0.10, 0.33)
    if expected is not None:
        return has(expected, 0.10, 0.33) and not has(expected, 0.39, 0.90)

    # A black frame, an alert, a stale audio page or an absent cover is not evidence.
    # Both fixtures lack artwork. The same dusk backdrop is a centred tile with
    # black gutters for listen-only, but spans the viewport for the normal WAV.
    def count(left, right, top, bottom, match):
        return sum(match(*pixel(x, y)) for y in range(int(top*height), int(bottom*height))
                   for x in range(left, right))

    def sky(r, g, b):
        return b > 65 and b > r + 20 and b > g + 8

    def bright(r, g, b):
        return min(r, g, b) > 160

    if label == "listen":
        return (count(52, 108, 0.14, 0.24, sky) > 150 and
                count(79, 110, 0.14, 0.25, bright) > 24 and
                all(count(x, x+18, 0.19, 0.30, lambda r, g, b: max(r, g, b) < 32) > 380
                    for x in (12, 130)) and
                count(12, 148, 0.36, 0.77, bright) > 48)
    return (label == "audio" and all(count(x, x+18, 0.21, 0.31, sky) > 180 for x in (12, 130))
            and count(12, 148, 0.52, 0.94, bright) > 48)


def observe(device, data, output, scratch, *, read_rgb=None, on_rejected_audio=None, capture_stage=None,
            audio_stage_timeout=75):
    marker = data / "tmp" / "qa-stage"
    for label, expected in SHOTS + [("pass", None)]:
        (output / "stage.txt").write_text("awaiting-" + label + "\n", encoding="utf-8")
        deadline = time.monotonic() + (audio_stage_timeout if label == "audio" else 75)
        while time.monotonic() < deadline:
            stage = marker.read_text(encoding="utf-8") if marker.is_file() else ""
            if stage.startswith("fail-"):
                require(stage[5:].replace("-", "").isalpha() and len(stage) < 40, "invalid failure code")
                (output / "stage.txt").write_text(stage + "\n", encoding="utf-8")
                raise RuntimeError("native probe rejected transition")
            if stage == label:
                break
            time.sleep(0.2)
        else:
            (output / "stage.txt").write_text("fail-timeout-" + label + "\n", encoding="utf-8")
            raise RuntimeError("native stage timeout")
        if label == "pass":
            return
        if capture_stage is not None:
            capture_stage(device, data, output, scratch, label, expected)
            continue
        (output / "stage.txt").write_text("capture-" + label + "\n", encoding="utf-8")
        png = scratch / (label + ".png")
        for _ in range(4):
            time.sleep(0.45)
            sim("io", device, "screenshot", png, timeout=10)
            if screen_matches(png, expected, label, read_rgb=read_rgb):
                shutil.copyfile(png, output / png.name)
                (data / "tmp" / ("qa-ack-" + label)).touch(exist_ok=False)
                break
        else:
            (output / "stage.txt").write_text("fail-frame-" + label + "\n", encoding="utf-8")
            if label == "audio" and on_rejected_audio is not None:
                try:
                    on_rejected_audio(png)
                except (OSError, RuntimeError, subprocess.SubprocessError) as error:
                    print("Could not preserve the rejected audio diagnostic: " + type(error).__name__, flush=True)
            raise RuntimeError("visible frame did not match marker")


@contextmanager
def preflight_ios_18_phone(output):
    """Reuse the same empty runner simulator for preflight, build, and capture."""
    device = boot_phone(output, exact_runtime=BASELINE_RUNTIME)
    try:
        mark(output, "verify-clean-ios-18-5-simulator")
        require_clean_baseline_app(device, output)
        print("iOS 18.5 clean preflight passed; building the disposable video probe.", flush=True)
        yield device
    finally:
        if not shutdown(device):
            print("Simulator shutdown could not be confirmed after baseline capture.", flush=True)


def prepare_fixtures(scratch, output):
    (output / "stage.txt").write_text("verify-synthetic-inputs\n", encoding="utf-8")
    sys.path.insert(0, str(HERE.parent / "qa"))
    from make_fixtures import tone
    hashes = make_video_fixtures(scratch)
    check_inputs(scratch)
    wav = scratch / "QA-Audio.wav"
    tone(wav, 330, 12)
    hashes[wav.name] = hashlib.sha256(wav.read_bytes()).hexdigest()
    return hashes


def run(scratch, output, *, ios_18_baseline=False):
    # Complete CPU-heavy generation and verification before booting any simulator.
    hashes = prepare_fixtures(scratch, output)
    if ios_18_baseline:
        print("Synthetic inputs verified; starting the iOS 18.5 clean preflight.", flush=True)
        with preflight_ios_18_phone(output) as device:
            prove(scratch, output, hashes=hashes, existing_phone=device)
    else:
        prove(scratch, output, hashes=hashes)


def prove(scratch, output, *, hashes, existing_phone=None, capture_observer=None, intel_build=False):
    (output / "stage.txt").write_text("verify-instrumented-build\n", encoding="utf-8")
    project = scratch / "ios"
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven")
    build = scratch / "DerivedData"
    intel_options = ["-jobs", "2", "ARCHS=x86_64"] if intel_build else []
    subprocess.run(["xcodebuild", "-quiet", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
                    "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
                    "-derivedDataPath", str(build), "CODE_SIGNING_ALLOWED=NO", *intel_options, "build"],
                   cwd=project, check=True, timeout=420)
    app = build / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    device = existing_phone if existing_phone is not None else str(uuid.UUID(phone())).upper()
    installed = False
    try:
        if existing_phone is None:
            (output / "stage.txt").write_text("boot-new-simulator\n", encoding="utf-8")
            sim("boot", device)
            sim("bootstatus", device, "-b", timeout=180)
        mark(output, "install-disposable-video-probe")
        sim("install", device, app, timeout=45)
        installed = True
        data = Path(sim("get_app_container", device, APP_ID, "data", timeout=20))
        require(data.is_absolute() and data.is_dir(), "missing disposable app container")
        for name in hashes:
            shutil.copyfile(scratch / name, data / "tmp" / name)
        sim("launch", device, APP_ID, "--qa-local-video", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN")
        (capture_observer or observe)(device, data, output, scratch)
        (output / "stage.txt").write_text("verify-imported-bytes\n", encoding="utf-8")
        library = data / "Library/Application Support/Audio"
        for name, digest in hashes.items():
            require(hashlib.sha256((data / "tmp" / name).read_bytes()).hexdigest() == digest, "source changed")
            if name == "QA-Mute.mp4":
                require(not (library / name).exists(), "silent control retained")
            else:
                require(hashlib.sha256((library / name).read_bytes()).hexdigest() == digest, "copy changed")
        (output / "stage.txt").write_text(
            ("pass: iOS 18.5 baseline; " if existing_phone is not None else "pass: instrumented Simulator; ")
            + "import-idle samples, silent rejection, frame cut, seek, "
            "expanded viewport, listen-only, same item/queue, WAV and bytes; "
            "not taps, Files, audible output or hardware.\n",
            encoding="utf-8")
    finally:
        if existing_phone is None:
            # Delete only the new simulator created by this invocation.
            subprocess.run(["xcrun", "simctl", "shutdown", device], check=False, timeout=45)
            sim("delete", device)
        elif installed:
            # Never delete a runner-provisioned device; the outer preflight shuts it down.
            try:
                sim("uninstall", device, APP_ID, timeout=25)
            except (OSError, subprocess.CalledProcessError, subprocess.TimeoutExpired):
                print("Could not uninstall the temporary simulator video probe.", flush=True)


def main(argv):
    baseline = len(argv) == 2 and argv[0] == "--ios-18-baseline"
    require((len(argv) == 1 or baseline) and sys.platform == "darwin"
            and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted",
            "requires disposable hosted macOS: [--ios-18-baseline] output")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    output = Path(argv[-1]).resolve()
    require(output.parent == temp, "use a new directory immediately under RUNNER_TEMP")
    output.mkdir(exist_ok=False)
    if baseline:
        mark(output, "verify-arm64-xcode-16-4-sdk-18-5")
        xcode = subprocess.check_output(["xcodebuild", "-version"], text=True, timeout=30)
        sdk = subprocess.check_output(["xcrun", "--sdk", "iphonesimulator", "--show-sdk-version"],
                                      text=True, timeout=30)
        require(os.uname().machine == "arm64" and xcode.splitlines()[:1] == ["Xcode 16.4"]
                and sdk.strip() == "18.5", "baseline requires arm64, Xcode 16.4 and the iOS 18.5 simulator SDK")
    with tempfile.TemporaryDirectory(prefix="earhaven-video-", dir=temp) as tmp:
        run(Path(tmp), output, ios_18_baseline=baseline)


if __name__ == "__main__":
    main(sys.argv[1:])
