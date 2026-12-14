import AVFoundation
import Combine
import Foundation
import UIKit

@MainActor
final class Playback: ObservableObject {
    @Published private var collection = AudioLibrary.ViewState()
    @Published private(set) var playlistSnapshot: PlaylistSnapshot?
    @Published private(set) var playlistLoadFailed = false
    @Published private(set) var editingPlaylists = false
    private var readingPlaylists = false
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
    @Published private(set) var sleepTimer = SleepTimer()
    @Published private(set) var sleepEnded = false
    @Published private(set) var duration: Double = 0
    @Published private(set) var loading = true
    @Published private(set) var importing = false
    @Published private(set) var importStatus: AudioImportBatch?
    @Published private(set) var stoppingImport = false
    @Published var problem: AudioProblem?

    @Published private var queue = PlaybackQueue()
    @Published private var removing = Set<URL>()

    var upNext: URL? { neighbor(1) }
    var upcoming: [URL] { queue.upcoming(after: current, excluding: removing) }

    func moveUpcoming(_ track: URL, direction: Int) {
        queue.moveUpcoming(track, after: current, direction: direction, excluding: removing)
    }

    func removeUpcoming(_ track: URL) {
        queue.removeUpcoming(track, after: current, excluding: removing)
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
    private var timeToken: Any?
    private var stateToken: AnyCancellable?
    private var itemTokens = Set<AnyCancellable>()
    private var endToken: AnyCancellable?
    private var endObserverEpoch: UUID?
    private var sleepItem: UUID?
    private var sleepWake: Task<Void, Never>?
    private let sleepClock = ContinuousClock()
    private var sessionTokens = Set<AnyCancellable>()
    private var systemControls: NowPlayingBridge?
    private var requiresExternalOutput = false
    private var pendingSeek: UUID?
    private var requestedPlayback = false
    private var replayFromStart = false

    init() {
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
                guard let self, self.remoteEnabled else { return }
                let reason = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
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
        if let timeToken { player.removeTimeObserver(timeToken) }
    }

    func openLibrary() async {
        guard loading else { return }
        defer { loading = false }
        await reload()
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
        let snapshot = PlaybackQueue(source: source, library: tracks)
        guard snapshot.contains(url) else { return }
        queue = snapshot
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
        guard case .countdown(let ticket, let deadline, _) = next.plan else { return }
        let clock = sleepClock
        sleepWake = Task { @MainActor [weak self] in
            do { try await clock.sleep(until: deadline, tolerance: .zero) }
            catch { return }
            guard !Task.isCancelled else { return }
            _ = self?.enforceSleepDeadline(ticket: ticket)
        }
    }

    @discardableResult
    private func enforceSleepDeadline(ticket: UUID? = nil) -> Bool {
        var timer = sleepTimer
        guard timer.expireCountdown(now: sleepClock.now, ticket: ticket) else { return false }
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
            player.play()
            return true
        } catch {
            fail()
            return false
        }
    }

    private func select(_ url: URL) {
        let alreadyEnded = pendingSeek == nil && duration > 0 && player.currentTime().seconds >= duration
        if current != url || replayFromStart || alreadyEnded {
            disarmNaturalEnd()
            let generation = UUID()
            sleepItem = generation
            var timer = sleepTimer
            timer.followSelectedItem(generation)
            installSleepTimer(timer)
            pendingSeek = nil
            replayFromStart = false
            itemTokens.removeAll()
            player.pause()
            remoteRate = 0
            let item = AVPlayerItem(asset: AudioLibrary.localAsset(url))
            current = url
            elapsed = 0
            duration = 0
            player.replaceCurrentItem(with: item)
            observe(item)
        }
    }

    func pause() {
        requestedPlayback = false
        disarmNaturalEnd()
        player.pause()
        playing = false
        remoteRate = 0
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func endSession() {
        remoteEnabled = false
        requiresExternalOutput = false
        pause()
    }

    func toggle() {
        guard !enforceSleepDeadline(), let current else { return }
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
        queue.neighbor(of: current, by: direction, excluding: removing)
    }

    func canStep(_ direction: Int) -> Bool {
        neighbor(direction) != nil
    }

    func step(_ direction: Int) {
        guard let next = neighbor(direction) else { return }
        start(next, origin: .user)
    }

    func seek(to seconds: Double) {
        guard !enforceSleepDeadline(), seconds.isFinite, duration > 0, let item = player.currentItem else { return }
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
                if !finished || self.replayFromStart || self.elapsed >= self.duration {
                    self.replayFromStart = self.replayFromStart || self.elapsed >= self.duration
                    self.pause()
                } else {
                    self.observeNaturalEnd()
                }
            }
        }
    }

    private func observeNaturalEnd() {
        guard requestedPlayback, pendingSeek == nil, remoteEnabled, let generation = sleepItem,
              let item = player.currentItem else { return }
        let epoch = UUID()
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
                if timer.completeNaturally(item: generation) {
                    self.replayFromStart = true
                    if self.duration > 0 { self.elapsed = self.duration }
                    self.completeSleep(timer)
                    return
                }
                if let next = self.upNext {
                    self.start(next, origin: .naturalEnd)
                } else {
                    self.endSession()
                    self.seek(to: 0)
                }
            }
    }

    private func refreshClock() {
        guard !enforceSleepDeadline(), pendingSeek == nil, let item = player.currentItem else { return }
        let length = item.duration.seconds
        let position = item.currentTime().seconds
        if length.isFinite && length > 0 { duration = length }
        if position.isFinite { elapsed = max(0, position) }
    }

    private func observe(_ item: AVPlayerItem) {
        item.publisher(for: \.status)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] status in
                guard let self, let item, self.player.currentItem === item else { return }
                if status == .failed { self.fail() }
                if status == .readyToPlay { self.refreshClock() }
            }.store(in: &itemTokens)

        NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item else { return }
                self.fail()
            }.store(in: &itemTokens)
    }

    private func clearSelection() {
        installSleepTimer(SleepTimer())
        sleepItem = nil
        sleepEnded = false
        itemTokens.removeAll()
        pendingSeek = nil
        replayFromStart = false
        queue = PlaybackQueue()
        endSession()
        player.replaceCurrentItem(with: nil)
        current = nil
        elapsed = 0
        duration = 0
    }

    private func fail() {
        clearSelection()
        problem = .playback
    }
}
