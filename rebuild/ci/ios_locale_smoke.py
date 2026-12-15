#!/usr/bin/env python3
"""Opt-in selector smoke in a clean app container on a GitHub-hosted iPhone Simulator.

python3 -B rebuild/ci/ios_locale_smoke.py "$RUNNER_TEMP/locale-proof"

Only Debug scratch copies are instrumented. The native menu's selection binding is
driven programmatically; review the resulting images for truncation. This is not
tap, VoiceOver, physical audio, device language settings or cold-persistence proof.
"""
import json
import os
from pathlib import Path
import plistlib
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
import wave

HERE = Path(__file__).resolve().parent
BUNDLE = "com.earhaven.rebuild"
CAPTURE_BUDGET = 300
CONTINUITY_SECONDS = CAPTURE_BUDGET + 60
BASELINE_RUNTIME = "18-5"
BASELINE_ENV = "EARHAVEN_IOS_LOCALE_BASELINE_RUNTIME"
FAILURE_REASONS = {"startup", "baseline", "resources", "start", "locale", "progress", "preference",
                   "ack", "interruption", "identity", "regression", "io"}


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
    row = ".pickerStyle(.menu)\n                    }\n                    .surface()"
    end = '.background(ThemeBackdrop())'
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
    for code in ("en", "en-GB", "en-US", "zh-Hans", "zh-Hant", "ja", "ko"):
        folder = app / (code + ".lproj")
        table = folder / "Localizable.strings"
        require(table.is_file(), "missing bundled string table: " + code)
        tables[code] = json.loads(subprocess.check_output(["plutil", "-convert", "json", "-o", "-", table],
                                                          timeout=8))
        require(tables[code].keys() == tables["en"].keys(), "incomplete bundled locale: " + code)
        for key in ("settings.system", "settings.language", "settings.title", "settings.palette"):
            require(tables[code][key].strip(), "empty settings label: " + code)
    for code, color, fav in (("en-GB", "Colour", "Favourites"), ("en-US", "Color", "Favorites")):
        require((tables[code]["settings.palette"], tables[code]["library.favorites"]) == (color, fav),
                "regional spelling mismatch: " + code)
    require(tables["en-US"] == tables["en"], "US and default English resources must agree")
    require(len({v["settings.language"] for v in tables.values()}) == 5, "missing localised language label")
    require(all(tables["zh-Hans"][key] != tables["zh-Hant"][key]
                for key in ("settings.language", "settings.system", "settings.title")),
            "Traditional Chinese must render distinct localized settings, not the Simplified table")


def sim(*args, timeout=60):
    return subprocess.check_output(["xcrun", "simctl", *map(str, args)], text=True, timeout=timeout).strip()


def mark(output, code):
    (output / "stage.txt").write_text(code + "\n", encoding="utf-8")


def available_phones(timeout=30):
    return json.loads(sim("list", "devices", "available", "-j", timeout=timeout))["devices"]


def candidates(groups):
    prefix = "com.apple.CoreSimulator.SimRuntime.iOS-"
    def version(key):
        return tuple(map(int, key.removeprefix(prefix).split("-")))

    for platform in sorted((key for key in groups if key.startswith(prefix)), key=version, reverse=True):
        for model in groups[platform]:
            if (model.get("isAvailable") and model.get("state") == "Shutdown" and
                    model["name"].startswith("iPhone") and "Pro Max" in model["name"]):
                yield platform.removeprefix(prefix), model["name"], str(uuid.UUID(model["udid"])).upper()


def shutdown(device):
    try:
        sim("shutdown", device, timeout=25)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
        pass

    # Accept only confirmed shutdown, even if the stop command returned zero.
    # Conversely, a failed command can mean the device had already stopped.
    for _ in range(3):
        try:
            if any(d.get("udid", "").upper() == device and d.get("state") == "Shutdown"
                   for devices in available_phones(timeout=5).values() for d in devices):
                return True
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ValueError):
            pass
        time.sleep(0.5)
    return False


def enumerate_boot_candidates(output):
    """Retry only timed-out, read-only discovery; never boot from a partial listing."""
    try:
        try:
            return list(candidates(available_phones(timeout=30)))
        except subprocess.TimeoutExpired:
            mark(output, "retry-enumerate-simulators")
            print("Simulator discovery timed out; retrying the read-only listing once (75s).", flush=True)
            return list(candidates(available_phones(timeout=75)))
    except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError):
        mark(output, "fail-enumerate-simulators")
        raise


