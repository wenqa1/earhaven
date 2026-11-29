import AVFoundation
import EarHavenDomain
import Foundation

actor LocalPlaybackLibrary {
    private let audio: any AudioRepository
    private let locations: any AudioLocationRepository
    private let saveTrack: @Sendable (PlaybackTrack) async throws -> Void
    #if DEBUG && targetEnvironment(simulator)
    private var didImportSimulatorFixture = false
    #endif

    init(
        audio: any AudioRepository,
        locations: any AudioLocationRepository,
        saveTrack: @escaping @Sendable (PlaybackTrack) async throws -> Void
    ) {
        self.audio = audio
        self.locations = locations
        self.saveTrack = saveTrack
    }

    func availableTracks() async throws -> [PlaybackTrack] {
        #if DEBUG && targetEnvironment(simulator)
        if !didImportSimulatorFixture,
           let rawID = ProcessInfo.processInfo.environment["EARHAVEN_UI_TEST_TONE_ID"],
           let toneID = UUID(uuidString: rawID) {
            didImportSimulatorFixture = true
            let fixture = try Self.makeSimulatorFixture(id: toneID)
            defer { try? FileManager.default.removeItem(at: fixture) }
            try await importAudio(from: fixture)
        }
        #endif
        async let savedAudio = audio.list()
        let savedLocations = try await locations.list()
        let items = try await savedAudio
        let audioByID = Dictionary(uniqueKeysWithValues: items.map { ($0.id, $0) })
        let tracks: [PlaybackTrack] = savedLocations.compactMap { location in
            guard location.isAvailable, case .local = location.address, let item = audioByID[location.audioID] else { return nil }
            return PlaybackTrack(audio: item, location: location)
        }
        return tracks.sorted { first, second in
            let comparison = first.audio.title.localizedStandardCompare(second.audio.title)
            return comparison == .orderedSame ? first.location.id < second.location.id : comparison == .orderedAscending
        }
    }

    func importAudio(from source: URL) async throws {
        let id = UUID().uuidString
        let fileName = source.pathExtension.isEmpty ? id : "\(id).\(source.pathExtension)"
        let path = "ImportedAudio/\(fileName)"
        let target = try Self.fileURL(for: path)
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)

        do {
            try Self.copyDocument(from: source, to: target)
            let asset = AVURLAsset(url: target)
            guard try await asset.load(.isPlayable), !(try await asset.loadTracks(withMediaType: .audio)).isEmpty else {
                throw LibraryError.unreadableAudio
            }
            let duration = milliseconds(from: try await asset.load(.duration))
            let title = source.deletingPathExtension().lastPathComponent
            let audio = AudioItem(id: id, title: title, durationMs: duration)
            let location = AudioLocation(id: UUID().uuidString, audioID: id, address: .local(path: path))
            try await saveTrack(PlaybackTrack(audio: audio, location: location))
        } catch {
            try? FileManager.default.removeItem(at: target)
            throw error
        }
    }

    static func fileURL(for path: String) throws -> URL {
        let support = try FileManager.default.url(
            for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true
        ).resolvingSymlinksInPath()
        let file = (path.hasPrefix("/") ? URL(fileURLWithPath: path) : support.appendingPathComponent(path))
            .standardizedFileURL.resolvingSymlinksInPath()
        guard file.path.hasPrefix(support.path + "/") else { throw LibraryError.invalidPath }
        return file
    }

    private static func copyDocument(from source: URL, to destination: URL) throws {
        let access = source.startAccessingSecurityScopedResource()
        defer { if access { source.stopAccessingSecurityScopedResource() } }
        var coordinationError: NSError?
        var copyError: Error?
        NSFileCoordinator().coordinate(readingItemAt: source, options: .withoutChanges, error: &coordinationError) { file in
            do { try FileManager.default.copyItem(at: file, to: destination) }
            catch { copyError = error }
        }
        if let coordinationError { throw coordinationError }
        if let copyError { throw copyError }
    }

    #if DEBUG && targetEnvironment(simulator)
    private static func makeSimulatorFixture(id: UUID) throws -> URL {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("A3 audio \(id.uuidString).wav")
        let frames = 20 * 8_000
        var wav = Data("RIFF".utf8)
        func append<Integer: FixedWidthInteger>(_ value: Integer) {
            var littleEndian = value.littleEndian
            withUnsafeBytes(of: &littleEndian) { wav.append(contentsOf: $0) }
        }
        append(UInt32(36 + frames * 2))
        wav.append(contentsOf: "WAVEfmt ".utf8)
        append(UInt32(16))
        append(UInt16(1))
        append(UInt16(1))
        append(UInt32(8_000))
        append(UInt32(16_000))
        append(UInt16(2))
        append(UInt16(16))
        wav.append(contentsOf: "data".utf8)
        append(UInt32(frames * 2))
        for frame in 0..<frames { append(Int16((frame % 80 - 40) * 90)) }
        try wav.write(to: file, options: .atomic)
        return file
    }
    #endif

    private enum LibraryError: Error {
        case invalidPath, unreadableAudio
    }
}

func milliseconds(from time: CMTime) -> Int64? {
    let milliseconds = time.seconds * 1_000
    guard milliseconds.isFinite, milliseconds >= 0, milliseconds < Double(Int64.max) else { return nil }
    return Int64(milliseconds.rounded(.down))
}
