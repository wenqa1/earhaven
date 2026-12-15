#!/usr/bin/env python3
"""Independent iOS 18.5 editorial redesign gate: real app frames, not a mockup."""
from collections import deque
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
import wave

from ios_home_glass_smoke import install_home_app, require_clean_home_app, stop_build_group
from ios_locale_smoke import BASELINE_RUNTIME, BUNDLE, boot_phone, mark, require, shutdown, sim
from ios_player_layout_smoke import distinct, has_content, thumbnail

HERE = Path(__file__).resolve().parent
TITLE = "Night Rain over Cedar Woods and an Open Window"
FIXTURE = TITLE + ".wav"
SHOTS = {
    "01-home": ("home.featuredTitle", "home.primaryAction"),
    "02-immersive": ("player.immersiveTitle", "player.playPause", "player.seek", "player.exit"),
}
TEXT = {"home.featuredTitle", "home.primaryAction", "player.immersiveTitle"}
TITLES = {"home.featuredTitle", "player.immersiveTitle"}
SRGB = tuple(v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4
             for v in (i / 255 for i in range(256)))


def instrument(root):
    """Exact selectors on product views; only temporary Debug Swift gets altered."""
    source = root / "ListeningRoom.swift"
    body = source.read_text(encoding="utf-8")
    anchor = "    var body: some View {\n        presentedContent\n    }"
    require(body.count(anchor) == 1, "editorial visual root anchor drift")
    replacement = '''    var body: some View {
        #if DEBUG && targetEnvironment(simulator)
        presentedContent.task { await editorialVisualRun() }
        #else
        presentedContent
        #endif
    }

    #if DEBUG && targetEnvironment(simulator)
    private func editorialVisualRun() async {
        let host = EditorialVisualProbe.Host(currentRoute: {
            if page == .listen { return "home" }
            if playerVisible && layoutPreview.effective(applied: appliedLayout) == .immersive &&
                playback.movieSize == .zero { return "immersive" }
            return "other"
        }, openPausedPlayer: { page = .playing })
        await EditorialVisualProbe.run(playback, host: host)
    }
    #endif'''
    source.write_text(body.replace(anchor, replacement) + "\n" +
                      (HERE / "ios_editorial_visual_probe.swift").read_text(encoding="utf-8"), encoding="utf-8")

    # IDs remain useful to production accessibility automation; this observer is
    # injected next to the actual role, not attached to a screenshot-only overlay.
    for role in (role for roles in SHOTS.values() for role in roles):
        count = 0
        find = re.compile(r'^([ ]*)\.accessibilityIdentifier\("' + re.escape(role) + r'"\)[ ]*$', re.M)
        for path in sorted(root.rglob("*.swift")):
            text = path.read_text(encoding="utf-8")
            def attach(match):
                indent = match[1]
                action = ", exit: close" if role == "player.exit" else ""
                return (match[0] + "\n" + indent + "#if DEBUG && targetEnvironment(simulator)\n" +
                        indent + f'.background {{ EditorialVisualBounds(role: "{role}"{action}) }}\n' +
                        indent + "#endif")
            changed, added = find.subn(attach, text)
            if added:
                count += added
                path.write_text(changed, encoding="utf-8")
        require(1 <= count <= (4 if role.startswith("home.") else 1),
                "missing or ambiguous editorial selector: " + role)

    with (root / "Playback.swift").open("a", encoding="utf-8") as dest:
        dest.write("""
#if DEBUG && targetEnvironment(simulator)
extension Playback {
    var editorialVisualItem: AVPlayerItem? { player.currentItem }
    var editorialVisualQueue: [URL] { queue.snapshot }

    var editorialVisualQuiet: Bool {
        !requestedPlayback && !playing && !remoteEnabled && remoteRate == 0 &&
            player.rate == 0 && player.timeControlStatus == .paused
    }

    func editorialVisualPark(_ track: URL) -> Bool {
        guard foreground, editorialVisualQuiet, current == nil, player.currentItem == nil,
              queue.snapshot.isEmpty, tracks == [track],
              track.lastPathComponent == EditorialVisualProbe.fileName else { return false }
        let ordered = PlaybackQueue(source: [track], library: tracks)
        guard ordered.snapshot == [track] else { return false }
        replaceQueue(with: ordered)
        select(track)
        return editorialVisualQuiet && current == track
    }
}
#endif
""")


