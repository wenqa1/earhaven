#!/usr/bin/env python3
"""Opt-in iOS 18.5 volume proof. Mounts the real settings and audio-player editor.

Scripted native handlers/bindings, not taps. Never requests playback or starts
an audio session. No hardware, real-device system behavior, or audible proof.
"""
import hashlib
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
import wave

from ios_locale_smoke import (BASELINE_RUNTIME, BUNDLE, boot_phone, mark, require,
                              require_clean_baseline_app, shutdown, sim)
from ios_player_layout_smoke import distinct, has_content, signal_host_to_app, thumbnail

HERE = Path(__file__).resolve().parent
SILENT = "QA-Gain-Silence.wav"
STEPS = {"startup", "settings-upper", "settings-lower", "settings-cancel", "settings-apply",
         "park-silence", "hud-apply", "reopen"}
REASONS = {"startup", "opener", "editor", "app-gain", "system-sample", "unexpected-playback",
           "persist", "unclean", "boundary", "step", "import", "park", "operation",
           "action-not-received", "inactive-sheet", "draft-open", "sheet-not-dismissed", "editor-not-unmounted",
           "host-not-ready", "sheet-not-ready", "dismiss-signal-missing", "host-not-restored",
           "visual-host-ready", "visual-overview", "visual-state", "visual-ack"}
SETTINGS_SHOTS = ("01-settings-overview", "02-settings-volume-zero")


