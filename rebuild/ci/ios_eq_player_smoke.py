#!/usr/bin/env python3
"""Opt-in 18.5 simulator only. Prove a same-item tap actually processes Stereo PCM.

Never patches the checkout, builds for hardware, accepts user audio, or exports
samples. The observer lives in a temporary Debug copy for the life of one app.
"""
import hashlib
import os
from pathlib import Path
import re
import secrets
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import wave

from ios_home_glass_smoke import stop_build_group
from ios_locale_smoke import (BASELINE_RUNTIME, BUNDLE, boot_phone, mark, require,
                              require_clean_baseline_app, shutdown, sim)

HERE = Path(__file__).resolve().parent
CLIP = "QA-EQ-Stereo.wav"
REASONS = {"startup", "dirty", "import", "park", "not-local", "baseline", "neutral", "attach",
           "no-play-command", "pre-play", "play", "changed", "source-audio", "clock", "no-prepare",
           "unsupported-format", "no-render", "no-left-marker", "no-right-marker", "response",
           "pause", "detach", "operation"}


def instrument(folder):
    def once(text, anchor, replacement):
        require(text.count(anchor) == 1, "EQ probe anchor drift: " + anchor[:70])
        return text.replace(anchor, replacement)

    support = folder.parent / "Tests/Support"
    kernel = (support / "LocalPCMEqualizer.swift").read_text(encoding="utf-8")
    tap = (support / "LocalPCMEqualizerAttachment.swift").read_text(encoding="utf-8")
    # Keep the candidate asset/item/lease checks. Change only the candidate's
    # incompatible route prerequisite in this isolated simulator experiment.
    for anchor in ("@MainActor\nfinal class LocalPCMEqualizerAttachment", "private enum LocalPCMTapBridge"):
        tap = once(tap, anchor, "@available(iOS 18.0, *)\n" + anchor)
    tap = once(tap, "player.currentItem === item && !player.allowsExternalPlayback && !player.isExternalPlaybackActive",
               "player.currentItem === item && player.allowsExternalPlayback && "
               "!player.isExternalPlaybackActive && Playback.qaEQSpeaker() != nil")
    anchor = "LocalPCMTapBridge.prepare(tap, frames: maxFrames, asbd: asbd.pointee)"
    tap = once(tap, anchor, "EQPlayerMeter.shared.prepared.store(true, ordering: .releasing)\n"
               "                    " + anchor)
    anchor = "state.pointee.layout = layout"
    tap = once(tap, anchor, anchor + "\n        EQPlayerMeter.shared.formatOK.store(true, ordering: .releasing)")
    anchor = "guard result == noErr, delivered.pointee >= 0, delivered.pointee <= requested else {"
    tap = once(tap, anchor, anchor + "\n            EQPlayerMeter.shared.sourceError.store(true, ordering: .releasing)")
    anchor = "guard frames <= layout.maxFrames else { state.pointee.kernel?.reset(); return }"
    tap = once(tap, anchor, """guard frames <= layout.maxFrames else {
            EQPlayerMeter.shared.sourceError.store(true, ordering: .releasing)
            state.pointee.kernel?.reset()
            return
        }""")
    anchor = "// Unsupported layout: leave source frames and flags intact, discard history across this gap."
    tap = once(tap, anchor, anchor + "\n            EQPlayerMeter.shared.sourceError.store(true, ordering: .releasing)")
    # Score source/output in the same callback. Never request a second source
    # or substitute a generated response for the actual rendered samples.
    for call, pair in [("processPlanar(l, right: r, frames: frames)", "l, r: r"),
                       ("processInterleaved(pcm, frames: frames)", "pcm, r: nil")]:
        anchor = f"if state.pointee.kernel?.{call} != true {{ state.pointee.kernel?.reset() }}"
        tap = once(tap, anchor, f"""guard layout.channels == 2 else {{
                EQPlayerMeter.shared.sourceError.store(true, ordering: .releasing)
                return
            }}
            let block = EQPlayerMeter.Block(l: {pair}, frames: frames)
            let hit = EQPlayerMeter.shared.before(block)
            if state.pointee.kernel?.{call} != true {{
                state.pointee.kernel?.reset()
                EQPlayerMeter.shared.sourceError.store(true, ordering: .releasing)
            }} else {{
                EQPlayerMeter.shared.after(hit, block)
            }}""")
    probe = (HERE / "ios_eq_player_probe.swift").read_text(encoding="utf-8")
    with (folder / "Playback.swift").open("a", encoding="utf-8") as f:
        f.write("\n#if DEBUG && targetEnvironment(simulator)\n" + kernel + "\n" + tap + "\n#endif\n" + probe)
    room = folder / "ListeningRoom.swift"
    anchor = "    var body: some View {\n        presentedContent\n    }"
    room.write_text(once(room.read_text(encoding="utf-8"), anchor, """    var body: some View {
        #if DEBUG && targetEnvironment(simulator)
        presentedContent.task {
            if #available(iOS 18.0, *) { await playback.qaProbeEQ() }
        }
        #else
        presentedContent
        #endif
    }"""), encoding="utf-8")


