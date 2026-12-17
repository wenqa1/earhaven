"""Hosted iOS 18.5 title pixels and real UI-test proof; no user inputs."""
import hashlib
import hmac
import json
import math
import os
from pathlib import Path
import platform
import re
import secrets
import subprocess
import sys
import tempfile
import uuid

import scene_probe
import title_ink

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "ios-video-eof-18"))
import ios_video_18 as arm
import compile as preflight
from ios_locale_smoke import available_phones, shutdown

phone, intel, require = arm.phone, arm.intel, arm.require
MARKER = "[ios-video-title-18-arm64]"
AX5 = "accessibility-extra-extra-extra-large"
TEST = "3f995d4ab2c1f894465463b985dfaf966fcf95f406bf00fe95dc08e2827fa513"
LEFT_GUARD = 16
CASES = (
    ("en-US", "testEnglishAX5",
     "A quiet night under the old observatory with rainfall on cedar trees and a long walk beside the far northern bank before the FINAL HARBOR WORDS",
     "FINAL HARBOR WORDS"),
    ("zh-Hant", "testTraditionalAX5",
     "晚風吹過安靜的湖面和山谷裡的松樹沿著岸邊小路踏著月光聽雨滴落在空屋簷前等雲層慢慢散去直到看見最後一盞歸航燈光",
     "最後一盞歸航燈光"),
)


def category(raw):
    names = ("extra-small", "small", "medium", "large", "extra-large", "extra-extra-large", "extra-extra-extra-large")
    sizes = names + tuple("accessibility-" + word for word in names[2:])
    codes = ("XS", "S", "M", "L", "XL", "XXL", "XXXL") + tuple(
        "Accessibility" + c for c in ("M", "L", "XL", "XXL", "XXXL"))
    known = {x: x for x in sizes} | {"UICTContentSizeCategory" + c: x for c, x in zip(codes, sizes)}
    token = re.fullmatch(r"(?:Current content size(?: category)?:\s*)?([A-Za-z-]+)\.?", raw)
    require(token is not None and token[1] in known, "cannot read exact Dynamic Type category")
    return known[token[1]]


def pick(groups):
    rows = [d for d in groups.get(phone.RUNTIME, ()) if d.get("state") == "Shutdown"
            and d.get("isAvailable") is True and d.get("deviceTypeIdentifier") == phone.MODEL
            and d.get("name") == "iPhone 16 Pro Max"]
    require(len(rows) == 1 and re.fullmatch(phone.UUID, rows[0]["udid"]), "missing unique exact idle device")
    return str(uuid.UUID(rows[0]["udid"])).upper()