def instrument(folder):
    def edit(name, edits, appendix=""):
        path = folder / name
        data = path.read_text(encoding="utf-8")
        for before, after in edits:
            require(data.count(before) == 1, "gain probe anchor drift: " + name)
            data = data.replace(before, after)
        path.write_text(data + appendix, encoding="utf-8")

    root = "    var body: some View {\n        presentedContent\n    }"
    edit("ListeningRoom.swift", [
        (root, """    var body: some View {
        #if DEBUG && targetEnvironment(simulator)
        presentedContent.task { await runGainProbe() }
        #else
        presentedContent
        #endif
    }

    #if DEBUG && targetEnvironment(simulator)
    private func runGainProbe() async {
        let host = GainProbe.Host(inSettings: { showingAppearance }, showSettings: { showingAppearance = true },
                                  hideSettings: { showingAppearance = false }, showPlayer: { page = .playing })
        await GainProbe.run(playback, host: host)
    }
    #endif"""),
    ], "\n" + (HERE / "ios_listening_gain_probe.swift").read_text(encoding="utf-8"))

    settings = "                    ListeningGainButton().frame(maxWidth: .infinity, alignment: .leading).surface()"
    scroll = "        NavigationStack {\n            ScrollView {"
    end = "            .background(ThemeBackdrop())"
    edit("Appearance.swift", [
        (scroll, "        NavigationStack {\n            ScrollViewReader { gainScroll in\n            ScrollView {"),
        (settings, settings + """
                    #if DEBUG && targetEnvironment(simulator)
                    .environment(\\.gainProofOrigin, .settings)
                    .id("qa-settings-gain-entry")
                    #endif"""),
        (end, """            #if DEBUG && targetEnvironment(simulator)
            .task {
                guard GainProbe.phase != nil else { return }
                await GainProbe.holdOverview()
                guard !Task.isCancelled else { return }
                await Task.yield()
                gainScroll.scrollTo("qa-settings-gain-entry", anchor: .bottom)
            }
            #endif
            }
""" + end),
    ])

    showing = "    @State private var showing = false"
    opener = "        Button { showing = true } label: {"
    button_id = '        .accessibilityIdentifier("listeningGain.open")'
    step = """        return Button {
            // Read the live draft so rapid taps still move exactly one point each.
            guard let current = playback.listeningGain.previewPercent(for: owner) else { return }
            playback.previewListeningGain(Double(current + delta), owner: owner)
        } label: {"""
    exact_id = '        .accessibilityIdentifier(decreasing ? "listeningGain.decreaseOne" : "listeningGain.increaseOne")'
    step_end = exact_id + "\n    }\n\n    var body: some View {"
    slider = """                    Slider(value: Binding(
                        get: { Double(value) },
                        set: { playback.previewListeningGain($0, owner: owner) }
                    ), in: 0...100, step: 1)"""
    slider_id = '                    .accessibilityIdentifier("listeningGain.slider")'
    apply = """                    Button {
                        if playback.applyListeningGain(owner) { dismiss() }
                    } label: {"""
    cancel = """                    Button("action.cancel") {
                        playback.cancelListeningGain(owner)
                        dismiss()
                    }"""
    sheet = "        .sheet(isPresented: $showing) {"
    scene = "    @Environment(\\.scenePhase) private var scenePhase"
    apply_id = '                    .accessibilityIdentifier("listeningGain.apply")'
    cancel_id = '                    .accessibilityIdentifier("listeningGain.cancel")'
    editor = "        .onAppear { playback.beginListeningGain(owner) }"
    disappear = "        .onDisappear { playback.cancelListeningGain(owner) }"
    edit("ListeningGainView.swift", [
        (showing, showing + """
    #if DEBUG && targetEnvironment(simulator)
    @Environment(\\.gainProofOrigin) private var proofOrigin
    @State private var proofButtonID = UUID()
    #endif

    private func openGainEditor() { showing = true }

    private func gainSheetDidDismiss() {
        #if DEBUG && targetEnvironment(simulator)
        GainProbe.noteSheetDismissal(proofButtonID)
        #endif
    }"""),
        (sheet, "        .sheet(isPresented: $showing, onDismiss: gainSheetDidDismiss) {"),
        (scene, scene + """
    #if DEBUG && targetEnvironment(simulator)
    @Environment(\\.isPresented) private var proofIsPresented
    #endif"""),
        (opener, "        Button(action: openGainEditor) {"),
        (button_id, button_id + """
        #if DEBUG && targetEnvironment(simulator)
        .onAppear { GainProbe.noteOpener(proofOrigin, id: proofButtonID, action: openGainEditor) }
        .onDisappear { GainProbe.removeOpener(proofOrigin, id: proofButtonID) }
        #endif"""),
        (step, "        return Button { stepGain(delta) } label: {"),
        ("        .disabled(!gain.isEditing(owner) || !(0...100).contains(value + delta))",
         "        .disabled(!allowsStep(delta))"),
        (step_end, exact_id + """
        #if DEBUG && targetEnvironment(simulator)
        .onAppear { GainProbe.noteStep(delta, owner: owner) }
        #endif
    }

    private func allowsStep(_ delta: Int) -> Bool {
        gain.isEditing(owner) && (0...100).contains(value + delta)
    }

    private func stepGain(_ delta: Int) {
        // Same handler for visible buttons and the probe; it reads the live draft.
        guard let current = playback.listeningGain.previewPercent(for: owner) else { return }
        playback.previewListeningGain(Double(current + delta), owner: owner)
    }

    private var gainSliderBinding: Binding<Double> {
        Binding(get: { Double(value) }, set: { playback.previewListeningGain($0, owner: owner) })
    }

    private func applyGain() {
        if playback.applyListeningGain(owner) { dismiss() }
    }

    private func cancelGain() {
        playback.cancelListeningGain(owner)
        dismiss()
    }

    #if DEBUG && targetEnvironment(simulator)
    private func registerGainProbe(_ presentedOwner: UUID) {
        let instance = GainProbe.Editor(owner: presentedOwner, slider: gainSliderBinding, controlsAllow: allowsStep,
                                       step: stepGain)
        GainProbe.noteEditor(instance)
    }
    #endif

    var body: some View {
        #if DEBUG && targetEnvironment(simulator)
        let gainEditorOwner = owner
        #endif"""),
        (slider, "                    Slider(value: gainSliderBinding, in: 0...100, step: 1)"),
        (slider_id, slider_id + """
                    #if DEBUG && targetEnvironment(simulator)
                    .onAppear { GainProbe.noteSlider(owner) }
                    #endif"""),
        (apply, "                    Button(action: applyGain) {"),
        (cancel, '                    Button("action.cancel", action: cancelGain)'),
        (apply_id, apply_id + """
                    #if DEBUG && targetEnvironment(simulator)
                    .onReceive(GainProbe.editorCommands) { command in
                        GainProbe.perform(command, kind: .apply, owner: gainEditorOwner,
                                          isPresented: proofIsPresented, action: applyGain)
                    }
                    #endif"""),
        (cancel_id, cancel_id + """
                    #if DEBUG && targetEnvironment(simulator)
                    .onReceive(GainProbe.editorCommands) { command in
                        GainProbe.perform(command, kind: .cancel, owner: gainEditorOwner,
                                          isPresented: proofIsPresented, action: cancelGain)
                    }
                    #endif"""),
        (editor, """        .onAppear {
            playback.beginListeningGain(owner)
            #if DEBUG && targetEnvironment(simulator)
            registerGainProbe(gainEditorOwner)
            #endif
        }"""),
        (disappear, """        .onDisappear {
            playback.cancelListeningGain(owner)
            #if DEBUG && targetEnvironment(simulator)
            GainProbe.removeEditor(gainEditorOwner)
            #endif
        }"""),
    ])

    with (folder / "Playback.swift").open("a", encoding="utf-8") as target:
        target.write("""
#if DEBUG && targetEnvironment(simulator)
extension Playback {
    var qaGainPlayer: AVPlayer { player }
    var qaGainRequested: Bool { requestedPlayback }

    // Call only the real paused-selection primitive. Do not call Playback.play,
    // Playback.pause (session deactivation), or any AVAudioSession setter.
    func qaParkGainFixture(_ url: URL) {
        guard !requestedPlayback, player.rate == 0, player.currentItem == nil,
              current == nil, tracks.contains(url), url.lastPathComponent == "QA-Gain-Silence.wav"
        else { return }
        select(url)
    }
}
#endif
""")


