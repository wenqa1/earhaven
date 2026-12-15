#!/usr/bin/env python3
"""Three actual SwiftUI audio layouts from one clean hosted iOS 18.5 simulator.

The disposable Debug app drives the mounted settings controls and a paused
AVPlayer with synthetic silent inputs. No playback or session activation is
requested. This is not tap, screen-reader, playing/audio, video or device proof.
"""
import hashlib
import os
from pathlib import Path
import secrets
import shutil
import signal
import struct
import subprocess
import sys
import tempfile
import time
import wave
import zlib

from ios_locale_smoke import (BASELINE_RUNTIME, BUNDLE, boot_phone, mark, require,
                              require_clean_baseline_app, shutdown, sim)

HERE = Path(__file__).resolve().parent
TRACKS = ("夜灯来信.wav", "暮潮余响.wav")
LRC = "QA-Layouts.lrc"
SHOTS = ("01-immersive", "02-compact", "03-lyrics-first")
STEPS = {"cold", "import", "attach-lyrics", "park", "immersive", "preview-cancel", "preview-exit",
         "compact", "lyrics-first", "reopen", "reset"}
REASONS = {"ack", "startup", "state", "import", "lyrics", "identity", "paused", "launch", "park",
           "render", "settings", "preference", "operation", "settings-selection", "settings-not-dismissed",
           "rendered-preference", "persisted-preference", "settings-action-missing", "settings-action-rejected",
           "host-ready"}
WIDTH, HEIGHT = 72, 156