def show_build_diagnostics(log):
    """Stream the whole local log; output only bounded, sanitized diagnostics and tail."""
    error = re.compile(r"(?:^|[\s:])(?:fatal\s+)?error:\s", re.I)
    note = re.compile(r"(?:^|[\s:])note:\s", re.I)
    terminal = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")
    sensitive = re.compile(
        r"\b(?:authorization|password|passwd|client[-_ ]?secret|(?:access|auth|refresh|session|github|runner)[-_ ]?token"
        r"|token|api[-_ ]?key|access[-_ ]?key|secret[-_ ]?key)\b\s*[:=]"
        r"|\bbearer\s+[\w._~-]+|://[^/@\s]+:[^/@\s]+@|-----BEGIN .*PRIVATE KEY-----"
        r"|\b(?:gh[pousr]_|github_pat_|sk-)[a-z0-9_-]{16,}", re.I)
    first, last, tail = [], deque(maxlen=3), deque(maxlen=14)
    current = None
    count = 0
    prefix = str(log.parent) + os.sep

    def clean(line):
        if sensitive.search(line):
            return "[sensitive build diagnostic redacted]"
        printable = "".join(ch if ch.isprintable() else " " for ch in line)
        return printable.replace(prefix, "<scratch>/").strip()[:480]

    with log.open("rb") as reader:
        number = 0
        while chunk := reader.readline(16384):
            number += 1
            # Drain any very long compiler invocation without retaining it.
            rest = chunk
            while rest and not rest.endswith(b"\n"):
                rest = reader.readline(16384)
            line = terminal.sub("", chunk.decode("utf-8", errors="replace"))
            display = clean(line)
            if display:
                tail.append((number, display))
            if error.search(line):
                count += 1
                current = (number, [display])
                if len(first) < 3:
                    first.append(current)
                last.append(current)
            elif current and number - current[0] <= 8 and len(current[1]) < 3 and note.search(line):
                current[1].append(display)
    print(f"xcodebuild: found {count} compiler error line(s); first/last groups follow.", flush=True)
    groups = dict(first + list(last))
    for number, lines in sorted(groups.items()):
        for line in lines:
            print(f"xcodebuild diagnostic L{number}: {line}", flush=True)
    print("xcodebuild: short sanitized tail follows.", flush=True)
    for number, line in tail:
        print(f"xcodebuild tail L{number}: {line}", flush=True)