def receipt(marker, phase, ticket, visual=False):
    if marker.is_symlink():
        raise RuntimeError("invalid gain signal path")
    if not marker.exists():
        return ""
    require(marker.is_file(), "invalid gain signal path")
    with marker.open("rb") as raw:
        signal = raw.read(129)
    require(len(signal) <= 128, "invalid gain signal length")
    observed, separator, value = signal.decode("ascii").partition(":")
    require(separator and observed == ticket, "gain signal is not from this launch")
    if value in {"started", "pass-" + phase} or (visual and phase == "edit" and value in {
            "shot-" + label for label in SETTINGS_SHOTS}):
        return value
    step, separator, reason = value[5:].partition(":")
    require(value.startswith("fail-") and separator and step in STEPS and reason in REASONS,
            "invalid gain diagnostic")
    return value


def launch_gain(device, marker, output, phase, ticket, timeout, visual=False):
    mark(output, "launch-gain-" + phase)
    extra = ("--qa-ios-gain-settings-visual", "-AppleLanguages", '("zh-Hans")', "-AppleLocale", "zh_CN") if visual else ()
    try:
        sim("launch", device, BUNDLE, "--qa-ios-gain-" + phase,
            "--qa-ios-gain-ticket=" + ticket, *extra, timeout=timeout)
    except subprocess.TimeoutExpired:
        # simctl may time out after launching. Never launch twice, and only
        # continue when the fresh app task proves the attempt with this ticket.
        try:
            value = receipt(marker, phase, ticket, visual=visual)
        except (OSError, UnicodeError, RuntimeError):
            mark(output, "fail-gain-" + phase + "-launch-invalid-receipt")
            raise
        if not value:
            mark(output, "fail-gain-" + phase + "-launch-unconfirmed")
            raise
        print("Gain " + phase + ": simctl timed out, but the native task confirmed this launch.", flush=True)


def observe(marker, output, phase, ticket, deadline, photograph=None):
    completed = []
    while time.monotonic() < deadline:
        try:
            value = receipt(marker, phase, ticket, visual=photograph is not None)
        except (OSError, UnicodeError, RuntimeError):
            mark(output, "fail-gain-" + phase + "-invalid-receipt")
            raise
        if value == "pass-" + phase:
            require(photograph is None or tuple(completed) == SETTINGS_SHOTS, "missing settings screenshots")
            mark(output, value)
            return
        if value.startswith("shot-"):
            label = value.removeprefix("shot-")
            if completed and label == completed[-1]:
                time.sleep(0.2)
                continue
            require(len(completed) < len(SETTINGS_SHOTS) and label == SETTINGS_SHOTS[len(completed)],
                    "settings screenshots out of order")
            photograph(label)
            completed.append(label)
            continue
        if value.startswith("fail-"):
            mark(output, value)
            raise RuntimeError("native gain probe rejected run: " + value)
        time.sleep(0.2)
    mark(output, "fail-gain-" + phase + "-timeout")
    raise RuntimeError("native gain result did not arrive")


def settings_frame(scratch, output, device, marker, ticket, deadline, seen, label):
    def still_expected():
        stage = receipt(marker, "edit", ticket, visual=True)
        if stage.startswith("fail-"):
            mark(output, stage)
            raise RuntimeError("native settings probe rejected run: " + stage)
        require(stage == "shot-" + label, "settings changed during screenshot validation")

    mark(output, "native-capture-" + label)
    png = scratch / (label + ".png")
    budget = deadline - time.monotonic()
    require(budget > 0, "settings screenshot deadline elapsed")
    sim("io", device, "screenshot", png, timeout=min(28, budget))
    still_expected()
    frame = thumbnail(png)
    require(has_content(frame) and all(distinct(frame, previous) for previous in seen),
            "invalid or duplicate native settings screenshot")
    still_expected()
    require(time.monotonic() < deadline, "settings screenshot validation expired")
    seen.append(frame)
    signal_host_to_app(marker.parent / ("qa-gain-visual-ack-" + label), ticket)


