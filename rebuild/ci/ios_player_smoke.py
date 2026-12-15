#!/usr/bin/env python3
"""One focused Debug iPhone Simulator check: paused, programmatically sought to 9 s.
Run on a disposable GitHub-hosted Mac: python3 -B rebuild/ci/ios_player_smoke.py "$RUNNER_TEMP/ios-player".
No consumer media, actual taps, audible playback, hardware or contrast certification.
"""
import json
import math
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import uuid
import zlib

HERE = Path(__file__).resolve().parent
BUNDLE = "com.earhaven.rebuild"


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def dawn():
    """Procedural test tag: near-white sky and foreground, coral sun near the crop centre."""
    n = 960
    rows = bytearray()
    for j in range(n):
        rows.append(0)
        y = j / n
        for i in range(n):
            x = i / n
            rgb = (230 + 25 * y, 241, 251 - 35 * y)
            if math.hypot(x - 0.5, y - 0.337) < 0.058:
                rgb = (255, 118 + 35 * math.cos(32 * y), 70)
            for k, color in enumerate(((186, 208, 225), (133, 164, 178), (60, 98, 112))):
                h = (0.463 + k * 0.059 - 0.27 * abs(x - 0.5) +
                     0.023 * math.sin(22 * x + k) + 0.007 * math.sin(79 * x + k))
                if y > h:
                    fog = min(1.0, (y - h) * 7.5)
                    rgb = tuple(c * (1 - fog) + 248 * fog for c in color)
            rows.extend(map(int, rgb))

    def chunk(tag, body):
        return struct.pack(">I", len(body)) + tag + body + struct.pack(">I", zlib.crc32(tag + body))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def fixture(work):
    # Same native encoding and M4A tag writer as the hosted media-privacy probe.
    sys.path.insert(0, str(HERE.parent / "qa"))
    from make_fixtures import tone
    import cover_track
    source, encoded, movie = work / "tone.wav", work / "tone.m4a", work / "QA-Dawn.m4a"
    tone(source, 330, 32)
    subprocess.run(["/usr/bin/afconvert", "-f", "m4af", "-d", "aac", "-b", "64000", source, encoded],
                   check=True, timeout=45)
    original = cover_track.cover
    try:
        cover_track.cover = dawn
        movie.write_bytes(cover_track.embed(encoded.read_bytes(), title="初雪来信", artist="静听 · 山色"))
    finally:
        cover_track.cover = original
    subprocess.run(["/usr/bin/afconvert", "-f", "WAVE", "-d", "LEI16", movie, work / "decoded.wav"],
                   check=True, timeout=45)
    require((work / "decoded.wav").stat().st_size > 1_000_000, "invalid generated audio")
    return movie


def instrument(room):
    text = room.read_text(encoding="utf-8")
    anchor = "            info = loaded\n"
    require(text.count(anchor) == 1 and text.index(anchor) > text.index("private struct ImmersivePlayer: View"),
            "player hook changed")
    hook = (HERE / "ios_player_guard.swift.inc").read_text(encoding="utf-8")
    room.write_text(text.replace(anchor, anchor + hook), encoding="utf-8")