def vision(work):
    old = (preflight.ROOT / "rebuild/ci/ios_editorial_visual_ocr.swift").read_text(encoding="utf-8")
    line = '        request.recognitionLanguages = ["en-US"]'
    crop = '''        guard let crop = image.cropping(to: rect), crop.width == box[2], crop.height == box[3]
        else { throw InvalidInput() }'''
    results = '''        lines[key] = (request.results ?? []).prefix(12).compactMap { observation in
            guard let match = observation.topCandidates(1).first else { return nil }'''
    require(all(old.count(t) == 1 for t in (line, "arguments.count == 3", crop, results)), "Vision template changed")
    replace = '''        let language = arguments[3]
        guard ["en-US", "zh-Hant"].contains(language),
              try request.supportedRecognitionLanguages().contains(language)
        else { throw InvalidInput() }
        request.recognitionLanguages = [language]'''
    # Do not truncate a trailing observation or silently drop an unreadable neighbor.
    bounded = '''        guard let observations = request.results, observations.count <= 24 else { throw InvalidInput() }
        lines[key] = try observations.map { observation in
            guard let match = observation.topCandidates(1).first else { throw InvalidInput() }'''
    # In-memory only. Start with exactly the same visible native crop. Never
    # expose a neighboring pixel or write a new screenshot. Python subtracts
    # the fixed left offset and applies the original bounds on all four sides.
    guarded = '''        guard let visible = image.cropping(to: rect), visible.width == box[2], visible.height == box[3]
        else { throw InvalidInput() }
        let crop: CGImage
        if arguments.count == 4 {
            crop = visible
        } else {
            let pad = __LEFT_GUARD__
            guard arguments[4] == "--left-guard", let space = visible.colorSpace, space.model == .rgb,
                  let canvas = CGContext(data: nil, width: visible.width + pad, height: visible.height,
                                         bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                         bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
            else { throw InvalidInput() }
            canvas.interpolationQuality = .none
            canvas.setBlendMode(.copy)
            canvas.setFillColor(red: 0, green: 0, blue: 0, alpha: 1)
            canvas.fill(CGRect(x: 0, y: 0, width: CGFloat(pad), height: CGFloat(visible.height)))
            canvas.draw(visible, in: CGRect(x: CGFloat(pad), y: 0,
                                           width: CGFloat(visible.width), height: CGFloat(visible.height)))
            guard let padded = canvas.makeImage(), padded.width == visible.width + pad, padded.height == visible.height
            else { throw InvalidInput() }
            crop = padded
        }'''.replace("__LEFT_GUARD__", str(LEFT_GUARD))
    source, binary = work / "TitleVision.swift", work / "title-vision"
    source.write_text(old.replace(line, replace).replace("arguments.count == 3", "(4...5).contains(arguments.count)")
                      .replace(crop, guarded).replace(results, bounded), encoding="utf-8")
    phone.output("xcrun", "--sdk", "macosx", "swiftc", str(source), "-o", str(binary), timeout=120)
    return binary


class UnverifiedTitlePixels(RuntimeError):
    """Negative visual observation, not a corrupt or unbound test input."""


class LeftEdgeRetry(UnverifiedTitlePixels):
    """Only the unguarded pass can request one fresh, independently bounded read."""


def exact_suffix(rows, locale, ending, uncertain_bottom):
    english = locale == "en-US"
    marker = re.escape(ending)
    if english:
        # Case insensitive ASCII fixture, with Unicode word boundaries.
        marker = r"(?<!\w)(?ai:" + marker + r")(?!\w)"

    def terminal(start):
        text = " ".join(v for _, parts in rows[start:] for _, v, _ in sorted(parts))
        # Keep digits, other scripts and ellipses. Allow only the existing
        # single OCR terminal stop, never a missing or interrupted word.
        text = (" ".join(text.split()).removesuffix(".") if english
                else "".join(text.split()).removesuffix("。"))
        matches = list(re.finditer(marker, text))
        return len(matches) == 1 and matches[0].end() == len(text)

    if not terminal(0):
        return False
    if uncertain_bottom is not None:
        # An omitted low-confidence word on or after any contributing row
        # must not make an interrupted or extended phrase look terminal.
        first = max(i for i in range(len(rows)) if terminal(i))
        if uncertain_bottom > min(t for _, _, t in rows[first][1]):
            return False
    return True


