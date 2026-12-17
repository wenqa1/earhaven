import AVFoundation
import Combine
import Foundation
import UIKit

@MainActor
final class Playback: ObservableObject {
    @Published private var collection = AudioLibrary.ViewState()
    enum ResumeIssue: Equatable { case unavailable, changedCue, storage }
    @Published private(set) var savedCheckpoint: QueueCheckpoint?
    @Published private(set) var stagedCheckpoint: QueueCheckpoint?
    @Published private(set) var restoringCheckpoint = false
    @Published private(set) var resumeIssue: ResumeIssue?
    private var checkpointWritable = false
    private var checkpointWriter: Task<Void, Never>?
    private enum CheckpointWrite {
        case save(QueueCheckpoint), clear
        var value: QueueCheckpoint? {
            if case .save(let value) = self { return value }
            return nil
        }
    }
    private var pendingCheckpoint: CheckpointWrite?
    private var checkpointLastTick: ContinuousClock.Instant?
    private var parkedCheckpoint: QueueCheckpoint?
    private var parkedIDs: Set<UUID> = []
    private var restoreTicket: UUID?
    private var restoreAsset: AVURLAsset?
    private var lyricsSelection: UUID?

    @Published private(set) var playlistSnapshot: PlaylistSnapshot?
    @Published private(set) var playlistLoadFailed = false
    @Published private(set) var editingPlaylists = false
    private var readingPlaylists = false
    @Published private(set) var userTagFilterSnapshot: LocalTagSnapshot?
    @Published private(set) var userTagFilterFailed = false
    private var userTagFilterRevision = 0
    private var playlistFilesByID: [UUID: URL] = [:]
    private var playlistIDsByName: [Data: UUID] = [:]

    @Published private var libraryTagsByID: [UUID: LibraryTrackTags] = [:]
    @Published private(set) var libraryTagsPending = false
    private var tagIDsByFilename: [Data: UUID] = [:]

    func libraryTags(for file: URL) -> LibraryTrackTags {
        guard let id = tagIDsByFilename[MediaCatalog.key(file.lastPathComponent)] else { return LibraryTrackTags() }
        return libraryTagsByID[id] ?? LibraryTrackTags()
    }

    var tracks: [URL] { collection.tracks }
    var canEditLibrary: Bool { collection.catalog != nil }
    func isFavorite(_ url: URL) -> Bool { collection.isFavorite(url) }
    @Published private(set) var current: URL?
    @Published private(set) var playing = false
    @Published private(set) var remoteEnabled = false
    @Published private(set) var remoteRate: Double = 0
    @Published private(set) var elapsed: Double = 0
    @Published private(set) var lyricPosition: Double = 0
    @Published private(set) var listeningGain: ListeningGain
    private let listeningDefaults: UserDefaults
    @Published private(set) var sleepTimer = SleepTimer()
    @Published private(set) var sleepEnded = false
    @Published private(set) var duration: Double = 0
    @Published private(set) var loading = true
    @Published private(set) var importing = false
    @Published private(set) var importStatus: AudioImportBatch?
    @Published private(set) var stoppingImport = false
    @Published var problem: AudioProblem?

    @Published private var queue = PlaybackQueue()
    @Published private(set) var playbackOrderMode: PlaybackOrderMode = .inOrder
    private var queueSourceOrder: [URL]?
    @Published private var removing = Set<URL>()

    // The selected mode is preserved. Only an armed end-of-queue timer suppresses repeats.
    private var effectiveOrder: PlaybackOrderMode {
        playbackOrderMode.effectiveOrder(finishingQueue: sleepTimer.finishesQueue)
    }
    var upNext: URL? { queue.naturalStep(after: current, mode: effectiveOrder, excluding: removing).track }
    var upcoming: [URL] { queue.upcoming(after: current, excluding: removing) }

    func choosePlaybackOrderMode(_ value: PlaybackOrderMode) {
        guard foreground, !restoringCheckpoint, let current, playbackOrderMode != value else { return }
        _ = enforceSleepDeadline()
        if value == .shuffle {
            queue.shuffleUpcoming(after: current, seed: UInt64.random(in: UInt64.min...UInt64.max), excluding: removing)
        }
        playbackOrderMode = value
        captureCheckpoint(force: true)
    }

    func moveUpcoming(_ track: URL, direction: Int) {
        queue.moveUpcoming(track, after: current, direction: direction, excluding: removing)
        captureCheckpoint(force: true)
    }

    func removeUpcoming(_ track: URL) {
        queue.removeUpcoming(track, after: current, excluding: removing)
        captureCheckpoint(force: true)
    }

    private let library = AudioLibrary()
    private var editingLibrary = false
    private var importTask: Task<Void, Never>?
    private struct TagInput: Equatable {
        let id: UUID
        let file: URL
    }
    private var shouldIndexTags = false
    private var tagTargets: [UUID: URL] = [:]
    private var pendingTagReads: [TagInput] = []
    private var activeTagRead: TagInput?
    private var tagWorker: Task<Void, Never>?
    private let player = AVPlayer()
    // A movie is another view onto this session, never a second playback lease.
    @Published private(set) var movieSize: CGSize = .zero
    var movieSurfaceID: UUID? { sleepItem }
    private weak var movieLayer: AVPlayerLayer?