def pixel_gate(bmp):
    # Apple sips produces an uncompressed BGR(A) bitmap; inspect a downsampled copy
    # while retaining the original, unedited simctl PNG as the only image evidence.
    require(bmp[:2] == b"BM" and 54 <= len(bmp) <= 4_000_000, "invalid sample")
    offset, = struct.unpack_from("<I", bmp, 10)
    width, height, planes, bits, mode = struct.unpack_from("<iiHHI", bmp, 18)
    step = bits // 8
    stride = ((width * step + 3) // 4) * 4
    require(150 < width < abs(height) <= 900 and planes == 1 and bits in (24, 32) and mode in (0, 3)
            and offset + stride * abs(height) <= len(bmp), "unsupported sample")
    def fraction(box, test):
        x0, y0, x1, y1 = box
        hit = count = 0
        for v in range(round(abs(height)*y0), round(abs(height)*y1), 2):
            row = v if height < 0 else height - v - 1
            for u in range(round(width*x0), round(width*x1), 2):
                b, g, r = struct.unpack_from("BBB", bmp, offset + row * stride + step * u)
                hit += test(r, g, b)
                count += 1
        return hit / count
    sun = fraction((.30, .24, .70, .43), lambda r,g,b: r > 175 and r-g > 60 and r-b > 90)
    sky = fraction((.08, .29, .92, .39), lambda r,g,b: min(r,g,b) > 183)
    dock = fraction((.05, .60, .95, .94), lambda r,g,b: max(r,g,b) < 115)
    play = fraction((.23, .66, .77, .94), lambda r,g,b: min(r,g,b)>105 and g-r>6 and g-b>4)
    title = fraction((.055, .54, .60, .66), lambda r,g,b: min(r,g,b)>195)
    return sun > .045 and sky > .20 and dock > .46 and play > .032 and title > .005


def sim(*args, timeout=60):
    return subprocess.check_output(["xcrun", "simctl", *map(str, args)], text=True, timeout=timeout).strip()


def capture(device, data, work, out):
    marker = data / "tmp" / "qa-player-stage"
    progress = out / "stage.txt"
    png, bmp = work / "probe.png", work / "sample.bmp"
    allow = ("mounted", "paused-9", "confirmed", "fail-artwork", "fail-duration", "fail-state", "fail-seek", "fail-ack")
    deadline = time.monotonic() + 125
    good = 0
    while time.monotonic() < deadline:
        stage = marker.read_text() if marker.is_file() else ""
        require(not stage or stage in allow, "invalid stage")
        if stage.startswith("fail-"):
            progress.write_text(stage + "\n")
            raise RuntimeError("player stage rejected")
        if stage == "confirmed" and good == 2:
            return png
        if stage == "paused-9" and good < 2:
            progress.write_text("await-visible-cover-and-controls\n")
            png.unlink(missing_ok=True)
            bmp.unlink(missing_ok=True)
            sim("io", device, "screenshot", png, timeout=12)
            subprocess.run(["/usr/bin/sips", "-Z", "640", "-s", "format", "bmp", png, "--out", bmp],
                           check=True, timeout=12, stdout=subprocess.DEVNULL)
            if not pixel_gate(bmp.read_bytes()):
                good = 0
                progress.write_text("reject-blank-or-unmountable-frame\n")
            else:
                good += 1
                if good == 2:
                    (data / "tmp" / "qa-player-captured").touch(exist_ok=False)
        time.sleep(0.45)
    raise RuntimeError("player proof timeout")


def run(work, out):
    stage = out / "stage.txt"
    stage.write_text("scratch-build\n")
    source = fixture(work)
    project, build = work / "ios", work / "derived"
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven/ListeningRoom.swift")
    subprocess.run(["xcodebuild", "-quiet", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
                    "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
                    "-derivedDataPath", str(build), "CODE_SIGNING_ALLOWED=NO", "build"],
                   cwd=project, check=True, timeout=420)
    app = build / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    stage.write_text("boot\n")
    groups = json.loads(sim("list", "devices", "available", "-j"))["devices"]
    versions = [k for k in groups if ".iOS-" in k]
    targets = [(d["deviceTypeIdentifier"], ver)
               for ver in sorted(versions, key=lambda k: tuple(map(int, k.split(".iOS-")[1].split("-"))), reverse=True)
               for d in groups[ver] if d["name"].startswith("iPhone") and "Pro Max" in d["name"]]
    require(targets, "missing iPhone simulator runtime")
    device = str(uuid.UUID(sim("create", "EarHaven-Player-" + uuid.uuid4().hex[:8], *targets[0]))).upper()
    try:
        sim("boot", device)
        sim("bootstatus", device, "-b", timeout=180)
        sim("install", device, app)
        data = Path(sim("get_app_container", device, BUNDLE, "data"))
        require(data.is_absolute() and data.is_dir(), "missing disposable container")
        library = data / "Library/Application Support/Audio"
        library.mkdir(parents=True, exist_ok=False)
        (data / "tmp").mkdir(exist_ok=True)
        (data / "tmp" / "qa-player-opt-in").touch(exist_ok=False)
        shutil.copyfile(source, library / source.name)
        stage.write_text("wait-mounted-and-paused\n")
        sim("ui", device, "appearance", "dark")
        sim("launch", device, BUNDLE, "--earhaven-screenshot-playing", "--qa-bright-player",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-appearance.palette", "pine")
        screenshot = capture(device, data, work, out)
        require((library / source.name).read_bytes() == source.read_bytes(), "fixture changed")
        shutil.copyfile(screenshot, out / "ios-bright-player-paused-9s.png")
        stage.write_text("pass: mounted native player, bright synthetic artwork, two visible captures, "
                         "confirmed paused programmatic seek 9s; not taps or audible output.\n")
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], timeout=45, check=False)
        sim("delete", device)


if __name__ == "__main__":
    require(len(sys.argv) == 2 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "requires disposable hosted macOS")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    target = Path(sys.argv[1]).resolve()
    require(target.parent == temp, "use a new directory directly under RUNNER_TEMP")
    target.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-player-", dir=temp) as scratch:
        run(Path(scratch), target)
