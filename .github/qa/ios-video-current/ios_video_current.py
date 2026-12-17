"""Two fresh app installs, one Intel iOS 26.5 simulator, no signing or network media.

The 18.5 test and its original sky oracle are separate and unchanged. This
lane accepts only a freshly calibrated editorial player plus all six original
AVPlayer transitions, independently inspected on Linux in the same attempt.
"""
from contextlib import contextmanager
import hashlib
import json
import math
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
CI = ROOT / "rebuild/ci"
sys.path.insert(0, str(CI))
import ios_editorial_visual_smoke as visual
import ios_local_video_smoke as video
import ios_video_intel as intel
from ios_locale_smoke import BUNDLE, mark, require, sim

DIMS = (1320, 2868)
WAV = "QA-Audio.wav"
ART = CI.parent / "ios/EarHaven/Assets.xcassets/EditorialDusk.imageset/editorial_dusk.jpg"
ART_SHA = "ab24d71a6e7f06b771d915febacc48236322db74d81d43aaf13843aad96e2143"
MOVIE = video.SHOTS[:-1]
CANDIDATE = "eh-ios-video-current-candidate"
KIND = "native-intel-ios26.5-current"
LIMITS = intel.CAPTURES | {"calibration.png": 16 << 20, "native.json": 16 << 10}
STAGE = ("native-only: iOS 26.5, two fresh imports, five movie scenes and WAV return; "
         "pending independent pixels. Not taps, audio output, devices or release.")
TOOLCHAIN = {"device": "iPhone 17 Pro Max", "runtime": "26.5", "simulator_sdk": "26.5",
             "xcode": ["Xcode 26.6", "Build version 17F113"], "locale": "zh-Hans",
             "appearance": "light", "dynamic_type": "large"}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def write_new(path, data):
    with path.open("xb") as stream:
        stream.write(data)


def instrument(root):
    """Augment a disposable Debug copy. Use a single root task, never racing imports."""
    require(root.resolve() != (CI.parent / "ios/EarHaven").resolve(), "use a disposable copy")
    video.instrument(root)
    visual.instrument(root, calibration=True)
    room = root / "ListeningRoom.swift"
    text = room.read_text(encoding="utf-8")
    edits = (
        ("""        #if DEBUG && targetEnvironment(simulator)
        .task { await LocalVideoProbe.run(playback) { page = .playing } }
        #endif
""", ""),
        ("await EditorialVisualProbe.run(playback, host: host)",
         "await EditorialVisualProbe.runCurrentLane(playback, host: host)"),
        ("static func run(_ playback: Playback, open: () -> Void) async {",
         "static func run(_ playback: Playback, host: EditorialVisualProbe.Host) async {"),
        ("            open()\n            try await wait {", "            host.openPausedPlayer()\n            try await wait {"),
        ('            try await capture("audio")\n            try require(pausedAudio())',
         '''            try stage("audio")
            try await EditorialVisualProbe.returnedWAV(playback, host: host, stillPaused: pausedAudio)
            try require(pausedAudio() && playback.hasPausedLyricPosition(6))'''),
    )
    for old, new in edits:
        require(text.count(old) == 1, "video/editorial integration anchor drift")
        text = text.replace(old, new)
    room.write_text(text + "\n" + (HERE / "ios_video_current_probe.swift").read_text(encoding="utf-8"),
                    encoding="utf-8")


def build(work, out, *, instrument_app=instrument, arch="x86_64"):
    require(arch in ("x86_64", "arm64"), "unknown Simulator architecture")
    vision = visual.build_vision(work, out)
    reader = work / "imageio"
    visual.run_build_command(["xcrun", "--sdk", "macosx", "swiftc", CI / "ios_video_intel_rgb.swift",
                              "-o", reader], work, work / "reader.log", out, "build-imageio", "host swiftc", 90)
    subprocess.run([reader, "--self-test"], check=True, timeout=8)
    project = work / "ios"
    shutil.copytree(CI.parent / "ios", project)
    instrument_app(project / "EarHaven")
    derived = work / "derived"
    print(f"Building disposable {arch} app before booting the exact simulator.", flush=True)
    visual.run_build_command(
        ["xcodebuild", "-hideShellScriptEnvironment", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
         "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator", "-jobs", "2",
         "-derivedDataPath", str(derived), f"ARCHS={arch}", "CODE_SIGNING_ALLOWED=NO", "build"],
        project, work / "build.log", out, "build-current-video", "xcodebuild", 540)
    app = derived / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    require(app.is_dir(), "missing disposable simulator app")
    return app, reader, vision