    func showMovie(on layer: AVPlayerLayer, for track: URL, active: Bool) {
        guard active, foreground, current == track, AudioLibrary.isMovieCandidate(track),
              movieSize != .zero, player.currentItem != nil else {
            layer.player = nil
            return
        }
        if movieLayer !== layer {
            movieLayer?.player = nil
            movieLayer = layer
        }
        if layer.player !== player { layer.player = player }
    }

    private func detachMovie() {
        movieLayer?.player = nil
        movieLayer = nil
    }

    private var timeToken: Any?
    private var stateToken: AnyCancellable?
    private var itemTokens = Set<AnyCancellable>()
    private var endToken: AnyCancellable?
    private var endObserverEpoch: UUID?
    private var sleepItem: UUID?
    private var queueDecoder: SleepTimer.QueueBinding?
    private var sleepWake: Task<Void, Never>?
    private let sleepClock = ContinuousClock()
    private var sleepFade = SleepTimer.Fade()
    private var sessionTokens = Set<AnyCancellable>()
    private var systemControls: NowPlayingBridge?
    private var requiresExternalOutput = false
    private var pendingSeek: UUID?
    private var requestedPlayback = false
    private var replayFromStart = false

    init(listeningDefaults: UserDefaults = .standard) {
        self.listeningDefaults = listeningDefaults
        listeningGain = ListeningGain(stored: listeningDefaults.object(forKey: ListeningGain.preferenceKey))
        applyCurrentGain()
        stateToken = player.publisher(for: \.timeControlStatus)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                guard let self else { return }
                // Read live values rather than a queued state from the preceding item.
                let state = self.player.timeControlStatus
                self.playing = self.requestedPlayback && state != .paused
                self.remoteRate = self.requestedPlayback && state == .playing ? Double(self.player.rate) : 0
            }
        let session = AVAudioSession.sharedInstance()
        NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification, object: session)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] note in
                guard let type = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                      type == AVAudioSession.InterruptionType.began.rawValue else { return }
                // Even a later shouldResume hint is not a new user gesture.
                self?.endSession()
            }.store(in: &sessionTokens)
        NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification, object: session)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] note in
                guard let self else { return }
                let reason = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
                if self.restoringCheckpoint && reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue {
                    self.cancelCheckpointPlayback()
                    return
                }
                guard self.remoteEnabled else { return }
                if reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue ||
                    (self.requiresExternalOutput && !self.hasExternalOutput) {
                    self.endSession()
                } else if self.requestedPlayback {
                    self.requiresExternalOutput = self.hasExternalOutput
                }
            }.store(in: &sessionTokens)
        NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in _ = self?.enforceSleepDeadline() }
            .store(in: &sessionTokens)
        NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                guard let self else { return }
                self.detachMovie()
                self.cancelCheckpointPlayback()
                self.cancelListeningGain()
                // A route-change notification may still be pending when the phone locks.
                if let current = self.current, AudioLibrary.isMovieCandidate(current),
                   self.requestedPlayback, self.requiresExternalOutput, !self.hasExternalOutput {
                    self.endSession()
                } else {
                    self.captureCheckpoint(force: true)
                }
            }
            .store(in: &sessionTokens)
        timeToken = player.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.refreshClock() }
        }
        systemControls = NowPlayingBridge(playback: self)
    }

    deinit {
        sleepWake?.cancel()
        tagWorker?.cancel()
        checkpointWriter?.cancel()
        if let timeToken { player.removeTimeObserver(timeToken) }
    }

    func openLibrary() async {
        guard loading else { return }
        defer { loading = false }
        await reload()
        do {
            savedCheckpoint = try await library.readCheckpoint()
            checkpointWritable = true
        } catch {
            // A future or damaged checkpoint does not block normal listening.
            checkpointWritable = false
        }
    }

    private func reload() async {
        do { receive(try await library.view()) }
        catch { problem = .library }
    }

    private func receive(_ state: AudioLibrary.ViewState) {
        let records = state.catalog?.entries ?? []
        let ids = Dictionary(uniqueKeysWithValues: records.map { (MediaCatalog.key($0.fileName), $0.id) })
        playlistIDsByName = ids
        let files = state.tracks.compactMap { file -> (UUID, URL)? in
            guard let id = ids[MediaCatalog.key(file.lastPathComponent)] else { return nil }
            return (id, file)
        }
        playlistFilesByID = Dictionary(files, uniquingKeysWith: { first, _ in first })
        collection = state
        if shouldIndexTags { stageLibraryTagReads(for: state) }
        queue.retain(state.tracks)
        if let current, !state.tracks.contains(current) { clearSelection() }
        if state.catalog == nil { problem = .library }
    }

    #if DEBUG
    private var acknowledgedLyricSeek: Double?

    func hasPausedLyricPosition(_ expected: Double) -> Bool {
        guard !requestedPlayback, !playing, !restoringCheckpoint, pendingSeek == nil,
              player.rate == 0, player.timeControlStatus == .paused,
              let item = player.currentItem, item.status == .readyToPlay,
              let acknowledgedLyricSeek, acknowledgedLyricSeek.isFinite else { return false }
        let actual = item.currentTime().seconds
        return actual.isFinite && abs(acknowledgedLyricSeek - expected) <= 0.25 &&
            abs(actual - expected) <= 0.25 && abs(lyricPosition - actual) <= 0.05
    }

    var hasPlaybackForCheckpointPreview: Bool {
        player.currentItem != nil || current != nil || remoteEnabled || playing || requestedPlayback
    }
    #endif

    func checkpointTitle(_ checkpoint: QueueCheckpoint) -> String? {
        playlistFilesByID[checkpoint.current].map { libraryTags(for: $0).displayTitle(for: $0) }
    }

    func unavailableCheckpointCount(_ checkpoint: QueueCheckpoint) -> Int {
        checkpoint.ordered.filter { playlistFilesByID[$0] == nil }.count
    }

    func stageSavedCheckpoint() {
        guard foreground, current == nil, let savedCheckpoint else { return }
        stagedCheckpoint = savedCheckpoint
        resumeIssue = playlistFilesByID[savedCheckpoint.current] == nil ? .unavailable : nil
    }

    func discardSavedCheckpoint() {
        cancelCheckpointPlayback()
        stagedCheckpoint = nil
        resumeIssue = nil
        enqueueCheckpoint(.clear)
    }

    func cancelCheckpointPlayback() {
        guard restoreTicket != nil else { return }
        restoreTicket = nil
        restoreAsset?.cancelLoading()
        restoreAsset = nil
        restoringCheckpoint = false
        if !requestedPlayback, current != nil {
            player.currentItem?.cancelPendingSeeks()
            clearSelection()
        }
    }

    func playStagedCheckpoint(fromBeginning: Bool = false) async -> Bool {
        guard foreground, current == nil, !restoringCheckpoint, let saved = stagedCheckpoint else { return false }
        guard let file = playlistFilesByID[saved.current] else { resumeIssue = .unavailable; return false }
        let ticket = UUID()
        let asset = AudioLibrary.localAsset(file)
        restoreTicket = ticket
        restoreAsset = asset
        restoringCheckpoint = true
        resumeIssue = nil
        defer { if restoreTicket == ticket { cancelCheckpointPlayback() } }
        let length: Double
        do { length = try await asset.load(.duration).seconds }
        catch {
            if restoreTicket == ticket { resumeIssue = .unavailable }
            return false
        }
        guard restoreTicket == ticket, foreground, playlistTrackID(file) == saved.current else { return false }
        guard length.isFinite, length > 0,
              let target = fromBeginning ? Optional(0.0) : saved.seekSeconds(duration: length) else {
            resumeIssue = .changedCue
            return false
        }
        let allowed = Set(playlistFilesByID.keys)
        guard let ids = saved.eligibleOrder(allowed) else { resumeIssue = .unavailable; return false }
        replaceQueue(with: PlaybackQueue(source: ids.compactMap { playlistFilesByID[$0] }, library: tracks))
        guard queue.contains(file) else { return false }
        playbackOrderMode = .inOrder
        queueSourceOrder = nil
        select(file, asset: asset)
        guard let item = player.currentItem, let generation = sleepItem else { return false }
        pendingSeek = ticket
        let seeked: Bool = if target == 0 { true } else {
            await withCheckedContinuation { ready in
                player.seek(to: CMTime(seconds: target, preferredTimescale: 60_000),
                            toleranceBefore: .zero, toleranceAfter: .zero) { finished in
                    ready.resume(returning: finished)
                }
            }
        }
        guard restoreTicket == ticket, foreground, pendingSeek == ticket, sleepItem == generation,
              player.currentItem === item, playlistTrackID(file) == saved.current else { return false }
        let actual = player.currentTime().seconds
        guard seeked && (target == 0 || (actual.isFinite && actual > 0 && abs(actual - target) <= 0.25)) else {
            resumeIssue = .changedCue
            return false
        }
        pendingSeek = nil
        elapsed = target == 0 ? 0 : actual
        lyricPosition = elapsed
        duration = length
        parkedCheckpoint = saved
        parkedIDs = Set(saved.ordered).subtracting(ids)
        restoreTicket = nil
        restoreAsset = nil
        restoringCheckpoint = false
        guard start(file, origin: .user) else {
            resumeIssue = .unavailable
            return false
        }
        stagedCheckpoint = nil
        captureCheckpoint(force: true)
        return true
    }

    private func captureCheckpoint(force: Bool = false) {
        guard checkpointWritable, !restoringCheckpoint, pendingSeek == nil, duration > 0,
              let current, let id = playlistTrackID(current) else { return }
        let now = sleepClock.now
        if !force, let last = checkpointLastTick, last.duration(to: now) < .seconds(15) { return }
        let position = player.currentTime().seconds
        let seconds = replayFromStart ? 0 : position.isFinite ? position : elapsed
        let activeIDs = queue.snapshot.compactMap { playlistTrackID($0) }
        let order = parkedCheckpoint?.mergingParked(into: activeIDs, parked: parkedIDs) ?? activeIDs
        guard let value = QueueCheckpoint.capture(ordered: order, current: id, seconds: seconds, duration: duration) else { return }
        checkpointLastTick = now
        enqueueCheckpoint(.save(value))
    }

    private func enqueueCheckpoint(_ intent: CheckpointWrite) {
        guard checkpointWritable else { return }
        pendingCheckpoint = intent
        guard checkpointWriter == nil else { return }
        checkpointWriter = Task { @MainActor [weak self] in
            defer { self?.checkpointWriter = nil }
            while !Task.isCancelled, let self, let request = self.pendingCheckpoint {
                self.pendingCheckpoint = nil
                do {
                    if self.savedCheckpoint != request.value {
                        try await self.library.writeCheckpoint(request.value)
                        self.savedCheckpoint = request.value
                    }
                } catch {
                    self.checkpointWritable = false
                    self.pendingCheckpoint = nil
                    self.resumeIssue = .storage
                    return
                }
            }
        }
    }

    func readLyrics(for trackID: UUID) async throws -> LocalLyrics? {
        try await library.lyrics(for: trackID)
    }

    func beginLyricsSelection() -> UUID {
        let selection = UUID()
        lyricsSelection = selection
        return selection
    }

    func attachLyrics(_ source: URL, trackID: UUID, selection: UUID) async throws {
        guard lyricsSelection == selection else { return }
        lyricsSelection = nil
        try await library.attachLyrics(source, trackID: trackID)
    }

    func removeLyrics(for trackID: UUID) async throws {
        lyricsSelection = nil
        try await library.removeLyrics(for: trackID)
    }

    func playlistTracks(_ playlist: LocalPlaylist) -> [URL] {
        playlist.members.compactMap { playlistFilesByID[$0] }
    }

    func playlistTrackID(_ file: URL) -> UUID? {
        guard let id = playlistIDsByName[MediaCatalog.key(file.lastPathComponent)],
              playlistFilesByID[id] == file else { return nil }
        return id
    }

    func loadPlaylists() async {
        guard !readingPlaylists, !editingPlaylists else { return }
        readingPlaylists = true
        defer { readingPlaylists = false }
        do {
            playlistSnapshot = try await library.readPlaylists()
            playlistLoadFailed = false
        } catch {
            // Keep the last confirmed list view read-only if a later read fails.
            playlistLoadFailed = true
        }
    }

    func changePlaylists(_ edit: PlaylistEdit) async -> PlaylistProblem? {
        guard !readingPlaylists, !editingPlaylists else { return .busy }
        guard playlistSnapshot != nil, !playlistLoadFailed else { return .storage }
        editingPlaylists = true
        defer { editingPlaylists = false }
        do {
            playlistSnapshot = try await library.editPlaylists(edit)
            return nil
        } catch let issue as PlaylistProblem where issue != .storage {
            return issue
        } catch {
            playlistLoadFailed = true
            return .storage
        }
    }

    func loadUserTagFilter() async {
        let revision = userTagFilterRevision
        do {
            let value = try await library.readUserTagsForFilter()
            guard !Task.isCancelled, revision == userTagFilterRevision else { return }
            userTagFilterSnapshot = value
            userTagFilterFailed = false
        } catch {
            guard !Task.isCancelled, revision == userTagFilterRevision else { return }
            userTagFilterFailed = true
        }
    }

    func readUserTags(for trackID: UUID) async throws -> LocalTagSnapshot {
        let revision = userTagFilterRevision
        do {
            let value = try await library.readUserTags(for: trackID)
            if !Task.isCancelled && revision == userTagFilterRevision {
                userTagFilterSnapshot = value
                userTagFilterFailed = false
            }
            return value
        } catch {
            if !Task.isCancelled && revision == userTagFilterRevision && (error as? LocalTagIssue) != .trackNotRetained {
                userTagFilterFailed = true
            }
            throw error
        }
    }

    func editUserTags(_ edit: LocalTagEdit, for trackID: UUID) async throws -> LocalTagChange {
        // Publishing the confirmed tag snapshot must not refresh the library or playback.
        do {
            let change = try await library.editUserTags(edit, for: trackID)
            userTagFilterRevision &+= 1
            userTagFilterSnapshot = change.snapshot
            userTagFilterFailed = false
            return change
        } catch {
            if (error as? LocalTagIssue ?? .storage) == .storage {
                userTagFilterRevision &+= 1
                userTagFilterFailed = true
            }
            throw error
        }
    }

    func startLibraryTags() {
        guard !shouldIndexTags else { return }
        shouldIndexTags = true
        stageLibraryTagReads(for: collection)
    }

    private func stageLibraryTagReads(for state: AudioLibrary.ViewState) {
        let entries = state.catalog?.entries ?? []
        let ids = Dictionary(uniqueKeysWithValues: entries.map { (MediaCatalog.key($0.fileName), $0.id) })
        let eligible = state.tracks.compactMap { file -> TagInput? in
            guard let id = ids[MediaCatalog.key(file.lastPathComponent)] else { return nil }
            return TagInput(id: id, file: file)
        }
        let targets = Dictionary(uniqueKeysWithValues: eligible.map { ($0.id, $0.file) })
        guard targets != tagTargets else { return }
        let previous = tagTargets
        tagTargets = targets
        tagIDsByFilename = ids
        libraryTagsByID = libraryTagsByID.filter { id, _ in
            targets[id] != nil && targets[id] == previous[id]
        }
        pendingTagReads = Array(eligible.reversed().filter { input in
            input != activeTagRead && libraryTagsByID[input.id] == nil
        })
        libraryTagsPending = !pendingTagReads.isEmpty || activeTagRead.map { targets[$0.id] == $0.file } == true
        guard tagWorker == nil, !pendingTagReads.isEmpty else { return }
        tagWorker = Task(priority: .utility) { @MainActor [weak self] in
            defer {
                self?.activeTagRead = nil
                self?.libraryTagsPending = false
                self?.tagWorker = nil
            }
            while !Task.isCancelled, let input = self?.pendingTagReads.popLast() {
                self?.activeTagRead = input
                let tags = await AudioLibrary.readLibraryTags(input.file)
                self?.activeTagRead = nil
                guard !Task.isCancelled, let self, self.tagTargets[input.id] == input.file else { continue }
                // Cache empty results too; missing tags never cause repeated reads.
                self.libraryTagsByID[input.id] = tags
                await Task.yield()
            }
        }
    }

    func beginImport(_ urls: [URL]) {
        guard !urls.isEmpty else { return }
        guard canEditLibrary, !loading else { problem = .library; return }
        guard !editingLibrary else {
            if !importing { problem = .busy }
            return
        }
        editingLibrary = true
        importing = true
        importStatus = AudioImportBatch(total: urls.count)
        importTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                self.importing = false
                self.stoppingImport = false
                self.editingLibrary = false
                self.importTask = nil
            }
            await AudioImportBatch.run(urls, publish: { self.importStatus = $0 }) { url in
                do { self.receive(try await self.library.add(url)) }
                catch let error as AudioProblem where error == .library {
                    await self.reload()
                    throw error
                }
            }
        }
    }

    func cancelImport() {
        guard importing, !stoppingImport else { return }
        stoppingImport = true
        importTask?.cancel()
    }

    func dismissImportResult() {
        if importStatus?.ending != nil { importStatus = nil }
    }

    func toggleFavorite(_ url: URL) async {
        guard canEditLibrary, !editingLibrary else { return }
        editingLibrary = true
        defer { editingLibrary = false }
        do { receive(try await library.toggleFavorite(url)) }
        catch { await reload(); problem = .library }
    }

    func remove(_ url: URL) async {
        guard canEditLibrary, !editingLibrary, tracks.contains(url),
              removing.insert(url).inserted else { return }
        editingLibrary = true
        defer { removing.remove(url); editingLibrary = false }
        do { receive(try await library.removeCopy(url)) }
        catch { await reload(); problem = .library }
    }

    func play(_ url: URL) {
        play(url, in: tracks)
    }

    func play(_ url: URL, in source: [URL]) {
        guard !enforceSleepDeadline() else { return }
        guard foreground, !removing.contains(url) else { return }
        var snapshot = PlaybackQueue(source: source, library: tracks)
        guard snapshot.contains(url) else { return }
        let sourceOrder = snapshot.snapshot
        let keepShuffle = playbackOrderMode == .shuffle && current == url && queueSourceOrder == sourceOrder
        cancelCheckpointPlayback()
        stagedCheckpoint = nil
        resumeIssue = nil
        parkedCheckpoint = nil
        parkedIDs = []
        if !keepShuffle {
            if playbackOrderMode == .shuffle {
                snapshot.shuffleUpcoming(after: url, seed: UInt64.random(in: UInt64.min...UInt64.max), excluding: removing)
            }
            replaceQueue(with: snapshot)
            queueSourceOrder = sourceOrder
        }
        start(url, origin: .user)
    }

    private var foreground: Bool { UIApplication.shared.applicationState == .active }

    private var hasExternalOutput: Bool {
        let outputs = AVAudioSession.sharedInstance().currentRoute.outputs
        return !outputs.isEmpty && outputs.allSatisfy {
            $0.portType != .builtInSpeaker && $0.portType != .builtInReceiver
        }
    }

    func startSleepTimer(minutes: Int) {
        guard foreground, sleepItem != nil, !enforceSleepDeadline() else { return }
        var next = sleepTimer
        guard next.arm(minutes: minutes, now: sleepClock.now) else { return }
        sleepEnded = false
        installSleepTimer(next)
    }

    func sleepAfterCurrentTrack() {
        guard foreground, let sleepItem, !enforceSleepDeadline(),
              !(duration > 0 && elapsed >= duration) else { return }
        var next = sleepTimer
        next.armFinishCurrent(item: sleepItem)
        sleepEnded = false
        installSleepTimer(next)
    }

    private func replaceQueue(with nextQueue: PlaybackQueue) {
        var timer = sleepTimer
        timer.keepQueue(nextQueue.lineage)
        installSleepTimer(timer)
        queue = nextQueue
    }

    private var readyQueueDecoder: SleepTimer.QueueBinding? {
        guard !restoringCheckpoint, pendingSeek == nil, let current, queue.contains(current),
              !removing.contains(current), let item = player.currentItem,
              item.status == .readyToPlay, item.error == nil,
              item.duration.seconds.isFinite, item.duration.seconds > 0,
              let queueDecoder,
              queueDecoder.matches(queue: queue.lineage, trackID: playlistTrackID(current),
                                   readyItem: sleepItem) else { return nil }
        return queueDecoder
    }

    var canSleepAfterQueue: Bool {
        guard foreground, !replayFromStart, readyQueueDecoder != nil,
              let item = player.currentItem else { return false }
        let position = item.currentTime().seconds
        return position.isFinite && position >= 0 && position < item.duration.seconds
    }

    func sleepAfterQueue() {
        guard !enforceSleepDeadline(), canSleepAfterQueue, let ready = readyQueueDecoder else { return }
        var next = sleepTimer
        next.armFinishQueue(ready: ready)
        sleepEnded = false
        installSleepTimer(next)
    }

    func cancelSleepTimer() {
        if !enforceSleepDeadline() { installSleepTimer(SleepTimer()) }
    }

    func dismissSleepResult() { sleepEnded = false }
    func sleepSecondsRemaining() -> Int? { sleepTimer.secondsRemaining(now: sleepClock.now) }

    private func installSleepTimer(_ next: SleepTimer) {
        guard next != sleepTimer else { return }
        sleepTimer = next
        sleepWake?.cancel()
        sleepWake = nil
        guard let firstWake = updateSleepGain() else { return }
        let clock = sleepClock
        sleepWake = Task { @MainActor [weak self] in
            var wake = firstWake
            while !Task.isCancelled {
                do { try await clock.sleep(until: wake, tolerance: .zero) }
                catch { return }
                // Equality includes the countdown ticket and the natural-end binding.
                guard !Task.isCancelled, self?.sleepTimer == next,
                      self?.enforceSleepDeadline() == false,
                      let following = self?.updateSleepGain() else { return }
                wake = following
            }
        }
    }

    // These actions never acquire audio focus, select a track, seek, or start playback.
    func beginListeningGain(_ owner: UUID) {
        guard foreground else { return }
        var next = listeningGain
        guard next.begin(owner) else { return }
        setListeningGain(next)
    }

    func previewListeningGain(_ percent: Double, owner: UUID) {
        guard foreground else { return }
        var next = listeningGain
        guard next.preview(percent, owner: owner) else { return }
        setListeningGain(next)
    }

    @discardableResult
    func applyListeningGain(_ owner: UUID) -> Bool {
        guard foreground else { return false }
        var next = listeningGain
        guard let committed = next.apply(owner) else { return false }
        listeningDefaults.set(committed, forKey: ListeningGain.preferenceKey)
        setListeningGain(next)
        return true
    }

    func cancelListeningGain(_ owner: UUID? = nil) {
        var next = listeningGain
        guard next.discard(owner) else { return }
        setListeningGain(next)
    }

    private func setListeningGain(_ next: ListeningGain) {
        listeningGain = next
        // An already-expired countdown must stop sound before either gain is restored.
        if !enforceSleepDeadline() { updateSleepGain() }
    }

    private func applyCurrentGain() {
        let level = sleepFade.volume(baseGain: listeningGain.fraction)
        if player.volume != level { player.volume = level }
    }

    @discardableResult
    private func updateSleepGain() -> SleepTimer.Instant? {
        let wake = sleepFade.step(plan: sleepTimer.plan, now: sleepClock.now, playing: requestedPlayback)
        applyCurrentGain()
        return wake
    }

    @discardableResult
    private func enforceSleepDeadline() -> Bool {
        var timer = sleepTimer
        guard timer.expireCountdown(now: sleepClock.now) else { return false }
        completeSleep(timer)
        return true
    }

    private func completeSleep(_ next: SleepTimer) {
        endSession()
        installSleepTimer(next)
        sleepEnded = true
    }

    private func disarmNaturalEnd() {
        endObserverEpoch = nil
        endToken = nil
    }

    private enum Origin { case user, remote, naturalEnd }

    @discardableResult
    private func start(_ url: URL, origin: Origin) -> Bool {
        guard !enforceSleepDeadline(), tracks.contains(url), !removing.contains(url) else { return false }
        switch origin {
        case .user:
            guard foreground else { return false }
        case .remote:
            guard remoteEnabled else { return false }
        case .naturalEnd:
            guard remoteEnabled, requestedPlayback else { return false }
        }

        // A route notification may still be waiting on the main queue at EOF.
        if origin != .user && requiresExternalOutput && !hasExternalOutput {
            endSession()
            return false
        }
        select(url)
        do {
            if !requestedPlayback {
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playback, mode: .default)
                try session.setActive(true)
            }
            guard !enforceSleepDeadline() else { return false }
            if origin != .user && requiresExternalOutput && !hasExternalOutput {
                endSession()
                return false
            }
            requiresExternalOutput = hasExternalOutput
            remoteEnabled = true
            requestedPlayback = true
            observeNaturalEnd()
            updateSleepGain() // The app may have slept through the start of the fade.
            player.play()
            return true
        } catch {
            fail()
            return false
        }
    }

    private func select(_ url: URL, asset: AVURLAsset? = nil) {
        let alreadyEnded = pendingSeek == nil && duration > 0 && player.currentTime().seconds >= duration
        if current != url || replayFromStart || alreadyEnded {
            disarmNaturalEnd()
            let generation = UUID()
            sleepItem = generation
            queueDecoder = playlistTrackID(url).map {
                SleepTimer.QueueBinding(lineage: queue.lineage, track: $0, item: generation)
            }
            var timer = sleepTimer
            timer.followSelectedItem(generation)
            installSleepTimer(timer)
            pendingSeek = nil
            replayFromStart = false
            itemTokens.removeAll()
            player.pause()
            detachMovie()
            movieSize = .zero
            let movie = AudioLibrary.isMovieCandidate(url)
            if movie { player.allowsExternalPlayback = false }
            remoteRate = 0
            let item = AVPlayerItem(asset: asset ?? AudioLibrary.localAsset(url))
            checkpointLastTick = nil
            current = url
            elapsed = 0
            lyricPosition = 0
            duration = 0
            player.replaceCurrentItem(with: item)
            if !movie { player.allowsExternalPlayback = true }
            observe(item)
        } else if let previous = queueDecoder, previous.lineage != queue.lineage {
            // Selecting the same track from another list preserves the AVPlayerItem
            // and position. The old queue's timer was canceled by replaceQueue;
            // explicit re-arming must nevertheless see the new queue.
            if queue.contains(url), player.currentItem != nil {
                queueDecoder = previous.reusingDecoder(in: queue.lineage, trackID: playlistTrackID(url),
                                                      itemGeneration: sleepItem)
            } else {
                queueDecoder = nil
            }
        }
    }

    func pause(saveCheckpoint: Bool = true) {
        if saveCheckpoint && requestedPlayback { captureCheckpoint(force: true) }
        requestedPlayback = false
        disarmNaturalEnd()
        player.pause()
        updateSleepGain()
        playing = false
        remoteRate = 0
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func endSession(saveCheckpoint: Bool = true) {
        remoteEnabled = false
        requiresExternalOutput = false
        pause(saveCheckpoint: saveCheckpoint)
    }

    func toggle() {
        guard !restoringCheckpoint, !enforceSleepDeadline(), let current else { return }
        if requestedPlayback { pause() } else { start(current, origin: .user) }
    }

    @discardableResult
    func remotePlay() -> Bool {
        guard !enforceSleepDeadline(), remoteEnabled, let current else { return false }
        return requestedPlayback || start(current, origin: .remote)
    }

    @discardableResult
    func remotePause() -> Bool {
        guard !enforceSleepDeadline(), remoteEnabled else { return false }
        pause()
        return true
    }

    @discardableResult
    func remoteToggle() -> Bool {
        guard !enforceSleepDeadline() else { return false }
        return requestedPlayback ? remotePause() : remotePlay()
    }

    @discardableResult
    func remoteStep(_ direction: Int) -> Bool {
        guard !enforceSleepDeadline(), remoteEnabled, let next = neighbor(direction) else { return false }
        if requestedPlayback { return start(next, origin: .remote) }
        // A remote skip while paused selects a song, not a new play intent.
        select(next)
        return true
    }

    @discardableResult
    func remoteSeek(to seconds: Double) -> Bool {
        guard !enforceSleepDeadline(), remoteEnabled, seconds.isFinite, duration > 0, player.currentItem != nil else { return false }
        seek(to: seconds)
        return true
    }

    private func neighbor(_ direction: Int) -> URL? {
        queue.manualNeighbor(of: current, direction: direction, mode: effectiveOrder, excluding: removing)
    }

    func canStep(_ direction: Int) -> Bool {
        neighbor(direction) != nil
    }

    func step(_ direction: Int) {
        guard !restoringCheckpoint, let next = neighbor(direction) else { return }
        if sleepTimer.finishesQueue && !requestedPlayback {
            guard foreground else { return }
            select(next) // Moving a paused queue cannot start audio or consume the timer.
            return
        }
        start(next, origin: .user)
    }

    func seek(to seconds: Double, saveCheckpoint: Bool = true) {
        guard !restoringCheckpoint, !enforceSleepDeadline(), seconds.isFinite, duration > 0, let item = player.currentItem else { return }
        #if DEBUG
        acknowledgedLyricSeek = nil
        #endif
        // Seeking to EOF can emit the same notification as actual playback.
        // Disarm before seeking; only the newest completed seek can rearm it.
        disarmNaturalEnd()
        let ticket = UUID()
        pendingSeek = ticket
        elapsed = min(max(0, seconds), duration)
        replayFromStart = elapsed >= duration
        let target = replayFromStart ? item.duration : CMTime(seconds: elapsed, preferredTimescale: 60_000)
        if replayFromStart { pause() }
        player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak item] finished in
            Task { @MainActor in
                guard let self, let item, self.player.currentItem === item, self.pendingSeek == ticket else { return }
                self.pendingSeek = nil
                self.refreshClock()
                #if DEBUG
                if finished, !self.replayFromStart { self.acknowledgedLyricSeek = item.currentTime().seconds }
                #endif
                if !finished || self.replayFromStart || self.elapsed >= self.duration {
                    self.replayFromStart = self.replayFromStart || self.elapsed >= self.duration
                    self.pause()
                } else {
                    if saveCheckpoint { self.captureCheckpoint(force: true) }
                    self.observeNaturalEnd()
                }
            }
        }
    }

    private func observeNaturalEnd() {
        guard requestedPlayback, pendingSeek == nil, remoteEnabled, let generation = sleepItem,
              let item = player.currentItem else { return }
        let epoch = UUID()
        let opened = queueDecoder
        endObserverEpoch = epoch
        endToken = NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item,
                      self.endObserverEpoch == epoch, self.sleepItem == generation,
                      item.status == .readyToPlay, item.error == nil,
                      self.requestedPlayback, self.pendingSeek == nil, self.remoteEnabled else { return }
                self.disarmNaturalEnd()
                if self.enforceSleepDeadline() { return }
                var timer = self.sleepTimer
                // A very short item may reach EOF before its ready observer runs.
                // Revalidate the exact open. Never fall back to repeat on an unconfirmed event.
                if timer.finishesQueue, !timer.confirmQueueDecoder(opened, ready: self.readyQueueDecoder) {
                    self.endSession(saveCheckpoint: false)
                    self.replayFromStart = true
                    return
                }
                let step = self.queue.naturalStep(after: self.current, mode: self.effectiveOrder,
                                                  excluding: self.removing)
                if timer.completeNaturally(item: generation, decoder: opened, exhausted: step == .exhausted) {
                    self.replayFromStart = true
                    if self.duration > 0 { self.elapsed = self.duration }
                    self.completeSleep(timer)
                    return
                }
                self.installSleepTimer(timer)
                switch step {
                case .replay(let file):
                    self.replayFromStart = true
                    self.start(file, origin: .naturalEnd)
                case .advance(let file):
                    self.start(file, origin: .naturalEnd)
                case .blocked:
                    self.endSession(saveCheckpoint: false)
                    self.replayFromStart = true
                case .exhausted:
                    self.endSession(saveCheckpoint: false)
                    self.seek(to: 0, saveCheckpoint: false)
                    if self.canEditLibrary, self.parkedIDs.isEmpty,
                       self.savedCheckpoint?.ordered.contains(where: { self.playlistFilesByID[$0] == nil }) != true {
                        self.enqueueCheckpoint(.clear)
                    }
                }
            }
    }

    private func refreshClock() {
        guard !enforceSleepDeadline(), pendingSeek == nil, let item = player.currentItem else { return }
        let length = item.duration.seconds
        let position = item.currentTime().seconds
        if length.isFinite && length > 0 { duration = length }
        if position.isFinite {
            elapsed = max(0, position)
            lyricPosition = elapsed
        }
        if requestedPlayback { captureCheckpoint() }
    }

    private func observe(_ item: AVPlayerItem) {
        if let current, AudioLibrary.isMovieCandidate(current) {
            item.publisher(for: \.presentationSize, options: [.initial, .new])
                .receive(on: DispatchQueue.main)
                .sink { [weak self, weak item] _ in
                    guard let self, let item, self.player.currentItem === item else { return }
                    let size = item.presentationSize
                    guard size.width.isFinite, size.height.isFinite, size.width > 0, size.height > 0,
                          self.movieSize != size else { return }
                    self.movieSize = size
                }.store(in: &itemTokens)
        }
        let opened = queueDecoder
        item.publisher(for: \.status)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] status in
                guard let self, let item, self.player.currentItem === item else { return }
                if status == .failed { self.fail() }
                if status == .readyToPlay {
                    self.refreshClock()
                    var timer = self.sleepTimer
                    if timer.finishesQueue, timer.confirmQueueDecoder(opened, ready: self.readyQueueDecoder) {
                        self.installSleepTimer(timer)
                    }
                }
            }.store(in: &itemTokens)

        NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item else { return }
                self.fail()
            }.store(in: &itemTokens)
    }

    private func clearSelection() {
        sleepItem = nil
        queueDecoder = nil
        sleepEnded = false
        itemTokens.removeAll()
        pendingSeek = nil
        replayFromStart = false
        queue = PlaybackQueue()
        queueSourceOrder = nil
        endSession()
        installSleepTimer(SleepTimer())
        detachMovie()
        movieSize = .zero
        player.replaceCurrentItem(with: nil)
        current = nil
        elapsed = 0
        lyricPosition = 0
        duration = 0
    }

    private func fail() {
        clearSelection()
        problem = .playback
    }
}
