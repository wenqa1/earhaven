#!/usr/bin/env python3
"""Native editorial evidence and separate iOS 26.5 synthetic WAV calibration."""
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
FORMAT_ROLE = "player.mediaFormat"
CAL_FRAME = "qa-audio"
CAL_FIXTURE = "QA-Audio.wav"
CAL_RUNTIME, CAL_MODEL = "26-5", "iPhone 17 Pro Max"
CAL_TEXT = {"player.immersiveTitle": "QA-Audio", FORMAT_ROLE: "WAV"}
SRGB = tuple(v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4
             for v in (i / 255 for i in range(256)))


def instrument(root, *, calibration=False):
    """Exact selectors on product views; only temporary Debug Swift gets altered."""
    source = root / "ListeningRoom.swift"
    body = source.read_text(encoding="utf-8")
    anchor = "    var body: some View {\n        presentedContent\n    }"
    require(body.count(anchor) == 1, "editorial visual root anchor drift")
    replacement = '''__CAL_LOCALE__    var body: some View {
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
        }, openPausedPlayer: { page = .playing }, usesSimplifiedChinese: { __CAL_CHINESE__ })
        await EditorialVisualProbe.run(playback, host: host)
    }
    #endif'''
    locale = r'    @Environment(\.locale) private var qaEditorialLocale' + "\n\n" if calibration else ""
    is_chinese = "qaEditorialLocale.identifier.replacingOccurrences(of: \"_\", with: \"-\").lowercased() == \"zh-hans\""
    replacement = replacement.replace("__CAL_LOCALE__", locale).replace(
        "__CAL_CHINESE__", is_chinese if calibration else "false")
    if calibration:
        format_anchor = '                        Text(verbatim: track.pathExtension.uppercased()).tracking(1.5)'
        require(body.count(format_anchor) == 1, "ordinary WAV media-format view drift")
        body = body.replace(format_anchor, format_anchor + '''
                            #if DEBUG && targetEnvironment(simulator)
                            .background { EditorialVisualBounds(role: "player.mediaFormat") }
                            #endif''')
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
    var editorialVisualNoMovie: Bool { movieSize == .zero && movieLayer == nil }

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


def show_build_diagnostics(log, tool):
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
    print(f"{tool}: found {count} compiler error line(s); first/last groups follow.", flush=True)
    groups = dict(first + list(last))
    for number, lines in sorted(groups.items()):
        for line in lines:
            print(f"{tool} diagnostic L{number}: {line}", flush=True)
    print(f"{tool}: short sanitized tail follows.", flush=True)
    for number, line in tail:
        print(f"{tool} tail L{number}: {line}", flush=True)


