"""First launch and cold relaunch of one unmodified Release on one fresh iOS 16.0 simulator."""

import hashlib
import json
import math
from pathlib import Path
import plistlib
import re
import shutil
import sys
import tempfile
import time

import probe
from probe import require

TREE = "a48158c246a2b6a244da3b7f8f528797b3284fca"
BUNDLE = "com.earhaven.rebuild"
MINIMUM = "rebuild/ci/check_ios_minimum.py"
BACKGROUND = "rebuild/ci/check_background.py"
OCR = "rebuild/ci/ios_editorial_visual_ocr.swift"
CHECKS = {
    MINIMUM: "f54e950c992e5cd1ec483828d4b00bf862ecf7ae",
    BACKGROUND: "bab81fb27da7a4baad0b2582043bac327217263b",
    OCR: "e7fca3c2402d1e5cac3653a127d0c393d5cd1526",
}
SIZE = [1170, 2532]  # iPhone 14, portrait, unscaled.


def digest(path, cap):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= cap, "bad-output")
    with path.open("rb") as source:
        h = hashlib.sha256()
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            h.update(chunk)
        return h.hexdigest()


def home_visible(raw):
    # Match native pixels from the shipped en-US strings; never accessibility values,
    # test overlays, file names or a made-up success marker inside the app.
    data = json.loads(raw)
    require(data["dimensions"] == SIZE, "wrong-screen-size")
    rows = data["lines"]["home"]
    require(isinstance(rows, list) and len(rows) <= 12, "invalid-ocr")
    lines = []
    for row in rows:
        box, confidence = row["edges"], row["confidence"]
        require(len(box) == 4 and all(math.isfinite(n) for n in box) and
                math.isfinite(confidence) and 0 <= confidence <= 1, "invalid-ocr")
        if confidence >= 0.50:
            lines.append((box[1], box[0], re.sub(r"[^a-z0-9]", "", row["text"].lower())))
    text = "".join(line[2] for line in sorted(lines))
    return re.search(r"aquieterplacetolisten.*importaudioormp4", text) is not None


def launch(device, work, label, previous_pid):
    raw = probe.sim("launch", device, BUNDLE, "-AppleLanguages", '("en-US")', "-AppleLocale", "en_US",
                    timeout=75)
    match = re.fullmatch(re.escape(BUNDLE) + r": ([1-9]\d{0,8})", raw.decode().strip())
    require(match and match[1] != previous_pid, "unconfirmed-new-process")
    image = work / (label + ".png")
    # Observe one launch with a bounded first-paint wait. Never relaunch on failure.
    deadline = time.monotonic() + 80
    for index in range(4):
        if time.monotonic() >= deadline:
            break
        time.sleep(4)
        shot = work / f"{label}-{index}.png"
        probe.sim("io", device, "screenshot", str(shot), timeout=25)
        sha = digest(shot, 16 * 1024**2)
        if home_visible(probe.command([work / "vision", shot, work / "crop.json"], 35)):
            shot.rename(image)
            # A dead/unknown application or a stale home image alone cannot pass.
            probe.sim("terminate", device, BUNDLE, timeout=35)
            return match[1], sha
    raise probe.Blocked("release-home-not-visible")


