#!/usr/bin/env python3
"""Opt-in selector smoke on a fresh GitHub-hosted iPhone Simulator.

python3 -B rebuild/ci/ios_locale_smoke.py "$RUNNER_TEMP/locale-proof"

Only Debug scratch copies are instrumented. The native menu's selection binding is
driven programmatically; review the resulting images for truncation. This is not
tap, VoiceOver, physical audio, device language settings or cold-persistence proof.
"""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import uuid

HERE = Path(__file__).resolve().parent
BUNDLE = "com.earhaven.rebuild"


def require(value, label):
    if not value:
        raise RuntimeError(label)


def instrument(folder):
    def replace(name, edits, appendix=""):
        path = folder / name
        text = path.read_text(encoding="utf-8")
        for before, after in edits:
            require(text.count(before) == 1, "locale probe anchor drift: " + name)
            text = text.replace(before, after)
        path.write_text(text + appendix, encoding="utf-8")

    # Observe the receiving sheet's locale and the root's pre-override fallback independently.
    replace("EarHavenApp.swift", [(".environmentObject(playback)",
        ".environmentObject(playback)\n                .onAppear { LocaleProbe.inherited = locale }")])
    row = ".surface()\n                }\n                .frame(maxWidth: 580)"
    end = '.background(ThemeBackdrop())\n            .navigationTitle("settings.title")'
    replace("Appearance.swift", [
        ("struct AppearanceSheet: View {", r"""struct AppearanceSheet: View {
    @Environment(\.locale) private var qaLocale
    @Environment(\.dynamicTypeSize) private var qaType
    @EnvironmentObject private var qaPlayback: Playback"""),
        ("NavigationStack {\n            ScrollView {",
         "NavigationStack {\n            ScrollViewReader { proxy in\n            ScrollView {"),
        (row, row.replace(".surface()", '.surface().id("qa-picker")')),
        (end, """.onChange(of: qaLocale) { LocaleProbe.observed = $0 }
            .task {
                LocaleProbe.observed = qaLocale
                await LocaleProbe.run($language, playback: qaPlayback,
                                      large: qaType.isAccessibilitySize, scroll: proxy)
            }
            }
            """ + end),
    ], "\n" + (HERE / "ios_locale_probe.swift").read_text(encoding="utf-8"))


def check_bundle(app):
    tables = {}
    for code in ("en", "en-GB", "en-US", "zh-Hans", "ja", "ko"):
        folder = app / (code + ".lproj")
        table = folder / "Localizable.strings"
        if code == "en-US" and not table.is_file():
            require((folder / "InfoPlist.strings").is_file(), "missing US registration")
            table = app / "en.lproj/Localizable.strings"
        tables[code] = json.loads(subprocess.check_output(["plutil", "-convert", "json", "-o", "-", table]))
        require(tables[code].keys() == tables["en"].keys(), "incomplete bundled locale: " + code)
        for key in ("settings.system", "settings.language", "settings.title", "settings.palette"):
            require(tables[code][key].strip(), "empty settings label: " + code)
    for code, color, fav in (("en-GB", "Colour", "Favourites"), ("en-US", "Color", "Favorites")):
        require((tables[code]["settings.palette"], tables[code]["library.favorites"]) == (color, fav),
                "regional spelling mismatch: " + code)
    require(len({v["settings.language"] for v in tables.values()}) == 4, "missing localised language label")


def sim(*args, timeout=60):
    return subprocess.check_output(["xcrun", "simctl", *map(str, args)], text=True, timeout=timeout).strip()


def capture(device, data, out, fallback):
    marker = data / "tmp" / "qa-language"
    marker.unlink(missing_ok=True)
    sim("ui", device, "content_size", "accessibility-extra-large" if fallback else "large")
    labels = (["fallback-ax", "ko-ax", "restore-ax"] if fallback else
              ["zh-Hans", "en-US", "en-GB", "ja", "ko", "system-GB"])
    sim("launch", device, BUNDLE, "--earhaven-screenshot-settings",
        "--qa-fallback" if fallback else "--qa-primary", "-AppleLanguages",
        '("fr-FR","en-US")' if fallback else '("en-GB")', "-AppleLocale", "fr_FR" if fallback else "en_GB")
    for label in labels + ["pass"]:
        (out / "stage.txt").write_text("waiting-" + label + "\n")
        for _ in range(200):
            stage = marker.read_text() if marker.exists() else ""
            if stage.startswith("fail-"):
                raise RuntimeError("native locale transition failed: " + label)
            if stage == label:
                break
            time.sleep(0.2)
        else:
            raise RuntimeError("missing locale marker: " + label)
        if label != "pass":
            sim("io", device, "screenshot", out / (label + ".png"))
            (data / "tmp" / ("qa-locale-ack-" + label)).touch(exist_ok=False)
    sim("terminate", device, BUNDLE)


def run(tmp, output):
    sys.path.insert(0, str(HERE.parent / "qa"))
    from make_fixtures import tone
    project = tmp / "ios"
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven")
    build = tmp / "derived"
    subprocess.run(["xcodebuild", "-quiet", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
                    "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
                    "-derivedDataPath", str(build), "CODE_SIGNING_ALLOWED=NO", "build"],
                   cwd=project, check=True, timeout=420)
    app = build / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    check_bundle(app)
    devices = json.loads(sim("list", "devices", "available", "-j"))["devices"]
    versions = [k for k in devices if ".iOS-" in k]
    targets = [(kind["deviceTypeIdentifier"], ver)
               for ver in sorted(versions, key=lambda k: tuple(map(int, k.split(".iOS-")[1].split("-"))), reverse=True)
               for kind in devices[ver] if kind["name"].startswith("iPhone") and "Pro Max" in kind["name"]]
    require(targets, "missing iPhone simulator runtime")
    device = str(uuid.UUID(sim("create", "EarHaven-Lang-" + uuid.uuid4().hex[:8], *targets[0]))).upper()
    try:
        sim("boot", device)
        sim("bootstatus", device, "-b", timeout=180)
        sim("install", device, app)
        data = Path(sim("get_app_container", device, BUNDLE, "data"))
        require(data.is_absolute() and data.is_dir(), "missing disposable container")
        library = data / "Library/Application Support/Audio"
        library.mkdir(parents=True, exist_ok=False)
        tone(library / "QA-Locale.wav", 330, 90)
        for fallback in (False, True):
            capture(device, data, output, fallback)
        (output / "stage.txt").write_text(
            "pass: native selector binding, inherited locale, GB/US resources, French to US resource "
            "fallback, AX size and playing-state continuity; not taps, VoiceOver or audible output.\n")
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], timeout=45, check=False)
        sim("delete", device)


if __name__ == "__main__":
    require(len(sys.argv) == 2 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "requires disposable hosted macOS")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a new directory directly under RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-locales-", dir=temp) as scratch:
        run(Path(scratch), out)