def run_build_command(cmd, cwd, log, out, stage, tool, timeout):
    mark(out, stage)
    try:
        with log.open("wb") as stream:
            try:
                proc = subprocess.Popen(cmd, cwd=cwd, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
            except OSError:
                mark(out, "fail-" + stage + "-start")
                raise
            try:
                code = proc.wait(timeout=timeout)
            except (subprocess.TimeoutExpired, KeyboardInterrupt):
                mark(out, "fail-" + stage + "-timeout-or-interrupted")
                stop_build_group(proc)
                raise
            if code:
                mark(out, "fail-" + stage + "-exit")
                stop_build_group(proc)
                raise subprocess.CalledProcessError(code, cmd)
    except (OSError, subprocess.SubprocessError, KeyboardInterrupt):
        if log.is_file():
            show_build_diagnostics(log, tool)
        raise


def build_vision(work, out):
    # This executable uses the runner's Vision framework, not the Simulator.
    # Finish its independent host-only check before booting an iPhone.
    vision = work / "editorial-vision"
    cmd = ["xcrun", "--sdk", "macosx", "swiftc", "-Onone",
           HERE / "ios_editorial_visual_ocr.swift", "-o", vision]
    run_build_command(cmd, work, work / "swiftc-vision.log", out, "build-offline-vision-check", "host swiftc", 75)
    if not (vision.is_file() and not vision.is_symlink() and os.access(vision, os.X_OK)):
        mark(out, "fail-offline-vision-output")
        raise RuntimeError("host Vision helper executable missing after build")
    return vision


def build(work, out, *, calibration=False):
    project, derived = work / "ios", work / "derived"
    mark(out, "instrument-editorial-debug")
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven", calibration=calibration)
    cmd = ["xcodebuild", "-hideShellScriptEnvironment", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
           "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator", "-jobs", "2",
           "-derivedDataPath", str(derived), "ARCHS=x86_64", "CODE_SIGNING_ALLOWED=NO", "build"]
    run_build_command(cmd, project, work / "xcodebuild.log", out,
                      "build-editorial-after-clean-simulator", "xcodebuild", 540)
    app = derived / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    require(app.is_dir(), "editorial simulator app missing after Xcode completed")
    return app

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
    roles = SHOTS["02-immersive"] + (FORMAT_ROLE,) if label == CAL_FRAME else SHOTS[label]
    require(receipt["ticket"] == ticket and receipt["frame"] == label and
            set(receipt["roles"]) == set(roles), "wrong editorial frame/role receipt")
    rects, dimensions = {}, None
    for role, item in receipt["roles"].items():
        x, y, width, height, scale, screen_w, screen_h = (item[key] for key in
            ("x", "y", "width", "height", "scale", "viewWidth", "viewHeight"))
        require(all(type(v) in (float, int) and math.isfinite(v)
                    for v in (x, y, width, height, scale, screen_w, screen_h)), "nonfinite editorial geometry")
        require(2 <= scale <= 3 and 350 <= screen_w <= 480 and 650 <= screen_h <= 1050 and
                0 < width and 0 < height and -1 <= x and -1 <= y and
                x + width <= screen_w + 1 and y + height <= screen_h + 1, "clipped or nonportrait editorial element")
        if role not in TITLES and role != FORMAT_ROLE:
            require(width >= 44 and height >= 44, "editorial touch geometry smaller than 44pt: " + role)
        dims = (round(screen_w * scale), round(screen_h * scale))
        require(dimensions is None or dimensions == dims, "editorial elements from different windows")
        dimensions = dims
        rects[role] = (max(0, math.floor(x * scale)), max(0, math.floor(y * scale)),
                       min(dims[0], math.ceil((x + width) * scale)),
                       min(dims[1], math.ceil((y + height) * scale)))
    if label in ("02-immersive", CAL_FRAME):
        controls = [rects[r] for r in SHOTS["02-immersive"] if r not in TITLES]
        require(all(min(a[2], b[2]) <= max(a[0], b[0]) or min(a[3], b[3]) <= max(a[1], b[1])
                    for i, a in enumerate(controls) for b in controls[:i]), "overlapping immersive controls")
    if label == CAL_FRAME:
        title, chip = (rects[role] for role in CAL_TEXT)
        require(chip[3] <= title[1], "overlapping WAV format and title crops")
    return dimensions, rects


def words(value):
    return re.findall(r"[a-z0-9]+", value.casefold())


class OCRProofError(RuntimeError):
    """A valid native frame was measured, but a text assertion did not hold."""

    def __init__(self, message, *, diagnostic=None):
        super().__init__(message)
        self.diagnostic = diagnostic


def half_open_ink(edges, element, dimensions, role, index):
    """Quantize once, after preserving Vision's continuous crop-local edges."""
    require(type(edges) is list and len(edges) == 4 and all(
        type(v) in (float, int) and math.isfinite(v) and abs(v) <= 100000 for v in edges),
        "invalid continuous OCR bounding box")
    x, y, right, bottom = element
    width, height = right - x, bottom - y

    def at_crop_edge(value, limit):
        # Allow no visible pixel of outside geometry. Two Float32 ULPs at
        # the normalized endpoint amount to at most ~0.001 physical px for
        # the largest admitted image. Do not snap interior coordinates.
        noise = (2 ** -22) * limit
        if abs(value) <= noise:
            return 0
        if abs(value - limit) <= noise:
            return limit
        return value

    a, b, c, d = (at_crop_edge(v, lim) for v, lim in zip(edges, (width, height, width, height)))
    pixels = x + math.floor(a), y + math.floor(b), x + math.ceil(c), y + math.ceil(d)
    if not (0 <= a < c <= width and 0 <= b < d <= height and
            x <= pixels[0] < pixels[2] <= right and y <= pixels[1] < pixels[3] <= bottom):
        # Role is from the fixed gate, not source/media metadata. No OCR text.
        raise OCRProofError(f"OCR ink outside visible element: role={role} line={index}; "
                            f"png={dimensions}; element={element}; "
                            f"crop_edges_px={tuple(round(v, 7) for v in edges)}; "
                            f"quantized_half_open={pixels}", diagnostic={
                                "reason": "vision-box-outside-crop", "role": role, "line": index,
                                "edges": [round(value, 7) for value in edges], "box": list(pixels),
                            })
    return pixels


def calibration_text_matches(role, text):
    if role == FORMAT_ROLE:
        return "".join(text.split()) == "WAV"
    return role == "player.immersiveTitle" and bool(re.fullmatch(r"QA[-‐‑–—]Audio", text.strip()))


def calibration_crops(rects, dimensions):
    # Vision's large serif line estimate may extend past both the side
    # bearings and line metrics. Read 4pt of real context on each title
    # edge, 2pt on the chip (@3x). The entire crop is also checked for
    # bright pixels outside the original, unchanged native label.
    crops = {}
    for role, (x, y, r, b) in rects.items():
        if role in CAL_TEXT:
            dx = 12 if role == "player.immersiveTitle" else 6
            dy = 12 if role == "player.immersiveTitle" else 6
            crops[role] = (x - dx, y - dy, r + dx, b + dy)
    require(set(crops) == set(CAL_TEXT) and all(
        0 <= x < r <= dimensions[0] and 0 <= y < b <= dimensions[1] for x, y, r, b in crops.values()),
        "missing or clipped WAV recognition context")
    require(crops[FORMAT_ROLE][3] <= crops["player.immersiveTitle"][1],
            "overlapping WAV recognition contexts")
    return crops


def calibration_ink(png, dimensions, crops):
    # Inspect the same fixed brightness and exact original PNG regions even
    # on rejection. No OCR text, glyph crops or image bytes are returned.
    minimum = {"player.immersiveTitle": 161, FORMAT_ROLE: 120}  # cream title, dimmer sage format
    ink = {role: [dimensions[0], dimensions[1], 0, 0] for role in CAL_TEXT}
    count = {role: 0 for role in CAL_TEXT}

    def observe(width, height, y, row, depth):
        require((width, height) == dimensions, "WAV calibration PNG and native geometry differ")
        for role, (left, top, right, bottom) in crops.items():
            if not top <= y < bottom:
                continue
            for x in range(left, right):
                i = depth * x
                require(depth == 3 or row[i + 3] == 255, "nonopaque WAV label context")
                if min(row[i:i + 3]) >= minimum[role]:
                    l, t, r, b = ink[role]
                    ink[role] = [min(l, x), min(t, y), max(r, x + 1), max(b, y + 1)]
                    count[role] += 1

    thumbnail(png, observe)
    return minimum, ink, count


def calibration_pixels(png, dimensions, rects, ocr):
    # Same full padded context; no high-contrast core may escape the role.
    minimum, ink, count = calibration_ink(png, dimensions, {role: entry["vision_crop"] for role, entry in ocr.items()})
    areas = icon_areas({role: box for role, box in rects.items() if role not in CAL_TEXT})
    for role in CAL_TEXT:
        x, y, right, bottom = rects[role]
        l, t, r, b = ink[role]
        vl, vt, vr, vb = ocr[role]["vision_box"]
        # Reject empty/sparse regions, fills, and estimates unrelated to
        # the measured ink. Require at least 75% overlap on each axis.
        area = (right - x) * (bottom - y)
        checks = {
            "ink-containment": x <= l < r <= right and y <= t < b <= bottom,
            "ink-density": area / 16 <= count[role] <= area / 2,
            "ink-coverage": 2 * (r - l) >= right - x and 3 * (b - t) >= bottom - y,
            "ink-overlap": min(r, vr) - max(l, vl) >= .75 * (r - l) and
                           min(b, vb) - max(t, vt) >= .75 * (b - t),
        }
        if not all(checks.values()):
            raise OCRProofError(f"WAV core ink absent, outside role or mismatched: {role}; "
                                f"element={rects[role]}; ink={ink[role]}; pixels={count[role]}",
                                diagnostic={
                                    "reason": "native-ink-rejected", "role": role, "ink": ink[role],
                                    "pixels": count[role], "vision_box": list((vl, vt, vr, vb)),
                                    "failed": [check for check, okay in checks.items() if not okay],
                                })
        ocr[role].update(ink=ink[role], core_pixels=count[role], core_min_rgb=minimum[role])
        areas.append((role, ink[role], 4.5))
    return measure_png(png, dimensions, areas)[1]


def text_areas(vision, png, dimensions, rects, work, *, calibration_ocr=None):
    if calibration_ocr is not None:
        rects = calibration_crops(rects, dimensions)
    roles = CAL_TEXT if calibration_ocr is not None else TEXT
    data = {role: [x, y, x2 - x, y2 - y] for role, (x, y, x2, y2) in rects.items() if role in roles}
    crop_spec = work / (png.stem + "-vision.json")
    crop_spec.write_text(json.dumps(data), encoding="ascii")
    result = subprocess.check_output([vision, png, crop_spec], timeout=35)
    require(len(result) <= 12288, "oversized OCR result")
    proof = json.loads(result)
    require(type(proof) is dict and set(proof) == {"dimensions", "lines"} and
            proof["dimensions"] == list(dimensions), "Vision image dimensions do not match native window")
    found = proof["lines"]
    require(type(found) is dict and set(found) == set(data), "missing OCR role")
    areas = []
    for role, lines in found.items():
        require(type(lines) is list and len(lines) <= 12, "unexpected OCR line count")
        kept, detections = [], []
        for index, line in enumerate(lines, 1):
            require(type(line) is dict and set(line) == {"text", "confidence", "edges"} and
                    type(line["confidence"]) in (float, int) and 0 <= line["confidence"] <= 1 and
                    type(line["text"]) is str, "invalid OCR line")
            if line["confidence"] >= .40 and words(line["text"]):
                box = half_open_ink(line["edges"], rects[role], dimensions, role, index)
                kept.append((box, words(line["text"])))
                if calibration_ocr is not None:
                    detections.append((line["text"], line["confidence"], box))
        if calibration_ocr is not None:
            if len(detections) != 1 or not calibration_text_matches(role, detections[0][0]):
                above = sum(row["confidence"] >= .40 for row in lines)
                reason = ("vision-no-lines" if not lines else "vision-below-confidence" if not above
                          else "vision-no-latin-token" if not detections else "vision-ambiguous-label"
                          if len(detections) > 1 else "vision-wrong-label")
                raise OCRProofError("full native calibration label not recognized: " + role, diagnostic={
                    "reason": reason, "role": role, "lines": len(lines), "above_confidence": above,
                    "accepted": len(detections), "best_confidence_milli": round(max((row["confidence"] for row in lines), default=0) * 1000),
                })
            _, confidence, box = detections[0]
            calibration_ocr[role] = {"text": CAL_TEXT[role], "confidence": confidence,
                                     "vision_crop": rects[role], "vision_box": box}
            continue
        kept.sort(key=lambda line: (round(line[0][1] / 10), line[0][0]))
        recognized = [word for _, line in kept for word in line]
        if role in TITLES and recognized != words(TITLE):
            raise OCRProofError("complete rendered title not recognized: " + role)
        if role not in TITLES and not recognized:
            raise OCRProofError("home primary action copy not legible in pixels")
        for index, (box, _) in enumerate(kept, 1):
            areas.append((f"{role}-{index}", box, 4.5))
    return areas


def retain_failed_ocr_original(out, png, dimensions, label, marker, ticket,
                               source, copied, fixture_hash, previous):
    """Retain a checked synthetic-runner original without passing the gate."""
    require(label in SHOTS and current_stage(marker, ticket) == label,
            "editorial state no longer matches failed OCR")
    raw = bounded(png, 16 * 1024 * 1024)
    require(raw.startswith(b"\x89PNG\r\n\x1a\n"), "failed OCR source is not a native PNG")
    digest = hashlib.sha256(raw).hexdigest()

    def verify_dimensions(width, height, y, row, depth):
        require((width, height) == dimensions, "failed OCR PNG doesn't match native window")

    thumb = thumbnail(png, verify_dimensions)
    require(has_content(thumb) and (previous is None or distinct(thumb, previous)),
            "failed OCR PNG is blank or duplicates the earlier frame")
    require(all(hashlib.sha256(bounded(path, 1024 * 1024)).hexdigest() == fixture_hash
                for path in (source, copied)), "synthetic source not intact for OCR diagnosis")
    require(current_stage(marker, ticket) == label and
            hashlib.sha256(bounded(png, 16 * 1024 * 1024)).hexdigest() == digest,
            "failed OCR frame changed during diagnosis")
    commit = os.environ.get("GITHUB_SHA", "")
    require(re.fullmatch(r"[0-9a-f]{40}", commit), "missing exact SHA for the OCR diagnosis")

    directory = out / "ocr-failure-diagnostic"
    directory.mkdir(mode=0o700, exist_ok=False)
    with (directory / "failed-native-frame.png").open("xb") as stream:
        stream.write(raw)
    # Write the receipt last; the workflow will not upload an incomplete
    # pair. Neither this image nor its receipt is the verified PNG artifact.
    with (directory / "receipt.json").open("x", encoding="ascii") as stream:
        json.dump({"status": "diagnostic-only-ocr-failed", "commit": commit,
                   "frame": label, "dimensions": dimensions, "sha256": digest},
                  stream, sort_keys=True)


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


def read_editorial_container(device, out):
    # Install can finish before the Simulator's data-container service responds.
    # Retry only a timed-out read, on the same simulator and bundle. An invalid
    # path or reported command error must never trigger installation or launch.
    deadline = time.monotonic() + 100
    mark(out, "resolve-editorial-private-container")
    for attempt, window in enumerate((35, 65), 1):
        try:
            remaining = deadline - time.monotonic()
            require(remaining > 0, "editorial container lookup budget elapsed")
            value = sim("get_app_container", device, BUNDLE, "data", timeout=min(window, remaining))
        except subprocess.TimeoutExpired:
            if attempt == 2 or time.monotonic() >= deadline:
                mark(out, "fail-editorial-container-timeout")
                raise
            mark(out, "retry-editorial-container-read")
            print("Editorial container read timed out; retrying that same lookup once.", flush=True)
            continue
        except (OSError, RuntimeError, subprocess.CalledProcessError):
            mark(out, "fail-editorial-container-query")
            raise
        data = Path(value)
        temporary = data / "tmp"
        if not (data.is_absolute() and ".." not in data.parts and
                any(parent.name.casefold() == device.casefold() for parent in data.parents) and
                data.is_dir() and temporary.is_dir() and
                not any(part.is_symlink() for part in (temporary, data, *data.parents))):
            mark(out, "fail-editorial-container-invalid")
            raise RuntimeError("missing disposable container")
        return data
    raise RuntimeError("editorial container lookup did not finish")


def calibration_runner():
    version = subprocess.check_output(["xcodebuild", "-version"], text=True, timeout=25).splitlines()
    sdk = subprocess.check_output(["xcrun", "--sdk", "iphonesimulator", "--show-sdk-version"],
                                  text=True, timeout=25).strip()
    run = {key.lower(): os.environ.get("GITHUB_" + key, "") for key in ("SHA", "RUN_ID", "RUN_ATTEMPT")}
    require(os.uname().machine == "x86_64" and version[:1] == ["Xcode 26.6"] and
            re.fullmatch(r"26\.[0-9]+(?:\.[0-9]+)?", sdk), "requires the proven iOS 26 Intel toolchain")
    require(re.fullmatch(r"[0-9a-f]{40}", run["sha"]) and
            all(re.fullmatch(r"[1-9][0-9]*", run[k]) for k in ("run_id", "run_attempt")),
            "missing exact calibration workflow identity")
    require(subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=HERE.parents[1], text=True,
                                    timeout=10).strip() == run["sha"], "calibration checkout SHA differs")
    return {"run": run, "device": CAL_MODEL, "runtime": CAL_RUNTIME.replace("-", "."),
            "xcode": version, "simulator_sdk": sdk, "locale": "zh-Hans",
            "appearance": "light", "dynamic_type": "large", "paused_cue_seconds": 4}


