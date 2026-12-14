#!/usr/bin/env python3
"""Use only an isolated AVD. No model injection, app-private fixtures or accessibility bypass."""
import hashlib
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

    def snapshot():
        remote = "/sdcard/eh-native-ui.xml"
        reply = sh("uiautomator", "dump", remote)
        if not re.search(rb"dumped|hierarchy", reply, re.I):
            raise RuntimeError("Fresh UI tree unavailable")
        raw = adb("exec-out", "cat", remote)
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
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                raw, nodes = snapshot()
                if predicate(nodes):
                    return raw, nodes
            except (RuntimeError, ET.ParseError, subprocess.SubprocessError):
                pass
            time.sleep(.6)
        raise RuntimeError(reason)

    def click(label, package=APP, last=False, area=lambda b: True):
        _, nodes = wait(lambda n: find(n, label, package, area), "Could not find " + label)
        boxes = find(nodes, label, package, area)
        x, y, right, bottom = max(boxes, key=lambda b: b[3]) if last else boxes[0]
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
                if not find(nodes, "Downloads", pkg):
                    click("Show roots", pkg)
                click("Downloads", pkg)
            click(FIXTURE, pkg)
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
        sh("am", "start", "-W", "-n", APP + "/.MainActivity")
        click("Library", last=True)
        capture("01-wide-empty", lambda n: find(n, "Choose a track to open the player."))
        choose("QA-Tide-A.wav")
        choose("QA-Tide-B.wav")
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
        capture("03-explicit-full-player", lambda n: find(n, "Minimize to library") and not find(n, "Open player"))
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
        (out / "FAIL.txt").write_text(str(exc) + "\n")
        try:
            (out / "failure-only.png").write_bytes(adb("exec-out", "screencap", "-p"))
        except (OSError, subprocess.SubprocessError):
            pass
        raise


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("usage: android_adaptive_smoke.py emulator-NNNN app-debug.apk output-dir")
    main(sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3]))