def ocr_lines(report, width, height, locale, ending, diagnostics=None, *, guarded=False):
    if diagnostics is None:
        diagnostics = {}

    def check(ok, code):
        if not ok:
            diagnostics["status"] = code
            raise RuntimeError("Vision observation rejected: " + code)

    check(type(report) is dict and set(report) == {"dimensions", "lines"}, "report-shape")
    check(report["dimensions"] == [1320, 2868], "image-dimensions")
    check(type(report["lines"]) is dict and set(report["lines"]) == {"movie.header"}, "crop-label")
    lines = report["lines"]["movie.header"]
    check(type(lines) is list, "line-collection")
    check(0 < len(lines) <= 24, "line-count")
    diagnostics["observations"] = len(lines)
    matches, outside = [], {}
    outside_count = outside_high = 0
    spill = 0.0
    can_retry = not guarded
    uncertain_bottom = None
    for item in lines:
        check(type(item) is dict and set(item) == {"edges", "confidence", "text"}, "item-shape")
        edges = item["edges"]
        check(type(edges) is list and len(edges) == 4, "edge-shape")
        check(all(type(v) in (int, float) for v in edges), "edge-type")
        conf, value = item["confidence"], item["text"]
        check(type(conf) in (int, float), "confidence-type")
        try:
            finite_edges = all(math.isfinite(v) for v in edges)
            finite_confidence = math.isfinite(conf)
        except OverflowError:
            check(False, "number-overflow")
        check(finite_edges, "edge-nonfinite")
        check(finite_confidence, "confidence-nonfinite")
        check(0 <= conf <= 1, "confidence-range")
        check(type(value) is str, "text-type")
        check(bool(value), "text-empty")
        check(len(value) <= 220, "text-size")
        l, t, r, b = edges
        if guarded:
            l, r = l - LEFT_GUARD, r - LEFT_GUARD
        check(l < r, "horizontal-order")
        check(t < b, "vertical-order")
        check(l < width and r > 0 and t < height and b > 0, "offscreen")
        overflow = {"left": -l, "right": r - width, "top": -t, "bottom": b - height}
        bad = {edge: n for edge, n in overflow.items() if n > .125}
        if bad:
            # Only high-confidence, left-only spills under one pixel
            # crossing into the actual title (past its 6px context).
            can_retry &= (set(bad) == {"left"} and -1 < l and 7 <= r <= width
                          and 0 <= t < b <= height and b-t >= 1 and conf >= .40)
            outside_count += 1
            for side, pixels in bad.items():
                outside[side] = outside.get(side, 0) + 1
                spill = max(spill, pixels)
            if conf >= .40:
                outside_high += 1
            continue
        # A context-only box or a fractional sliver inside the title
        # cannot witness even one native pixel, let alone a visible row.
        check(min(r, width-6) - max(l, 6) >= 1 and min(b, height) - max(t, 0) >= 1, "no-visible-pixel")
        if conf >= .40:
            matches.append(((t+b)/2, l, value, t))
        else:
            uncertain_bottom = b if uncertain_bottom is None else max(uncertain_bottom, b)
    if outside:
        diagnostics.update(outside_sides=outside, outside_count=outside_count, outside_high_confidence=outside_high,
                           largest_spill=next((label for limit, label in (
                               (1, "lt-1px"), (4, "lt-4px"), (16, "lt-16px"), (64, "lt-64px"))
                               if spill < limit), "ge-64px"))
        diagnostics["status"] = "out-of-crop"
        if can_retry:
            raise LeftEdgeRetry("Vision observation rejected: out-of-crop")
        raise UnverifiedTitlePixels("Vision observation rejected: out-of-crop")
    rows = []
    for y, x, value, top in sorted(matches):
        if not rows or y - rows[-1][0] >= 18:
            rows.append((y, []))
        rows[-1][1].append((x, value, top))
    exact = exact_suffix(rows, locale, ending, uncertain_bottom)
    visible = sum(any(c.isalnum() for _, value, _ in parts for c in value) for _, parts in rows)
    diagnostics.update(status="valid", visible_rows=visible, exact_ending=exact)
    return visible, exact