def instrument(folder):
    """Patch anchors only in the temporary project; fail if production shapes drift."""
    def edit(name, edits, appendix=""):
        p = folder / name
        source = p.read_text(encoding="utf-8")
        for before, after in edits:
            require(source.count(before) == 1, "layout proof anchor drift: " + name)
            source = source.replace(before, after)
        p.write_text(source + appendix, encoding="utf-8")

    def mods(anchor, lines):
        whitespace = anchor[:len(anchor) - len(anchor.lstrip())]
        return (anchor + "\n" + whitespace + "#if DEBUG && targetEnvironment(simulator)\n" +
                "\n".join(whitespace + line for line in lines.splitlines()) +
                "\n" + whitespace + "#endif")

    # The product root is an opaque, already factored view. Add the test task
    # only around that small boundary; type-check Host construction separately.
    root = "    var body: some View {\n        presentedContent\n    }"
    audio_tail = "        .modifier(PlayerLayoutMotion())\n        .task(id: track) {"
    full_cover = "                        CoverBackdrop(artwork: info.artwork)"
    compact_cover = "                                PlayerCover(track: track).frame(width: 64, height: 64).accessibilityHidden(true)"
    edit("ListeningRoom.swift", [
        (root, """    var body: some View {
        #if DEBUG && targetEnvironment(simulator)
        qaObservedLayout.task { await runNativeLayoutProof() }
        #else
        presentedContent
        #endif
    }

    #if DEBUG && targetEnvironment(simulator)
    private var qaObservedLayout: some View {
        // Snapshot the AppStorage-derived value from the current SwiftUI body,
        // not a root view struct captured when the first task started.
        let applied = appliedLayout
        return presentedContent.task(id: applied) { PlayerLayoutProbe.noteApplied(applied) }
    }

    private func runNativeLayoutProof() async {
        let current: () -> PlayerLayoutProbe.State = {
            PlayerLayoutProbe.State(pending: layoutPreview.candidate,
                                    playerVisible: playerVisible, settingsVisible: showingAppearance)
        }
        let showPlayer: () -> Void = { page = .playing }
        let showSettings: () -> Void = { showingAppearance = true }
        let hideSettings: () -> Void = { showingAppearance = false }
        let host = PlayerLayoutProbe.Host(state: current, openPlayer: showPlayer,
                                          openSettings: showSettings, closeSettings: hideSettings)
        await PlayerLayoutProbe.run(playback, host: host)
    }
    #endif
"""),
        (audio_tail, mods("        .modifier(PlayerLayoutMotion())",
                         """.onAppear { PlayerLayoutProbe.noteAudio(track, playerLayout, close: close) }
.onChange(of: playerLayout) { PlayerLayoutProbe.noteAudio(track, $0, close: close) }
.onDisappear { PlayerLayoutProbe.removeAudio(track) }""")
         + "\n        .task(id: track) {"),
        (full_cover, mods(full_cover, """.onAppear { PlayerLayoutProbe.noteArt(track, layout: .immersive, visible: true) }
.onDisappear { PlayerLayoutProbe.noteArt(track, layout: .immersive, visible: false) }""")),
        (compact_cover, mods(compact_cover, """.onAppear { PlayerLayoutProbe.noteArt(track, layout: .compact, visible: true) }
.onDisappear { PlayerLayoutProbe.noteArt(track, layout: .compact, visible: false) }""")),
    ], "\n" + (HERE / "ios_player_layout_probe.swift").read_text(encoding="utf-8"))

    layout_control = """                    PlayerLayoutSettingsSection(applied: playerLayout, apply: applyPlayerLayout,
                                                previewOnPlayer: previewPlayerLayout)"""
    scroller = "        NavigationStack {\n            ScrollView {"
    backdrop = "            .background(ThemeBackdrop())"
    edit("Appearance.swift", [
        (scroller, "        NavigationStack {\n            ScrollViewReader { layoutScroll in\n            ScrollView {"),
        (layout_control, mods(layout_control, '.id("qa-native-layout-settings")')),
        (backdrop, """            #if DEBUG && targetEnvironment(simulator)
            .task {
                guard PlayerLayoutProbe.enabled else { return }
                await Task.yield()
                layoutScroll.scrollTo("qa-native-layout-settings", anchor: .bottom)
            }
            #endif
            }
""" + backdrop),
    ])
    state = "    private var selection: PlayerLayout { draft ?? applied }"
    draft = "    @State private var draft: PlayerLayout?"
    selection = """            Picker("playerLayout.title", selection: Binding(
                get: { selection }, set: { draft = $0 }
            )) {"""
    settings_tail = """        .surface()
    }

    private func layoutButton("""
    banner = '        .accessibilityIdentifier("playerLayout.livePreview")'
    cue = '                    Text(verbatim: lines.prefix(3).joined(separator: "\\n"))'
    edit("PlayerLayoutViews.swift", [
        (draft, draft + """
    #if DEBUG && targetEnvironment(simulator)
    @State private var qaSettingsMount = UUID()
    @Environment(\\.isPresented) private var qaLayoutIsPresented
    #endif
"""),
        (state, state + """
    private var layoutBinding: Binding<PlayerLayout> {
        Binding(get: { selection }, set: { draft = $0 })
    }

    @MainActor private func submitLayoutPreview(_ value: PlayerLayout) {
        previewOnPlayer?(value)
    }

    @MainActor private func submitLayoutApply(_ value: PlayerLayout) {
        apply(value)
        draft = nil
    }

    @MainActor private func submitLayoutReset() {
        submitLayoutApply(.immersive)
    }

    #if DEBUG && targetEnvironment(simulator)
    @MainActor private func registerLayoutProbeSettings() {
        let mount = PlayerLayoutProbe.SettingsMount(id: qaSettingsMount, picker: layoutBinding, applied: applied,
                                                    selection: selection, canPreview: previewOnPlayer != nil)
        PlayerLayoutProbe.noteSettings(mount)
    }

    @MainActor private func receiveLayoutCommand(_ command: PlayerLayoutProbe.Command,
                                                 _ kind: PlayerLayoutProbe.SettingsCommand,
                                                 enabled: Bool, action: () -> Void) {
        PlayerLayoutProbe.perform(command, kind: kind, mount: qaSettingsMount, selection: selection,
                                  available: enabled && qaLayoutIsPresented, action: action)
    }
    #endif
"""),
        (selection, '            Picker("playerLayout.title", selection: layoutBinding) {'),
        ('''            if let previewOnPlayer {
                layoutButton("playerLayout.preview", id: "playerLayout.preview") { previewOnPlayer(selection) }
                    .disabled(selection == applied)
            }
            layoutButton("playerLayout.apply", id: "playerLayout.apply") { apply(selection); draft = nil }
                .disabled(selection == applied)
            layoutButton("playerLayout.reset", id: "playerLayout.reset") { apply(.immersive); draft = nil }
                .disabled(applied == .immersive && selection == .immersive)''',
         '''            if previewOnPlayer != nil {
                layoutButton("playerLayout.preview", id: "playerLayout.preview") { submitLayoutPreview(selection) }
                    .disabled(selection == applied)
                    #if DEBUG && targetEnvironment(simulator)
                    .onReceive(PlayerLayoutProbe.settingsCommands) { command in
                        receiveLayoutCommand(command, .preview, enabled: selection != applied && previewOnPlayer != nil) {
                            submitLayoutPreview(selection)
                        }
                    }
                    #endif
            }
            layoutButton("playerLayout.apply", id: "playerLayout.apply") { submitLayoutApply(selection) }
                .disabled(selection == applied)
                #if DEBUG && targetEnvironment(simulator)
                .onReceive(PlayerLayoutProbe.settingsCommands) { command in
                    receiveLayoutCommand(command, .apply, enabled: selection != applied) { submitLayoutApply(selection) }
                }
                #endif
            layoutButton("playerLayout.reset", id: "playerLayout.reset") { submitLayoutReset() }
                .disabled(applied == .immersive && selection == .immersive)
                #if DEBUG && targetEnvironment(simulator)
                .onReceive(PlayerLayoutProbe.settingsCommands) { command in
                    receiveLayoutCommand(command, .reset, enabled: applied != .immersive || selection != .immersive) {
                        submitLayoutReset()
                    }
                }
                #endif'''),
        (settings_tail, mods("        .surface()", """.onAppear(perform: registerLayoutProbeSettings)
.onChange(of: selection) { _ in registerLayoutProbeSettings() }
.onChange(of: applied) { _ in registerLayoutProbeSettings() }
.onDisappear { PlayerLayoutProbe.removeSettings(qaSettingsMount) }""") + "\n    }\n\n    private func layoutButton("),
        (banner, mods(banner, """.onAppear { PlayerLayoutProbe.noteBanner(layout, apply: apply, cancel: cancel) }
.onChange(of: layout) { PlayerLayoutProbe.noteBanner($0, apply: apply, cancel: cancel) }
.onDisappear { PlayerLayoutProbe.removeBanner(layout) }""")),
        (cue, mods(cue, """.onAppear { PlayerLayoutProbe.noteLyric(track, lines.first, visible: true) }
.onChange(of: lines.first) { PlayerLayoutProbe.noteLyric(track, $0, visible: true) }
.onDisappear { PlayerLayoutProbe.noteLyric(track, lines.first, visible: false) }""")),
    ])
    with (folder / "Playback.swift").open("a", encoding="utf-8") as output:
        output.write("""
#if DEBUG && targetEnvironment(simulator)
extension Playback {
    var qaLayoutPlayer: AVPlayer { player }
    var qaLayoutQueue: [URL] { queue.snapshot }
    var qaLayoutRequested: Bool { requestedPlayback }

    // Only these two checked synthetic library entries in an empty, paused
    // session. The real selection primitive never starts an AVAudioSession.
    func qaParkLayoutFixture(_ source: [URL]) -> Bool {
        guard foreground, !requestedPlayback, !remoteEnabled, player.rate == 0, player.currentItem == nil,
              current == nil, queue.snapshot.isEmpty, tracks.count == 2,
              source.map({ $0.lastPathComponent }) == ["夜灯来信.wav", "暮潮余响.wav"],
              let first = source.first else { return false }
        let ordered = PlaybackQueue(source: source, library: tracks)
        guard ordered.snapshot == source else { return false }
        replaceQueue(with: ordered)
        select(first)
        return true
    }
}
#endif
""")