def decode(path, *filters):
    return video.decode(path, "-frames:v", "1", "-vf", ",".join((*filters, "scale=160:-2")),
                        "-pix_fmt", "rgb24", "-f", "rawvideo")


def projected_art():
    # The bundled 1536x1024 landscape JPEG is aspect-filled, centre cropped.
    require(sha(intel.checked_file(ART, 8 << 20)) == ART_SHA, "recalibrate changed editorial artwork")
    width = round(1024 * 160 / 348)
    return decode(ART, f"crop={width}:1024:{(1536-width)//2}:0:exact=1")


def check_art(raw, reference=None):
    """Only this new lane checks EditorialDusk edges, not a blue sky."""
    legacy = intel.audio_thresholds(raw)
    require(len(raw) == 160 * 348 * 3 and (reference is None or len(raw) == len(reference)),
            "unexpected WAV downsample size")
    require(all(legacy["thresholds"][name]["met"] for name in
                ("cyan_consecutive_rows", "orange_consecutive_rows", "lower_bright_pixels")),
            "movie bands or missing audio controls")
    def pixel(src, x, y):
        i = (y * 160 + x) * 3
        return src[i:i + 3]

    def luma(src, x, y):
        r, g, b = pixel(src, x, y)
        return (5 * r + 11 * g + 4 * b) / 20

    rows = [sum(r >= 135 and g >= 105 and b >= 65 and r - g >= 8 and g - b >= 10
                for r, g, b in (pixel(raw, x, y) for x in range(45, 115)))
            for y in range(int(.74 * 348), int(.89 * 348))]
    require(sum(rows) >= 140 and sum(n >= 12 for n in rows) >= 6, "missing warm transport control")
    scores = []
    for start, stop in ((3, 52), (56, 104), (108, 157)):
        for dx, dy, minimum in ((2, 0, 1.2), (0, 2, 3.0)):
            def axis(src):
                edges = [luma(src, x + dx, y + dy) - luma(src, x - dx, y - dy)
                         for y in range(int(.16 * 348) + 2, int(.46 * 348) - 2, 4)
                         for x in range(start + 2, stop - 2, 4)]
                mean = sum(edges) / len(edges)
                centered = [v - mean for v in edges]
                norm = math.sqrt(sum(v * v for v in centered))
                require(norm >= minimum * math.sqrt(len(edges)), "blank or low-detail editorial band")
                return [v / norm for v in centered]
            actual = axis(raw)
            if reference is not None:
                score = sum(x * y for x, y in zip(actual, axis(reference)))
                require(score >= .80, "wrong editorial artwork or framing")
                scores.append(round(score, 4))
    return {"legacy_test_only": legacy, "art": scores, "warm_pixels": sum(rows)}


def glyphs_and_seek(png, rects, second):
    """Linux re-reads actual glyph cores and the scrubber, never text metadata."""
    masks = {name: bytearray() for name in visual.CAL_TEXT}
    x, top, right, bottom = rects["player.seek"]
    width, height = right - x, bottom - top
    thumb = []
    def observe(w, h, y, row, depth):
        require((w, h) == DIMS, "wrong native frame dimensions")
        def core(pos, minimum):
            i = pos * depth
            require(depth == 3 or row[i + 3] == 255, "nonopaque pixels")
            return min(row[i:i + 3]) >= minimum
        for name, values in masks.items():
            l, t, r, b = rects[name]
            if t <= y < b:
                values.extend(core(xx, 120 if name == visual.FORMAT_ROLE else 161) for xx in range(l, r))
        # Upper portion of the actual thumb, well above the filled slider rail.
        if .30 <= (y - top) / height <= .39:
            thumb.extend(xx for xx in range(x, right) if core(xx, 130))

    visual.thumbnail(png, observe)
    require(len(thumb) >= width * height * .001 and max(thumb) - min(thumb) <= width * .13,
            "missing or ambiguous seek thumb")
    position = (sum(thumb) / len(thumb) - x) / width
    require(abs(position - second / 12) <= .045, "wrong WAV position or reused calibration")
    require(all(len(bits) / 16 <= sum(bits) <= len(bits) / 2 for bits in masks.values()), "empty or filled glyph")
    return {name: sha(values) for name, values in masks.items()}


@contextmanager
def clean_install(device, app, out, previous):
    visual.require_clean_home_app(device, out)
    visual.install_home_app(device, app, out, legacy=True)
    try:
        data = visual.read_editorial_container(device, out)
        require(data != previous and not any(path.name.startswith("qa-") for path in (data / "tmp").iterdir()),
                "stale or reused app container")
        yield data
    finally:
        # Only an app installed here after a verified clean listing.
        sim("uninstall", device, BUNDLE, timeout=45)


