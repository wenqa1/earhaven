#!/usr/bin/env python3
"""Opt-in iOS 18.5 volume proof. Mounts the real settings and audio-player editor.

Scripted native handlers/bindings, not taps. Never requests playback or starts
an audio session. No hardware, real-device system behavior, or audible proof.
"""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import wave

from ios_locale_smoke import (BASELINE_RUNTIME, BUNDLE, boot_phone, mark, require,
                              require_clean_baseline_app, shutdown, sim)

HERE = Path(__file__).resolve().parent
SILENT = "QA-Gain-Silence.wav"
STEPS = {"startup", "settings-upper", "settings-lower", "settings-cancel", "settings-apply",
         "park-silence", "hud-apply", "reopen"}
REASONS = {"startup", "opener", "editor", "app-gain", "system-sample", "unexpected-playback",
           "persist", "unclean", "boundary", "step", "import", "park", "operation"}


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
    editor = "        .onAppear { playback.beginListeningGain(owner) }"
    disappear = "        .onDisappear { playback.cancelListeningGain(owner) }"
    edit("ListeningGainView.swift", [
        (showing, showing + """
    #if DEBUG && targetEnvironment(simulator)
    @Environment(\\.gainProofOrigin) private var proofOrigin
    @State private var proofButtonID = UUID()
    #endif

    private func openGainEditor() { showing = true }"""),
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
    private func registerGainProbe() {
        let instance = GainProbe.Editor(owner: owner, slider: gainSliderBinding, controlsAllow: allowsStep,
                                       step: stepGain, apply: applyGain, cancel: cancelGain)
        GainProbe.noteEditor(instance)
    }
    #endif

    var body: some View {"""),
        (slider, "                    Slider(value: gainSliderBinding, in: 0...100, step: 1)"),
        (slider_id, slider_id + """
                    #if DEBUG && targetEnvironment(simulator)
                    .onAppear { GainProbe.noteSlider(owner) }
                    #endif"""),
        (apply, "                    Button(action: applyGain) {"),
        (cancel, '                    Button("action.cancel", action: cancelGain)'),
        (editor, """        .onAppear {
            playback.beginListeningGain(owner)
            #if DEBUG && targetEnvironment(simulator)
            registerGainProbe()
            #endif
        }"""),
        (disappear, """        .onDisappear {
            playback.cancelListeningGain(owner)
            #if DEBUG && targetEnvironment(simulator)
            GainProbe.removeEditor(owner)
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


def observe(data, output, phase, deadline):
    marker = data / "tmp" / ("qa-gain-" + phase)
    while time.monotonic() < deadline:
        value = marker.read_text(encoding="utf-8") if marker.is_file() else ""
        if value == "pass-" + phase:
            mark(output, value)
            return
        if value.startswith("fail-"):
            step, separator, reason = value[5:].partition(":")
            require(separator and step in STEPS and reason in REASONS, "invalid gain diagnostic")
            mark(output, value)
            raise RuntimeError("native gain probe rejected run: " + value)
        time.sleep(0.2)
    mark(output, "fail-gain-" + phase + "-timeout")
    raise RuntimeError("native gain result did not arrive")


def run(scratch, output):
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
        session_deadline = time.monotonic() + 240

        def remaining(limit):
            left = session_deadline - time.monotonic()
            require(left > 0, "gain verification total time budget elapsed")
            return min(limit, left)

        for phase in ("edit", "reopen"):
            marker = data / "tmp" / ("qa-gain-" + phase)
            require(not (marker.exists() or marker.is_symlink()), "stale gain evidence")
            mark(output, "launch-gain-" + phase)
            sim("launch", device, BUNDLE, "--qa-ios-gain-" + phase, timeout=remaining(75))
            mark(output, "waiting-gain-" + phase)
            observe(data, output, phase, min(session_deadline, time.monotonic() + 110))
            sim("terminate", device, BUNDLE, timeout=remaining(30))
        mark(output, "verify-silent-inputs")
        copied = data / "Library/Application Support/Audio" / SILENT
        require(hashlib.sha256(clip.read_bytes()).digest() == before and
                hashlib.sha256(copied.read_bytes()).digest() == before, "silent fixture bytes changed")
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
    require(len(sys.argv) == 2 and sys.platform == "darwin" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and os.environ.get("DEVELOPER_DIR") == "/Applications/Xcode_16.4.app/Contents/Developer",
            "requires dedicated hosted iOS 18.5 lane")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    out = Path(sys.argv[1]).resolve()
    require(out.parent == temp, "use a fresh output directory immediately under RUNNER_TEMP")
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-gain-", dir=temp) as work:
        run(Path(work), out)