def paeth(a, b, c):
    guess = a + b - c
    da, db, dc = abs(guess - a), abs(guess - b), abs(guess - c)
    if da <= db and da <= dc:
        return a
    return b if db <= dc else c


def thumbnail(path, observe_row=None):
    """Bounded decoder for simctl's standard non-interlaced 8-bit RGB/RGBA PNG."""
    require(32 < path.stat().st_size <= 16 * 1024 * 1024, "unexpected PNG size")
    data = path.read_bytes()
    require(data[:8] == b"\x89PNG\r\n\x1a\n", "unexpected PNG signature")
    offset, frame, idat = 8, None, bytearray()
    finished = False
    while offset + 12 <= len(data):
        size, tag = struct.unpack_from(">I4s", data, offset)
        end = offset + 8 + size
        require(end + 4 <= len(data), "short PNG chunk")
        chunk = data[offset + 8:end]
        actual = zlib.crc32(chunk, zlib.crc32(tag))
        require(actual == struct.unpack_from(">I", data, end)[0], "invalid PNG CRC")
        offset = end + 4
        if tag == b"IHDR":
            require(frame is None and size == 13, "unexpected PNG header")
            frame = struct.unpack(">IIBBBBB", chunk)
        elif tag == b"IDAT":
            idat.extend(chunk)
        elif tag == b"IEND":
            finished = size == 0 and offset == len(data)
            break
    require(frame is not None and finished and len(idat) > 0, "incomplete PNG")
    width, height, bits, mode, compression, filters, interlace = frame
    require(320 <= width <= 1800 and 640 <= height <= 4200 and 1.90 < height / width < 2.40 and
            bits == 8 and mode in (2, 6) and not (compression or filters or interlace), "not a supported portrait PNG")
    depth = 3 if mode == 2 else 4
    stride = width * depth
    size = height * (stride + 1)
    decoder = zlib.decompressobj()
    pixels = decoder.decompress(idat, size + 1)
    require(len(pixels) == size and decoder.eof and not decoder.unused_data, "wrong PNG decoded size")
    px = [int((x + 0.5) * width / WIDTH) * depth for x in range(WIDTH)]
    py = {int((y + 0.5) * height / HEIGHT) for y in range(HEIGHT)}
    previous = bytearray(stride)
    small = bytearray()
    for y in range(height):
        start = y * (stride + 1)
        mode = pixels[start]
        row = bytearray(pixels[start + 1:start + 1 + stride])
        if mode == 1:
            for x in range(depth, stride):
                row[x] = (row[x] + row[x - depth]) & 255
        elif mode == 2:
            for x in range(stride):
                row[x] = (row[x] + previous[x]) & 255
        elif mode in (3, 4):
            for x in range(stride):
                left = row[x - depth] if x >= depth else 0
                corner = previous[x - depth] if x >= depth else 0
                hint = (left + previous[x]) // 2 if mode == 3 else paeth(left, previous[x], corner)
                row[x] = (row[x] + hint) & 255
        else:
            require(mode == 0, "unknown PNG row filter")
        if y in py:
            small.extend((2 * row[x] + 5 * row[x + 1] + row[x + 2]) // 8 for x in px)
        if observe_row is not None:
            observe_row(width, height, y, row, depth)
        previous = row
    return bytes(small)


def has_content(frame):
    # Exclude the OS status area, home indicator and most peripheral glow. An
    # actual player has both tonal range and sharp interior text/control edges.
    main = frame[16 * WIDTH:137 * WIDTH]
    if len(main) != 121 * WIDTH or max(main) - min(main) < 72:
        return False
    return sum(abs(frame[y * WIDTH + x] - frame[y * WIDTH + x + 1]) >= 34
               for y in range(18, 137) for x in range(5, WIDTH - 6)) >= 20


def distinct(frame, earlier):
    # Compare the player body, not clock or home indicator. The mounted native
    # layout/cover/cue checks are the semantic evidence; this rejects stale PNGs.
    first, end = 19 * WIDTH, 112 * WIDTH
    return sum(abs(a - b) >= 25 for a, b in zip(frame[first:end], earlier[first:end])) >= (end - first) * 0.035


def valid_native_failure(value):
    step, sep, reason = value.removeprefix("fail-").partition(":")
    return value.startswith("fail-") and bool(sep) and step in STEPS and reason in REASONS


def receipt(path, phase, ticket):
    if path.is_symlink():
        raise RuntimeError("invalid layout signal path")
    if not path.exists():
        return ""
    require(path.is_file(), "invalid layout signal path")
    with path.open("rb") as f:
        raw = f.read(129)
    require(len(raw) <= 128, "invalid layout signal size")
    observed, sep, value = raw.decode("ascii").partition(":")
    require(sep and observed == ticket, "layout signal is not from this launch")
    require(value in {"started", "pass-" + phase} or (phase == "edit" and value in SHOTS)
            or valid_native_failure(value), "invalid layout signal")
    return value


def signal_host_to_app(path, ticket):
    # Publish the whole 32-byte ticket atomically, without replacing an
    # existing signal. The private pending sibling is never read by Swift.
    pending = path.with_name(path.name + ".pending")
    with pending.open("x", encoding="ascii") as signal:
        signal.write(ticket)
    try:
        os.link(pending, path)
    finally:
        pending.unlink()


def launch_layout(device, marker, output, phase, ticket, timeout):
    mark(output, "launch-layout-" + phase)
    try:
        sim("launch", device, BUNDLE, "--qa-player-layout-" + phase, "--qa-layout-ticket=" + ticket,
            "-AppleLanguages", '("zh-Hans")', "-AppleLocale", "zh_CN", timeout=timeout)
    except subprocess.TimeoutExpired:
        # simctl may time out after dispatch. Do not retry a launch. Only this
        # ticket's receipt (even a native failure) can prove the app was started.
        try:
            value = receipt(marker, phase, ticket)
        except (OSError, UnicodeError, RuntimeError):
            mark(output, "fail-layout-launch-invalid-receipt")
            raise
        if not value:
            mark(output, "fail-layout-launch-unconfirmed")
            raise
        print("Layout " + phase + ": simctl timed out, but the native task confirmed this launch.", flush=True)
    except subprocess.CalledProcessError:
        mark(output, "fail-layout-launch")
        raise


def require_current_frame(marker, phase, ticket, label, output):
    current = receipt(marker, phase, ticket)
    if current.startswith("fail-"):
        mark(output, current)
        raise RuntimeError("native layout transition failed: " + current)
    require(current == label, "layout changed during screenshot capture or validation")


def observe(device, marker, output, scratch, phase, ticket, total_deadline):
    captures = SHOTS if phase == "edit" else ()
    seen = []
    previous = "started"
    for label in (*captures, "pass-" + phase):
        mark(output, "waiting-" + label)
        deadline = min(total_deadline, time.monotonic() + 100)
        while time.monotonic() < deadline:
            try:
                value = receipt(marker, phase, ticket)
            except (RuntimeError, UnicodeError, OSError):
                mark(output, "fail-layout-invalid-receipt")
                raise
            if value.startswith("fail-"):
                mark(output, value)
                raise RuntimeError("native layout transition failed: " + value)
            if value == label:
                break
            if value not in {"", previous}:
                mark(output, "fail-layout-out-of-order")
                raise RuntimeError("layout stages arrived out of order")
            time.sleep(0.2)
        else:
            mark(output, "fail-wait-" + label)
            raise RuntimeError("missing layout marker: " + label)
        if label == "pass-" + phase:
            return

        png = scratch / (label + ".png")
        mark(output, "capture-" + label)
        remaining = total_deadline - time.monotonic()
        require(remaining > 0, "layout capture exceeded budget")
        began = time.monotonic()
        sim("io", device, "screenshot", png, timeout=min(28, remaining))
        require_current_frame(marker, phase, ticket, label, output)
        captured = time.monotonic()
        print(f"Layout {label}: captured in {captured - began:.1f}s; validating the original PNG.", flush=True)
        frame = thumbnail(png)
        if not has_content(frame) or any(not distinct(frame, old) for old in seen):
            mark(output, "fail-visible-" + label)
            raise RuntimeError("native frame is blank or resembles an earlier layout")
        # Swift must still be showing this layout after decoding, and all
        # original checks still pass before any signal advances the app.
        require_current_frame(marker, phase, ticket, label, output)
        seen.append(frame)
        shutil.copyfile(png, output / png.name)
        require_current_frame(marker, phase, ticket, label, output)
        require(time.monotonic() < total_deadline, "layout validation exceeded budget")
        signal_host_to_app(marker.parent / ("qa-layout-ack-" + label), ticket)
        print(f"Layout {label}: original validated; ACK sent after {time.monotonic() - captured:.1f}s.", flush=True)
        previous = label


def make_inputs(scratch):
    for name, seconds in zip(TRACKS, (12, 8)):
        with wave.open(str(scratch / name), "wb") as audio:
            audio.setparams((1, 2, 22050, 0, "NONE", "not compressed"))
            audio.writeframes(bytes(2 * 22050 * seconds))
    (scratch / LRC).write_text("[00:00.00]潮声停在窗外\n[00:03.00]灯影落入深蓝\n", encoding="utf-8")
    return {name: hashlib.sha256((scratch / name).read_bytes()).hexdigest() for name in (*TRACKS, LRC)}


# Match the native home-glass lane's cleanup without importing it here:
# it already imports our PNG checks, so a reverse import creates a cycle.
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


def build_probe(scratch, result):
    # Compile without a booted simulator competing for the Intel runner's CPU.
    # Product build settings, required clean slot and native assertions stay unchanged.
    mark(result, "instrument-layout-debug-app")
    project, derived = scratch / "ios", scratch / "derived"
    shutil.copytree(HERE.parent / "ios", project)
    instrument(project / "EarHaven")
    command = ["xcodebuild", "-hideShellScriptEnvironment", "-project", "EarHaven.xcodeproj",
               "-scheme", "EarHaven", "-configuration", "Debug", "-jobs", "2",
               "-destination", "generic/platform=iOS Simulator", "-derivedDataPath", str(derived),
               "ARCHS=x86_64", "CODE_SIGNING_ALLOWED=NO", "build"]
    timeout, log = 540, scratch / "layout-xcodebuild.log"
    mark(result, "build-layout-debug-app-before-boot")
    print(f"Building disposable layout Debug app before simulator boot; budget {timeout}s.", flush=True)
    try:
        with log.open("wb") as output:
            process = subprocess.Popen(command, cwd=project, stdout=output, stderr=subprocess.STDOUT,
                                       start_new_session=True)
            try:
                code = process.wait(timeout=timeout)
            except (subprocess.TimeoutExpired, KeyboardInterrupt) as error:
                mark(result, "fail-layout-build-timeout" if isinstance(error, subprocess.TimeoutExpired)
                     else "fail-layout-build-interrupted")
                stop_build_group(process)
                raise
            if code:
                mark(result, "fail-layout-build-exit")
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
    if not app.is_dir():
        mark(result, "fail-layout-build-app-missing")
        raise RuntimeError("instrumented layout app missing after build")
    return app


def run(scratch, output):
    app = build_probe(scratch, output)
    device = boot_phone(output, exact_runtime=BASELINE_RUNTIME)
    installed = False
    try:
        mark(output, "verify-clean-simulator-container")
        require_clean_baseline_app(device, output)
        mark(output, "install-simulator-app")
        sim("install", device, app, timeout=45)
        installed = True
        data = Path(sim("get_app_container", device, BUNDLE, "data", timeout=20))
        require(data.is_absolute() and (data / "tmp").is_dir(), "missing disposable app container")
        hashes = make_inputs(scratch)
        for name in hashes:
            shutil.copyfile(scratch / name, data / "tmp" / name)
        sim("ui", device, "content_size", "large", timeout=30)
        phases = ("edit", "reopen")
        markers = {phase: data / "tmp" / ("qa-layout-stage-" + phase) for phase in phases}
        ready = {phase: data / "tmp" / ("qa-layout-host-ready-" + phase) for phase in phases}
        app_signals = (*ready.values(), *(data / "tmp" / ("qa-layout-ack-" + label) for label in SHOTS))
        signals = (*markers.values(), *app_signals, *(p.with_name(p.name + ".pending") for p in app_signals))
        require(not any(path.exists() or path.is_symlink() for path in signals), "stale layout evidence")
        deadline = time.monotonic() + 300

        def remaining(cap):
            left = deadline - time.monotonic()
            require(left > 0, "layout verification total time budget elapsed")
            return min(cap, left)

        for phase in phases:
            marker = markers[phase]
            require(not (marker.exists() or marker.is_symlink()), "layout phase has stale evidence")
            ticket = secrets.token_hex(16)
            launch_start = time.monotonic()
            launch_layout(device, marker, output, phase, ticket, remaining(75))
            remaining(1)
            signal_host_to_app(ready[phase], ticket)
            print(f"Layout {phase}: host ready {time.monotonic() - launch_start:.1f}s after simctl launch.", flush=True)
            observe(device, marker, output, scratch, phase, ticket, deadline)
            sim("terminate", device, BUNDLE, timeout=remaining(30))

        mark(output, "verify-original-and-copy-bytes")
        library = data / "Library/Application Support/Audio"
        for name, digest in hashes.items():
            require(hashlib.sha256((data / "tmp" / name).read_bytes()).hexdigest() == digest,
                    "original fixture changed")
            if name in TRACKS:
                require(hashlib.sha256((library / name).read_bytes()).hexdigest() == digest,
                        "managed audio copy changed")
        with (output / "screenshots.sha256").open("x", encoding="ascii") as manifest:
            for label in SHOTS:
                name = label + ".png"
                digest = hashlib.sha256((output / name).read_bytes()).hexdigest()
                require(digest == hashlib.sha256((scratch / name).read_bytes()).hexdigest(),
                        "evidence PNG changed")
                manifest.write(f"{digest}  {name}\n")
        mark(output, "pass: iOS 18.5 baseline; three mounted native audio layouts, two paused LRC cues, "
                     "preview cancel/exit/commit, cold persisted layout and independent reset, stable AVPlayer "
                     "item and queue within each process. No playback requested; not taps, screen readers, "
                     "playing or audible output, MP4, iPad or hardware.")
    finally:
        if installed:
            try:
                sim("uninstall", device, BUNDLE, timeout=25)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                print("Could not uninstall the temporary layout proof app.", flush=True)
        if not shutdown(device):
            print("Could not confirm simulator shutdown.", flush=True)


if __name__ == "__main__":
    require(len(sys.argv) == 2 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and os.uname().machine == "x86_64"
            and os.environ.get("DEVELOPER_DIR") == "/Applications/Xcode_16.4.app/Contents/Developer",
            "requires dedicated hosted iOS 18.5 lane")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a new output directory immediately under RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-layout-", dir=temp, ignore_cleanup_errors=True) as work:
        run(Path(work), out)