def verify_frames(export, case, device, locale, ending, binary, work, ocr_checks):
    record, = json.loads(intel.checked_file(export / "manifest.json", 256 << 10), object_pairs_hook=intel.unique_pairs)
    require(phone.recorded_case(record["testIdentifier"], case), "wrong attached test")
    entries = record["attachments"]

    def entries_for(stem, ext):
        pattern = re.escape(stem) + r"(?:_\d+_" + phone.UUID + r")?(?:\." + ext + r")?"
        return [v for v in entries if re.fullmatch(pattern, v.get("suggestedHumanReadableName", ""))]

    names = [locale + "-top"] + [f"{locale}-tail-{i}" for i in (1, 2) if entries_for(f"{locale}-tail-{i}", "png")]
    require(len(entries) == 2 * len(names) and (len(names) != 2 or names[1].endswith("-1")), "wrong attachments")
    result, observations = {}, []
    for stem in names:
        png, _ = phone.allowed_png(export, case, stem, device)
        payload, = entries_for(stem + "-crop", "json")
        file = payload["exportedFileName"]
        require(payload["isAssociatedWithFailure"] is False and
                (not payload.get("deviceId") or payload["deviceId"].upper() == device) and
                re.fullmatch(r"[A-Za-z0-9_.-]{1,160}\.json", file), "wrong geometry source")
        crop = json.loads(intel.checked_file(export / file, 2048), object_pairs_hook=intel.unique_pairs)
        require(set(crop) == {"movie.header"} and
                len(crop["movie.header"]) == 4 and all(type(v) is int for v in crop["movie.header"]), "wrong geometry")
        x, y, w, h = crop["movie.header"]
        require(210 <= x and x+w <= 1110 and 192 <= y and y+h <= 2760 and w >= 360 and h >= 72, "title region outside safe frame")
        coordinates = work / (stem + ".json")
        geometry = json.dumps({"movie.header": [x-6, y, w+12, h]}).encode("ascii")
        coordinates.write_bytes(geometry)
        original = intel.checked_file(png, 12 << 20)
        diagnostic = ocr_checks.setdefault(stem.removeprefix(locale + "-"), {})

        def read(*, guarded=False):
            flags = ("--left-guard",) if guarded else ()
            try:
                raw = phone.output(str(binary), str(png), str(coordinates), locale, *flags, timeout=55)
            except (OSError, UnicodeError, subprocess.SubprocessError):
                diagnostic["status"] = "vision-command"
                raise RuntimeError("Vision command failed") from None
            require(intel.checked_file(png, 12 << 20) == original and
                    intel.checked_file(coordinates, 2048) == geometry, "title input changed during recognition")
            if len(raw) > 16 << 10:
                diagnostic["status"] = "json-size"
                raise RuntimeError("Vision JSON exceeds bounds")
            try:
                report = json.loads(raw, object_pairs_hook=intel.unique_pairs)
            except (ValueError, RuntimeError):
                diagnostic["status"] = "json-invalid"
                raise RuntimeError("Vision JSON invalid") from None
            return ocr_lines(report, w+12, h, locale, ending, diagnostic, guarded=guarded)

        try:
            try:
                observation = read()
            except LeftEdgeRetry:
                initial = diagnostic.copy()
                diagnostic.clear()
                diagnostic["left_guard_retry"] = initial
                observation = read(guarded=True)
        except UnverifiedTitlePixels:
            ink = title_ink.measure(png, (x, y, w, h), phone.thumbnail)
            require(intel.checked_file(png, 12 << 20) == original and
                    intel.checked_file(coordinates, 2048) == geometry, "title input changed during ink diagnostic")
            diagnostic["ink"] = ink
            raise
        observations.append(observation)
        result[stem + ".png"] = original
    # MovieTitleUITests verifies title.frame.maxY <= the safe bottom after
    # the final attachment. Only that frame (top if no scroll) can prove the
    # ending. Five distinct rows must still occur together in one frame.
    if max(count for count, _ in observations) < 5 or not observations[-1][1]:
        raise UnverifiedTitlePixels("exact title ending or five visible rows not confirmed")
    return result


def record_pixels(scene, verified, checks, read):
    try:
        originals = read()
    except UnverifiedTitlePixels:
        checks["pixels_passed"] = False
        if not scene:
            raise
        return
    checks["pixels_passed"] = True
    verified.update(originals)


def xcode(work, project, operation, destination, name, *opts):
    command = ["xcrun", "xcodebuild", "-project", str(project), "-scheme", phone.SUITE, "-configuration", "Debug",
               "-destination", destination, "-parallel-testing-enabled", "NO", "-jobs", "2",
               "-derivedDataPath", str(work / "derived"), "ARCHS=arm64", "CODE_SIGNING_ALLOWED=NO", *opts, operation]
    with (work / (name + ".log")).open("xb") as log:
        proc = subprocess.Popen(command, stdout=log, stderr=log, start_new_session=True)
        try:
            code = proc.wait(timeout=600 if operation == "build-for-testing" else 400)
        except (subprocess.TimeoutExpired, KeyboardInterrupt, InterruptedError):
            phone.stop_build_group(proc)
            raise
    require(code == 0, "Xcode stage did not complete")