def wait_for(tmp, ticket, target, seconds):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        stage = visual.current_stage(tmp / "qa-editorial-stage", ticket)
        if stage == target:
            return
        require(not stage.startswith("fail-"), "native WAV probe rejected " + target)
        time.sleep(.2)
    raise TimeoutError("timeout waiting for native WAV " + target)


def launch(device, data, ticket, *, movie, calibration_flag):
    tmp = data / "tmp"
    mode = ("--qa-local-video",) if movie else ()
    try:
        sim("launch", device, BUNDLE, "--qa-editorial-visual", ticket, calibration_flag, *mode,
            "-AppleLanguages", '("zh-Hans")', "-AppleLocale", "zh_CN",
            "-appearance.language", "simplifiedChinese", timeout=75)
    except subprocess.TimeoutExpired:
        require(visual.current_stage(tmp / "qa-editorial-stage", ticket) == "started",
                "launch timed out without a fresh native ticket")
    wait_for(tmp, ticket, "started", 25)
    visual.signal(tmp / "qa-editorial-ready", ticket)


def fresh_wav(device, data, ticket, movie, work, out, vision, read_rgb, reference, hashes, *,
              return_wav_timeout=38):
    name, second = ("audio", 6) if movie else ("calibration", 4)
    tmp, label = data / "tmp", visual.CAL_FRAME
    marker = tmp / "qa-editorial-stage"
    def current():
        require(visual.current_stage(marker, ticket) == label, "WAV moved before acknowledgement")
        if movie:
            require(intel.checked_file(tmp / "qa-stage", 64) == b"audio", "movie driver left the WAV")

    mark(out, "waiting-for-" + name)
    wait_for(tmp, ticket, label, return_wav_timeout if movie else 145)
    check_copies(data, hashes)
    dimensions, rects = visual.geometry(tmp, label, ticket)
    require(dimensions == DIMS, "requires a 1320x2868 portrait screenshot")
    receipt = tmp / ("qa-editorial-" + label + ".json")
    geometry = intel.checked_file(receipt, 4096)
    png = work / (name + ".png")
    require(not png.exists() and not png.is_symlink(), "stale WAV screenshot")
    current()
    mark(out, "native-screenshot-" + name)
    sim("io", device, "screenshot", png, timeout=28)
    current()
    pixels = visual.calibration_frame(png, dimensions)
    try:
        rgb = read_rgb(png, timeout=8)
        art = check_art(rgb, reference)
        mark(out, "vision-and-real-pixels-" + name)
        ocr = {}
        visual.text_areas(vision, png, dimensions, rects, work, calibration_ocr=ocr)
        ratios = visual.calibration_pixels(png, dimensions, rects, ocr)
        glyphs_and_seek(png, rects, second)
    except (RuntimeError, ValueError, subprocess.SubprocessError):
        # Keep only this exact synthetic frame, not a successful native result.
        current()
        check_copies(data, hashes)
        require(intel.checked_file(png, 16 << 20) == pixels, "changed rejected screenshot")
        diagnostic = out.parent / "eh-ios-video-current-unconfirmed"
        diagnostic.mkdir(exist_ok=False)
        write_new(diagnostic / png.name, pixels)
        write_new(diagnostic / "diagnostic.json", json.dumps({
            "status": "unconfirmed-no-ack", "run": intel.identify_run(), "png": sha(pixels),
            "role": name, "geometry_px": rects, "cue_seconds": second
        }, sort_keys=True).encode("ascii"))
        raise
    require(intel.checked_file(receipt, 4096) == geometry and intel.checked_file(png, 16 << 20) == pixels,
            "native geometry or PNG changed during verification")
    check_copies(data, hashes)
    current()
    write_new(out / png.name, pixels)
    visual.signal(tmp / ("qa-editorial-ack-" + label), ticket)
    wait_for(tmp, ticket, "pass", 12)
    return rgb, {"geometry": json.loads(geometry, object_pairs_hook=intel.unique_pairs), "vision": ocr,
                 "contrast": ratios, "imageio": art, "post_ack_seconds": second, "png": sha(pixels)}


def check_copies(data, hashes):
    library = data / "Library/Application Support/Audio"
    for name, digest in hashes.items():
        require(sha(intel.checked_file(data / "tmp" / name, intel.INPUTS[name])) == digest, "source media changed")
        copied = library / name
        if name == "QA-Mute.mp4":
            require(not copied.exists() and not copied.is_symlink(), "silent negative was copied")
        else:
            require(sha(intel.checked_file(copied, intel.INPUTS[name])) == digest, "private media changed")


