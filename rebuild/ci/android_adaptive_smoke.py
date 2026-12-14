#!/usr/bin/env python3
"""Use only an isolated AVD. No model injection, app-private fixtures or accessibility bypass."""
import hashlib
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from xml.etree import ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "qa"))
from make_fixtures import tone

APP = "com.earhaven.rebuild"
FIXTURE = "EH-Adaptive-QA"
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
PNG = b"\x89PNG\r\n\x1a\n"


def main(serial, apk, out):
    if not re.fullmatch(r"emulator-\d{4,5}", serial):
        raise SystemExit("An isolated emulator is required")
    out.mkdir(parents=True, exist_ok=True)

    def adb(*args):
        return subprocess.check_output(["adb", "-s", serial, *args], stderr=subprocess.STDOUT, timeout=30)

    def sh(*args):
        return adb("shell", *args)

    if adb("emu", "avd", "name").decode().splitlines()[0].strip() != "eh-adaptive":
        raise SystemExit("Refusing emulator other than eh-adaptive")
    if b"package:" in sh("pm", "list", "packages", APP):
        raise SystemExit("Refusing non-clean installation")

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

    def choose(filename):
        click("Add audio")
        click("Choose files")
        _, nodes = wait(picker, "The DocumentsUI activity did not appear")
        pkg = picker(nodes)
        if not find(nodes, filename, pkg):
            if not find(nodes, FIXTURE, pkg):
                if not find(nodes, "Open from", pkg):
                    click("Show roots", pkg)
                product = sh("getprop", "ro.product.model").decode().strip()
                if not product:
                    raise RuntimeError("No disposable device storage label")
                wait(lambda n: find(n, "Open from", pkg) and find(n, product, pkg),
                     "Actual device-storage root was not offered")
                click(product, pkg)
                wait(lambda n: not find(n, "Open from", pkg) and find(n, "Download", pkg),
                     "DocumentsUI did not open device storage")
                click("Download", pkg)
                wait(lambda n: find(n, FIXTURE, pkg), "Fixture folder is not visible in device Download")
            click(FIXTURE, pkg)
            wait(lambda n: find(n, filename, pkg), "Fixture WAV is not visible through DocumentsUI")
        click(filename, pkg)
        _, nodes = wait(lambda n: not picker(n) or find(n, "Open", pkg),
                        "Selecting the file did not finish or display Open")
        if picker(nodes):
            click("Open", pkg)
        wait(lambda n: not picker(n) and find(n, filename.removesuffix(".wav")),
             "Imported file did not appear")

    def capture(stage, expectation):
        raw, _ = wait(expectation, "Missing UI state for " + stage)
        png = adb("exec-out", "screencap", "-p")
        if not png.startswith(PNG):
            raise RuntimeError("Native capture unavailable")
        (out / (stage + ".xml")).write_bytes(raw)
        (out / (stage + ".png")).write_bytes(png)
        (out / (stage + ".config")).write_bytes(
            sh("wm", "size") + sh("wm", "density") + sh("settings", "get", "system", "font_scale")
        )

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

    try:
        (out / "target.txt").write_bytes(sh("getprop", "ro.build.version.sdk") + sh("getprop", "ro.build.id"))
        (out / "apk-sha256.txt").write_text(hashlib.sha256(apk.read_bytes()).hexdigest() + "\n")
        adb("install", "-t", str(apk.resolve()))
        sh("input", "keyevent", "82")
        sh("settings", "put", "system", "accelerometer_rotation", "0")
        sh("settings", "put", "system", "user_rotation", "0")
        with tempfile.TemporaryDirectory() as tmp:
            dest = "/sdcard/Download/" + FIXTURE
            sh("mkdir", "-p", dest)
            for label, pitch in [("A", 330), ("B", 440)]:
                sample = Path(tmp) / f"QA-Tide-{label}.wav"
                tone(sample, pitch, 120)
                adb("push", str(sample), dest + "/" + sample.name)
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
        stage = "open-library"
        click("Library", last=True)
        capture("01-wide-empty", lambda n: find(n, "Choose a track to open the player."))
        stage = "system-file-picker"
        choose("QA-Tide-A.wav")
        choose("QA-Tide-B.wav")
        if os.environ.get("EARHAVEN_ANDROID_TAG_PROOF") == "true":
            stage = "tag-editor-and-cold-reopen"
            tag_proof()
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
        (out / "PASS.txt").write_text("Actual selector, UI tree and native captures on isolated emulator. No sound or split-screen assertion.\n")
    except Exception as exc:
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