def fixture_digest(path):
    raw = bounded(path, 1 << 20)
    require(raw.startswith(b"RIFF") and raw[8:12] == b"WAVE", "missing original private calibration WAV")
    return hashlib.sha256(raw).hexdigest()


def calibration_frame(png, dimensions):
    def dimensions_match(width, height, _y, _row, _depth):
        require((width, height) == dimensions, "WAV calibration PNG and native geometry differ")
    raw = bounded(png, 16 << 20)
    require(raw.startswith(b"\x89PNG\r\n\x1a\n") and has_content(thumbnail(png, dimensions_match)),
            "missing or blank native WAV calibration frame")
    require(bounded(png, 16 << 20) == raw, "calibration source PNG changed during inspection")
    return raw


def save_calibration(out, png, raw, dims, rects, ocr, meta, original, *, confirmed):
    require(not confirmed or set(ocr) == set(CAL_TEXT), "incomplete native WAV OCR receipt")
    require(bounded(png, 16 << 20) == raw, "calibration source PNG changed before saving")
    name = "qa-audio-native.png" if confirmed else "qa-audio-ocr-unconfirmed.png"
    with (out / name).open("xb") as image:
        image.write(raw)
    with (out / "calibration.json").open("x", encoding="ascii") as receipt:
        json.dump({**meta, "status": "calibration-only",
                   "pixel_labels": "confirmed" if confirmed else "unconfirmed",
                   "post_ack_paused_state": confirmed, "frame": name, "dimensions": dims,
                   "png_sha256": hashlib.sha256(raw).hexdigest(), "source_and_imported_wav_sha256": original,
                   "geometry_px": rects, "native_vision": ocr}, receipt, sort_keys=True)