def two_launches(device, built, inputs, hashes, work, out, *,
                 calibration_flag="--qa-audio-calibration-26", inspect_install=None,
                 audio_stage_timeout=75, return_wav_timeout=38):
    app, reader, vision = built
    def read_rgb(png, *, timeout):
        return subprocess.check_output([reader, png], timeout=timeout)

    previous = reference = None
    tickets = [secrets.token_hex(16) for _ in range(2)]
    require(tickets[0] != tickets[1], "repeated launch nonce")
    result = {}
    for movie, ticket in enumerate(tickets):
        name = "audio" if movie else "calibration"
        print("Fresh app install: " + ("local video" if movie else "WAV calibration"), flush=True)
        with clean_install(device, app, out, previous) as data:
            previous = data
            selected = hashes if movie else {WAV: hashes[WAV]}
            for file, digest in selected.items():
                raw = intel.checked_file(inputs / file, intel.INPUTS[file])
                require(sha(raw) == digest, "changed source before staging media")
                write_new(data / "tmp" / file, raw)
            mark(out, "launch-" + name)
            try:
                launch(device, data, ticket, movie=bool(movie), calibration_flag=calibration_flag)
            except (OSError, RuntimeError, subprocess.SubprocessError):
                if calibration_flag == "--qa-audio-calibration-18":
                    try:
                        failure = visual.current_stage(data / "tmp/qa-editorial-stage", ticket)
                        if failure in {"fail-native-appearance", "fail-native-content-size"}:
                            mark(out, failure)
                    except (OSError, RuntimeError, ValueError):
                        pass
                raise
            if not movie:
                reference, result[name] = fresh_wav(device, data, ticket, False, work, out,
                                                    vision, read_rgb, None, selected)
            else:
                def capture(d, container, folder, stage, label, expected):
                    if label == "audio":
                        _, result["audio"] = fresh_wav(d, container, ticket, True, stage, folder,
                                                       vision, read_rgb, reference, selected,
                                                       return_wav_timeout=return_wav_timeout)
                    else:
                        require((label, expected) in MOVIE, "unknown movie frame")
                        intel.capture_with_deadline(d, container, folder, stage, label, expected,
                                                    read_rgb=read_rgb, on_rejected_audio=None)
                video.observe(device, data, out, work, capture_stage=capture,
                              audio_stage_timeout=audio_stage_timeout)
                require(intel.checked_file(data / "tmp/qa-stage", 64) == b"pass", "missing movie post-ack")
            check_copies(data, selected)
            if inspect_install is not None:
                inspect_install(device, data, ticket, bool(movie))
    require(result["calibration"]["png"] != result["audio"]["png"], "duplicated calibration frame")
    return result


def capture(temp):
    out = temp / CANDIDATE
    out.mkdir(exist_ok=False)
    mark(out, "check-current-intel-toolchain")
    meta = visual.calibration_runner()
    require(all(meta[k] == v for k, v in TOOLCHAIN.items()), "wrong Xcode build or runtime")
    inputs = temp / "eh-ios-video-intel-inputs"
    fixture = os.environ["EXPECTED_FIXTURE_MANIFEST"]
    hashes = intel.verify(inputs, "verified-synthetic-fixtures", intel.INPUTS, fixture)
    with tempfile.TemporaryDirectory(prefix="eh-current-", dir=temp) as name:
        work = Path(name)
        built = build(work, out)
        device = visual.boot_phone(out, exact_runtime=visual.CAL_RUNTIME, exact_model=visual.CAL_MODEL)
        try:
            sim("ui", device, "appearance", "light", timeout=25)
            sim("ui", device, "content_size", "large", timeout=25)
            sim("status_bar", device, "override", "--time", "9:41", "--dataNetwork", "wifi", timeout=25)
            shots = two_launches(device, built, inputs, hashes, work, out)
        finally:
            try:
                sim("status_bar", device, "clear", timeout=20)
            finally:
                require(visual.shutdown(device), "could not confirm simulator shutdown")
    proof = {"run": intel.identify_run(), "toolchain": TOOLCHAIN, "media": hashes, "waves": shots}
    write_new(out / "native.json", json.dumps(proof, sort_keys=True, allow_nan=False).encode("ascii"))
    mark(out, STAGE)
    intel.publish_digest(intel.seal(out, KIND, LIMITS, fixture))


