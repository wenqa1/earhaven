"""Opt-in, disposable scene-scope Dynamic Type instrumentation. No simulator settings."""
from hashlib import sha256


def requested(message):
    lines = [s for s in message.splitlines() if s.strip().lower().startswith("qa-scene-ax5")]
    if lines and lines != ["QA-Scene-AX5: yes"]:
        raise ValueError("malformed or duplicate scene probe selection")
    return bool(lines)


def stage(work, test, receipt):
    source = work / "EarHaven/ListeningRoom.swift"
    if source.resolve(strict=True) != source or source.stat().st_nlink != 1:
        raise ValueError("expected disposable app source")
    payload = source.read_bytes()
    if (sha256(payload).hexdigest() != "955d0c61262e9ed8773ba8ad1397104d7cde112d5a2abc9436c0142e5c6b877b"
            or sha256(test).hexdigest() != "d733b9e4d89de30f233207eeb6e44fe312e7183b8df7fbbb0586ed4596024ba8"):
        raise ValueError("unreviewed scene probe input")
    root = b"            .task(id: !playback.loading && scenePhase == .active) { await runDebugFixtures() }"
    title = (b"                .fixedSize(horizontal: false, vertical: textSize.isAccessibilitySize)\n"
             b"                .frame(maxWidth: .infinity)\n"
             b"                .accessibilityAddTraits(.isHeader)")
    launch = b"        app.launch()"
    if payload.count(root) != 1 or payload.count(title) != 1 or test.count(launch) != 1:
        raise ValueError("changed scene probe hook")
    payload = payload.replace(root, root + b"""
            .task(id: scenePhase) { if scenePhase == .active { MovieAX5.activate() } }""")
    payload = payload.replace(title, title + b"""
                .onAppear { MovieAX5.observe(textSize, playback.playing) }
                .onChange(of: textSize) { MovieAX5.observe($0, playback.playing) }
                .onChange(of: playback.playing) { MovieAX5.observe(textSize, $0) }""") + PROBE
    test = test.replace(launch, b'        app.launchArguments.append("--qa-movie-scene-ax5")\n' + launch)
    source.write_bytes(payload)
    receipt.update(dynamic_type_scope="instrumented-window-scene", system_size_modified=False,
                   staged_room_sha256=sha256(payload).hexdigest(), test_sha256=sha256(test).hexdigest())
    return test


def confirm_build(products, test, output):
    app = products / "Debug-iphonesimulator/EarHaven.app"
    image = app / "EarHaven.debug.dylib"
    binary = app / "EarHaven"
    if not image.exists():
        image = binary
    flag = b"--qa-movie-scene-ax5"
    for file in {binary, image, test}:
        if (file.resolve(strict=True) != file or not file.is_file() or file.stat().st_size > 256 << 20
                or output("xcrun", "lipo", "-archs", str(file)) != "arm64"):
            raise ValueError("unexpected scene build")
    payload = image.read_bytes()
    if flag not in test.read_bytes() or flag not in payload or b"eh-movie-scene-size" not in payload:
        raise ValueError("compiled scene probe missing")


def new_witness(data):
    file = data / "tmp/eh-movie-scene-size"
    if file.resolve() != file or file.exists() or file.is_symlink():
        raise ValueError("unexpected pre-existing witness")
    return file


def confirm(file, checked_file):
    if file.resolve(strict=True) != file or file.stat().st_nlink != 1 or checked_file(file, 16) != b"AX5-paused":
        raise ValueError("scene, window and movie Dynamic Type not verified")


PROBE = b"""
#if DEBUG && targetEnvironment(simulator)
@MainActor
private enum MovieAX5 {
    static let target = UIContentSizeCategory.accessibilityExtraExtraExtraLarge
    static weak var scene: UIWindowScene?
    static var played = false

    static func activate() {
        let active = UIApplication.shared.connectedScenes.filter { $0.activationState == .foregroundActive }
        guard #available(iOS 17.0, *), active.count == 1, let current = active.first as? UIWindowScene,
              ProcessInfo.processInfo.arguments.contains("--qa-movie-scene-ax5") else { return }
        scene = current
        current.traitOverrides.preferredContentSizeCategory = target
    }

    static func observe(_ size: DynamicTypeSize, _ playing: Bool) {
        guard let scene, scene.activationState == .foregroundActive,
              scene.traitCollection.preferredContentSizeCategory == target,
              scene.keyWindow?.traitCollection.preferredContentSizeCategory == target,
              size == .accessibility5 else { fatalError("AX5 not observed") }
        played = played || playing
        let status = playing ? "AX5-playing" : (played ? "AX5-paused" : "AX5-ready")
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("eh-movie-scene-size")
        do { try Data(status.utf8).write(to: file, options: .atomic) }
        catch { fatalError("AX5 receipt unavailable") }
    }
}
#else
#error("Scene probe requires the disposable simulator Debug target")
#endif
"""