def boot_phone(output, *, exact_runtime=None, exact_model=None):
    require(exact_model is None or exact_runtime, "a pinned simulator model requires an exact runtime")
    label = ("ios-18-5-baseline" if exact_runtime == BASELINE_RUNTIME else
             f"ios-{exact_runtime}-simulator" if exact_runtime else "host-simulator")
    mark(output, "select-" + label)
    phones = enumerate_boot_candidates(output)
    if exact_runtime:
        phones = [p for p in phones if p[0] == exact_runtime and (exact_model is None or p[1] == exact_model)]
        if not phones:
            mark(output, f"fail-no-idle-ios-{exact_runtime}-phone")
    require(phones, "missing shutdown iPhone Pro Max on requested hosted runtime")
    attempts = [phones[0]]
    if exact_runtime is None:
        retry = next((phone for phone in phones[1:] if phone[0] != phones[0][0]), None)
        if retry is not None:
            attempts.append(retry)
        elif len(phones) > 1:
            attempts.append(phones[1])
        else:
            attempts.append(phones[0])

    # WAV calibration reached Waiting on System App only at 235s on first boot.
    # Keep one checked boot; do not extend unpinned runs or the 18.5 baseline.
    first_timeout = 360 if (exact_runtime, exact_model) == ("26-5", "iPhone 17 Pro Max") else 240
    for number, ((runtime, model, device), timeout) in enumerate(zip(attempts, (first_timeout, 180)), 1):
        mark(output, "boot-simulator-" + str(number))
        print(f"Simulator boot {number}: {model}, iOS {runtime.replace('-', '.')}, budget {timeout}s", flush=True)
        try:
            # bootstatus -b starts and waits; do not create another device or start
            # a second boot command. Xcode's runner-provisioned phone is disposable.
            subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"],
                           text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout, check=True)
            return device
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
            tail = error.stdout or ""
            if isinstance(tail, bytes):
                tail = tail.decode(errors="replace")
            print(tail[-1600:], flush=True)
            mark(output, "fail-simulator-boot-" + str(number))
            if not shutdown(device):
                print("Simulator shutdown could not be confirmed; no overlapping retry.", flush=True)
                raise
            if number == len(attempts):
                raise


def _require_clean_listing(raw):
    xml = subprocess.check_output(["plutil", "-convert", "xml1", "-o", "-", "-"],
                                  input=raw.encode("utf-8"), timeout=10)
    apps = plistlib.loads(xml)
    require(isinstance(apps, dict) and BUNDLE not in apps, "simulator does not have a clean app slot")


def require_clean_app(device, timeout=20):
    _require_clean_listing(sim("listapps", device, timeout=timeout))


def require_clean_baseline_app(device, output):
    """Use only an empty app slot on the already-booted, exact baseline device."""
    failure = "fail-ios-18-5-clean-preflight"
    try:
        try:
            raw = sim("listapps", device, timeout=30)
        except subprocess.TimeoutExpired:
            mark(output, "retry-listapps-timeout")
            print("Simulator app listing timed out; retrying the same device once (60s).", flush=True)
            try:
                raw = sim("listapps", device, timeout=60)
            except subprocess.TimeoutExpired:
                failure = "fail-listapps-timeout"
                raise
        # Validate the one completed response. Parsing errors and an existing app
        # are terminal, never reasons to retry, uninstall, erase, or reset.
        _require_clean_listing(raw)
    except (OSError, RuntimeError, ValueError, plistlib.InvalidFileException, subprocess.SubprocessError):
        mark(output, failure)
        raise