def verify_waves(folder, waves, work):
    require(set(waves) == {"calibration", "audio"}, "missing standalone or transition evidence")
    reference = projected_art()
    tickets, masks, results = set(), [], {}
    for name, cue in (("calibration", 4), ("audio", 6)):
        item = waves[name]
        ticket = item["geometry"]["ticket"]
        require(re.fullmatch(r"[0-9a-f]{32}", ticket) and ticket not in tickets and
                item["post_ack_seconds"] == cue, "missing distinct launch or cue")
        tickets.add(ticket)
        root = work / name
        root.mkdir()
        write_new(root / "qa-editorial-qa-audio.json", json.dumps(item["geometry"]).encode("ascii"))
        dims, rects = visual.geometry(root, visual.CAL_FRAME, ticket)
        png = folder / (name + ".png")
        require(dims == DIMS and sha(intel.checked_file(png, LIMITS[png.name])) == item["png"] and
                waves["calibration"]["png"] != waves["audio"]["png"], "wrong WAV frame identity")
        ocr, crops = item["vision"], visual.calibration_crops(rects, dims)
        require(set(ocr) == set(visual.CAL_TEXT), "unexpected label set")
        for role, expected in visual.CAL_TEXT.items():
            line = ocr[role]
            l, t, r, b = line["vision_box"]
            x, y, right, bottom = crops[role]
            require(line["text"] == expected and type(line["confidence"]) in (float, int) and
                    .40 <= line["confidence"] <= 1 and tuple(line["vision_crop"]) == crops[role] and
                    all(type(value) is int for value in (l, t, r, b)) and
                    x <= l < r <= right and y <= t < b <= bottom, "invalid text evidence")
        require(visual.calibration_pixels(png, dims, rects, ocr) == item["contrast"], "contrast mismatch")
        masks.append(glyphs_and_seek(png, rects, cue))
        results[name] = check_art(decode(png), reference)
    require(masks[0] == masks[1], "different visible title or format from the fresh native calibration")
    return results


def verify(temp):
    source = temp / CANDIDATE
    fixture = os.environ["EXPECTED_FIXTURE_MANIFEST"]
    media = intel.verify(temp / "eh-ios-video-intel-inputs", "verified-synthetic-fixtures", intel.INPUTS, fixture)
    hashes = intel.verify(source, KIND, LIMITS, os.environ["EXPECTED_CAPTURE_MANIFEST"], fixture)
    proof = json.loads(intel.checked_file(source / "native.json", LIMITS["native.json"]),
                       object_pairs_hook=intel.unique_pairs)
    require(proof["run"] == intel.identify_run() and proof["toolchain"] == TOOLCHAIN and
            proof["media"] == media and intel.checked_file(source / "stage.txt", 1024) == (STAGE + "\n").encode(),
            "wrong native workflow, toolchain, media or stage")
    for label, expected in MOVIE:
        require(video.screen_matches(source / (label + ".png"), expected, label),
                "FFmpeg rejected original " + label)
    with tempfile.TemporaryDirectory(dir=temp) as name:
        results = verify_waves(source, proof["waves"], Path(name))
    final = temp / "eh-ios-video-current-verified"
    final.mkdir(exist_ok=False)
    for file, digest in hashes.items():
        raw = intel.checked_file(source / file, LIMITS[file])
        require(sha(raw) == digest, "candidate changed during independent checks")
        write_new(final / file, raw)
    write_new(final / "linux.json", json.dumps(results, sort_keys=True).encode("ascii"))
    write_new(final / "verified.txt", b"iOS 26.5 simulator + Linux pixels. Not hardware or release proof.\n")
    intel.publish_digest(intel.seal(final, "independent-ffmpeg-ios26.5-current",
                                    LIMITS | {"linux.json": 8192, "verified.txt": 256}, fixture))
    print("Verified simulator frames and native transitions; not physical-device/audio or release proof.", flush=True)


if __name__ == "__main__":
    mode, = sys.argv[1:]
    platform, run = {"capture": ("darwin", capture), "verify": ("linux", verify)}[mode]
    require(sys.platform == platform and os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and
            os.environ.get("GITHUB_REPOSITORY") == "wenqa1/earhaven" and
            os.environ.get("GITHUB_REF") == "refs/heads/6.3achonggou" and
            subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT,
                                    text=True, timeout=10).strip() == intel.identify_run()["sha"],
            "requires the exact branch checkout on its hosted runner")
    require(tuple(label for label, _ in video.SHOTS) ==
            ("cyan", "orange", "expanded", "listen", "restored", "audio"), "unexpected capture sequence")
    run(Path(os.environ["RUNNER_TEMP"]).resolve(strict=True))
