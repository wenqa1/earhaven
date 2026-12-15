import AVFoundation
import Foundation

/// Only the copies committed in this folder belong to the library.
/// The original file is never retained, moved or removed.
actor AudioLibrary {
    struct ViewState {
        var tracks: [URL] = []
        var catalog: MediaCatalog?

        func isFavorite(_ url: URL) -> Bool {
            guard let catalog, let id = catalog.id(for: url.lastPathComponent) else { return false }
            return catalog.favorites.contains(id)
        }
    }

    private let files = FileManager.default
    private let applicationSupport: URL?
    private var userTagStores: [URL: LocalUserTagStore] = [:]

    init(applicationSupport: URL? = nil) {
        self.applicationSupport = applicationSupport
    }

    // The picker adds only MPEG-4 movies; an extension is not evidence of playable frames.
    static func isMovieCandidate(_ file: URL) -> Bool {
        file.isFileURL && file.pathExtension.lowercased() == "mp4"
    }

    // A selected file must not redirect playback to the network or another file.
    static func localAsset(_ url: URL) -> AVURLAsset {
        AVURLAsset(url: url, options: [
            AVURLAssetReferenceRestrictionsKey: NSNumber(value: AVAssetReferenceRestrictions.forbidAll.rawValue)
        ])
    }

    private static func commonText(_ tags: [AVMetadataItem], identifier: AVMetadataIdentifier) async -> String? {
        guard !Task.isCancelled,
              let tag = AVMetadataItem.metadataItems(from: tags, filteredByIdentifier: identifier).first,
              let raw = try? await tag.load(.stringValue), !Task.isCancelled else { return nil }
        return raw
    }

    // Reads only the owned local copy, without loading artwork or following media references.
    static func readLibraryTags(_ url: URL) async -> LibraryTrackTags {
        guard !Task.isCancelled, url.isFileURL,
              let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey]),
              values.isRegularFile == true, values.isSymbolicLink != true,
              let tags = try? await localAsset(url).load(.commonMetadata), !Task.isCancelled else {
            return LibraryTrackTags()
        }
        let title = await commonText(tags, identifier: .commonIdentifierTitle)
        let artist = await commonText(tags, identifier: .commonIdentifierArtist)
        let album = await commonText(tags, identifier: .commonIdentifierAlbumName)
        return LibraryTrackTags(title: title, artist: artist, album: album)
    }

    private func folder() throws -> URL {
        let base = try applicationSupport ?? files.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                        appropriateFor: nil, create: true)
        var name = "Audio"
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-import") {
            name = "Audio.ImportPreview"
        } else if ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-tags") {
            name = "Audio.TagsPreview"
        } else if ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-playlists") ||
                    ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-playlists-reopen") {
            name = "Audio.PlaylistPreview"
        } else if ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-sleep") ||
                    ProcessInfo.processInfo.arguments.contains("--earhaven-test-sleep-track") {
            name = "Audio.SleepPreview"
        } else if ProcessInfo.processInfo.arguments.contains("--earhaven-seed-resume") ||
                    ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-resume") {
            name = "Audio.ResumePreview"
        } else if ProcessInfo.processInfo.arguments.contains("--earhaven-seed-lyrics") ||
                    ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-lyrics") {
            name = "Audio.LyricsPreview"
        }
        #endif
        let folder = base.appendingPathComponent(name, isDirectory: true)
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        try checkOwnedDirectory(folder)
        return folder
    }

    private func checkOwnedDirectory(_ url: URL) throws {
        let values = try url.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard values.isDirectory == true, values.isSymbolicLink != true else { throw AudioProblem.library }
    }

    private func store(in folder: URL) -> MediaIdentityStore {
        var name = "MediaCatalog.v1.json"
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if args.contains("--earhaven-screenshot-import") {
            name = "MediaCatalog.importPreview.v1.json"
        } else if args.contains("--earhaven-screenshot-tags") {
            name = "MediaCatalog.tagsPreview.v1.json"
        } else if args.contains("--earhaven-screenshot-playlists") ||
                    args.contains("--earhaven-screenshot-playlists-reopen") {
            name = "MediaCatalog.playlistPreview.v1.json"
        } else if args.contains("--earhaven-screenshot-sleep") ||
                    args.contains("--earhaven-test-sleep-track") {
            name = "MediaCatalog.sleepPreview.v1.json"
        } else if args.contains("--earhaven-seed-resume") ||
                    args.contains("--earhaven-screenshot-resume") {
            name = "MediaCatalog.resumePreview.v1.json"
        } else if args.contains("--earhaven-seed-lyrics") || args.contains("--earhaven-screenshot-lyrics") {
            name = "MediaCatalog.lyricsPreview.v1.json"
        } else if args.contains("--earhaven-screenshot-favorites") || args.contains("--earhaven-screenshot-favorites-reopen") {
            name = "MediaCatalog.favoritePreview.v1.json"
        }
        #endif
        return MediaIdentityStore(url: folder.deletingLastPathComponent().appendingPathComponent(name))
    }

    private func tracks(in folder: URL) throws -> [URL] {
        let entries = try files.contentsOfDirectory(at: folder,
            includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        return try entries.filter { url in
            let metadata = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            return metadata.isRegularFile == true && metadata.isSymbolicLink != true
        }.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
    }

    func view(reportImportStorage: Bool = false) throws -> ViewState {
        let folder = try folder()
        let visible = try tracks(in: folder)
        do {
            let store = store(in: folder)
            if files.fileExists(atPath: removals(in: store).path), !files.fileExists(atPath: store.url.path) {
                throw AudioProblem.library
            }
            let legacy = UserDefaults.standard.array(forKey: MediaIdentityStore.legacyFavoriteKey) ?? []
            let catalog = try store.open(fileNames: visible.map(\.lastPathComponent), legacyFavorites: legacy)
            try recoverPendingRemovals(catalog, store: store, folder: folder)
            return ViewState(tracks: try tracks(in: folder), catalog: catalog)
        } catch {
            if reportImportStorage && ImportWriteFailure.isStorageExhaustion(error) { throw AudioProblem.storageFull }
            // Preserve existing copies for playback without turning a broken catalog into a writable empty one.
            return ViewState(tracks: visible, catalog: nil)
        }
    }

    private func requireWritable(reportImportStorage: Bool = false) throws -> ViewState {
        let state = try view(reportImportStorage: reportImportStorage)
        guard state.catalog != nil else { throw AudioProblem.library }
        return state
    }

    func add(_ source: URL) async throws -> ViewState {
        do {
            return try await addOwnedCopy(source)
        } catch {
            if ImportWriteFailure.isStorageExhaustion(error) { throw AudioProblem.storageFull }
            throw error
        }
    }

    private func addOwnedCopy(_ source: URL) async throws -> ViewState {
        try Task.checkCancellation()
        guard source.isFileURL, MediaCatalog.valid(source.lastPathComponent) else { throw AudioProblem.access }
        let folder = try folder()
        let target = folder.appendingPathComponent(source.lastPathComponent)
        let existing = try requireWritable(reportImportStorage: true)
        guard !files.fileExists(atPath: target.path),
              existing.catalog?.id(for: source.lastPathComponent) == nil else { throw AudioProblem.duplicate }

        let temporary = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            .appendingPathExtension(source.pathExtension)
        defer { try? files.removeItem(at: temporary) }
        try copySelection(source, to: temporary)
        try Task.checkCancellation()

        let asset = Self.localAsset(temporary)
        do {
            let playable = try await asset.load(.isPlayable)
            let duration = try await asset.load(.duration)
            let sound = try await asset.loadTracks(withMediaType: .audio)
            guard playable, !sound.isEmpty, duration.seconds.isFinite, duration.seconds > 0 else {
                throw AudioProblem.format
            }
            if Self.isMovieCandidate(source) {
                let picture = try await asset.loadTracks(withMediaType: .video)
                guard let video = picture.first, let audio = sound.first,
                      try await video.load(.isDecodable), try await audio.load(.isDecodable),
                      try await video.load(.isEnabled), try await audio.load(.isEnabled) else {
                    throw AudioProblem.format
                }
            }
        } catch {
            try Task.checkCancellation()
            throw AudioProblem.format
        }
        try Task.checkCancellation()
        let state = try requireWritable(reportImportStorage: true)
        guard var catalog = state.catalog else { throw AudioProblem.library }
        guard !files.fileExists(atPath: target.path),
              catalog.id(for: source.lastPathComponent) == nil else { throw AudioProblem.duplicate }
        let before = catalog
        let entry = try catalog.append(target.lastPathComponent)
        let store = store(in: folder)
        do {
            try files.createDirectory(at: store.pendingCopies, withIntermediateDirectories: true)
            try checkOwnedDirectory(store.pendingCopies)
            try store.commitOwnedImport(temporary, entry: entry, in: folder, before: before, after: catalog)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            // Journal recovery owns uncertain commits; do not delete staged or existing copies here.
            throw ImportWriteFailure.isStorageExhaustion(error) ? AudioProblem.storageFull : AudioProblem.library
        }
        let urls = (state.tracks + [target]).sorted {
            $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending
        }
        return ViewState(tracks: urls, catalog: catalog)
    }

    private func copySelection(_ source: URL, to destination: URL) throws {
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }

        var coordinationError: NSError?
        var copyError: Error?
        NSFileCoordinator(filePresenter: nil).coordinate(readingItemAt: source, options: [],
                                       error: &coordinationError) { readable in
            do {
                try Task.checkCancellation()
                let metadata = try readable.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
                guard metadata.isRegularFile == true, metadata.isSymbolicLink != true else {
                    throw AudioProblem.access
                }
                try files.copyItem(at: readable, to: destination)
                try Task.checkCancellation()
            } catch {
                copyError = error
            }
        }
        if copyError.map({ ImportWriteFailure.isStorageExhaustion($0) }) == true ||
            coordinationError.map({ ImportWriteFailure.isStorageExhaustion($0) }) == true {
            throw AudioProblem.storageFull
        }
        if let copyError { throw copyError }
        if let coordinationError { throw coordinationError }
    }

    private func lyricsStore() throws -> LocalLyricsStore {
        let catalog = store(in: try folder()).url
        let directory = catalog.deletingLastPathComponent()
            .appendingPathComponent("Lyrics", isDirectory: true)
            .appendingPathComponent(catalog.lastPathComponent, isDirectory: true)
        return LocalLyricsStore(directory: directory)
    }

    func lyrics(for trackID: UUID) throws -> LocalLyrics? {
        guard let bytes = try lyricsStore().read(trackID) else { return nil }
        return try LocalLyrics.parse(bytes)
    }

    func attachLyrics(_ source: URL, trackID: UUID) throws {
        try Task.checkCancellation()
        guard source.isFileURL, ["lrc", "txt"].contains(source.pathExtension.lowercased()) else {
            throw LocalLyricsFailure.invalid
        }
        let state = try requireWritable()
        guard state.tracks.contains(where: { state.catalog?.id(for: $0.lastPathComponent) == trackID })
        else { throw LocalLyricsFailure.storage }
        let document = try Self.readLyricsSelection(source)
        try Task.checkCancellation()
        try lyricsStore().write(Data(document.normalizedText.utf8), for: trackID)
    }

    func removeLyrics(for trackID: UUID) throws {
        let state = try requireWritable()
        guard state.tracks.contains(where: { state.catalog?.id(for: $0.lastPathComponent) == trackID })
        else { throw LocalLyricsFailure.storage }
        try lyricsStore().remove(trackID)
    }

    private static func readLyricsSelection(_ source: URL) throws -> LocalLyrics {
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }
        var coordinationError: NSError?
        var result: Result<LocalLyrics, Error>?
        NSFileCoordinator(filePresenter: nil).coordinate(readingItemAt: source, options: [],
                                       error: &coordinationError) { readable in
            result = Result {
                try Task.checkCancellation()
                let metadata = try readable.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
                guard metadata.isRegularFile == true, metadata.isSymbolicLink != true,
                      metadata.fileSize.map({ $0 <= maxLocalLyricBytes }) != false else { throw LocalLyricsFailure.invalid }
                let handle = try FileHandle(forReadingFrom: readable)
                defer { try? handle.close() }
                return try LocalLyrics.parse(readBoundedLyrics(handle))
            }
        }
        if let result { return try result.get() }
        if let coordinationError { throw coordinationError }
        throw LocalLyricsFailure.invalid
    }

    private func checkpointStore(create: Bool) throws -> QueueCheckpointStore {
        let catalog = store(in: try folder()).url
        var support = catalog.deletingLastPathComponent().appendingPathComponent("LocalPlayback", isDirectory: true)
        if create {
            try files.createDirectory(at: support, withIntermediateDirectories: true)
            try checkOwnedDirectory(support)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try support.setResourceValues(values)
        } else if files.fileExists(atPath: support.path) {
            try checkOwnedDirectory(support)
        }
        let name = catalog.lastPathComponent + ".checkpoint-v1"
        return QueueCheckpointStore(url: support.appendingPathComponent(name))
    }

    func readCheckpoint() throws -> QueueCheckpoint? { try checkpointStore(create: false).read() }

    func writeCheckpoint(_ value: QueueCheckpoint?) throws {
        try checkpointStore(create: value != nil).write(value)
    }

    private func playlistStore() throws -> LocalPlaylistStore {
        let mediaStore = store(in: try folder())
        return LocalPlaylistStore(url: mediaStore.url.appendingPathExtension("playlists-v1"))
    }

    func readPlaylists() throws -> PlaylistSnapshot { try playlistStore().load() }

    func editPlaylists(_ edit: PlaylistEdit) throws -> PlaylistSnapshot {
        let available: Set<UUID>
        if case .add = edit {
            guard let state = try? requireWritable(), let catalog = state.catalog else {
                throw PlaylistProblem.unavailable
            }
            let names = Set(state.tracks.map { MediaCatalog.key($0.lastPathComponent) })
            available = Set(catalog.entries.compactMap { entry in
                names.contains(MediaCatalog.key(entry.fileName)) ? entry.id : nil
            })
        } else {
            available = []
        }
        return try playlistStore().update(edit, availableIDs: available)
    }

    private func userTagContext(for trackID: UUID) throws -> (LocalUserTagStore, Set<UUID>) {
        let catalogStore = store(in: try folder())
        let catalog = try catalogStore.read()
        guard let catalog, catalog.entries.contains(where: { $0.id == trackID }) else {
            throw LocalTagIssue.trackNotRetained
        }
        return (userTags(for: catalogStore.url), Set(catalog.entries.map(\.id)))
    }

    private func userTags(for catalogURL: URL) -> LocalUserTagStore {
        if let existing = userTagStores[catalogURL] { return existing }
        let tags = LocalUserTagStore(catalogURL: catalogURL)
        userTagStores[catalogURL] = tags
        return tags
    }

    func readUserTags(for trackID: UUID) throws -> LocalTagSnapshot {
        let (tags, _) = try userTagContext(for: trackID)
        return try tags.loadVerified()
    }

    func readUserTagsForFilter() throws -> LocalTagSnapshot {
        let catalog = store(in: try folder())
        guard try catalog.read() != nil else { throw LocalTagIssue.storage }
        return try userTags(for: catalog.url).loadVerified()
    }

    /// This UI's authority is one retained UUID. It cannot reuse another sheet's selection.
    func editUserTags(_ edit: LocalTagEdit, for trackID: UUID) throws -> LocalTagChange {
        if case .setMembership(_, let selected, _) = edit, selected != [trackID] {
            throw LocalTagIssue.trackNotRetained
        }
        let (tags, retained) = try userTagContext(for: trackID)
        return try tags.edit(edit, retained: retained)
    }

    func toggleFavorite(_ url: URL) throws -> ViewState {
        let state = try requireWritable()
        guard var catalog = state.catalog, state.tracks.contains(url),
              let id = catalog.id(for: url.lastPathComponent) else { throw AudioProblem.library }
        try catalog.toggle(id)
        try store(in: folder()).save(catalog)
        return ViewState(tracks: state.tracks, catalog: catalog)
    }

    private func removals(in store: MediaIdentityStore) -> URL {
        store.pendingCopies
    }

    private func recoverPendingRemovals(_ catalog: MediaCatalog, store: MediaIdentityStore,
                                        folder: URL) throws {
        let directory = removals(in: store)
        guard files.fileExists(atPath: directory.path) else { return }
        try checkOwnedDirectory(directory)
        for pending in try tracks(in: directory) {
            try store.settlePendingCopy(pending, in: folder, catalog: catalog)
        }
    }

    func removeCopy(_ url: URL) throws -> ViewState {
        let folder = try folder()
        let store = store(in: folder)
        let state = try requireWritable()
        guard var catalog = state.catalog, state.tracks.contains(url),
              let id = catalog.id(for: url.lastPathComponent) else { throw AudioProblem.library }
        let owned = folder.appendingPathComponent(url.lastPathComponent)
        guard owned.standardizedFileURL == url.standardizedFileURL else { throw AudioProblem.library }
        let directory = removals(in: store)
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
        try checkOwnedDirectory(directory)
        let pending = directory.appendingPathComponent(id.uuidString)
        try files.moveItem(at: owned, to: pending)
        catalog.remove(id)
        do {
            try store.save(catalog)
        } catch {
            // A still-valid catalog and the pending path allow restoration on a future read.
            try? files.moveItem(at: pending, to: owned)
            throw AudioProblem.library
        }
        try? files.removeItem(at: pending)
        return ViewState(tracks: state.tracks.filter { $0 != url }, catalog: catalog)
    }
}
