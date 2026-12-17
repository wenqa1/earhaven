#!/usr/bin/env python3
"""Use only an isolated AVD. No model injection, app-private fixtures or accessibility bypass."""
import hashlib
import os
import re
import struct
import subprocess
import sys
import tempfile
import time
import zlib
from pathlib import Path
from xml.etree import ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "qa"))
from make_fixtures import tone

APP = "com.earhaven.rebuild"
FIXTURE = "EH-Adaptive-QA"
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
PNG = b"\x89PNG\r\n\x1a\n"


def appearance_frame(raw, *, dimensions=(540, 1200)):
    """Decode the bounded RGB/RGBA PNG returned by Android screencap -p."""
    if dimensions not in ((540, 1200), (540, 1440), (420, 1200), (360, 900),
                           (1280, 900), (800, 1280), (600, 960), (800, 360), (640, 320), (720, 1600), (640, 1280)):
        raise RuntimeError("Unsupported native capture size")
    if not raw.startswith(PNG) or len(raw) > 6 * 1024 * 1024:
        raise RuntimeError("Appearance capture did not return a bounded native PNG")
    width, height, channels, offset = 0, 0, 0, len(PNG)
    image = bytearray()
    done = False
    while offset + 12 <= len(raw):
        size, kind = struct.unpack_from(">I4s", raw, offset)
        end = offset + 8 + size
        if end + 4 > len(raw):
            raise RuntimeError("Appearance PNG is truncated")
        chunk = raw[offset + 8:end]
        crc = struct.unpack_from(">I", raw, end)[0]
        if zlib.crc32(kind + chunk) != crc:
            raise RuntimeError("Appearance PNG failed its chunk integrity check")
        if kind == b"IHDR":
            if offset != len(PNG) or size != 13:
                raise RuntimeError("Appearance PNG header is malformed")
            width, height, depth, color, compression, filter_kind, interlace = struct.unpack(">IIBBBBB", chunk)
            if (width, height) != dimensions or depth != 8 or color not in (2, 6) or any(
                (compression, filter_kind, interlace)
            ):
                raise RuntimeError("Appearance capture is not the expected native RGB/RGBA PNG")
            channels = 4 if color == 6 else 3
        elif kind == b"IDAT":
            image.extend(chunk)
        elif kind == b"IEND":
            done = size == 0 and end + 4 == len(raw)
            break
        offset = end + 4
    if not channels or not image or not done:
        raise RuntimeError("Appearance PNG has no complete pixel payload")

    stride = width * channels
    expected = height * (stride + 1)
    inflater = zlib.decompressobj()
    try:
        scan = inflater.decompress(image, expected + 1)
    except zlib.error as exc:
        raise RuntimeError("Appearance PNG has invalid pixel compression") from exc
    if len(scan) != expected or not inflater.eof or inflater.unused_data:
        raise RuntimeError("Appearance PNG scanline length is invalid")
    pixels = bytearray()
    previous = bytearray(stride)
    pos = 0
    for _ in range(height):
        kind = scan[pos]
        line = bytearray(scan[pos + 1:pos + 1 + stride])
        pos += stride + 1
        if kind == 1:
            for i in range(channels, stride):
                line[i] = (line[i] + line[i - channels]) & 255
        elif kind == 2:
            line = bytearray((a + b) & 255 for a, b in zip(line, previous))
        elif kind in (3, 4):
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                up = previous[i]
                if kind == 3:
                    predicted = (left + up) // 2
                else:
                    corner = previous[i - channels] if i >= channels else 0
                    pa, pb, pc = abs(up - corner), abs(left - corner), abs(left + up - 2 * corner)
                    predicted = left if pa <= pb and pa <= pc else up if pb <= pc else corner
                line[i] = (line[i] + predicted) & 255
        elif kind != 0:
            raise RuntimeError("Appearance PNG uses an unknown scanline filter")
        pixels.extend(line)
        previous = line

    def rgb(x, y):
        if not (0 <= x < width and 0 <= y < height):
            raise RuntimeError("Appearance sampling is outside the captured frame")
        i = channels * (y * width + x)
        return tuple(pixels[i:i + 3])

    return rgb


def rgb_change(first, second):
    return sum(abs(a - b) for p, q in zip(first, second) for a, b in zip(p, q)) / (3 * len(first))


def thumb_center(rgb, bounds):
    # The tall thumb crosses rows outside the track and tick marks. Inspect both
    # sides of that vertical feature, not color (disabled thumb uses different ink).
    left, top, right, bottom = bounds
    if right - left < 180 or bottom - top < 28 or left < 8 or right > 532:
        raise RuntimeError("Slider does not have full on-screen bounds")
    y = (top + bottom) // 2
    def score(x):
        rows = []
        for dy in (-14, -11, -8, 8, 11, 14):
            center = rgb(x, y + dy)
            rows.append(min(
                sum(abs(a - b) for a, b in zip(center, rgb(x - 6, y + dy))),
                sum(abs(a - b) for a, b in zip(center, rgb(x + 6, y + dy))),
            ))
        return sorted(rows)[2]
    scores = {x: score(x) for x in range(left, right)}
    peak = max(scores, key=scores.get)
    strength = scores[peak]
    if strength < 20:
        raise RuntimeError("No distinct native slider thumb found")
    low = high = peak
    while low > left and scores[low - 1] >= .90 * strength:
        low -= 1
    while high < right - 1 and scores[high + 1] >= .90 * strength:
        high += 1
    return (low + high) / 2


def thumb_fraction(rgb, bounds):
    # The 1x, 160dpi proof uses the Material slider's painted path, not
    # its outer 44px accessibility touch box. At the real 0/100 ends
    # photographed on this AVD the thumb is centered 12px in from each edge.
    # A single 5% step is >22px, far larger than the allowed error below.
    left, _, right, _ = bounds
    return (thumb_center(rgb, bounds) - left - 12) / (right - left - 24)


def video_seconds(nodes):
    # Ignore unrelated audio controls and accessibility descriptions.
    times = [m for node in nodes if node.get("package") == APP and
             (m := re.fullmatch(r"0:([0-4]\d) / 0:4[78]", node.get("text", "")))]
    return int(times[0][1]) if len(times) == 1 else -1