def run(scratch, output, settings_visual=False):
    device = boot_phone(output, exact_runtime=BASELINE_RUNTIME)
    installed = False
    try:
        mark(output, "verify-clean-simulator-container")
        require_clean_baseline_app(device, output)
        mark(output, "verify-instrumented-build")
        project = scratch / "ios"
        shutil.copytree(HERE.parent / "ios", project)
        instrument(project / "EarHaven")
        build = scratch / "derived"
        subprocess.run(["xcodebuild", "-quiet", "-project", "EarHaven.xcodeproj", "-scheme", "EarHaven",
                        "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
                        "-derivedDataPath", str(build), "CODE_SIGNING_ALLOWED=NO", "build"],
                       cwd=project, check=True, timeout=420)
        mark(output, "install-simulator-app")
        app = build / "Build/Products/Debug-iphonesimulator/EarHaven.app"
        sim("install", device, app, timeout=45)
        installed = True
        data = Path(sim("get_app_container", device, BUNDLE, "data", timeout=20))
        require(data.is_absolute() and (data / "tmp").is_dir(), "disposable app container is missing")
        clip = data / "tmp" / SILENT
        with wave.open(str(clip), "wb") as audio:
            audio.setparams((1, 2, 22050, 0, "NONE", "not compressed"))
            audio.writeframes(bytes(2 * 22050 * 6))
        before = hashlib.sha256(clip.read_bytes()).digest()
        if settings_visual:
            sim("ui", device, "appearance", "light", timeout=30)
            sim("ui", device, "content_size", "large", timeout=30)
            signals = ("ready", *("ack-" + label for label in SETTINGS_SHOTS))
            for name in signals:
                signal = data / "tmp" / ("qa-gain-visual-" + name)
                require(not (signal.exists() or signal.is_symlink() or signal.with_name(signal.name + ".pending").exists()
                             or signal.with_name(signal.name + ".pending").is_symlink()), "stale settings visual signal")
        session_deadline = time.monotonic() + (360 if settings_visual else 240)
        seen = []

        def remaining(limit):
            left = session_deadline - time.monotonic()
            require(left > 0, "gain verification total time budget elapsed")
            return min(limit, left)

        for phase in ("edit", "reopen"):
            marker = data / "tmp" / ("qa-gain-" + phase)
            require(not (marker.exists() or marker.is_symlink()), "stale gain evidence")
            ticket = secrets.token_hex(16)
            visual = settings_visual and phase == "edit"
            launch_gain(device, marker, output, phase, ticket, remaining(75), visual=visual)
            mark(output, "waiting-gain-" + phase)
            deadline = min(session_deadline, time.monotonic() + (255 if visual else 110))
            if visual:
                signal_host_to_app(data / "tmp" / "qa-gain-visual-ready", ticket)
                def photograph(label):
                    settings_frame(scratch, output, device, marker, ticket, deadline, seen, label)
                observe(marker, output, phase, ticket, deadline, photograph=photograph)
            else:
                observe(marker, output, phase, ticket, deadline)
            sim("terminate", device, BUNDLE, timeout=remaining(30))
        mark(output, "verify-silent-inputs")
        copied = data / "Library/Application Support/Audio" / SILENT
        require(hashlib.sha256(clip.read_bytes()).digest() == before and
                hashlib.sha256(copied.read_bytes()).digest() == before, "silent fixture bytes changed")
        if settings_visual:
            require(len(seen) == len(SETTINGS_SHOTS), "settings screenshots not validated")
            with (output / "screenshots.sha256").open("x", encoding="ascii") as manifest:
                for label in SETTINGS_SHOTS:
                    name = label + ".png"
                    shutil.copyfile(scratch / name, output / name)
                    digest = hashlib.sha256((output / name).read_bytes()).hexdigest()
                    require(digest == hashlib.sha256((scratch / name).read_bytes()).hexdigest(), "settings screenshot changed")
                    manifest.write(f"{digest}  {name}\n")
        mark(output, "pass: iOS 18.5 baseline; mounted settings and paused audio-player gain editors, "
                     "scripted one-point controls and boundaries, cancel rollback, restart persistence, "
                     "AVPlayer gain and unchanged simulator outputVolume samples within each launch. "
                     "No playback was requested; not taps, VoiceOver, hardware or audible output.")
    finally:
        if installed:
            try:
                sim("uninstall", device, BUNDLE, timeout=25)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                print("Could not uninstall the temporary gain proof app.", flush=True)
        if not shutdown(device):
            print("Could not confirm simulator shutdown.", flush=True)


if __name__ == "__main__":
    require((len(sys.argv) == 2 or (len(sys.argv) == 3 and sys.argv[2] == "--settings-visual"))
            and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and os.environ.get("DEVELOPER_DIR") == "/Applications/Xcode_16.4.app/Contents/Developer",
            "requires dedicated hosted iOS 18.5 lane")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a fresh output directory immediately under RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-gain-", dir=temp) as work:
        run(Path(work), out, settings_visual=len(sys.argv) == 3)