def fixture(path):
    # An odd period shifts the pulse relative to common callback boundaries.
    # One isolated low-level pulse per channel per period, 10s, no user files.
    frames = 480_000
    pcm = bytearray(4 * frames)
    for i in range(1_536, frames, 12_013):
        struct.pack_into("<h", pcm, i*4, 4096)
        if i + 6_144 < frames:
            struct.pack_into("<h", pcm, (i+6_144)*4 + 2, -2048)
    with wave.open(str(path), "wb") as stream:
        stream.setparams((2, 2, 48_000, 0, "NONE", "not compressed"))
        stream.writeframes(pcm)
    return hashlib.sha256(path.read_bytes()).digest()


def verify_inputs(tmp, copy, digest):
    for file in (tmp / CLIP, copy):
        require(not file.is_symlink() and file.is_file() and file.stat().st_size == 1_920_044 and
                hashlib.sha256(file.read_bytes()).digest() == digest, "synthetic stereo fixture mismatch")


def receipt(file, ticket):
    require(not file.is_symlink(), "invalid receipt path")
    if not file.exists():
        return ""
    require(file.is_file(), "invalid receipt kind")
    with file.open("rb") as f:
        raw = f.read(257)
    require(len(raw) <= 256, "oversize EQ receipt")
    nonce, sep, value = raw.decode("ascii").partition(":")
    require(nonce == ticket and sep, "not this EQ launch")
    if value in ("started", "parked") or (value.startswith("fail:") and value[5:] in REASONS):
        return value
    require(re.fullmatch(r"pass:-?[0-9]{1,10}(?:,-?[0-9]{1,10}){9}", value), "bad EQ receipt")
    numbers = list(map(int, value[5:].split(",")))
    # Cross-check the fixed near-ear reference independently of the app's success flag.
    for group, amplitude, peak, following in [(numbers[:5], 125_000_000, 48_953_548, 9_038_055),
                                              (numbers[5:], -62_500_000, -24_476_774, 4_519_028)]:
        source, output, tail, error, leak = group
        require(abs(source - amplitude) < 10_000 and abs(output - peak) <= 210_000 and
                abs(tail - following) <= 210_000 and 0 <= error <= 200_000 and 0 <= leak <= 1_000,
                "EQ response out of range")
    return value


def observe(tmp, copy, digest, ticket, out, limit):
    state, go = tmp / "qa-eq-state", tmp / "qa-eq-play"
    sent = False
    while time.monotonic() < limit:
        value = receipt(state, ticket)
        if value.startswith("fail:"):
            mark(out, value)
            raise RuntimeError("simulator rejected EQ proof: " + value)
        if value == "parked" and not sent:
            mark(out, "verify-parked-input")
            verify_inputs(tmp, copy, digest)
            with go.open("xb") as command:
                command.write(ticket.encode("ascii"))
            sent = True
            mark(out, "observe-explicit-play")
        if value.startswith("pass:"):
            require(sent, "unexpected playback receipt before explicit authorization")
            return value[5:]
        time.sleep(0.15)
    mark(out, "fail-timeout-after-play" if sent else "fail-timeout-before-play")
    raise RuntimeError("no timely EQ result")


