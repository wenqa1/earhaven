import Foundation

/// Offline rehearsal of a rebuild-v0 library, not a test of the player or legacy app.
@main
enum LocalColdRestoreSanity {
    private static let names = ["01-夜雨.wav", "02-回声.wav"]

    private struct Fixture {
        let root: URL
        var audio: URL { root.appendingPathComponent("Audio", isDirectory: true) }
        var media: [URL] { LocalColdRestoreSanity.names.map { audio.appendingPathComponent($0) } }
        var catalog: MediaIdentityStore { MediaIdentityStore(url: root.appendingPathComponent("MediaCatalog.v1.json")) }
        var playlists: LocalPlaylistStore { LocalPlaylistStore(url: catalog.url.appendingPathExtension("playlists-v1")) }
        var checkpoint: QueueCheckpointStore {
            QueueCheckpointStore(url: root.appendingPathComponent("LocalPlayback", isDirectory: true)
                .appendingPathComponent("MediaCatalog.v1.json.checkpoint-v1"))
        }
        var trackedFiles: [URL] { media + [catalog.url, playlists.url, checkpoint.url] }
    }

    private enum Failed: Error { case check(String) }

    private static func require(_ condition: @autoclosure () throws -> Bool, _ message: String) throws {
        if try !condition() { throw Failed.check(message) }
    }

    private static func tinyWave(sample: UInt8) -> Data {
        // Valid 12-second 8-kHz mono signed-16 PCM, never decoded or played here.
        let sampleCount = 12 * 8_000
        var data = Data()
        func text(_ value: String) { data.append(contentsOf: value.utf8) }
        func little(_ value: Int, bytes: Int) {
            for index in 0..<bytes { data.append(UInt8(truncatingIfNeeded: value >> (8 * index))) }
        }
        text("RIFF"); little(36 + sampleCount * 2, bytes: 4); text("WAVEfmt ")
        little(16, bytes: 4); little(1, bytes: 2); little(1, bytes: 2)
        little(8_000, bytes: 4); little(16_000, bytes: 4); little(2, bytes: 2); little(16, bytes: 2)
        text("data"); little(sampleCount * 2, bytes: 4)
        for _ in 0..<sampleCount { data.append(sample); data.append(0) }
        return data
    }

    private static func verify(_ fixture: Fixture, first: UUID, second: UUID, list: UUID) throws {
        guard let catalog = try fixture.catalog.read() else { throw Failed.check("migrated catalog missing") }
        try require(catalog.id(for: names[0]) == first && catalog.id(for: names[1]) == second
                    && catalog.favorites == [first], "migrated identities or favorite changed on cold reopen")
        let playlists = try fixture.playlists.load().playlists
        try require(playlists.count == 1 && playlists.first?.id == list && playlists.first?.members == [second, first],
                    "ordered playlist did not reopen with the migrated IDs")
        guard let cue = try fixture.checkpoint.read() else { throw Failed.check("checkpoint missing") }
        try require(cue.current == second && cue.eligibleOrder(Set(catalog.entries.map(\.id))) == [second, first]
                    && cue.positionMilliseconds == 7_000 && cue.seekSeconds(duration: 12) == 7,
                    "cold checkpoint lost its migrated track, queue order or 7-second cue")
        let keys = try JSONSerialization.jsonObject(with: Data(contentsOf: fixture.checkpoint.url)) as? [String: Any]
        try require(Set(keys?.keys.map { $0 } ?? []) ==
                    ["version", "ordered", "current", "positionMilliseconds", "durationMilliseconds"],
                    "checkpoint persisted extra state including possible play intent")
    }

    static func main() throws {
        let args = CommandLine.arguments
        if args.count == 6, args[1] == "--verify", let first = UUID(uuidString: args[3]),
           let second = UUID(uuidString: args[4]), let list = UUID(uuidString: args[5]) {
            try verify(Fixture(root: URL(fileURLWithPath: args[2], isDirectory: true)), first: first, second: second, list: list)
            return
        }
        try require(args.count == 1, "unexpected arguments")
        let files = FileManager.default
        let fixture = Fixture(root: files.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true))
        try files.createDirectory(at: fixture.root, withIntermediateDirectories: false)
        defer { try? files.removeItem(at: fixture.root) }
        try files.createDirectory(at: fixture.audio, withIntermediateDirectories: false)
        try files.createDirectory(at: fixture.checkpoint.url.deletingLastPathComponent(), withIntermediateDirectories: false)
        let waveBytes = [tinyWave(sample: 0), tinyWave(sample: 11)]
        for (url, wave) in zip(fixture.media, waveBytes) { try wave.write(to: url, options: .atomic) }
        // Only filenames and the old favorites values exist here, as in the rebuild's v0.
        let oldFavorites = [names[0], names[0], "missing.wav"]
        let filenames = try files.contentsOfDirectory(atPath: fixture.audio.path)
        let catalog = try fixture.catalog.open(fileNames: filenames, legacyFavorites: oldFavorites)
        guard let a = catalog.id(for: names[0]), let b = catalog.id(for: names[1]),
              let cue = QueueCheckpoint.capture(ordered: [b, a], current: b, seconds: 7, duration: 12),
              let list = try fixture.playlists.update(.create("QA 夜色")).playlists.first else {
            throw Failed.check("could not stage migrated track and playlist")
        }
        try require(a != b && catalog.favorites == [a], "unexpected v0 migration")
        _ = try fixture.playlists.update(.add(list.id, b), availableIDs: Set(catalog.entries.map(\.id)))
        _ = try fixture.playlists.update(.add(list.id, a), availableIDs: Set(catalog.entries.map(\.id)))
        try fixture.checkpoint.write(cue)
        let before = try fixture.trackedFiles.map { try Data(contentsOf: $0) }
        try require(Array(before.prefix(2)) == waveBytes, "migration changed managed media")

        let cold = Process()
        cold.executableURL = URL(fileURLWithPath: args[0])
        cold.arguments = ["--verify", fixture.root.path, a.uuidString, b.uuidString, list.id.uuidString]
        try cold.run()
        cold.waitUntilExit()
        try require(cold.terminationReason == .exit && cold.terminationStatus == 0, "cold verification process failed")
        try require(try fixture.trackedFiles.map { try Data(contentsOf: $0) } == before, "cold reopen rewrote bytes")

        var future = cue
        future.version = cue.version + 1
        let futureBytes = try JSONEncoder().encode(future)
        try futureBytes.write(to: fixture.checkpoint.url, options: .atomic)
        do {
            try fixture.checkpoint.write(nil)
            throw Failed.check("future checkpoint was accepted or cleared")
        } catch QueueCheckpoint.Invalid.content {}
        let protected = Array(before.dropLast()) + [futureBytes]
        try require(try fixture.trackedFiles.map { try Data(contentsOf: $0) } == protected,
                    "future checkpoint rejection changed protected bytes")
        print("Rebuild-v0 cold restore: IDs, favorites, playlist, 7s cue, no play intent, exact bytes and future checkpoint protection passed")
    }
}