def capture(device, data, out, fallback, deadline):
    def within_budget(*args):
        remaining = deadline - time.monotonic()
        require(remaining > 0, "locale capture exceeded total time budget")
        return sim(*args, timeout=min(30, remaining))

    marker = data / "tmp" / "qa-language"
    marker.unlink(missing_ok=True)
    within_budget("ui", device, "content_size", "accessibility-extra-large" if fallback else "large")
    labels = (["fallback-ax", "ko-ax", "restore-ax"] if fallback else
              ["zh-Hans", "zh-Hant", "en-US", "en-GB", "ja", "ko", "system-GB"])
    within_budget("launch", device, BUNDLE, "--earhaven-screenshot-settings",
        "--qa-fallback" if fallback else "--qa-primary", "-AppleLanguages",
        '("fr-FR","en-US")' if fallback else '("en-GB")', "-AppleLocale", "fr_FR" if fallback else "en_GB")
    for label in labels + ["pass"]:
        (out / "stage.txt").write_text("waiting-" + label + "\n")
        label_deadline = min(deadline, time.monotonic() + 40)
        while time.monotonic() < label_deadline:
            stage = marker.read_text() if marker.exists() else ""
            if stage.startswith("fail-"):
                failed, sep, reason = stage[5:].partition(":")
                require(failed in ["system", "audio", *labels] and sep and reason in FAILURE_REASONS,
                        "invalid native locale failure marker")
                mark(out, stage)
                raise RuntimeError("native locale transition failed: " + stage)
            if stage == label:
                break
            time.sleep(0.2)
        else:
            mark(out, "fail-await-" + label)
            raise RuntimeError("missing locale marker: " + label)
        if label != "pass":
            within_budget("io", device, "screenshot", out / (label + ".png"))
            (data / "tmp" / ("qa-locale-ack-" + label)).touch(exist_ok=False)
    within_budget("terminate", device, BUNDLE)


def write_continuity_fixture(tmp, target):
    sys.path.insert(0, str(HERE.parent / "qa"))
    from make_fixtures import tone

    # Each launch gets more playable audio than the combined capture budget.
    sample = tmp / "qa-tone-one-second.wav"
    tone(sample, 330, 1)
    with wave.open(str(sample), "rb") as source:
        channels, width, rate, count, compression, description = source.getparams()
        require(count == rate and compression == "NONE", "invalid PCM tone seed")
        pcm = source.readframes(count)
    with wave.open(str(target), "wb") as track:
        track.setparams((channels, width, rate, count * CONTINUITY_SECONDS, compression, description))
        for _ in range(CONTINUITY_SECONDS):
            track.writeframesraw(pcm)


def build_probe(tmp, output):
    mark(output, "build-instrumented-simulator-app")
    project = tmp / "ios"
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven")
    build = tmp / "derived"
    subprocess.run(["xcodebuild", "-quiet", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
                    "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
                    "-derivedDataPath", str(build), "CODE_SIGNING_ALLOWED=NO", "build"],
                   cwd=project, check=True, timeout=420)
    app = build / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    mark(output, "verify-bundled-localizations")
    check_bundle(app)
    return app


def run(tmp, output):
    runtime = os.environ.get(BASELINE_ENV)
    require(runtime in (None, BASELINE_RUNTIME), "unsupported iOS locale baseline runtime")

    # The older hosted lane is a bounded preflight first: take one already
    # provisioned 18.5 phone and build only if its empty app slot is reachable.
    app = None if runtime else build_probe(tmp, output)
    device = boot_phone(output, exact_runtime=runtime)
    installed = False
    try:
        mark(output, "verify-clean-simulator-container")
        if runtime:
            require_clean_baseline_app(device, output)
            print("iOS 18.5 baseline preflight passed; using the same simulator for capture.", flush=True)
            app = build_probe(tmp, output)
        else:
            require_clean_app(device)
        mark(output, "install-simulator-app")
        sim("install", device, app, timeout=45)
        installed = True
        data = Path(sim("get_app_container", device, BUNDLE, "data", timeout=20))
        require(data.is_absolute() and data.is_dir(), "missing disposable container")
        library = data / "Library/Application Support/Audio"
        library.mkdir(parents=True, exist_ok=False)
        write_continuity_fixture(tmp, library / "QA-Locale.wav")
        deadline = time.monotonic() + CAPTURE_BUDGET
        for fallback in (False, True):
            capture(device, data, output, fallback, deadline)
        (output / "stage.txt").write_text(
            ("pass: iOS 18.5 baseline; " if runtime else "pass: ")
            + "native selector binding, inherited locale, GB/US resources, French to US resource "
            "fallback, AX size and playing-state continuity; not taps, VoiceOver or audible output.\n")
    finally:
        # Clean the temporary app, not the runner-provisioned device. Cleanup
        # must never replace a more useful failure from boot or a test assertion.
        if installed:
            try:
                sim("uninstall", device, BUNDLE, timeout=25)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                print("Could not uninstall the temporary simulator app.", flush=True)
        if not shutdown(device):
            print("Simulator shutdown could not be confirmed after evidence capture.", flush=True)


if __name__ == "__main__":
    require(len(sys.argv) == 2 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "requires disposable hosted macOS")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a new directory directly under RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-locales-", dir=temp) as scratch:
        run(Path(scratch), out)
