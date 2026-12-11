import AVFoundation
import EarHavenDomain
import Foundation

struct ImportReview: Sendable {
    let job: ImportJob
    let artwork: [String: Data]
    let canTrashSource: Bool
    let savedChoice: ImportCoverChoice?
}

struct ImportCoverChoice: Codable, Sendable {
    let frame: ImportFrameCandidate?
    let photo: Data?
    let trashSource: Bool
}

enum ImportOutcome: Sendable {
    case imported, duplicate, checkingCover, sourceRetained, skipped
}

actor LocalPlaybackLibrary {
    private let audio: any AudioRepository
    private let locations: any AudioLocationRepository
    private let covers: any CoverRepository
    private let jobs: any ImportJobRepository
    private let saveImportBatch: @Sendable ([ImportJob]) async throws -> Void
    private let saveTrack: @Sendable (PlaybackTrack, Cover?, ImportJob?) async throws -> Void
    private var queuedSources: [String: URL] = [:]
    #if DEBUG && targetEnvironment(simulator)
    private var didImportSimulatorFixture = false
    #endif

    init(
        audio: any AudioRepository,
        locations: any AudioLocationRepository,
        covers: any CoverRepository,
        jobs: any ImportJobRepository,
        saveImportBatch: @escaping @Sendable ([ImportJob]) async throws -> Void,
        saveTrack: @escaping @Sendable (PlaybackTrack, Cover?, ImportJob?) async throws -> Void
    ) {
        self.audio = audio
        self.locations = locations
        self.covers = covers
        self.jobs = jobs
        self.saveImportBatch = saveImportBatch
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
            let job = try await enqueueSimulatorFixture(fixture)
            _ = try await process(id: job.id)
        }
        #endif
        async let savedAudio = audio.list()
        async let savedCovers = covers.list()
        let savedLocations = try await locations.list()
        let items = try await savedAudio
        let selectedCovers = try await savedCovers.filter(\.isSelected)
        let artworkByID = Dictionary(selectedCovers.compactMap { cover in cover.imagePath.map { (cover.audioID, $0) } }, uniquingKeysWith: { first, _ in first })
        let audioByID = Dictionary(uniqueKeysWithValues: items.map { ($0.id, $0) })
        let tracks: [PlaybackTrack] = savedLocations.compactMap { location in
            guard location.isAvailable, case .local = location.address, let item = audioByID[location.audioID] else { return nil }
            return PlaybackTrack(audio: item, location: location, artworkPath: artworkByID[item.id])
        }
        return tracks.sorted { first, second in
            let comparison = first.audio.title.localizedStandardCompare(second.audio.title)
            return comparison == .orderedSame ? first.location.id < second.location.id : comparison == .orderedAscending
        }
    }

    func importJobs() async throws -> [ImportJob] {
        try await jobs.list().filter {
            $0.stage != .done && $0.stage != .canceled && ($0.inputPath != nil || $0.stage == .failed)
        }
    }

    func recoverImports() async {
        guard let recorded = try? await jobs.list() else { return }
        let registeredAudioIDs = (try? await audio.list()).map { Set($0.map(\.id)) }
        for job in recorded {
            if job.stage != .done, let registeredAudioIDs, !registeredAudioIDs.contains(job.id) {
                Self.removeUncommittedOutput(for: job)
            }
            if job.stage == .done || job.stage == .canceled {
                try? FileManager.default.removeItem(at: Self.jobDirectory(job.id))
            }
        }
    }

    func enqueue(_ sources: [URL]) async throws -> [ImportJob] {
        let batch = sources.map(Self.makeJob)
        try await saveImportBatch(batch)
        for (source, job) in zip(sources, batch) {
            queuedSources[job.id] = source
            // Record every selection before opening bookmarks or copying audio from a file provider.
            if let bookmark = ImportMedia.bookmark(source), let directory = try? Self.jobDirectory(job.id) {
                try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try? bookmark.write(to: directory.appendingPathComponent("original.bookmark"), options: .atomic)
            }
        }
        return batch
    }

    private static func makeJob(_ source: URL) -> ImportJob {
        let id = UUID().uuidString
        let ext = safeExtension(source.pathExtension)
        let input = "ImportStaging/\(id)/source\(ext)"
        return ImportJob(id: id, displayName: source.deletingPathExtension().lastPathComponent, inputPath: input)
    }

    func process(id: String) async throws -> ImportOutcome {
        guard let job = try await jobs.get(id: id), job.stage != .done, job.stage != .canceled else { return .skipped }
        if job.stage == .confirming { return .checkingCover }
        do {
            try Task.checkCancellation()
            let source = try Self.inputURL(job)
            try await saveStage(.probing, 0.10, for: job)
            if !FileManager.default.fileExists(atPath: source.path) {
                let original = try queuedSources[id] ?? Self.reopenOriginal(job)
                try Self.stageSource(original, to: source)
            }
            queuedSources.removeValue(forKey: id)
            let digest = try ImportMedia.digest(source)
            let pending = try await isDuplicatePending(job, digest: digest)
            let alreadySaved = try await isDuplicateSaved(job, source: source, digest: digest)
            if alreadySaved || pending {
                try await finishWithoutTrack(job)
                return .duplicate
            }
            let asset = AVURLAsset(url: source)
            let videoTracks = try await asset.loadTracks(withMediaType: .video)
            let audioTracks = try await asset.loadTracks(withMediaType: .audio)
            guard let first = audioTracks.first else { throw ImportMedia.Failure.noAudio }
            let duration = milliseconds(from: try await asset.load(.duration))
            if videoTracks.isEmpty {
                guard try await asset.load(.isPlayable) else { throw ImportMedia.Failure.unreadable }
                let embedded = await ImportMedia.embeddedCover(from: asset)
                try Task.checkCancellation()
                try await finish(job, source: source, digest: digest, duration: duration, video: false, selection: nil, custom: embedded, trash: false)
                return .imported
            }
            let output = try Self.jobDirectory(job.id).appendingPathComponent("audio.m4a")
            if job.stage != .covering || !FileManager.default.fileExists(atPath: output.path) {
                try await saveStage(.extracting, 0.32, for: job)
                #if DEBUG && targetEnvironment(simulator)
                if ProcessInfo.processInfo.environment["EARHAVEN_UI_TEST_HOLD_EXTRACTION"] == job.displayName {
                    try await Task.sleep(nanoseconds: 60_000_000_000)
                }
                #endif
                let pending = output.deletingLastPathComponent().appendingPathComponent("audio-partial.m4a")
                try? FileManager.default.removeItem(at: pending)
                defer { try? FileManager.default.removeItem(at: pending) }
                try await ImportMedia.exportAudio(track: first, to: pending)
                try Task.checkCancellation()
                try Self.replacePrivateFile(from: pending, to: output)
            }
            try await saveStage(.covering, 0.76, for: job)
            let frames = try await ImportMedia.frameCandidates(
                from: asset, durationMs: duration ?? 0, directory: "ImportStaging/\(job.id)"
            )
            try Task.checkCancellation()
            let hashFile = try Self.jobDirectory(job.id).appendingPathComponent("source-sha256")
            try Data(digest.utf8).write(to: hashFile, options: .atomic)
            try await saveStage(.confirming, 0.90, for: job, frames: frames)
            return .checkingCover
        } catch {
            if !Task.isCancelled { try await markFailed(job, error: error) }
            throw error
        }
    }

    func review(id: String) async throws -> ImportReview {
        guard let job = try await jobs.get(id: id), job.stage == .confirming else { throw ImportMedia.Failure.missingInput }
        var artwork: [String: Data] = [:]
        let prefix = "ImportStaging/\(job.id)/frame-"
        for candidate in job.candidateFrames {
            guard let path = candidate.imagePath, path.hasPrefix(prefix),
                  let url = try? Self.fileURL(for: path), let data = try? Data(contentsOf: url) else { continue }
            artwork[path] = data
        }
        let directory = try Self.jobDirectory(job.id)
        let saved = try? Data(contentsOf: directory.appendingPathComponent("cover-choice.json"))
        let savedChoice = saved.flatMap { try? JSONDecoder().decode(ImportCoverChoice.self, from: $0) }
        let canTrashSource = FileManager.default.fileExists(atPath: directory.appendingPathComponent("original.bookmark").path)
        return ImportReview(job: job, artwork: artwork, canTrashSource: canTrashSource, savedChoice: savedChoice)
    }

    func confirm(
        id: String, selection: ImportFrameCandidate?, photo: Data?, trash: Bool,
        onPublishingRecords: @escaping @MainActor @Sendable () -> Void
    ) async throws -> ImportOutcome {
        let review = try await review(id: id)
        let job = review.job
        if let selection, !job.candidateFrames.contains(selection) || selection.imagePath.flatMap({ review.artwork[$0] }) == nil {
            throw ImportMedia.Failure.invalidCover
        }
        let cover = try photo.map(ImportMedia.normalizedCover(from:))
        let choice = ImportCoverChoice(frame: cover == nil ? selection : nil, photo: cover, trashSource: trash && review.canTrashSource)
        let directory = try Self.jobDirectory(id)
        try Task.checkCancellation()
        try JSONEncoder().encode(choice).write(to: directory.appendingPathComponent("cover-choice.json"), options: .atomic)
        let source = try Self.inputURL(job)
        let digest = try ImportMedia.digest(source)
        if try await isDuplicateSaved(job, source: source, digest: digest) {
            try await finishWithoutTrack(job)
            return .duplicate
        }
        let output = directory.appendingPathComponent("audio.m4a")
        let asset = AVURLAsset(url: output)
        let duration = milliseconds(from: try await asset.load(.duration))
        return try await finish(job, source: output, digest: digest, duration: duration, video: true,
                                selection: choice.frame, custom: choice.photo, trash: choice.trashSource,
                                onPublishingRecords: onPublishingRecords)
    }

    func failureMessage(for id: String) -> String {
        guard let file = try? Self.jobDirectory(id).appendingPathComponent("failure.txt"),
              let code = try? String(contentsOf: file, encoding: .utf8) else { return "此次导入失败，可重试。" }
        switch code {
        case "noAudio": return "文件没有音轨。"
        case "unsupported": return "无法提取此文件的音频，请检查视频格式。"
        case "missingInput": return "无法再次读取源文件，请重新选择。"
        default: return "此次导入失败，可重试。"
        }
    }

    func cancel(id: String) async throws {
        guard let job = try await jobs.get(id: id), ![.done, .canceled].contains(job.stage) else { return }
        let hasSavedAudio = try await audio.get(id: id) != nil
        try await jobs.save(ImportJob(id: job.id, displayName: job.displayName, inputPath: job.inputPath,
                                     stage: .canceled, progress: job.progress))
        queuedSources.removeValue(forKey: id)
        if !hasSavedAudio { Self.removeUncommittedOutput(for: job) }
        try? FileManager.default.removeItem(at: Self.jobDirectory(id))
    }

    private static func removeUncommittedOutput(for job: ImportJob) {
        guard UUID(uuidString: job.id) != nil else { return }
        let inputExtension = job.inputPath.map { URL(fileURLWithPath: $0).pathExtension } ?? ""
        let prefix = "ImportedAudio/\(job.id)"
        let paths: Set = [prefix + safeExtension(inputExtension), prefix + ".m4a", "ImportedCovers/\(job.id).jpg"]
        for path in paths {
            for candidate in [path, path + ".partial"] {
                try? FileManager.default.removeItem(at: fileURL(for: candidate))
            }
        }
    }

    private func isDuplicateSaved(_ job: ImportJob, source: URL, digest: String) async throws -> Bool {
        let existing = try await audio.list().filter { $0.id != job.id }
        if existing.contains(where: { $0.dedupeKey == digest }) { return true }

        // Imports made before hashing still have the original audio bytes in the private library.
        let unhashed = Set(existing.filter { $0.dedupeKey == nil && $0.origin == .localAudio }.map(\.id))
        guard !unhashed.isEmpty,
              let size = try? source.resourceValues(forKeys: [.fileSizeKey]).fileSize else { return false }
        for location in try await locations.list() where location.isAvailable && unhashed.contains(location.audioID) {
            try Task.checkCancellation()
            guard case .local(let path) = location.address, let file = try? Self.fileURL(for: path),
                  (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) == size else { continue }
            if (try? ImportMedia.digest(file)) == digest { return true }
        }
        try Task.checkCancellation()
        return false
    }

    private func isDuplicatePending(_ job: ImportJob, digest: String) async throws -> Bool {
        let unfinished = try await jobs.list().filter { $0.id != job.id && $0.stage == .confirming }
        return unfinished.contains { item in
            guard let path = try? Self.jobDirectory(item.id).appendingPathComponent("source-sha256"),
                  let saved = try? String(contentsOf: path, encoding: .utf8) else { return false }
            return saved == digest
        }
    }

    private func saveStage(_ stage: ImportStage, _ progress: Double, for job: ImportJob, frames: [ImportFrameCandidate] = []) async throws {
        try Task.checkCancellation()
        try await jobs.save(ImportJob(id: job.id, displayName: job.displayName, inputPath: job.inputPath,
                                     stage: stage, progress: progress, candidateFrames: frames))
    }

    private func markFailed(_ job: ImportJob, error: Error) async throws {
        guard let latest = try await jobs.get(id: job.id), latest.stage != .done, latest.stage != .canceled else { return }
        let code: String
        switch error as? ImportMedia.Failure {
        case .noAudio: code = "noAudio"
        case .unsupported: code = "unsupported"
        case .missingInput: code = "missingInput"
        default: code = "unknown"
        }
        try? Data(code.utf8).write(to: Self.jobDirectory(job.id).appendingPathComponent("failure.txt"), options: .atomic)
        try await saveStage(.failed, latest.progress, for: latest)
    }

    private func finishWithoutTrack(_ job: ImportJob) async throws {
        try Task.checkCancellation()
        Self.removeUncommittedOutput(for: job)
        try await jobs.save(ImportJob(id: job.id, displayName: job.displayName, stage: .done, progress: 1))
        try? FileManager.default.removeItem(at: Self.jobDirectory(job.id))
    }

    @discardableResult
    private func finish(
        _ job: ImportJob, source: URL, digest: String, duration: Int64?, video: Bool,
        selection: ImportFrameCandidate?, custom: Data?, trash: Bool,
        onPublishingRecords: (@MainActor @Sendable () -> Void)? = nil
    ) async throws -> ImportOutcome {
        let path = "ImportedAudio/\(job.id)\(Self.safeExtension(source.pathExtension))"
        let target = try Self.fileURL(for: path)
        let artwork = selection.flatMap(\.imagePath)
        let coverType: CoverKind = custom != nil && video ? .custom : selection?.isSuggested == true ? .auto : selection != nil ? .frame : .auto
        let coverPath = artwork != nil || custom != nil ? "ImportedCovers/\(job.id).jpg" : nil
        let cover = coverPath.map { Cover(id: job.id, audioID: job.id, kind: coverType, imagePath: $0,
                                          framePositionMs: custom == nil ? selection?.positionMs : nil, isSelected: true) }
        let track = PlaybackTrack(
            audio: AudioItem(id: job.id, title: job.displayName, durationMs: duration, origin: video ? .video : .localAudio, dedupeKey: digest, coverMode: coverType),
            location: AudioLocation(id: job.id, audioID: job.id, address: .local(path: path)), artworkPath: coverPath
        )
        let complete = ImportJob(id: job.id, displayName: job.displayName, stage: .done, progress: 1)
        let coverURL = try coverPath.map(Self.fileURL(for:))
        try Task.checkCancellation()
        do {
            try Self.publishPrivateFile(from: source, to: target)
            if let coverURL {
                if let custom {
                    try FileManager.default.createDirectory(at: coverURL.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try custom.write(to: coverURL, options: .atomic)
                } else if let artwork {
                    try Self.publishPrivateFile(from: Self.fileURL(for: artwork), to: coverURL)
                }
            }
            if let onPublishingRecords { await onPublishingRecords() }
            #if DEBUG && targetEnvironment(simulator)
            if ProcessInfo.processInfo.environment["EARHAVEN_UI_TEST_HOLD_CONFIRMATION"] == job.displayName {
                try await Task.sleep(nanoseconds: 60_000_000_000)
            }
            #endif
            try Task.checkCancellation()
            try await saveTrack(track, cover, complete)
        } catch {
            Self.removeUncommittedOutput(for: job)
            throw error
        }
        let directory = try Self.jobDirectory(job.id)
        defer { try? FileManager.default.removeItem(at: directory) }
        // Recovery removes staging for committed jobs and leaves their source video in place.
        if trash {
            do {
                let bookmark = try Data(contentsOf: directory.appendingPathComponent("original.bookmark"))
                try ImportMedia.trashOriginal(bookmark, matching: digest)
            } catch { return .sourceRetained }
        }
        return .imported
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

    private static func jobDirectory(_ id: String) throws -> URL {
        guard UUID(uuidString: id) != nil else { throw LibraryError.invalidPath }
        return try fileURL(for: "ImportStaging/\(id)")
    }

    private static func inputURL(_ job: ImportJob) throws -> URL {
        guard let path = job.inputPath, path.hasPrefix("ImportStaging/\(job.id)/source") else { throw ImportMedia.Failure.missingInput }
        return try fileURL(for: path)
    }

    private static func reopenOriginal(_ job: ImportJob) throws -> URL {
        guard let bookmark = try? Data(contentsOf: jobDirectory(job.id).appendingPathComponent("original.bookmark")) else {
            throw ImportMedia.Failure.missingInput
        }
        var stale = false
        guard let source = try? URL(resolvingBookmarkData: bookmark, options: [], relativeTo: nil, bookmarkDataIsStale: &stale), !stale else {
            throw ImportMedia.Failure.missingInput
        }
        return source
    }

    private static func safeExtension(_ ext: String) -> String {
        guard !ext.isEmpty, ext.count <= 12, ext.utf8.allSatisfy({ (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) }) else { return "" }
        return "." + ext.lowercased()
    }

    private static func stageSource(_ source: URL, to target: URL) throws {
        let directory = target.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let partial = directory.appendingPathComponent("source-partial")
        try? FileManager.default.removeItem(at: partial)
        defer { try? FileManager.default.removeItem(at: partial) }
        try ImportMedia.copyDocument(from: source, to: partial)
        try Task.checkCancellation()
        try replacePrivateFile(from: partial, to: target)
    }

    private static func publishPrivateFile(from source: URL, to destination: URL) throws {
        let parent = destination.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: parent, withIntermediateDirectories: true)
        let partial = parent.appendingPathComponent(destination.lastPathComponent + ".partial")
        try? FileManager.default.removeItem(at: partial)
        defer { try? FileManager.default.removeItem(at: partial) }
        do { try FileManager.default.linkItem(at: source, to: partial) }
        catch { try FileManager.default.copyItem(at: source, to: partial) }
        try replacePrivateFile(from: partial, to: destination)
    }

    private static func replacePrivateFile(from partial: URL, to destination: URL) throws {
        if FileManager.default.fileExists(atPath: destination.path) {
            _ = try FileManager.default.replaceItemAt(destination, withItemAt: partial)
        } else {
            try FileManager.default.moveItem(at: partial, to: destination)
        }
    }

    #if DEBUG && targetEnvironment(simulator)
    func enqueueSimulatorFixture(_ source: URL) async throws -> ImportJob {
        let job = Self.makeJob(source)
        try Self.stageSource(source, to: Self.inputURL(job))
        try await jobs.save(job)
        return job
    }

    private static func makeSimulatorFixture(id: UUID) throws -> URL {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("A3 audio \(id.uuidString).wav")
        let frames = 20 * 8_000
        var wav = Data("RIFF".utf8)
        func append<Integer: FixedWidthInteger>(_ value: Integer) {
            var littleEndian = value.littleEndian
            withUnsafeBytes(of: &littleEndian) { wav.append(contentsOf: $0) }
        }
        let marker = Data(id.uuidString.utf8)
        append(UInt32(36 + frames * 2 + 8 + marker.count))
        wav.append(contentsOf: "WAVEfmt ".utf8)
        append(UInt32(16))
        append(UInt16(1))
        append(UInt16(1))
        append(UInt32(8_000))
        append(UInt32(16_000))
        append(UInt16(2))
        append(UInt16(16))
        wav.append(contentsOf: "JUNK".utf8)
        append(UInt32(marker.count))
        wav.append(marker)
        wav.append(contentsOf: "data".utf8)
        append(UInt32(frames * 2))
        for frame in 0..<frames { append(Int16((frame % 80 - 40) * 90)) }
        try wav.write(to: file, options: .atomic)
        return file
    }
    #endif

    private enum LibraryError: Error {
        case invalidPath
    }
}

func milliseconds(from time: CMTime) -> Int64? {
    let milliseconds = time.seconds * 1_000
    guard milliseconds.isFinite, milliseconds >= 0, milliseconds < Double(Int64.max) else { return nil }
    return Int64(milliseconds.rounded(.down))
}