def build(work, out):
    project, derived = work / "ios", work / "derived"
    mark(out, "instrument-editorial-debug")
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven")
    vision = work / "editorial-vision"
    mark(out, "build-offline-vision-check")
    subprocess.run(["xcrun", "swiftc", "-O", HERE / "ios_editorial_visual_ocr.swift", "-o", vision],
                   check=True, timeout=75)
    cmd = ["xcodebuild", "-hideShellScriptEnvironment", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
           "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator", "-jobs", "2",
           "-derivedDataPath", str(derived), "ARCHS=x86_64", "CODE_SIGNING_ALLOWED=NO", "build"]
    log = work / "xcodebuild.log"
    mark(out, "build-editorial-before-boot")
    try:
        with log.open("wb") as stream:
            proc = subprocess.Popen(cmd, cwd=project, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
            try:
                code = proc.wait(timeout=540)
            except (subprocess.TimeoutExpired, KeyboardInterrupt):
                mark(out, "fail-editorial-build-timeout-or-interrupted")
                stop_build_group(proc)
                raise
            if code:
                mark(out, "fail-editorial-build-exit")
                stop_build_group(proc)
                raise subprocess.CalledProcessError(code, cmd)
    except (OSError, subprocess.SubprocessError, KeyboardInterrupt):
        if log.is_file():
            show_build_diagnostics(log)
        raise
    app = derived / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    require(app.is_dir(), "editorial simulator app missing after Xcode completed")
    return app, vision


def bounded(path, limit):
    if path.is_symlink():
        raise RuntimeError("unexpected symlink in editorial evidence")
    if not path.is_file():
        return b""
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    require(len(data) <= limit, "oversized editorial receipt")
    return data


def current_stage(path, ticket):
    data = bounded(path, 128).decode("ascii")
    if not data:
        return ""
    seen, sep, stage = data.partition(":")
    require(sep and seen == ticket and re.fullmatch(r"[a-z0-9-]{3,55}", stage), "stale editorial app receipt")
    return stage


def signal(path, ticket):
    pending = path.with_suffix(".pending")
    require(not path.exists() and not path.is_symlink(), "duplicate editorial host signal")
    with pending.open("x", encoding="ascii") as stream:
        stream.write(ticket)
    pending.replace(path)


def geometry(temporary, label, ticket):
    receipt = json.loads(bounded(temporary / ("qa-editorial-" + label + ".json"), 4096))
    require(receipt["ticket"] == ticket and receipt["frame"] == label and
            set(receipt["roles"]) == set(SHOTS[label]), "wrong editorial frame/role receipt")
    rects, dimensions = {}, None
    for role, item in receipt["roles"].items():
        x, y, width, height, scale, screen_w, screen_h = (item[key] for key in
            ("x", "y", "width", "height", "scale", "viewWidth", "viewHeight"))
        require(all(type(v) in (float, int) and math.isfinite(v)
                    for v in (x, y, width, height, scale, screen_w, screen_h)), "nonfinite editorial geometry")
        require(2 <= scale <= 3 and 350 <= screen_w <= 480 and 650 <= screen_h <= 1050 and
                0 < width and 0 < height and -1 <= x and -1 <= y and
                x + width <= screen_w + 1 and y + height <= screen_h + 1, "clipped or nonportrait editorial element")
        if role not in TITLES:
            require(width >= 44 and height >= 44, "editorial touch geometry smaller than 44pt: " + role)
        dims = (round(screen_w * scale), round(screen_h * scale))
        require(dimensions is None or dimensions == dims, "editorial elements from different windows")
        dimensions = dims
        rects[role] = (max(0, math.floor(x * scale)), max(0, math.floor(y * scale)),
                       min(dims[0], math.ceil((x + width) * scale)),
                       min(dims[1], math.ceil((y + height) * scale)))
    if label == "02-immersive":
        controls = [rects[r] for r in SHOTS[label] if r not in TITLES]
        require(all(min(a[2], b[2]) <= max(a[0], b[0]) or min(a[3], b[3]) <= max(a[1], b[1])
                    for i, a in enumerate(controls) for b in controls[:i]), "overlapping immersive controls")
    return dimensions, rects


def words(value):
    return re.findall(r"[a-z0-9]+", value.casefold())


def text_areas(vision, png, rects, work):
    data = {role: [x, y, x2 - x, y2 - y] for role, (x, y, x2, y2) in rects.items() if role in TEXT}
    crop_spec = work / (png.stem + "-vision.json")
    crop_spec.write_text(json.dumps(data), encoding="ascii")
    result = subprocess.check_output([vision, png, crop_spec], timeout=35)
    require(len(result) <= 12288, "oversized OCR result")
    found = json.loads(result)
    require(set(found) == set(data), "missing OCR role")
    areas = []
    for role, lines in found.items():
        kept = [line for line in lines if line["confidence"] >= .40 and words(line["text"])]
        kept.sort(key=lambda line: (round(line["pixels"][1] / 10), line["pixels"][0]))
        recognized = [word for line in kept for word in words(line["text"])]
        if role in TITLES:
            require(recognized == words(TITLE), "complete rendered title not recognized: " + role)
        else:
            require(recognized, "home primary action copy not legible in pixels")
        for index, line in enumerate(kept):
            x, y, right, bottom = line["pixels"]
            lx, ly, rx, by = rects[role]
            require(lx <= x < right <= rx and ly <= y < bottom <= by, "OCR ink outside visible element")
            areas.append((f"{role}-{index + 1}", (x, y, right, bottom), 4.5))
    return areas


def icon_areas(rects):
    result = []
    for name, (x, y, right, bottom) in rects.items():
        if name in TEXT:
            continue
        width, height = right - x, bottom - y
        # The paused 4s/12s marker lies well inside the seek crop, not at an edge.
        left, top, r, b = ((.23, .39, .58, .61) if name == "player.seek" else (.31, .28, .69, .72))
        result.append((name, (round(x + width * left), round(y + height * top),
                              round(x + width * r), round(y + height * b)), 3))
    return result


def measure_png(png, dimensions, areas):
    # Oversampled core pixels versus adjacent backing bands; no palette RGB
    # expectations, skip AA extremes and require both nearby backing areas.
    ink = {name: [] for name, _, _ in areas}
    backdrop = {name: ([], []) for name, _, _ in areas}

    def row(width, height, y, pixels, depth):
        require((width, height) == dimensions, "native PNG doesn't match measured window")
        def light(x):
            off = depth * x
            return .2126 * SRGB[pixels[off]] + .7152 * SRGB[pixels[off + 1]] + .0722 * SRGB[pixels[off + 2]]
        for name, (left, top, right, bottom), _ in areas:
            if top <= y < bottom:
                ink[name].extend(light(x) for x in range(left, right))
            elif max(0, top - 9) <= y < top - 2:
                backdrop[name][0].extend(light(x) for x in range(left, right))
            elif bottom + 2 <= y < min(height, bottom + 9):
                backdrop[name][1].extend(light(x) for x in range(left, right))

    thumb = thumbnail(png, row)
    require(has_content(thumb), "blank or missing editorial app frame")
    ratios = {}
    for name, _, limit in areas:
        values = sorted(ink[name])
        sides = [sorted(band) for band in backdrop[name]]
        require(len(values) >= 100 and all(len(s) >= 60 for s in sides), "missing contrast pixels: " + name)
        actual = [s[len(s) // 2] for s in sides]
        dark, bright = values[len(values) // 16], values[-1 - len(values) // 16]
        ratio = max(min((b + .05) / (dark + .05) for b in actual),
                    min((bright + .05) / (b + .05) for b in actual))
        require(ratio >= limit, f"editorial pixel contrast {name} {ratio:.2f}:1 below {limit:.2f}:1")
        ratios[name] = round(ratio, 3)
    return thumb, ratios


def run(work, out):
    app, vision = build(work, out)
    device = boot_phone(out, exact_runtime=BASELINE_RUNTIME)
    installed = False
    try:
        require_clean_home_app(device, out)
        install_home_app(device, app, out, legacy=True)
        installed = True
        data = Path(sim("get_app_container", device, BUNDLE, "data", timeout=25))
        temporary = data / "tmp"
        require(data.is_absolute() and temporary.is_dir() and not temporary.is_symlink(), "missing disposable container")
        source = temporary / FIXTURE
        require(not source.exists() and not source.is_symlink(), "stale editorial WAV")
        with wave.open(str(source), "wb") as audio:
            audio.setparams((1, 2, 22050, 0, "NONE", "not compressed"))
            audio.writeframes(bytes(22050 * 12 * 2))
        original = hashlib.sha256(source.read_bytes()).hexdigest()
        marker = temporary / "qa-editorial-stage"
        require(not any(path.name.startswith("qa-editorial-") for path in temporary.iterdir()), "stale editorial evidence")
        ticket = secrets.token_hex(16)
        sim("ui", device, "appearance", "light", timeout=25)
        sim("ui", device, "content_size", "large", timeout=25)
        sim("status_bar", device, "override", "--time", "9:41", "--dataNetwork", "wifi", timeout=25)
        mark(out, "launch-editorial-probe")
        try:
            sim("launch", device, BUNDLE, "--qa-editorial-visual", ticket,
                "-AppleLanguages", '("en-US")', "-AppleLocale", "en_US", timeout=75)
        except subprocess.TimeoutExpired:
            require(current_stage(marker, ticket) == "started", "editorial launch timeout without fresh app receipt")
        signal(temporary / "qa-editorial-ready", ticket)

        summary, previous = {}, None
        deadline = time.monotonic() + 225
        for label in (*SHOTS, "pass"):
            mark(out, "waiting-" + label)
            while time.monotonic() < deadline:
                stage = current_stage(marker, ticket)
                if stage.startswith("fail-"):
                    mark(out, stage)
                    raise RuntimeError("native editorial app rejected frame: " + stage)
                if stage == label:
                    break
                time.sleep(.25)
            else:
                raise TimeoutError("fresh editorial stage absent: " + label)
            if label == "pass":
                break

            dims, rects = geometry(temporary, label, ticket)
            png = work / (label + ".png")
            mark(out, "native-capture-" + label)
            sim("io", device, "screenshot", png, timeout=28)
            require(current_stage(marker, ticket) == label, "editorial app moved before screenshot acknowledgement")
            mark(out, "pixel-check-" + label)
            samples = text_areas(vision, png, rects, work) + icon_areas(rects)
            thumb, ratios = measure_png(png, dims, samples)
            require(previous is None or distinct(thumb, previous), "editorial home/player images duplicate")
            previous = thumb
            summary[label] = ratios
            signal(temporary / ("qa-editorial-ack-" + label), ticket)

        copied = data / "Library/Application Support/Audio" / FIXTURE
        require(all(hashlib.sha256(path.read_bytes()).hexdigest() == original for path in (source, copied)),
                "editorial synthetic WAV was changed")
        with (out / "screenshots.sha256").open("x", encoding="ascii") as manifest:
            for label in SHOTS:
                name = label + ".png"
                shutil.copyfile(work / name, out / name)
                manifest.write(f"{hashlib.sha256((out / name).read_bytes()).hexdigest()}  {name}\n")
        mark(out, "pass: iOS 18.5 iPhone portrait, normal-large light en-US, native home and immersive player; "
                  "one real synthetic import; no autoplay; paused seek and real exit action returned to home; "
                  "full native title OCR; >=44pt geometry; >=4.5:1 text and >=3:1 control pixel samples. "
                  "Not physical taps, VoiceOver, audible output, or large accessibility-font verification.\n" +
                  json.dumps(summary, sort_keys=True, separators=(",", ":")))
    finally:
        if installed:
            try:
                sim("uninstall", device, BUNDLE, timeout=25)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                print("Could not uninstall disposable editorial app.", flush=True)
        if not shutdown(device):
            print("Could not confirm editorial simulator shutdown.", flush=True)


if __name__ == "__main__":
    require(len(sys.argv) == 2 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "requires opted-in hosted editorial runner")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a new output directory directly below RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-editorial-", dir=temp, ignore_cleanup_errors=True) as scratch:
        run(Path(scratch), out)