def video_scene(png, rows=(486, 500, 514)):
    # Inside the upper half of the 16:9 texture at the fixed 540x1200 size.
    # The status bar, progress control and text cannot satisfy this condition.
    sample = appearance_frame(png)
    pixels = [sample(x, y) for y in rows for x in range(60, 480, 6)]
    for label, expected in (("cyan", (19, 181, 199)), ("orange", (239, 116, 56))):
        hits = sum(max(abs(a - b) for a, b in zip(p, expected)) < 48 for p in pixels)
        if hits >= .90 * len(pixels):
            return label
    raise RuntimeError("Expected cyan or orange video scene not visible")


def main(serial, apk, out):
    if not re.fullmatch(r"emulator-\d{4,5}", serial):
        raise SystemExit("An isolated emulator is required")
    out.mkdir(parents=True, exist_ok=True)

    def adb(*args, timeout=30):
        return subprocess.check_output(["adb", "-s", serial, *args], stderr=subprocess.STDOUT, timeout=timeout)

    def sh(*args):
        return adb("shell", *args)

    recents = os.environ.get("EARHAVEN_ANDROID_RECENTS_PRIVACY_PROOF") == "true"
    if recents:
        import android_recents_privacy_smoke as recents_probe
        try:
            recents_probe.preflight(serial, adb, sh)
        except (OSError, RuntimeError, subprocess.SubprocessError):
            (out / "RECENTS-RESULT.json").write_text(
                '{"result":"BLOCKED","stage":"isolated-avd-preflight"}\n', encoding="ascii")
            raise SystemExit("Recents BLOCKED: isolated-avd-preflight") from None
    api29 = os.environ.get("EARHAVEN_ANDROID_API29_LOCALE_PROOF") == "true"
    expected_avd = "eh-locales-api29" if api29 else "eh-adaptive"
    if adb("emu", "avd", "name").decode().splitlines()[0].strip() != expected_avd:
        raise SystemExit("Refusing unexpected AVD")
    if api29:
        from android_api29_locale_smoke import calibrate_locale_before_install, check_target, prove_locales
        check_target(serial, sh)

        def locale_probe(*args):
            return adb("shell", *args, timeout=3)
    packages = sh("pm", "list", "packages", APP).strip()
    if b"package:" in packages or (api29 and packages):
        raise SystemExit("Refusing non-clean installation")

    backup = os.environ.get("EARHAVEN_ANDROID_BACKUP_PREVIEW_PROOF") == "true"
    if backup:
        from android_backup_preview_smoke import prepare as prepare_backup, prove as prove_backup
        prepare_backup(serial, apk, sh, APP, FIXTURE)
    eq = os.environ.get("EARHAVEN_ANDROID_PLAYER_EQ_PROOF") == "true"
    if eq:
        from android_player_eq_smoke import DURATION, prepare, prove
        music_index = prepare(serial, apk, sh)

    def layout(width, height, scale):
        sh("wm", "density", "160")
        sh("wm", "size", f"{width}x{height}")
        sh("settings", "put", "system", "font_scale", str(scale))

    last_ui = b""
    last_error = ""
    stage = "preflight"
    resumed = re.compile(rb"(?:topResumedActivity|mResumedActivity)[^\r\n]*")

    def resumed_package():
        activities = sh("dumpsys", "activity", "activities")
        lines = resumed.findall(activities)
        if not lines:
            return "unknown"
        return "earhaven" if any(b"com.earhaven.rebuild/.MainActivity" in line for line in lines) else "other"

    def snapshot():
        nonlocal last_ui
        if recents:
            # The system UI tree is used only in memory, never as an artifact.
            raw = adb("exec-out", "uiautomator", "dump", "/dev/stdout")
            begin = raw.find(b"<?xml ")
            end = raw.find(b"</hierarchy>", begin)
            if not 0 <= begin < end < 262_144 or b"<!DOCTYPE" in raw or b"<!ENTITY" in raw:
                raise RuntimeError("Fresh UI tree unavailable")
            raw = raw[begin:end + len(b"</hierarchy>")]
            return raw, list(ET.fromstring(raw).iter("node"))
        remote = "/sdcard/eh-native-ui.xml"
        reply = sh("uiautomator", "dump", remote)
        if not re.search(rb"dumped|hierarchy", reply, re.I):
            raise RuntimeError("Fresh UI tree unavailable")
        raw = adb("exec-out", "cat", remote)
        last_ui = raw[:262_144]
        return raw, list(ET.fromstring(raw).iter("node"))

    def box(node):
        match = BOUNDS.fullmatch(node.get("bounds", ""))
        return tuple(map(int, match.groups())) if match else None

    def find(nodes, label, package=APP, area=lambda b: True):
        items = []
        for node in nodes:
            b = box(node)
            if b and b[2] > b[0] and b[3] > b[1] and area(b) and node.get("package") == package:
                if label in (node.get("text"), node.get("content-desc")):
                    items.append(b)
        return items

    def wait(predicate, reason, seconds=38):
        nonlocal last_error
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                raw, nodes = snapshot()
                if predicate(nodes):
                    return raw, nodes
            except (RuntimeError, ET.ParseError, subprocess.SubprocessError) as error:
                last_error = type(error).__name__
            time.sleep(.6)
        raise RuntimeError(reason)

    def click(label, package=APP, last=False, area=lambda b: True):
        _, nodes = wait(lambda n: find(n, label, package, area), "Could not find " + label)
        boxes = find(nodes, label, package, area)
        bounds = max(boxes, key=lambda b: b[3]) if last else boxes[0]
        node = next(n for n in nodes if box(n) == bounds and n.get("package") == package
                    and label in (n.get("text"), n.get("content-desc")))
        parents = {child: parent for parent in nodes for child in parent}
        for _ in range(8):
            if node.get("clickable") == "true":
                if target := box(node):
                    if target[2] > target[0] and target[3] > target[1]:
                        bounds = target
                break
            node = parents.get(node)
            if node is None or node.get("package") != package:
                break
        x, y, right, bottom = bounds
        sh("input", "tap", str((x + right) // 2), str((y + bottom) // 2))

    def picker(nodes):
        return next((n.get("package") for n in nodes if "documentsui" in n.get("package", "").lower()), None)

    def choose(filename, video=False, *, saved=False, batch_companion=None, preview=False, expected_audio=None):
        if preview and (not backup or video or saved or batch_companion or filename not in ("QA-C05-A.txt", "QA-C05-B.txt")):
            raise ValueError("Expected one synthetic backup fixture")
        if saved and not video:
            raise ValueError("The saved picker is only for MP4")
        if batch_companion and (video or saved or filename == batch_companion):
            raise ValueError("A synthetic audio batch requires two distinct WAVs")
        if preview:
            click("Choose JSON file")
        else:
            click("Add audio")
            click("Add MP4 to library" if saved else "Open MP4 video" if video else "Choose files")
        if video and not saved:
            # Some Android versions route GET_CONTENT to the system photo picker.
            # Only take its Browse path; never select an unnamed thumbnail.
            def photos(n):
                return next((x.get("package") for x in n if x.get("package") in
                             ("com.google.android.providers.media.module", "com.android.providers.media.module")), None)

            _, tree = wait(lambda n: picker(n) or photos(n), "No recognized local video picker")
            if not picker(tree):
                package = photos(tree)
                def browse(n):
                    return next((t for t in ("Browse", "Browse…", "Browse...") if find(n, t, package)), None)
                if not browse(tree):
                    click("More options", package)
                _, tree = wait(browse, "Photo picker did not expose Browse")
                click(browse(tree), package)
        _, nodes = wait(picker, "The DocumentsUI activity did not appear")
        pkg = picker(nodes)
        if preview and pkg not in ("com.android.documentsui", "com.google.android.documentsui"):
            raise RuntimeError("Unexpected backup document picker")
        if saved:
            from android_saved_video_smoke import require_document_picker
            require_document_picker(sh("dumpsys", "activity", "activities"), pkg)

        def open_root(label):
            _, tree = snapshot()
            if not find(tree, "Open from", pkg):
                click("Show roots", pkg)
            drawer_left = lambda b: b[0] < 280 and b[3] > 105
            if not find(wait(lambda n: find(n, "Open from", pkg), "DocumentsUI roots did not open")[1],
                        label, pkg, drawer_left):
                return False
            click(label, pkg, area=drawer_left)
            wait(lambda n: not find(n, "Open from", pkg), "DocumentsUI roots did not close")
            return True

        def enter_fixture(nodes):
            if not find(nodes, FIXTURE, pkg):
                return False
            click(FIXTURE, pkg)
            wait(lambda n: find(n, filename, pkg), "Fixture is not visible through DocumentsUI")
            return True

        if not find(nodes, filename, pkg) and not enter_fixture(nodes):
            try:
                configured = open_root("Downloads")
                if not configured:
                    raise RuntimeError("Dedicated Downloads root was not offered")
                _, nodes = wait(lambda n: find(n, filename, pkg) or find(n, FIXTURE, pkg),
                                "Downloads does not show the indexed fixture", seconds=12)
                if not find(nodes, filename, pkg):
                    enter_fixture(nodes)
            except RuntimeError:
                # On system images that don't list raw folders in Downloads,
                # traverse the explicitly offered device root, like a person.
                product = sh("getprop", "ro.product.model").decode().strip()
                if not product or not open_root(product):
                    raise RuntimeError("Actual device-storage root was not offered")
                try:
                    wait(lambda n: find(n, "Download", pkg), "Device storage did not list Download", seconds=12)
                    click("Download", pkg)
                    _, nodes = wait(lambda n: find(n, FIXTURE, pkg), "Fixture folder is not visible in device Download")
                    enter_fixture(nodes)
                except RuntimeError:
                    if preview:
                        raise RuntimeError("Synthetic backup not found under local Download") from None
                    # Require an actual indexed view and a tap on the exact synthetic name.
                    if not open_root("Videos" if video else "Audio"):
                        raise RuntimeError("DocumentsUI did not show storage or a suitable media root")
                    wait(lambda n: find(n, filename, pkg) or find(n, FIXTURE, pkg),
                         "DocumentsUI could not find the indexed fixture", seconds=20)
                    _, nodes = snapshot()
                    if not find(nodes, filename, pkg):
                        enter_fixture(nodes)
        if batch_companion:
            _, multiple = wait(lambda n: find(n, filename, pkg) and find(n, batch_companion, pkg),
                               "Both synthetic documents must be visible in the same picker view")
            x, y, right, bottom = find(multiple, filename, pkg)[0]
            center = str((x + right) // 2), str((y + bottom) // 2)
            sh("input", "swipe", *center, *center, "900")
            wait(lambda n: find(n, "1 selected", pkg), "DocumentsUI did not enter multiselect")
            click(batch_companion, pkg)
            wait(lambda n: find(n, "2 selected", pkg), "DocumentsUI did not select the second WAV")

            def confirm_target(nodes):
                if not find(nodes, "2 selected", pkg):
                    return None
                # ACTION_OPEN on Android 15 calls this action Select, not Open.
                for label in ("Select", "SELECT", "Open", "OPEN"):
                    bounds = find(nodes, label, pkg)
                    if len(bounds) == 1:
                        return bounds[0]
                return None

            # Use the same UI tree for the count and the actual confirm button.
            _, confirmed = wait(confirm_target, "DocumentsUI did not show the two-document confirm action")
            x, y, right, bottom = confirm_target(confirmed)
            sh("input", "tap", str((x + right) // 2), str((y + bottom) // 2))
            wait(lambda n: not picker(n) and resumed_package() == "earhaven",
                 "Two-document picker did not return to EarHaven")
            return
        click(filename, pkg)
        _, nodes = wait(lambda n: not picker(n) or find(n, "Open", pkg),
                        "Selecting the file did not finish or display Open")
        if picker(nodes):
            click("Open", pkg)
        if preview:
            return pkg
        if saved:
            if not find(nodes, "Add audio"):
                _, nodes = wait(lambda n: not picker(n) and find(n, "Add audio"),
                                "Persistent video selection did not return to Library")
            return nodes
        expected = "Local video" if video else expected_audio or filename.removesuffix(".wav")
        wait(lambda n: not picker(n) and find(n, expected), "Selected file did not open")

    def capture(stage, expectation):
        raw, nodes = wait(expectation, "Missing UI state for " + stage)
        png = adb("exec-out", "screencap", "-p")
        if not png.startswith(PNG):
            raise RuntimeError("Native capture unavailable")
        (out / (stage + ".xml")).write_bytes(raw)
        (out / (stage + ".png")).write_bytes(png)
        (out / (stage + ".config")).write_bytes(
            sh("wm", "size") + sh("wm", "density") + sh("settings", "get", "system", "font_scale")
        )
        return nodes

    def tag_checked(nodes, name):
        parents = {child: parent for parent in nodes for child in parent}
        for node in nodes:
            if node.get("package") != APP or name not in (node.get("text"), node.get("content-desc")):
                continue
            for _ in range(7):
                if node.get("checkable") == "true":
                    return node.get("checked") == "true"
                node = parents.get(node)
                if node is None or node.get("package") != APP:
                    break
        return None

    def tag_proof():
        click("Edit tags for QA-Tide-A")
        wait(lambda n: find(n, "Track tags") and find(n, "Tag name"), "Tag editor did not load")
        click("Tag name")
        sh("input", "text", "QuietQA")
        sh("input", "keyevent", "66")
        click("Create tag")
        wait(lambda n: tag_checked(n, "QuietQA") is False, "New tag missing in actual editor")
        click("QuietQA")
        wait(lambda n: tag_checked(n, "QuietQA") is True, "Tag checkbox did not commit")
        click("Done")
        force_stop = sh("am", "force-stop", APP)
        start = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                   "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        if b"Status: ok" not in start:
            raise RuntimeError("Tag cold restart failed")
        click("Library", last=True)
        click("Edit tags for QA-Tide-A")
        capture("07-tag-cold-reopen", lambda n: tag_checked(n, "QuietQA") is True)
        click("Done")
        click("Edit tags for QA-Tide-B")
        wait(lambda n: tag_checked(n, "QuietQA") is False, "Second track's membership changed unexpectedly")
        click("Done")
        (out / "TAG-PASS.txt").write_text("Tag created and assigned through the native UI. Survived force-stop; other track unchanged.\n")

    def sleep_proof(title, upcoming):
        nonlocal stage

        def field(nodes, value):
            return next((n for n in nodes if n.get("package") == APP and
                         n.get("class") == "android.widget.EditText" and n.get("text") == value and
                         any(child.get("text") == "Minutes" for child in n.iter("node"))), None)

        def draft(nodes, value, enabled):
            # Compose's TextView stays enabled even when the actual clickable parent is disabled.
            return (field(nodes, value) is not None and find(nodes, "No timer set") and
                    not find(nodes, "Turn off timer") and any(
                        n.get("package") == APP and n.get("clickable") == "true" and
                        n.get("enabled") == enabled and any(c.get("text") == "Start timer" for c in n)
                        for n in nodes))

        def clock(nodes, prefix="", suffix=""):
            return next((60 * int(m[1]) + int(m[2]) for n in nodes if n.get("package") == APP
                         and (m := re.fullmatch(prefix + r"([0-2]):([0-5]\d)" + suffix, n.get("text", "")))), -1)

        def player(nodes, playing):
            labels = ("Now playing", "Pause") if playing else ("Paused", "Play")
            pos, left = clock(nodes), clock(nodes, "−")
            return (all(find(nodes, t) for t in (*labels, title, "Up next: " + upcoming)) and
                    pos > 0 and left > 0 and 119 <= pos + left <= 120)

        def focus(nodes, value):
            x, y, right, bottom = box(field(nodes, value))
            sh("input", "tap", str((x + right) // 2), str((y + bottom) // 2))

        stage = "sleep-invalid-181"
        sh("settings", "put", "system", "screen_off_timeout", "180000")
        click("Sleep timer")
        _, nodes = wait(lambda n: field(n, "") is not None, "Missing custom minutes field")
        focus(nodes, "")
        sh("input", "text", "181")
        sh("input", "keyevent", "66")  # IME Done may hide the keyboard but must not arm a timer.
        invalid = capture("08-sleep-181-disabled", lambda n: draft(n, "181", "false"))
        stage = "sleep-valid-1"
        focus(invalid, "181")
        sh("input", "keyevent", "123", "67", "67", "66")  # Move to end, delete twice, Done.
        capture("09-sleep-1-enabled", lambda n: draft(n, "1", "true"))
        stage = "sleep-start"
        click("Start timer")
        started = time.monotonic()
        armed = capture("10-sleep-armed", lambda n: player(n, True) and 42 <= clock(n, suffix=" remaining") <= 60)
        if abs(clock(armed, suffix=" remaining") + time.monotonic() - started - 60) > 4:
            raise RuntimeError("Initial countdown disagrees with a one-minute timer")
        target = clock(armed) + clock(armed, suffix=" remaining")
        if not 60 <= target < 118:
            raise RuntimeError("Insufficient playback before fixture EOF to prove timer expiry")
        stage = "sleep-counting"
        time.sleep(max(0, started + 50 - time.monotonic()))
        near = capture("11-sleep-counting", lambda n: player(n, True) and 1 <= clock(n, suffix=" remaining") <= 11)
        if clock(near) <= clock(armed) or abs(clock(near) + clock(near, suffix=" remaining") - target) > 3:
            raise RuntimeError("Transport and countdown did not advance together")
        stage = "sleep-expiry"
        time.sleep(max(0, started + 60 - time.monotonic()))

        def stopped(n):
            return (player(n, False) and any(x.get("package") == APP and x.get("text") == "Sleep timer" for x in n)
                    and clock(n, suffix=" remaining") == -1 and abs(clock(n) - target) <= 3)

        expired = capture("12-sleep-paused", stopped)
        elapsed = time.monotonic() - started
        if elapsed > 75:
            raise RuntimeError("Pause not confirmed within 75s of Start")
        stage = "sleep-stays-paused"
        time.sleep(3)
        capture("13-sleep-held", lambda n: stopped(n) and clock(n) == clock(expired))
        (out / "SLEEP-PASS.txt").write_text(
            f"Native custom 181 disabled, 1 enabled and explicitly started. {title} (120s) at "
            f"{clock(armed)}s -> {clock(near)}s -> {clock(expired)}s paused, observed +{elapsed:.1f}s. "
            f"Countdown {clock(armed, suffix=' remaining')}s -> {clock(near, suffix=' remaining')}s -> off. "
            "Foreground emulator UI only; no sound or lock-screen assertion.\n")

    def stage_video_fixtures():
        from video_fixtures import make_video_fixtures
        nonlocal stage
        stage = "video-fixtures"
        remote = "/sdcard/Download/" + FIXTURE + "/"
        with tempfile.TemporaryDirectory() as tmp:
            digests = make_video_fixtures(Path(tmp))
            for name, digest in digests.items():
                adb("push", str(Path(tmp) / name), remote + name)
                if sh("sha256sum", remote + name).decode().split()[0] != digest:
                    raise RuntimeError("Staged MP4 differed from its generated source")
                sh("am", "broadcast", "--user", "current", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                   "-d", "file:///storage/emulated/0/Download/" + FIXTURE + "/" + name)

        return remote, digests

    def video_proof(title, upcoming, remote, digests):
        nonlocal stage
        stage = "video-audio-baseline"
        # Restart the music queue normally in case a preceding timer proof
        # left little time on the original 120-second WAV.
        click(upcoming, area=left)
        wait(lambda n: find(n, upcoming, area=right), "Second audio selection did not commit")
        click(title, area=left)
        wait(wide, "Music queue did not restart")
        layout(540, 1200, 1.0)
        bottom = lambda b: b[1] > 850

        def mini(n, playing):
            return (not find(n, "Local video") and find(n, "Clear search") and find(n, title, area=bottom)
                    and find(n, "Pause" if playing else "Play", area=bottom)
                    and not find(n, "Play" if playing else "Pause", area=bottom))

        _, nodes = wait(lambda n: mini(n, True) or mini(n, False), "Missing previous music queue")
        if not mini(nodes, True):
            click("Play", area=bottom)
        capture("video-00-music-playing", lambda n: mini(n, True))

        def clip(n, playing):
            return (all(find(n, label) for label in ("Local video", "Close video", "Playback position",
                                                      "Pause" if playing else "Play"))
                    and not find(n, "Play" if playing else "Pause") and not picker(n))

        stage = "video-system-picker"
        choose("QA-Film.mp4", video=True)
        stage = "video-no-autoplay"
        ready = lambda n: clip(n, False) and video_seconds(n) == 0
        capture("video-01-ready", ready)
        time.sleep(3)
        capture("video-02-held", ready)
        stage = "video-explicit-play"
        click("Play")
        first = capture("video-03-playing", lambda n: clip(n, True) and 1 <= video_seconds(n) <= 30)
        start = video_seconds(first)
        scene = video_scene((out / "video-03-playing.png").read_bytes())
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            time.sleep(.4)
            frame = adb("exec-out", "screencap", "-p")
            after = video_scene(frame)
            if scene != after:
                (out / "video-04-cut.png").write_bytes(frame)
                break
        else:
            raise RuntimeError("Video did not visibly cross its cyan/orange cut")
        last = capture("video-05-advanced", lambda n: clip(n, True) and start + 2 <= video_seconds(n) <= 46)

        stage = "video-close-while-playing"
        click("Close video")
        capture("video-06-queue-paused", lambda n: mini(n, False))
        click("Listen", last=True)

        def parked(n):
            return all(find(n, t) for t in (title, "Play", "Paused", "Up next: " + upcoming))

        def clock(n):
            times = [x.get("text") for x in n if x.get("package") == APP and
                     re.fullmatch(r"[01]:[0-5]\d", x.get("text", ""))]
            return times[0] if len(times) == 1 else None

        original = capture("video-07-audio", lambda n: parked(n) and clock(n))
        time.sleep(3)
        capture("video-08-still-paused", lambda n: parked(n) and clock(n) == clock(original))
        stage = "video-no-audio-track"
        click("Minimize to library")
        choose("QA-Mute.mp4", video=True)
        error = "Cannot play this MP4. Choose a video with sound in a format supported by this device."
        capture("video-09-rejected", lambda n: find(n, error) and find(n, "Close video")
                and not any(find(n, t) for t in ("Play", "Pause", "Playback position")))
        click("Close video")
        wait(lambda n: mini(n, False), "Silent video changed previous audio state")
        for name, digest in digests.items():
            if sh("sha256sum", remote + name).decode().split()[0] != digest:
                raise RuntimeError("Video selection modified its public input")
        (out / "VIDEO-PASS.txt").write_text(
            f"System picker: H.264/AAC held at zero, Play advanced {start}s -> {video_seconds(last)}s, "
            f"visible cut {scene} -> {after}. Closing while playing left {title} paused at {clock(original)}, "
            f"with {upcoming} next. No-audio control rejected. Public MP4 files unchanged: {digests}.\n"
            "Foreground emulator UI and picture only. Not headphone output, background, or Recents privacy.\n")

    def appearance_proof():
        nonlocal stage
        themes = ("Mist", "Record Room", "Minimal")
        palettes = ("Pine Mist", "Deep Tide", "Amber Room", "Dusk Iris", "Graphite", "Coral")
        controls = ("Frost strength", "Edge highlight")
        switch = "Frosted panels"

        def checked(nodes, label):
            return tag_checked(nodes, label)  # same Compose checkable ancestor as the tag editor

        def selected(nodes, choices, active):
            return all(checked(nodes, choice) is (choice == active) for choice in choices)

        def slider(nodes, label):
            for n in nodes:
                if (n.get("package") == APP and n.get("class") in ("android.widget.SeekBar", "android.widget.ProgressBar")
                        and any(c.get("content-desc") == label for c in n.iter("node"))):
                    return n
            return None

        def glass(nodes, enabled):
            return checked(nodes, switch) is enabled and all(
                (node := slider(nodes, label)) is not None and (node.get("enabled") == "true") == enabled
                and box(node) for label in controls
            )

        def settings():
            click("Settings", last=True)
            wait(lambda n: find(n, "Theme style") and find(n, "Color palette"),
                 "Settings appearance controls are missing")

        def frame():
            return appearance_frame(adb("exec-out", "screencap", "-p"))

        def background():
            rgb = frame()
            # No headings, controls, nav or status icons in these outer margins.
            return [rgb(x, y) for y in range(150, 850, 10) for x in (6, 12, 530, 535)]

        def choose(label, options):
            click(label)
            return wait(lambda n: selected(n, options, label), "Incorrect radio selection for " + label)[1]

        def shot(name, theme, palette):
            return capture(name, lambda n: selected(n, themes, theme) and selected(n, palettes, palette)
                           and glass(n, True))

        def positions(nodes):
            rgb = frame()
            return tuple(thumb_fraction(rgb, box(slider(nodes, label))) for label in controls)

        def panel_background(nodes):
            rgb = frame()
            left, top, right, _ = box(slider(nodes, controls[0]))
            return [rgb(x, y) for x in range(left + (right - left) // 3, right - 60, 5)
                    for y in range(top - 16, top - 7, 2)]

        def verify_levels(actual, expected):
            if any(abs(a - b) >= .024 for a, b in zip(actual, expected)):
                raise RuntimeError(f"Native glass slider levels {actual} do not match {expected}")

        def move(nodes, label, to_end):
            left, top, right, bottom = box(slider(nodes, label))
            # Slider semantics include an outer touch region. A tap at the
            # edge needn't hit the track; drag from the actual native thumb.
            rgb = frame()
            before = thumb_fraction(rgb, (left, top, right, bottom))
            start = round(thumb_center(rgb, (left, top, right, bottom)))
            y = (top + bottom) // 2
            end = min(538, right + 14) if to_end else max(1, left - 14)
            sh("input", "swipe", str(start), str(y), str(end), str(y), "650")
            want = 1.0 if to_end else 0.0
            last = before

            def reached(tree):
                nonlocal last
                if not glass(tree, True):
                    return False
                bounds = box(slider(tree, label))
                last = thumb_fraction(frame(), bounds)
                return abs(last - want) < .024

            try:
                return wait(reached, "Glass slider did not settle at its endpoint", seconds=13)[1]
            except RuntimeError as exc:
                raise RuntimeError(
                    f"{label} gesture {start},{y} to {end},{y}: expected {want:.2f}, observed {last:.3f}"
                ) from exc

        stage = "appearance-settings"
        layout(540, 1200, 1.0)
        settings()
        shot("appearance-01-mist-pine", "Mist", "Pine Mist")
        stage = "appearance-six-palettes"
        washes = {}
        for label in palettes:
            choose(label, palettes)
            washes[label] = background()
        min_palette_delta = min(rgb_change(a, b) for i, a in enumerate(washes.values())
                                for b in list(washes.values())[i + 1:])
        if min_palette_delta < 0.7:
            raise RuntimeError(f"Palette change did not render six different backgrounds: {min_palette_delta:.2f}")

        stage = "appearance-three-themes"
        choose("Amber Room", palettes)
        choose("Record Room", themes)
        shot("appearance-02-record-amber", "Record Room", "Amber Room")
        record = background()
        choose("Minimal", themes)
        minimal = background()
        amber = washes["Amber Room"]
        min_theme_delta = min(rgb_change(amber, record), rgb_change(amber, minimal), rgb_change(record, minimal))
        if min_theme_delta < 0.7:
            raise RuntimeError(f"Theme change did not render three different backgrounds: {min_theme_delta:.2f}")
        choose("Graphite", palettes)
        nodes = shot("appearance-03-minimal-graphite", "Minimal", "Graphite")
        stage = "appearance-independent-levels"
        verify_levels(positions(nodes), (.60, .45))
        nodes = move(nodes, controls[0], False)
        verify_levels(positions(nodes), (0., .45))
        nodes = move(nodes, controls[1], True)
        verify_levels(positions(nodes), (0., 1.))
        nodes = shot("appearance-04-glass-zero-frost", "Minimal", "Graphite")
        translucent = panel_background(nodes)
        stage = "appearance-glass-off"
        click(switch)
        nodes = capture("appearance-05-glass-off", lambda n: glass(n, False))
        verify_levels(positions(nodes), (0., 1.))
        panel_delta = rgb_change(translucent, panel_background(nodes))
        if panel_delta < 0.7:
            raise RuntimeError(f"Off did not change the actual glass panel pixels: {panel_delta:.2f}")

        stage = "appearance-cold-reopen"
        sh("am", "force-stop", APP)
        launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                    "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        if b"Status: ok" not in launch:
            raise RuntimeError("Appearance cold restart failed")
        settings()
        nodes = capture("appearance-06-cold-reopen-off", lambda n: selected(n, themes, "Minimal")
                        and selected(n, palettes, "Graphite") and glass(n, False))
        verify_levels(positions(nodes), (0., 1.))
        click(switch)
        nodes = shot("appearance-07-glass-on-retained", "Minimal", "Graphite")
        verify_levels(positions(nodes), (0., 1.))
        if rgb_change(translucent, panel_background(nodes)) > 0.7:
            raise RuntimeError("Re-enabled glass does not restore the original panel appearance")

        stage = "appearance-glass-reset"
        click("Reset glass effects")
        nodes = shot("appearance-08-reset-only-glass", "Minimal", "Graphite")
        verify_levels(positions(nodes), (.60, .45))
        choose("Mist", themes)
        choose("Pine Mist", palettes)
        layout(1280, 900, 1.0)
        (out / "APPEARANCE-PASS.txt").write_text(
            "Actual API 35 emulator Settings: all three themes and six palettes selected through normal UI. "
            f"Min. mean RGB delta (per channel): palettes {min_palette_delta:.2f}, fixed-palette themes "
            f"{min_theme_delta:.2f}, glass panel on/off {panel_delta:.2f}.\n"
            "Frost 0% and highlight 100% independent, retained while off, after cold restart and re-enable. "
            "Reset restored 60%/45% and preserved current theme/palette. Native screenshots, single "
            "window size and system appearance as provided by AVD; no optical-refraction or WCAG claim.\n")

    try:
        (out / "target.txt").write_bytes(sh("getprop", "ro.build.version.sdk") + sh("getprop", "ro.build.id"))
        (out / "apk-sha256.txt").write_text(hashlib.sha256(apk.read_bytes()).hexdigest() + "\n")
        if api29:
            stage = "api29-preinstall-calibration"
            calibration = calibrate_locale_before_install(out, locale_probe)
        adb("install", "-t", str(apk.resolve()))
        sh("input", "keyevent", "82")
        sh("settings", "put", "system", "accelerometer_rotation", "0")
        sh("settings", "put", "system", "user_rotation", "0")
        if api29:
            stage = "api29-locales-standalone"
            prove_locales(out, calibration=calibration, sh=sh, probe=locale_probe,
                          layout=layout, wait=wait, click=click, capture=capture,
                          find=find, box=box, snapshot=snapshot, resumed_package=resumed_package,
                          appearance_frame=appearance_frame)
            return
        if recents:
            recents_probe.prove(out, adb=adb, sh=sh, layout=layout, wait=wait, click=click,
                                choose=choose, snap=snapshot, box=box, find=find,
                                appearance_frame=appearance_frame, folder=FIXTURE, apk=apk)
            return
        if os.environ.get("EARHAVEN_ANDROID_EDITORIAL_PREVIEW") == "true":
            stage = "editorial-preview-standalone"
            from android_editorial_preview import prove_editorial
            prove_editorial(out, adb=adb, sh=sh, layout=layout, wait=wait, click=click, capture=capture,
                            find=find, box=box, choose=choose, resumed_package=resumed_package,
                            appearance_frame=appearance_frame, folder=FIXTURE)
            return
        if os.environ.get("EARHAVEN_ANDROID_APP_VOLUME_PROOF") == "true":
            stage = "app-volume-standalone"
            from android_app_volume_smoke import app_volume_proof
            app_volume_proof(out, adb=adb, sh=sh, layout=layout, wait=wait, click=click, capture=capture,
                             find=find, box=box, resumed_package=resumed_package, appearance_frame=appearance_frame,
                             thumb_center=thumb_center, thumb_fraction=thumb_fraction)
            return
        if os.environ.get("EARHAVEN_ANDROID_HOME_GLASS_PROOF") == "true":
            stage = "home-glass-standalone"
            from android_home_glass_smoke import home_glass_proof
            home_glass_proof(out, sh=sh, layout=layout, wait=wait, click=click, capture=capture,
                             find=find, box=box, tag_checked=tag_checked, resumed_package=resumed_package,
                             appearance_frame=appearance_frame)
            return
        with tempfile.TemporaryDirectory() as tmp:
            dest = "/sdcard/Download/" + FIXTURE
            sh("mkdir", "-p", dest)
            wav_hashes = {}
            for label, pitch in [("A", 330), ("B", 440)]:
                sample = Path(tmp) / f"QA-Tide-{label}.wav"
                tone(sample, pitch, DURATION if eq else 120)
                remote = dest + "/" + sample.name
                adb("push", str(sample), remote)
                digest = hashlib.sha256(sample.read_bytes()).hexdigest()
                if sh("sha256sum", remote).decode().split()[0] != digest:
                    raise RuntimeError("Synthetic WAV bytes were not staged in public emulator storage")
                wav_hashes[remote] = digest
                # Waits for the broadcast; DocumentsUI still discovers and grants
                # access through the unmodified public system picker UI.
                sh("am", "broadcast", "--user", "current",
                   "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                   "-d", "file:///storage/emulated/0/Download/" + FIXTURE + "/" + sample.name)
        if backup:
            layout(540, 1200, 1.0)
        else:
            layout(1280, 900, 1.0)
        stage = "launch"
        launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                    "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        (out / "launch.txt").write_bytes(launch[-4096:])
        if b"Status: ok" not in launch or b"Error:" in launch or b"Exception" in launch:
            raise RuntimeError("Launcher did not report a successful start")
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            if resumed_package() == "earhaven":
                break
            time.sleep(1)
        else:
            raise RuntimeError("App did not become the resumed activity")
        if os.environ.get("EARHAVEN_ANDROID_APPEARANCE_PROOF") == "true":
            appearance_proof()
            if os.environ.get("GITHUB_ACTIONS") == "true":
                from android_glass_large import prove as prove_glass_large
                try:
                    prove_glass_large(out, serial=serial, adb=adb, sh=sh, layout=layout, wait=wait,
                                      box=box, resumed_package=resumed_package, appearance_frame=appearance_frame,
                                      thumb_center=thumb_center, thumb_fraction=thumb_fraction)
                finally:
                    last_ui = b""  # Do not export any of the supplementary Settings trees.
        stage = "open-library"
        click("Library", last=True)
        if not backup:
            capture("01-wide-empty", lambda n: find(n, "Choose a track to open the player."))
        stage = "system-file-picker"
        if backup:
            # The product intentionally opens a single picked track for playback.
            # Select two in one real DocumentsUI request to populate an idle library.
            stage = "backup-batch-selection"
            choose("QA-Tide-A.wav", batch_companion="QA-Tide-B.wav")
            stage = "backup-batch-report"
            wait(lambda n: all(len(find(n, label)) == 1 for label in (
                     "Import results", "Added: 2 · Already in library: 0 · Failed: 0", "Done"))
                 and not any(find(n, label) for label in (
                     "Of those added, available for this session only: 1",
                     "Of those added, available for this session only: 2",
                     "Pause", "Open player", "Minimize to library"))
                 and resumed_package() == "earhaven",
                 "The two-document import did not produce a retained, idle Library report")
            click("Done")
            wait(lambda n: not find(n, "Import results") and find(n, "Search library"),
                 "Batch report did not dismiss back to Library")
            stage = "backup-preview"
            prove_backup(wav_hashes, out, app=APP, fixture=FIXTURE, adb=adb, sh=sh, wait=wait, click=click,
                         find=find, snapshot=snapshot, choose=choose, resumed_package=resumed_package,
                         appearance_frame=appearance_frame)
            return
        choose("QA-Tide-A.wav")
        choose("QA-Tide-B.wav")
        if os.environ.get("EARHAVEN_ANDROID_TAG_PROOF") == "true":
            stage = "tag-editor-and-cold-reopen"
            tag_proof()
            stage = "compact-tags"
            layout(360, 900, 1.0)
            more, editor = "More options for QA-Tide-A", "Edit tags for QA-Tide-A"

            def compact(n):
                return (find(n, "Search library") and find(n, "QA-Tide-A") and find(n, "QA-Tide-B")
                        and not find(n, editor) and not find(n, "Track tags")
                        and len(find(n, more, area=lambda b: 260 <= b[0] < b[2] <= 360)) == 1)

            capture("08-compact-library", compact)
            frame = (out / "08-compact-library.png").read_bytes()
            if struct.unpack(">II", frame[16:24]) != (360, 900):
                raise RuntimeError("Compact Library did not reach the requested width")
            click(more)
            click(editor)
            capture("09-compact-tag-entry", lambda n: find(n, "Track tags") and tag_checked(n, "QuietQA") is True)
            click("Done")
            wait(compact, "Compact tag dismissal did not return to the two tracks")
            layout(1280, 900, 1.0)
            wait(lambda n: find(n, editor, area=lambda b: b[0] > 640) and find(n, "Search library"),
                 "Wide Library did not restore its inline tag action")
        stage = "search-and-play"
        click("Search library")
        sh("input", "text", "QA-Tide")
        wait(lambda n: find(n, "Clear search"), "The real search field did not apply the query")
        sh("input", "keyevent", "66")  # IME search, no global Back
        left = lambda b: b[0] < 640
        right = lambda b: b[0] > 640
        _, nodes = wait(lambda n: all(find(n, t, area=left) for t in ("QA-Tide-A", "QA-Tide-B")),
                        "Both imported tracks must be visible in the filtered left pane")
        first, second = sorted(("QA-Tide-A", "QA-Tide-B"), key=lambda t: find(nodes, t, area=left)[0][1])
        click(second, area=left)
        wait(lambda n: find(n, second, area=right) and find(n, "Open player", area=right),
             "Selecting the second result left the expected wide Library")
        click(first, area=left)
        def wide(n):
            return (find(n, "Clear search") and find(n, first, area=right) and
                    find(n, "Open player", area=right) and find(n, "Up next: " + second, area=right))
        capture("02-wide-selected", wide)
        click("Open player", area=right)
        capture("03-explicit-full-player", lambda n: find(n, "Minimize to library")
                and not any(find(n, tab) for tab in ("Listen", "Library", "Settings")))
        if eq:
            stage = "player-equalizer"
            prove(first, second, out, music_index, wav_hashes, sh=sh, layout=layout, wait=wait, click=click,
                  capture=capture, find=find, box=box, checked=tag_checked, resumed_package=resumed_package,
                  appearance_frame=appearance_frame, thumb_center=thumb_center)
            return
        if os.environ.get("EARHAVEN_ANDROID_SLEEP_PROOF") == "true":
            sleep_proof(first, second)
            stage = "return-from-player"
        click("Minimize to library")
        wait(wide, "Returned Library lost the filtered queue")
        def narrow(n):
            return (find(n, "Clear search") and find(n, first, area=lambda b: b[1] > 650) and not find(n, "Open player"))
        layout(480, 900, 1.0)
        capture("04-narrow", narrow)
        layout(1280, 900, 2.0)
        capture("05-wide-large-text", narrow)
        layout(1280, 900, 1.0)
        capture("06-wide-returned", wide)
        if os.environ.get("EARHAVEN_ANDROID_PLAYER_LAYOUT_PROOF") == "true":
            stage = "player-layouts"
            remote, digests = stage_video_fixtures()
            from android_player_layout_smoke import player_layout_proof
            player_layout_proof(first, second, out, adb=adb, sh=sh, layout=layout, wait=wait,
                                click=click, capture=capture, find=find, box=box, choose=choose,
                                tag_checked=tag_checked, video_seconds=video_seconds,
                                appearance_frame=appearance_frame, thumb_fraction=thumb_fraction,
                                fixture_folder=FIXTURE)
            for name, digest in digests.items():
                if sh("sha256sum", remote + name).decode().split()[0] != digest:
                    raise RuntimeError("Player layout proof changed a synthetic video input")

        temporary_video = os.environ.get("EARHAVEN_ANDROID_VIDEO_PROOF") == "true"
        saved_video = os.environ.get("EARHAVEN_ANDROID_SAVED_VIDEO_PROOF") == "true"
        if temporary_video or saved_video:
            remote, digests = stage_video_fixtures()
        if temporary_video:
            video_proof(first, second, remote, digests)
        if saved_video:
            stage = "saved-video"
            from android_saved_video_smoke import saved_video_proof
            saved_video_proof(first, second, out, adb=adb, sh=sh, layout=layout, wait=wait,
                              click=click, capture=capture, find=find, choose=choose, wide=wide,
                              video_scene=video_scene)
            for name, digest in digests.items():
                if sh("sha256sum", remote + name).decode().split()[0] != digest:
                    raise RuntimeError("Library video proof changed a synthetic input")
            (out / "SAVED-VIDEO-PASS.txt").write_text(
                "System document picker, retained MP4, Watch/Listen, cold reopen and negative control "
                f"verified by foreground UI, clock and native pixels. Public inputs unchanged: {digests}.\n"
                "No audible output, UUID inspection, reboot, revocation, background or physical-device proof.\n")
        if os.environ.get("EARHAVEN_ANDROID_LOCALE_PROOF") == "true":
            stage = "language-picker"
            from android_locale_smoke import locale_proof
            locale_proof(first, second, out, sh=sh, layout=layout, wait=wait,
                         click=click, capture=capture, find=find, box=box)
        # Add resize/rotation-shaped windows only to the standalone adaptive proof.
        # Other lanes depend on the existing fixture, picker order and clock.
        requested = {key for key, value in os.environ.items()
                     if key.startswith("EARHAVEN_ANDROID_") and value == "true"}
        if requested == {"EARHAVEN_ANDROID_ADAPTIVE_REQUESTED"}:
            stage = "window-size-matrix"
            from android_window_sizes import prove as prove_windows
            prove_windows(out, first, second, adb=adb, sh=sh, layout=layout, wait=wait, click=click,
                          find=find, box=box, resumed_package=resumed_package, appearance_frame=appearance_frame)
            for remote, digest in wav_hashes.items():
                if sh("sha256sum", remote).decode().split()[0] != digest:
                    raise RuntimeError("Resize proof changed a synthetic input")
        (out / "PASS.txt").write_text("Actual selector, UI tree and native captures on isolated emulator. No sound or split-screen assertion.\n")
    except Exception as exc:
        if recents:
            (out / "RECENTS-RESULT.json").write_text(
                '{"result":"BLOCKED","stage":"prepare-clean-emulator"}\n', encoding="ascii")
            raise SystemExit("Recents BLOCKED: prepare-clean-emulator") from None
        if backup:
            # Don't collect document picker XML, logcat, filenames or provider URIs on failure.
            reason = str(exc) if type(exc) is RuntimeError else type(exc).__name__
            reason = reason if "QA-" not in reason and "://" not in reason else type(exc).__name__
            (out / "FAIL.txt").write_text(f"{stage}: {reason}\n")
            raise SystemExit(f"{stage}: {reason}") from None
        (out / "FAIL.txt").write_text(f"{stage}: {exc}\n", encoding="utf-8")
        try:
            (out / "foreground.txt").write_text(
                f"{resumed_package()}\nlast-ui-probe: {last_error or 'none'}\n", encoding="utf-8"
            )
        except (OSError, subprocess.SubprocessError):
            pass
        if last_ui:
            (out / "failure-ui.xml").write_bytes(last_ui)
        for name, args in [
            ("failure-only.png", ("exec-out", "screencap", "-p")),
            ("failure-crash.txt", ("logcat", "-b", "crash", "-d", "-t", "70", "-v", "brief")),
        ]:
            try:
                (out / name).write_bytes(adb(*args)[:2_097_152])
            except (OSError, subprocess.SubprocessError):
                pass
        raise


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("usage: android_adaptive_smoke.py emulator-NNNN app-debug.apk output-dir")
    main(sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3]))