def build(work, out):
    project, derived = work / "ios", work / "derived"
    mark(out, "instrument-eq-probe")
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven")
    mark(out, "build-eq-probe")
    command = ["xcodebuild", "-quiet", "-hideShellScriptEnvironment", "-project", "EarHaven.xcodeproj",
               "-scheme", "EarHaven", "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
               "-derivedDataPath", str(derived), "-jobs", "2", "ARCHS=x86_64", "CODE_SIGNING_ALLOWED=NO", "build"]
    process = subprocess.Popen(command, cwd=project, start_new_session=True)
    try:
        require(process.wait(timeout=540) == 0, "EQ instrumented build failed")
    except (subprocess.TimeoutExpired, KeyboardInterrupt, RuntimeError):
        mark(out, "fail-build-eq-probe")
        stop_build_group(process)
        raise
    app = derived / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    require(app.is_dir(), "instrumented app missing")
    return app


def run(work, out):
    app = build(work, out)
    device = boot_phone(out, exact_runtime=BASELINE_RUNTIME)
    installed = False
    try:
        mark(out, "clean-simulator")
        require_clean_baseline_app(device, out)
        mark(out, "install-eq-probe")
        sim("install", device, app, timeout=45)
        installed = True
        data = Path(sim("get_app_container", device, BUNDLE, "data", timeout=25))
        tmp = data / "tmp"
        copy = data / "Library/Application Support/Audio" / CLIP
        require(data.is_absolute() and tmp.is_dir() and not tmp.is_symlink(), "missing disposable app slot")
        for f in (copy, tmp / CLIP, tmp / "qa-eq-state", tmp / "qa-eq-play"):
            require(not f.exists() and not f.is_symlink(), "old EQ state in app slot")
        digest = fixture(tmp / CLIP)
        ticket = secrets.token_hex(16)
        mark(out, "launch-eq-probe")
        try:
            sim("launch", device, BUNDLE, "--qa-ios-eq-ticket=" + ticket, timeout=75)
        except subprocess.TimeoutExpired:
            if not receipt(tmp / "qa-eq-state", ticket):
                mark(out, "fail-launch-unconfirmed")
                raise
        mark(out, "waiting-for-park")
        values = observe(tmp, copy, digest, ticket, out, time.monotonic() + 125)
        sim("terminate", device, BUNDLE, timeout=30)
        verify_inputs(tmp, copy, digest)
        mark(out, "pass: iOS 18.5 simulator; same paused AVPlayerItem, original nil mix, explicit Play, "
                  "clock >= 1s, pre-effects tap before/after near-ear EQ, pause and owned detach. "
                  "Synthetic 48 kHz PCM; each 128-frame L/R window reports "
                  "source,output,tail,maxError,oppositeLeak in 1e-9 units: " + values +
                  ". Not an output capture, hardware, route-transition, listening or production EQ proof.")
    finally:
        if installed:
            try:
                sim("uninstall", device, BUNDLE, timeout=25)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                print("Disposable EQ app cleanup could not be confirmed.", flush=True)
        if not shutdown(device):
            print("Simulator shutdown could not be confirmed.", flush=True)


if __name__ == "__main__":
    require(len(sys.argv) == 2 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and os.environ.get("GITHUB_REPOSITORY") == "wenqa1/earhaven"
            and os.environ.get("GITHUB_REF") == "refs/heads/6.3achonggou"
            and os.environ.get("DEVELOPER_DIR") == "/Applications/Xcode_16.4.app/Contents/Developer",
            "requires the opt-in hosted iOS 18.5 lane")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a new evidence directory immediately under RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-eq-player-", dir=temp, ignore_cleanup_errors=True) as work:
        run(Path(work), out)
