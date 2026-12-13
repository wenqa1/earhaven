import AVFoundation
import Foundation

enum AudioProblem: Error {
    case access, duplicate, format, library, playback
}

/// Only the copies committed in this folder belong to the library.
/// The original file is never retained, moved or removed.
actor AudioLibrary {
    private let files = FileManager.default

    // A selected file must not redirect playback to the network or another file.
    static func localAsset(_ url: URL) -> AVURLAsset {
        AVURLAsset(url: url, options: [
            AVURLAssetReferenceRestrictionsKey: NSNumber(value: AVAssetReferenceRestrictions.forbidAll.rawValue)
        ])
    }

    private func folder() throws -> URL {
        let base = try files.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                 appropriateFor: nil, create: true)
        let folder = base.appendingPathComponent("Audio", isDirectory: true)
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    func tracks() throws -> [URL] {
        let entries = try files.contentsOfDirectory(at: folder(),
            includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        return try entries.filter { url in
            let metadata = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            return metadata.isRegularFile == true && metadata.isSymbolicLink != true
        }.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
    }

    func add(_ source: URL) async throws {
        guard source.isFileURL else { throw AudioProblem.access }
        let target = try folder().appendingPathComponent(source.lastPathComponent, isDirectory: false)
        guard !files.fileExists(atPath: target.path) else { throw AudioProblem.duplicate }

        let temporary = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            .appendingPathExtension(source.pathExtension)
        defer { try? files.removeItem(at: temporary) }
        try copySelection(source, to: temporary)

        let asset = Self.localAsset(temporary)
        do {
            let playable = try await asset.load(.isPlayable)
            let duration = try await asset.load(.duration)
            let sound = try await asset.loadTracks(withMediaType: .audio)
            guard playable, !sound.isEmpty, duration.seconds.isFinite, duration.seconds > 0 else {
                throw AudioProblem.format
            }
        } catch {
            throw AudioProblem.format
        }
        try Task.checkCancellation()
        try files.moveItem(at: temporary, to: target)
    }

    private func copySelection(_ source: URL, to destination: URL) throws {
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }

        var coordinationError: NSError?
        var copyError: Error?
        NSFileCoordinator(filePresenter: nil).coordinate(readingItemAt: source, options: [],
                                       error: &coordinationError) { readable in
            do {
                let metadata = try readable.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
                guard metadata.isRegularFile == true, metadata.isSymbolicLink != true else {
                    throw AudioProblem.access
                }
                try files.copyItem(at: readable, to: destination)
            } catch {
                copyError = error
            }
        }
        if let coordinationError { throw coordinationError }
        if let copyError { throw copyError }
    }

    func removeCopy(_ url: URL) throws {
        let owned = try folder().appendingPathComponent(url.lastPathComponent, isDirectory: false)
        guard owned.standardizedFileURL == url.standardizedFileURL else { throw AudioProblem.library }
        try files.removeItem(at: owned)
    }
}
