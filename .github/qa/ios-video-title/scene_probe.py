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
                .onAppear { MovieAX5.observe(textSize, playback.playing, playback.current) }
                .onChange(of: textSize) { MovieAX5.observe($0, playback.playing, playback.current) }
                .onChange(of: playback.playing) { MovieAX5.observe(textSize, $0, playback.current) }""") + PROBE
    test = test.replace(launch, b'        app.launchArguments.append("--qa-movie-scene-ax5")\n' + launch)
    entry = work / "EarHaven/EarHavenApp.swift"
    if entry.resolve(strict=True) != entry or entry.stat().st_nlink != 1:
        raise ValueError("expected disposable app entry")
    app = entry.read_bytes()
    start = b"                    await playback.openLibrary()"
    if (sha256(app).hexdigest() != "815146ffe0ea7f4ca6bf93be905532dcc35421498a603ca8a12d3b770c8d41fd"
            or app.count(start) != 1):
        raise ValueError("unreviewed app entry")
    app = app.replace(start, b"                    MovieBinding.begin()\n" + start) + BINDING
    entry.write_bytes(app)
    source.write_bytes(payload)
    receipt.update(dynamic_type_scope="instrumented-window-scene", system_size_modified=False,
                   staged_app_sha256=sha256(app).hexdigest(), staged_room_sha256=sha256(payload).hexdigest(),
                   test_sha256=sha256(test).hexdigest())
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
    required = (flag, b"eh-movie-scene-size", b"eh-movie-binding-challenge", b"eh-movie-binding-entry",
                b"eh-movie-binding-paused")
    if flag not in test.read_bytes() or not all(key in payload for key in required):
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

    static func observe(_ size: DynamicTypeSize, _ playing: Bool, _ movie: URL?) {
        guard let scene, scene.activationState == .foregroundActive,
              scene.traitCollection.preferredContentSizeCategory == target,
              scene.keyWindow?.traitCollection.preferredContentSizeCategory == target,
              size == .accessibility5 else { fatalError("AX5 not observed") }
        played = played || playing
        MovieBinding.observe(movie, pausedAfterPlayback: played && !playing)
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


# Only in the disposable scene build. The process key remains in memory until
# after the AX5 movie view has observed both playing and paused in this process.
BINDING = br"""
#if DEBUG && targetEnvironment(simulator)
import CryptoKit

@MainActor
enum MovieBinding {
    private static let key = SymmetricKey(size: .bits256)
    private static var initial: Snapshot?
    private static var completed = false

    private struct Snapshot: Equatable {
        let support: URL
        let movie: URL
        let binding: Data
    }

    private static func proof(_ phase: String, _ value: Snapshot) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: Data(phase.utf8) + value.binding, using: key))
    }

    private static func inode(_ url: URL) throws -> UInt64 {
        let attrs = try FileManager.default.attributesOfItem(atPath: url.path)
        guard let number = attrs[.systemFileNumber] as? NSNumber else { fatalError("Missing file identity") }
        return number.uint64Value
    }

    private static func read(_ url: URL, limit: Int) throws -> Data {
        let attrs = try FileManager.default.attributesOfItem(atPath: url.path)
        guard attrs[.type] as? FileAttributeType == .typeRegular,
              (attrs[.referenceCount] as? NSNumber)?.intValue == 1,
              let size = (attrs[.size] as? NSNumber)?.intValue, (1...limit).contains(size)
        else { fatalError("Unexpected binding file") }
        let bytes = try Data(contentsOf: url)
        guard bytes.count == size else { fatalError("Binding file changed") }
        return bytes
    }

    private static func snapshot() throws -> Snapshot {
        let files = FileManager.default
        let support = try files.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                    appropriateFor: nil, create: false)
        let root = support.deletingLastPathComponent().deletingLastPathComponent()
        let folder = support.appendingPathComponent("Audio", isDirectory: true)
        let movies = try files.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
        guard movies.count == 1, let movie = movies.first, movie.pathExtension == "mp4",
              movie.resolvingSymlinksInPath().path == movie.path else { fatalError("Unexpected movie") }
        let challenge = try read(support.appendingPathComponent("eh-movie-binding-challenge"), limit: 48)
        let bytes = try read(movie, limit: 8 << 20)
        guard challenge.count == 48, challenge.suffix(32) == Data(SHA256.hash(data: bytes))
        else { fatalError("Movie challenge failed") }
        let identity = "\(root.lastPathComponent):\(try inode(root)):\(try inode(movie))"
        return Snapshot(support: support, movie: movie, binding: challenge + Data(identity.utf8))
    }

    static func begin() {
        guard initial == nil, ProcessInfo.processInfo.arguments.contains("--qa-movie-scene-ax5")
        else { fatalError("Unexpected movie startup") }
        do {
            let value = try snapshot()
            let start = value.support.appendingPathComponent("eh-movie-binding-entry")
            try proof("entry", value).write(to: start, options: .withoutOverwriting)
            initial = value
        } catch { fatalError("Cannot bind movie startup") }
    }

    static func observe(_ current: URL?, pausedAfterPlayback: Bool) {
        guard let initial, current?.path == initial.movie.path else { fatalError("Unexpected movie selection") }
        guard pausedAfterPlayback, !completed else { return }
        do {
            let value = try snapshot()
            let start = value.support.appendingPathComponent("eh-movie-binding-entry")
            guard value == initial, try read(start, limit: 32) == proof("entry", value)
            else { fatalError("Movie binding changed") }
            let end = value.support.appendingPathComponent("eh-movie-binding-paused")
            let session = key.withUnsafeBytes { Data($0) }
            try (session + proof("paused", value)).write(to: end, options: .withoutOverwriting)
            completed = true
        } catch { fatalError("Cannot bind paused movie") }
    }
}
#else
#error("Movie binding requires the disposable simulator Debug target")
#endif
"""