def build(work, receipt):
    receipt["app_stage"] = "resolved-settings"
    # Copy the pinned tree without injecting any QA hooks or editing the project.
    shutil.copytree("rebuild/ios", work / "ios")
    derived = work / "derived"
    args = ["xcrun", "xcodebuild", "-project", work / "ios/EarHaven.xcodeproj", "-scheme", "EarHaven",
            "-configuration", "Release", "-destination", "generic/platform=iOS Simulator",
            "-derivedDataPath", derived, "-jobs", "2", "ARCHS=arm64", "CODE_SIGNING_ALLOWED=NO"]
    settings = work / "settings.json"
    settings.write_bytes(probe.command(args + ["-showBuildSettings", "-json"], 90))
    probe.command([sys.executable, "-B", MINIMUM, "settings", settings, "--platform", "iphonesimulator",
                   "--configuration", "Release"], 15)
    receipt["app_stage"] = "build-release"
    probe.command(args + ["-quiet", "build"], 540)
    receipt["app_stage"] = "package"
    app = derived / "Build/Products/Release-iphonesimulator/EarHaven.app"
    info = app / "Info.plist"
    probe.command([sys.executable, "-B", MINIMUM, "package", app, "--platform", "iphonesimulator"], 15)
    probe.command([sys.executable, "-B", BACKGROUND, "ios", info], 15)
    plist = plistlib.loads(info.read_bytes())
    require(plist.get("DTSDKName") == "iphonesimulator18.5" and plist.get("CFBundleExecutable") == "EarHaven",
            "unexpected-release-build")
    executable = app / "EarHaven"
    require(probe.command(["xcrun", "lipo", "-archs", executable], 15).strip() == b"arm64", "wrong-slice")
    receipt.update(minimum_os="16.0", configuration="Release", architecture="arm64",
                   executable_sha256=digest(executable, 128 * 1024**2))
    receipt["app_stage"] = "host-vision"
    probe.command(["xcrun", "--sdk", "macosx", "swiftc", "-Onone", OCR, "-o", work / "vision"], 90)
    (work / "crop.json").write_text(json.dumps({"home": [0, 0, *SIZE]}), encoding="ascii")
    return app


class ReleaseSmoke:
    marker = "[ios-16-release-smoke]"
    paths = [".github/qa/ios16-runtime/release_smoke.py", ".github/qa/ios16-runtime/test_release_smoke.py"]
    xcode = "/Applications/Xcode_16.4.app/Contents/Developer"
    version = [b"Xcode 16.4", b"Build version 16F6"]

    @staticmethod
    def verify_source(receipt):
        require(probe.command(["git", "rev-parse", "HEAD:rebuild/ios"], 10).decode().strip() == TREE,
                "unpinned-app-tree")
        for path, sha in CHECKS.items():
            require(probe.command(["git", "hash-object", path], 10).decode().strip() == sha, "unpinned-check")
        require(not probe.command(["git", "status", "--porcelain", "--untracked-files=all", "--",
                                   "rebuild/ios", ".github/qa/ios16-runtime", probe.WORKFLOW], 15),
                "dirty-checkout")
        require(probe.command(["xcrun", "--sdk", "iphonesimulator", "--show-sdk-version"], 20).strip() == b"18.5",
                "wrong-sdk")
        receipt.update(ios_tree=TREE, sdk="iphonesimulator18.5")

    @staticmethod
    def exercise(root, device, receipt):
        with tempfile.TemporaryDirectory(prefix="eh-ios16-release-", dir=root) as folder:
            work = Path(folder)
            app = build(work, receipt)
            receipt["app_stage"] = "install"
            probe.sim("install", device, str(app), timeout=90)
            # Keep any path local; read the executable only in this new simulator's container.
            container = Path(probe.sim("get_app_container", device, BUNDLE, "app", timeout=45).decode().strip())
            base = Path.home() / "Library/Developer/CoreSimulator/Devices" / device / "data/Containers/Bundle/Application"
            require(container.name == app.name and container.resolve().parent.parent == base.resolve()
                    and probe.UUID.fullmatch(container.parent.name), "unexpected-container")
            require(digest(container / "EarHaven", 128 * 1024**2) == receipt["executable_sha256"],
                    "installed-executable-mismatch")
            receipt["app_stage"] = "first-home"
            pid, first = launch(device, work, "first", None)
            receipt["app_stage"] = "cold-home"
            _, cold = launch(device, work, "cold", pid)
            output = root / "eh-ios16-home"
            output.mkdir()
            for label in ("first", "cold"):
                shutil.copyfile(work / (label + ".png"), output / (label + ".png"))
            receipt.update(app_stage="verified", first_png_sha256=first, cold_png_sha256=cold,
                           installed_executable_matched=True, fresh_processes=2)


if __name__ == "__main__":
    raise SystemExit(probe.main(ReleaseSmoke()))