# Source lines of TEST, before the one-line scene launch injection.
TEST_FAILURE_STEPS = {
    14: "uncaught-test-error", 28: "library-tab-exists", 29: "library-tab-hittable",
    33: "fixture-row-exists", 34: "fixture-row-unique", 44: "movie-frame-exists",
    45: "tabs-hidden", 52: "seek-label-type", 53: "seek-elapsed",
    55: "seek-stable", 60: "header-nonoverlap", 61: "header-control-alignment",
    62: "title-height", 71: "title-bottom", 73: "paused-final", 74: "seek-restored",
    88: "window-size",
}


TEST_WAIT_STEPS = frozenset({
    "library-row-reach", "movie-controls-reach", "playback-start", "playback-pause",
    "header-reach", "header-top-frame", "header-tail-scroll", "header-tail-moved", "header-tail-frame",
    "controls-return",
})
TEST_WAIT_LINE = 152


def test_failure_step(log, case, *, scene):
    # Xcode writes a disposable log. Never output any raw diagnostic text,
    # source path, frame attachment, method argument or assertion value.
    name = re.escape(phone.SOURCE.encode("ascii"))
    pattern = rb"(?:^|/)" + name + rb":([0-9]{1,3}): error: [-+]\[.*?\b" + re.escape(
        case.replace("/", " ").encode("ascii")) + rb"\] : "
    try:
        if log.is_symlink() or not log.is_file():
            return "unclassified"
        with log.open("rb") as stream:
            size = stream.seek(0, 2)
            stream.seek(max(0, size-(1 << 20)))
            lines = stream.read(1 << 20).splitlines()
        found = set()
        for line in lines:
            if not (match := re.search(pattern, line)):
                continue
            observed = int(match[1])
            # The scene injects one line immediately before app.launch() (25).
            original = observed - int(scene and observed > 25)
            if original == TEST_WAIT_LINE:
                marker = re.fullmatch(rb"failed - EH-TITLE-STEP:([a-z-]{1,32}):(timeout|geometry)[ \t]*",
                                      line[match.end():])
                if marker and (step := marker[1].decode("ascii")) in TEST_WAIT_STEPS:
                    reason = marker[2].decode("ascii")
                    found.add(step + ":" + reason)
                    continue
            found.add(TEST_FAILURE_STEPS.get(original, "unclassified"))
        if found - {"uncaught-test-error"}:
            found.discard("uncaught-test-error")
        if len(found) == 1:
            return found.pop()
    except OSError:
        pass
    return "unclassified"


def checked_binding(receipt, key, predicate):
    try:
        passed = predicate()
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
        receipt[key] = "error"
        raise RuntimeError("could not verify " + key) from None
    receipt[key] = "pass" if passed else "mismatch"
    require(passed, "post-test binding mismatch: " + key)


def fresh_data(device, data, used):
    root = Path.home() / "Library/Developer/CoreSimulator/Devices" / device / "data/Containers/Data/Application"
    tmp = data / "tmp"
    return (data.parent == root and re.fullmatch(phone.UUID, data.name) is not None
            and data.name.upper() not in used and tmp.is_dir() and tmp.resolve(strict=True) == tmp)


def absent(path):
    try:
        path.lstat()
    except FileNotFoundError:
        return True
    return False


def member(path, limit):
    require(path.resolve(strict=True) == path and path.lstat().st_nlink == 1, "linked binding member")
    return intel.checked_file(path, limit)