def run(work, out, *, calibration=False):
    fixture = CAL_FIXTURE if calibration else FIXTURE
    labels = (CAL_FRAME,) if calibration else tuple(SHOTS)
    if calibration:
        mark(out, "prepare-ios-26-5-wav-calibration")
        calibration_meta = calibration_runner()
        sys.path.insert(0, str(HERE.parent / "qa"))
        from make_fixtures import tone
        tone(work / fixture, 330, 12)  # Same ordinary WAV recipe as the separate video lane.
        prepared = fixture_digest(work / fixture)
    vision = build_vision(work, out)
    device = boot_phone(out, exact_runtime=CAL_RUNTIME if calibration else BASELINE_RUNTIME,
                        exact_model=CAL_MODEL if calibration else None)
    installed = False
    try:
        # Same proven order in each mode: clean catalog after bootstatus,
        # then compile and install exactly once.
        require_clean_home_app(device, out)
        app = build(work, out, calibration=calibration)
        install_home_app(device, app, out, legacy=True)
        installed = True
        data = read_editorial_container(device, out)
        temporary = data / "tmp"
        source = temporary / fixture
        require(not source.exists() and not source.is_symlink(), "stale editorial WAV")
        marker = temporary / "qa-editorial-stage"
        require(not any(path.name.startswith("qa-editorial-") for path in temporary.iterdir()), "stale editorial evidence")
        if calibration:
            with source.open("xb") as dest:
                dest.write(bounded(work / fixture, 1 << 20))
            original = fixture_digest(source)
            require(original == prepared, "calibration WAV changed on staging")
        else:
            with wave.open(str(source), "wb") as audio:
                audio.setparams((1, 2, 22050, 0, "NONE", "not compressed"))
                audio.writeframes(bytes(22050 * 12 * 2))
            original = hashlib.sha256(source.read_bytes()).hexdigest()
        copied = data / "Library/Application Support/Audio" / fixture
        ticket = secrets.token_hex(16)
        sim("ui", device, "appearance", "light", timeout=25)
        sim("ui", device, "content_size", "large", timeout=25)
        sim("status_bar", device, "override", "--time", "9:41", "--dataNetwork", "wifi", timeout=25)
        mark(out, "launch-editorial-probe")
        locale_args = (("--qa-audio-calibration-26", "-AppleLanguages", '("zh-Hans")', "-AppleLocale", "zh_CN",
                        "-appearance.language", "simplifiedChinese") if calibration else
                       ("-AppleLanguages", '("en-US")', "-AppleLocale", "en_US"))
        try:
            sim("launch", device, BUNDLE, "--qa-editorial-visual", ticket, *locale_args, timeout=75)
        except subprocess.TimeoutExpired:
            require(current_stage(marker, ticket) == "started", "editorial launch timeout without fresh app receipt")
        signal(temporary / "qa-editorial-ready", ticket)

        summary, previous = {}, None
        deadline = time.monotonic() + 225
        for label in (*labels, "pass"):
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
            if calibration:
                require(current_stage(marker, ticket) == label and not png.exists() and not png.is_symlink(),
                        "stale native WAV calibration capture")
            sim("io", device, "screenshot", png, timeout=28)
            require(current_stage(marker, ticket) == label, "editorial app moved before screenshot acknowledgement")
            mark(out, "pixel-check-" + label)
            if calibration:
                raw = calibration_frame(png, dims)
                ocr = {}
                try:
                    text_areas(vision, png, dims, rects, work, calibration_ocr=ocr)
                    calibration_meta["contrast"] = calibration_pixels(png, dims, rects, ocr)
                except OCRProofError:
                    require(current_stage(marker, ticket) == label and
                            fixture_digest(source) == fixture_digest(copied) == original,
                            "WAV calibration state or bytes changed before diagnosis")
                    save_calibration(out, png, raw, dims, rects, ocr, calibration_meta, original, confirmed=False)
                    mark(out, "calibration-ocr-unconfirmed-not-video")
                    raise
                require(current_stage(marker, ticket) == label and bounded(png, 16 << 20) == raw,
                        "WAV calibration state or native PNG changed during OCR")
                signal(temporary / ("qa-editorial-ack-" + label), ticket)
                continue
            try:
                samples = text_areas(vision, png, dims, rects, work) + icon_areas(rects)
            except OCRProofError:
                mark(out, "fail-editorial-ocr-" + label)
                try:
                    retain_failed_ocr_original(out, png, dims, label, marker, ticket, source,
                                               copied, original, previous)
                except (OSError, RuntimeError, ValueError):
                    print("Failed OCR original did not meet diagnostic-artifact integrity checks.", flush=True)
                raise  # No frame acknowledgement, normal output, or passing status.
            thumb, ratios = measure_png(png, dims, samples)
            require(previous is None or distinct(thumb, previous), "editorial home/player images duplicate")
            previous = thumb
            summary[label] = ratios
            signal(temporary / ("qa-editorial-ack-" + label), ticket)

        if calibration:
            require(fixture_digest(source) == fixture_digest(copied) == prepared == original,
                    "synthetic WAV calibration bytes changed")
            save_calibration(out, png, raw, dims, rects, ocr, calibration_meta, original, confirmed=True)
            mark(out, "calibration-only: iOS 26.5, zh-Hans, real WAV import, paused 4s; "
                      "native QA-Audio and WAV pixels recognized. Not an iOS 18.5 video or release proof.")
            return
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
    calibration = len(sys.argv) == 3 and sys.argv[2] == "--wav-calibration-26"
    require((len(sys.argv) == 2 or calibration) and sys.platform == "darwin" and
            os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted",
            "requires opted-in hosted editorial runner")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a new output directory directly below RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-editorial-", dir=temp, ignore_cleanup_errors=True) as scratch:
        run(Path(scratch), out, calibration=calibration)
