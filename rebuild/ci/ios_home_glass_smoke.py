#!/usr/bin/env python3
"""A synchronized native simulator pair from the real Listen view, not UI taps."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time

from ios_locale_smoke import (BASELINE_RUNTIME, BUNDLE, _require_clean_listing, boot_phone, mark,
                              require, shutdown, sim)
from ios_player_layout_smoke import WIDTH, has_content, thumbnail

HERE = Path(__file__).resolve().parent
FIXTURE = "夜灯来信.wav"
SHOTS = ("01-home-glass-default", "02-home-glass-off")
FAILURES = {"fail-runtime", "fail-dirty", "fail-listen", "fail-library", "fail-now-playing",
            "fail-return-listen", "fail-settings", "fail-default", "fail-persist", "fail-dismiss",
            "fail-quiet", "fail-ack", "fail-interrupted", "fail-legacy-tab-scope", "fail-legacy-tab-normal"}


def instrument(folder):
    """Touch only a scratch Debug copy; reject drift in exact production anchors."""
    def edit(name, changes, appendix=""):
        path = folder / name
        source = path.read_text(encoding="utf-8")
        for anchor, replacement in changes:
            require(source.count(anchor) == 1, "home glass proof anchor drift: " + name)
            source = source.replace(anchor, replacement, 1)
        path.write_text(source + appendix, encoding="utf-8")

    def observe(anchor, lines):
        line = anchor.rsplit("\n", 1)[-1]
        indent = line[:len(line) - len(line.lstrip())]
        return (anchor + "\n" + indent + "#if DEBUG && targetEnvironment(simulator)\n" +
                "\n".join(indent + line for line in lines.splitlines()) +
                "\n" + indent + "#endif")

    root = "    var body: some View {\n        presentedContent\n    }"
    tabs = "        .modifier(HomeGlassTabSurface())"
    settings = '                            .accessibilityLabel("settings.title")'
    play = '''                        Button { start(track, in: visible) } label: {
                            Label("action.play", systemImage: "play.fill")
                        }
                        .buttonStyle(HomeGlassButtonStyle(.primary))'''
    show_all = '''                Button("action.showAll") { showAll() }
                    .buttonStyle(HomeGlassButtonStyle())'''
    edit("ListeningRoom.swift", [
        (root, '''    var body: some View {
        #if DEBUG && targetEnvironment(simulator)
        presentedContent.task { await qaHomeGlass() }
        #else
        presentedContent
        #endif
    }

    #if DEBUG && targetEnvironment(simulator)
    private func qaHomeGlass() async {
        await HomeGlassProbe.run(
            quiet: { !playback.loading && playback.current == nil && !playback.playing &&
                playback.tracks.count == 1 && playback.tracks.first?.lastPathComponent == "夜灯来信.wav" },
            openSettings: { showingAppearance = true }, showAll: showAll,
            select: { selection in
                switch selection {
                case .listen: page = .listen
                case .library: page = .library
                case .playing: page = .playing
                }
            }
        )
    }
    #endif
'''),
        (tabs, observe(tabs, '''.task(id: page == target) { @MainActor in
    guard HomeGlassProbe.enabled, page == target else { return }
    switch target {
    case .listen: HomeGlassProbe.rendered = .listen
    case .library: HomeGlassProbe.rendered = .library
    case .playing: HomeGlassProbe.rendered = .playing
    }
}''')),
        (settings, observe(settings, '''.onAppear { if target == .listen { HomeGlassProbe.note(.settings, visible: true) } }
.onDisappear { if target == .listen { HomeGlassProbe.note(.settings, visible: false) } }''')),
        (play, observe(play,
                                     '''.onAppear { HomeGlassProbe.note(.play, visible: true) }
.onDisappear { HomeGlassProbe.note(.play, visible: false) }''')),
        (show_all, observe(show_all,
                                             '''.onAppear { HomeGlassProbe.note(.showAll, visible: true) }
.onDisappear { HomeGlassProbe.note(.showAll, visible: false) }''')),
    ], "\n" + (HERE / "ios_home_glass_probe.swift").read_text(encoding="utf-8"))

    loaded = '''        .onAppear {
            #if DEBUG && targetEnvironment(simulator)
            let directory = FileManager.default.temporaryDirectory'''
    end = '''        }
    }

    private var '''
    appearance = (folder / "Appearance.swift").read_text(encoding="utf-8")
    require(appearance.count('Toggle("settings.glass", isOn: glass.$enabled)') == 1 and
            appearance.count('Button("action.done") { dismiss() }') == 1,
            "home glass Toggle/Done anchors drifted")
    begin = appearance.find(loaded)
    rest = appearance[begin:] if begin >= 0 else ""
    index = rest.find(end)
    require(index > 0, "home glass appearance mount anchor drifted")
    unmount = rest[:index] + """        }
        #if DEBUG && targetEnvironment(simulator)
        .onDisappear {
            guard HomeGlassProbe.enabled else { return }
            HomeGlassProbe.toggle = nil
            HomeGlassProbe.closeSettings = nil
        }
        #endif
    }

    private var """
    edit("Appearance.swift", [(rest[:index] + end, unmount.replace(loaded,
         loaded.replace("            let directory",
         """            if HomeGlassProbe.enabled {
                HomeGlassProbe.toggle = glass.$enabled
                HomeGlassProbe.closeSettings = { dismiss() }
            }
            let directory"""), 1))])

    native_button = '            .overlay { rim(in: shape) }'
    fallback = '        .overlay { rim(in: shape) }\n    }\n\n    private func rim'
    native_bar = "            content\n        } else {"
    old_bar = "                .toolbarBackground(.visible, for: .tabBar)"
    scoped_bar = "            guard let bar = owningTabBar() else { return }"
    edit("HomeGlassControls.swift", [
        (native_button + "\n        } else {", observe(native_button, '''.task { @MainActor in
    if HomeGlassProbe.enabled { HomeGlassProbe.buttons[emphasis] = .native }
}''') + "\n        } else {"),
        (fallback, observe("        .overlay { rim(in: shape) }", '''.task(id: usesGlass) { @MainActor in
    if HomeGlassProbe.enabled { HomeGlassProbe.buttons[emphasis] = usesGlass ? .material : .opaque }
}''') + "\n    }\n\n    private func rim"),
        (native_bar, observe("            content", '''.task { @MainActor in
    if HomeGlassProbe.enabled { HomeGlassProbe.bar = .native }
}''') + "\n        } else {"),
        (old_bar, observe(old_bar, '''.task(id: translucent) { @MainActor in
    if HomeGlassProbe.enabled { HomeGlassProbe.bar = translucent ? .material : .opaque }
}''')),
        (scoped_bar, observe(scoped_bar, "if HomeGlassProbe.enabled { HomeGlassProbe.legacyTabBar = bar }")),
    ])


# Exact iPhone 16 Pro Max/iOS 18.5 light portrait geometry proved by the
# baseline. An unknown layout is not a passing accessibility measurement.
LEGACY_FRAME = (1320, 2868)
TAB_ROLES = {"library-icon": (600, 717, 2633, 2713, 3.0),
             "library-label": (600, 717, 2730, 2760, 4.5),
             "playing-icon": (1028, 1168, 2633, 2713, 3.0),
             "playing-label": (1028, 1168, 2730, 2760, 4.5)}
SRGB = tuple(v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4
             for v in (code / 255 for code in range(256)))


class LegacyTabContrast:
    def __init__(self):
        self.regions = {name: ([], []) for name in TAB_ROLES}

    def observe_row(self, width, height, y, row, depth):
        require((width, height) == LEGACY_FRAME, "unsupported legacy tab contrast geometry")

        def luminance(x):
            index = x * depth
            r, g, b = row[index:index + 3]
            return (0.2126 * SRGB[r]) + (0.7152 * SRGB[g]) + (0.0722 * SRGB[b])

        for name, (left, right, top, bottom, _) in TAB_ROLES.items():
            if top <= y < bottom:
                foreground, background = self.regions[name]
                foreground.extend(luminance(x) for x in range(left, right))
                background.extend(luminance(x) for x in range(left - 20, left - 5))
                background.extend(luminance(x) for x in range(right + 5, right + 20))

    def ratios(self):
        values = {}
        for name, (foreground, background) in self.regions.items():
            require(len(foreground) >= 1000 and len(background) >= 500, "legacy tab pixels missing")
            # Use the darkest 1% as a core-stroke sample, excluding most anti-
            # aliasing, versus the median of flank pixels alongside each glyph.
            text = sorted(foreground)[len(foreground) // 100]
            backing = sorted(background)[len(background) // 2]
            values[name] = (backing + 0.05) / (text + 0.05)
        return values

    def backing_luminance(self):
        sample = sorted(pixel for _, background in self.regions.values() for pixel in background)
        require(sample, "legacy tab background pixels missing")
        return sample[len(sample) // 2]

    @staticmethod
    def passes(values):
        return all(values[name] >= minimum for name, (*_, minimum) in TAB_ROLES.items())


def changed_body(a, b):
    # Ignore clock, Dynamic Island and home indicator. The real branch and
    # mounted quick actions are the assertions; this just rejects stale images.
    start, end = 17 * WIDTH, 143 * WIDTH
    return sum(abs(x - y) >= 8 for x, y in zip(a[start:end], b[start:end])) >= 25


def read_signal(path):
    if path.is_symlink() or not path.is_file():
        return ""
    with path.open("rb") as source:
        return source.read(65).decode("ascii")


def observe(device, temporary, out, work, mode):
    stage = temporary / "qa-home-glass-stage"
    before = None
    contrast = []
    backings = []
    deadline = time.monotonic() + 170
    for label in (*SHOTS, "pass"):
        mark(out, "waiting-" + label)
        while time.monotonic() < deadline:
            value = read_signal(stage)
            if value.startswith("fail-"):
                require(value in FAILURES, "invalid native home glass failure marker")
                mark(out, value)
                raise RuntimeError("native home glass check: " + value)
            if value == label:
                break
            time.sleep(0.25)
        else:
            mark(out, "fail-wait-" + label)
            raise RuntimeError("missing fresh home glass stage: " + label)
        if label == "pass":
            break
        path = work / (label + ".png")
        sim("io", device, "screenshot", path, timeout=28)
        legacy = LegacyTabContrast() if mode == "material" else None
        pixels = thumbnail(path, legacy.observe_row if legacy else None)
        if not has_content(pixels) or (before is not None and not changed_body(before, pixels)):
            mark(out, "fail-visible-" + label)
            raise RuntimeError("home glass frame is blank or stale")
        if legacy:
            ratios = legacy.ratios()
            summary = label + ": " + ", ".join(f"{key}={value:.2f}:1" for key, value in ratios.items())
            print("Legacy tab contrast: " + summary, flush=True)
            if not legacy.passes(ratios):
                mark(out, "fail-legacy-tab-contrast: " + summary)
                raise RuntimeError("native legacy tab contrast below required minimum")
            backing = legacy.backing_luminance()
            if backings and backing - backings[0] < 0.04:
                mark(out, "fail-legacy-tab-backing: same opaque-looking bar in both settings")
                raise RuntimeError("native legacy bar material/off backgrounds did not differ")
            backings.append(backing)
            contrast.append(summary + f"; background luminance={backing:.3f}")
        before = pixels
        (temporary / ("qa-home-glass-ack-" + label)).touch(exist_ok=False)

    runtime = read_signal(temporary / "qa-home-glass-runtime")
    require((mode == "native" and re.fullmatch(r"26\.\d+(?:\.\d+)?", runtime)) or
            (mode == "material" and runtime == "18.5"), "unexpected simulator runtime receipt")
    return runtime, contrast


def require_clean_home_app(device, out):
    """Retry only a timed-out read, then validate one complete listing."""
    try:
        try:
            listing = sim("listapps", device, timeout=45)
        except subprocess.TimeoutExpired:
            mark(out, "retry-listapps-timeout")
            print("Simulator app listing timed out; retrying the same read once (90s).", flush=True)
            try:
                listing = sim("listapps", device, timeout=90)
            except subprocess.TimeoutExpired:
                mark(out, "fail-listapps-timeout")
                raise
    except subprocess.CalledProcessError:
        mark(out, "fail-listapps-command")
        raise

    # No retry, uninstall or cleanup of a dirty app slot after any completed read.
    mark(out, "validate-clean-simulator-app-list")
    _require_clean_listing(listing)


def stop_build_group(process):
    """Stop only the session created for this build, including its children."""
    for signum in (signal.SIGTERM, signal.SIGKILL):
        try:
            os.killpg(process.pid, signum)
        except ProcessLookupError:
            break
        if signum == signal.SIGTERM:
            try:
                process.wait(timeout=6)
            except subprocess.TimeoutExpired:
                pass
    try:
        process.wait(timeout=4)
    except subprocess.TimeoutExpired:
        print("Xcode build process did not exit after group cleanup.", flush=True)


def build_home_probe(work, out, mode):
    project, derived = work / "ios", work / "derived"
    mark(out, "instrument-home-glass-debug-app")
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven")

    command = ["xcodebuild", "-hideShellScriptEnvironment",
               "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
               "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
               "-derivedDataPath", str(derived)]
    timeout = 540 if mode == "material" else 420
    if mode == "material":
        # This lane verifies x86_64 before launch. Don't build an unused
        # arm64 slice or overcommit the Intel VM to parallel compiler jobs.
        command.extend(["-jobs", "2", "ARCHS=x86_64"])
    command.extend(["CODE_SIGNING_ALLOWED=NO", "build"])
    log = work / "home-glass-xcodebuild.log"
    mark(out, "build-instrumented-debug-app")
    print(f"Building disposable {mode} home glass app; budget {timeout}s.", flush=True)
    try:
        with log.open("wb") as output:
            process = subprocess.Popen(command, cwd=project, stdout=output, stderr=subprocess.STDOUT,
                                       start_new_session=True)
            try:
                code = process.wait(timeout=timeout)
            except (subprocess.TimeoutExpired, KeyboardInterrupt) as error:
                mark(out, "fail-build-timeout" if isinstance(error, subprocess.TimeoutExpired)
                     else "fail-build-interrupted")
                stop_build_group(process)
                raise
            if code:
                mark(out, "fail-build-exit")
                stop_build_group(process)
                raise subprocess.CalledProcessError(code, command)
    except (OSError, subprocess.SubprocessError, KeyboardInterrupt):
        if log.is_file():
            with log.open("rb") as source:
                source.seek(max(0, source.seek(0, os.SEEK_END) - 12_000))
                for line in source.read(12_000).decode("utf-8", errors="replace").splitlines()[-45:]:
                    print("xcodebuild: " + line, flush=True)
        raise
    app = derived / "Build/Products/Debug-iphonesimulator/EarHaven.app"
    require(app.is_dir(), "instrumented simulator app missing after build")
    return app


def install_home_app(device, app, out, *, legacy):
    mark(out, "install-simulator-app")
    try:
        # The slow, exact Intel baseline gets one bounded attempt. A timeout
        # is ambiguous; never issue another install or continue to launch.
        sim("install", device, app, timeout=90 if legacy else 45)
    except subprocess.TimeoutExpired:
        mark(out, "fail-install-timeout")
        raise
    except (OSError, subprocess.CalledProcessError):
        mark(out, "fail-install-command")
        raise


def run(work, out, mode):
    exact_runtime = BASELINE_RUNTIME if mode == "material" else None
    # Keep the Intel legacy compile and the simulator from competing for CPU.
    # The matching phone's clean-app gate still runs before any install.
    app = build_home_probe(work, out, mode) if exact_runtime else None
    device = boot_phone(out, exact_runtime=exact_runtime)
    installed = False
    try:
        mark(out, "clean-simulator")
        require_clean_home_app(device, out)
        if not exact_runtime:
            app = build_home_probe(work, out, mode)
        install_home_app(device, app, out, legacy=bool(exact_runtime))
        installed = True
        data = Path(sim("get_app_container", device, BUNDLE, "data", timeout=25))
        require(data.is_absolute() and (data / "tmp").is_dir(), "missing disposable app container")
        temporary = data / "tmp"
        library = data / "Library/Application Support/Audio"
        library.mkdir(parents=True, exist_ok=False)
        sys.path.insert(0, str(HERE.parent / "qa"))
        from make_fixtures import tone
        source = work / FIXTURE
        tone(source, 330, 8)
        expected_hash = hashlib.sha256(source.read_bytes()).digest()
        shutil.copyfile(source, library / FIXTURE)
        for name in ("qa-home-glass-stage", "qa-home-glass-runtime",
                     *("qa-home-glass-ack-" + shot for shot in SHOTS)):
            path = temporary / name
            require(not path.exists() and not path.is_symlink(), "stale home glass probe signal")
        (temporary / "qa-home-glass-opt-in").touch(exist_ok=False)
        sim("ui", device, "appearance", "light", timeout=25)
        sim("ui", device, "content_size", "large", timeout=25)
        sim("status_bar", device, "override", "--time", "9:41", "--dataNetwork", "wifi", timeout=25)

        mark(out, "launch-home-glass-probe")
        try:
            sim("launch", device, BUNDLE, "--qa-home-glass", "--qa-home-glass-" + mode,
                "-AppleLanguages", '("zh-Hans")', "-AppleLocale", "zh_CN", timeout=75)
        except subprocess.TimeoutExpired:
            # Never launch a second app process; require a marker from this launch.
            value = read_signal(temporary / "qa-home-glass-stage")
            if value not in {"started", SHOTS[0], *FAILURES}:
                mark(out, "fail-launch-unconfirmed")
                raise
        runtime, contrast = observe(device, temporary, out, work, mode)
        require(hashlib.sha256(source.read_bytes()).digest() == expected_hash and
                hashlib.sha256((library / FIXTURE).read_bytes()).digest() == expected_hash,
                "synthetic fixture bytes changed")
        # Publish the pair only after all semantic and image checks pass.
        for label in SHOTS:
            shutil.copyfile(work / (label + ".png"), out / (label + ".png"))
        mark(out, f"pass: iOS {runtime} simulator {mode} default and opaque off, same mounted Listen "
                  "quick actions, native TabView routes, real settings binding persisted with no playback; "
                  "not taps, physical hardware, VoiceOver or OS accessibility preference coverage." +
                  ("\n" + "\n".join(contrast) if contrast else ""))
    finally:
        if installed:
            try:
                sim("uninstall", device, BUNDLE, timeout=25)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                print("Could not uninstall the temporary home glass probe app.", flush=True)
        if not shutdown(device):
            print("Could not confirm simulator shutdown.", flush=True)


if __name__ == "__main__":
    require(len(sys.argv) == 3 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and sys.argv[2] in {"native", "material"}, "requires an opt-in hosted home glass lane")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a new output directory immediately under RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    # Preserve the real stage if a detached Xcode service races DerivedData cleanup.
    with tempfile.TemporaryDirectory(prefix="earhaven-home-glass-", dir=temp, ignore_cleanup_errors=True) as work:
        run(Path(work), out, sys.argv[2])