def seed_scene(media, hashed, receipt):
    checked_binding(receipt, "donor_fixture", lambda:
                    list(media.parent.iterdir()) == [media]
                    and phone.sha(member(media, intel.INPUTS["QA-Film.mp4"])) == hashed)
    support = media.parent.parent
    checked_binding(receipt, "donor_unclaimed", lambda: all(
        absent(support / ("eh-movie-binding-" + s)) for s in ("challenge", "entry", "paused")))
    challenge = secrets.token_bytes(16) + bytes.fromhex(hashed)
    path = support / "eh-movie-binding-challenge"

    def write_once():
        with path.open("xb") as f:
            f.write(challenge)
        return member(path, 48) == challenge

    checked_binding(receipt, "donor_challenge", write_once)
    return challenge


def check_scene_pair(current, media, challenge, receipt):
    # No absolute path, nonce, file number or process key is exported. Both
    # in-app checkpoints must describe THIS post-XCTest home and movie.
    support = media.parent.parent
    checked_binding(receipt, "challenge", lambda: member(support / "eh-movie-binding-challenge", 48) == challenge)

    def verify():
        start = member(support / "eh-movie-binding-entry", 32)
        end = member(support / "eh-movie-binding-paused", 64)
        if len(start) != 32 or len(end) != 64:
            return False
        key = end[:32]
        identity = f"{current.name}:{current.lstat().st_ino}:{media.lstat().st_ino}".encode("ascii")
        return all(hmac.compare_digest(mac, hmac.digest(key, phase + challenge + identity, "sha256"))
                   for phase, mac in ((b"entry", start), (b"paused", end[32:])))

    checked_binding(receipt, "movie_process_pair", verify)


def verify_post_test_binding(device, data, library, media, hashed, app_hashes, receipt, *, scene=None):
    def lookup(kind):
        try:
            path = Path(phone.sim("get_app_container", device, phone.BUNDLE, kind))
        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
            receipt[kind + "_lookup"] = "error"
            raise RuntimeError("could not query " + kind + " container") from None
        receipt[kind + "_lookup"] = "pass"
        return path

    current, installed = lookup("data"), lookup("app")
    if scene is None:
        checked_binding(receipt, "data_container_exact", lambda: current == data)
    else:
        challenge, donor_stat, used = scene
        receipt["data_container_exact"] = current == data
        receipt["data_parent_exact"] = current.parent == data.parent
        checked_binding(receipt, "current_data", lambda: current.parent == data.parent and fresh_data(device, current, used))
        receipt["data_inode_unchanged"] = os.path.samestat(donor_stat, current.lstat())
        checked_binding(receipt, "donor_retired", lambda: current == data or absent(data))
        library = current / library.relative_to(data)
        media = library / media.name
        checked_binding(receipt, "current_library", lambda: library.resolve(strict=True) == library)
        checked_binding(receipt, "single_link_movie", lambda: media.lstat().st_nlink == 1)
    checked_binding(receipt, "sole_fixture", lambda: {p.name for p in library.iterdir()} == {media.name})
    checked_binding(receipt, "fixture_sha256", lambda: phone.sha(
        intel.checked_file(media, intel.INPUTS["QA-Film.mp4"])) == hashed)
    # Preserve the original exact ownership gate; record case-only mismatch separately.
    receipt["app_device_casefold"] = any(part.casefold() == device.casefold() for part in installed.parts)
    checked_binding(receipt, "app_device_exact", lambda: device in installed.parts)
    checked_binding(receipt, "app_path_canonical", lambda: installed.resolve(strict=True) == installed)
    checked_binding(receipt, "app_binary_digests", lambda: arm.binaries(installed) == app_hashes)
    if scene is not None:
        check_scene_pair(current, media, challenge, receipt)
    return current


def main():
    run = intel.identify_run()
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
                "RUNNER_ARCH": "ARM64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
                "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": "title-native"}
    require(all(os.environ.get(k) == v for k, v in expected.items()) and platform.machine() == "arm64"
            and platform.system() == "Darwin" and run["run_attempt"] == "1", "not the isolated ARM runner")
    require(preflight.ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True), "wrong checkout")
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    scene = scene_probe.requested(event["head_commit"]["message"])
    flags = set(re.findall(r"\[(?:ios|android|ipad)-[a-z0-9-]+\]", event["head_commit"]["message"], re.I))
    require(event["after"] == event["head_commit"]["id"] == run["sha"] and flags == {MARKER}, "wrong event")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(temp != preflight.ROOT and preflight.ROOT not in temp.parents, "unsafe temp")
    out = temp / "eh-title-native"
    out.mkdir(mode=0o700)
    stage = "verify-inputs"
    state = {**run, "ios_tree": preflight.APP_TREE, "test_sha256": TEST, "runtime_tested": False, "screenshots": {},
             "simulator_shutdown": "not-needed", "dynamic_type_restore": "not-needed"}
    try:
        preflight.checkout(run["sha"])
        require(not phone.template.git(preflight.ROOT, "status", "--porcelain", "--untracked-files=all", "--",
                                       ".github/workflows/rebuild-ios-video-title-native.yml",
                                       ".github/qa/ios-video-current", ".github/qa/ios-video-eof-18"), "unverified input changes")
        arm.require_tools()
        inputs = temp / "eh-ios-video-intel-inputs"
        bound = os.environ["EXPECTED_FIXTURE_MANIFEST"]
        manifest = intel.verify(inputs, "verified-synthetic-fixtures", intel.INPUTS, bound)
        sample = intel.checked_file(inputs / "QA-Film.mp4", intel.INPUTS["QA-Film.mp4"])
        hashed = phone.sha(sample)
        require(hashed == manifest["QA-Film.mp4"], "wrong media")
        state["fixture_manifest"] = bound
        state["movie_sha256"] = hashed
        test = intel.checked_file(HERE / "MovieTitleUITests.swift", 16384)
        require(phone.sha(test) == TEST, "test changed")

        with tempfile.TemporaryDirectory(prefix="eh-title-runtime-", dir=temp) as root:
            work = Path(root)
            stage = "stage-test-target"
            project = phone.stage_target(work)
            if scene:
                test = scene_probe.stage(work, test, state)
                state["movie_ax5_confirmed"] = []
            (work / "QA" / phone.SOURCE).write_bytes(test)
            stage = "compile-vision"
            reader = vision(work)
            stage = "build-for-testing"
            xcode(work, project, "build-for-testing", "generic/platform=iOS Simulator", "build")
            app = work / "derived/Build/Products/Debug-iphonesimulator/EarHaven.app"
            app_hashes = arm.binaries(app)
            arm.require_arm_slices(app, app_hashes)

            stage = "select-simulator"
            device = pick(available_phones(timeout=30))
            old_size = previous = None
            used = set()
            verified = {}
            try:
                stage = "boot-simulator"
                state["simulator_shutdown"] = "pending"
                phone.sim("bootstatus", device, "-b", timeout=240)
                if not scene:
                    stage = "dynamic-type"
                    old_size = category(phone.sim("ui", device, "content_size", timeout=20))
                    state["dynamic_type_restore"] = "pending"
                    phone.sim("ui", device, "content_size", AX5, timeout=20)
                    require(category(phone.sim("ui", device, "content_size", timeout=20)) == AX5, "AX5 not confirmed")
                state["title_run_checks"] = {}
                for locale, method, title, ending in CASES:
                    checks = {"xcuitest_passed": False, "binding": {}}
                    state["title_run_checks"][locale] = checks
                    stage = "clean-install-" + locale
                    if not scene:
                        require(category(phone.sim("ui", device, "content_size", timeout=20)) == AX5, "AX5 changed")
                    case = "MovieTitleUITests/" + method
                    with arm.lane.clean_install(device, app, work, previous) as data:
                        binding = None
                        if scene:
                            checked_binding(checks["binding"], "donor_data", lambda: fresh_data(device, data, used))
                            witness = scene_probe.new_witness(data).relative_to(data)
                        library = data / "Library/Application Support/Audio"
                        require(library.resolve() == library and not library.exists(), "fixture library not new")
                        library.mkdir(parents=True)
                        media = library / (title + ".mp4")
                        with media.open("xb") as dest:
                            dest.write(sample)
                        if scene:
                            stage = "fixture-binding-" + locale
                            binding = (seed_scene(media, hashed, checks["binding"]), data.lstat(), used)
                        bundle = work / (locale + ".xcresult")
                        stage = "test-command-" + locale
                        try:
                            xcode(work, project, "test-without-building", f"platform=iOS Simulator,id={device}", locale,
                                  "-resultBundlePath", str(bundle), f"-only-testing:{phone.SUITE}/{case}")
                        except subprocess.TimeoutExpired:
                            checks["xcuitest_command_failure"] = "timeout"
                            raise
                        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
                            checks["xcuitest_command_failure"] = "error"
                            checks["xcuitest_failure_step"] = test_failure_step(work / (locale + ".log"), case, scene=scene)
                            raise
                        stage = "test-result-" + locale
                        ident = phone.verify_result(bundle, case, device)
                        checks["xcuitest_passed"] = True
                        stage = "posttest-binding-" + locale
                        previous = verify_post_test_binding(device, data, library, media, hashed, app_hashes,
                                                            checks["binding"], scene=binding)
                        if scene:
                            stage = "scene-witness-" + locale
                            scene_probe.confirm(previous / witness, intel.checked_file)
                            used.update((data.name.upper(), previous.name.upper()))
                            state["movie_ax5_confirmed"].append(locale)
                    stage = "pixels-" + locale
                    export = work / (locale + "-attachments")
                    export.mkdir()
                    phone.output("xcrun", "xcresulttool", "export", "attachments", "--test-id", ident,
                                 "--path", str(bundle), "--output-path", str(export), timeout=45)
                    checks["vision"] = {}
                    record_pixels(scene, verified, checks,
                                  lambda: verify_frames(export, case, device, locale, ending, reader, work,
                                                        checks["vision"]))
            finally:
                try:
                    if old_size is not None:
                        phone.sim("ui", device, "content_size", old_size, timeout=20)
                        require(category(phone.sim("ui", device, "content_size", timeout=20)) == old_size, "restore category failed")
                        state["dynamic_type_restore"] = "confirmed"
                finally:
                    state["simulator_shutdown"] = "confirmed" if shutdown(device) else "unconfirmed"
                    require(state["simulator_shutdown"] == "confirmed", "shutdown was not confirmed")
            preflight.checkout(run["sha"])
            require(phone.sha(intel.checked_file(inputs / "QA-Film.mp4", intel.INPUTS["QA-Film.mp4"])) == hashed,
                    "upstream fixture changed")
            stage = "seal-originals"
            if scene:
                require(state["movie_ax5_confirmed"] == ["en-US", "zh-Hant"], "missing scene verification")
                rejected_locales = [loc for loc, checks in state["title_run_checks"].items()
                                    if checks.get("pixels_passed") is not True]
                if rejected_locales:
                    stage = "scene-ax5-interactions-only"
                    state["pixels_unverified_locales"] = rejected_locales
                    raise UnverifiedTitlePixels("Both locale interactions passed, visual proof remains incomplete")
            for name, png in verified.items():
                require(re.fullmatch(r"(?:en-US|zh-Hant)-(?:top|tail-1|tail-2)\.png", name), "unexpected output name")
                (out / name).write_bytes(png)
            state.update(runtime_tested=True, model="iPhone 16 Pro Max", system="18.5", dynamic_type=AX5,
                         title_endings_verified=["en-US", "zh-Hant"], screenshots={n: phone.sha(p) for n, p in verified.items()})
            stage = "scene-ax5-pixels-pass" if scene else "native-pixels-pass"
    finally:
        state["stage"] = stage
        (out / "result.json").write_text(json.dumps(state, sort_keys=True) + "\n", encoding="ascii")
        print("Video title proof stage: " + stage, flush=True)


if __name__ == "__main__":
    main()
