import AVFoundation
import EarHavenDomain
import Foundation
import UIKit

@MainActor
final class AVPlayerPlaybackSession: PlaybackSession {
    private let player = AVPlayer()
    private let progress: any PlaybackProgressRepository
    private let wallTimeMs: @MainActor () -> Int64
    private let saveSleepTimerDeadline: (Int64?) throws -> Void
    private let rememberLocation: @MainActor (String) -> Void
    private let audioSession = AVAudioSession.sharedInstance()
    private var machine: PlaybackMachine
    private var sleepTimerTick: Task<Void, Never>?
    private var subscribers: [UUID: AsyncStream<PlaybackState>.Continuation] = [:]
    private var preparation: Task<Void, Never>?
    private var restoration: Task<Void, Never>?
    private var artworkLoad: Task<Void, Never>?
    private var itemStatus: NSKeyValueObservation?
    private var transportStatus: NSKeyValueObservation?
    private var timeObserver: Any?
    private var itemNotifications: [NSObjectProtocol] = []
    private var endObserver: NSObjectProtocol?
    private var artwork: UIImage?
    private var pendingCheckpoints: [String: PlaybackProgress] = [:]
    private var writingCheckpoint: PlaybackProgress?
    private var checkpointWrite: Task<Void, Never>?
    private var lastQueuedCheckpoint: PlaybackProgress?
    private lazy var system = SystemPlaybackControls { [weak self] command in
        await self?.send(command)
    }

    init(
        progress: any PlaybackProgressRepository,
        sleepTimerDeadlineMs: Int64?,
        saveSleepTimerDeadline: @escaping (Int64?) throws -> Void,
        wallTimeMs: @escaping @MainActor () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1_000) },
        rememberLocation: @escaping @MainActor (String) -> Void
    ) throws {
        self.progress = progress
        self.wallTimeMs = wallTimeMs
        self.saveSleepTimerDeadline = saveSleepTimerDeadline
        self.rememberLocation = rememberLocation
        machine = PlaybackMachine(sleepTimerDeadlineMs: sleepTimerDeadlineMs)
        try audioSession.setCategory(.playback, mode: .spokenAudio)
        player.actionAtItemEnd = .pause
        refreshSleepTimer()
    }

    deinit {
        sleepTimerTick?.cancel()
        preparation?.cancel()
        restoration?.cancel()
        artworkLoad?.cancel()
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        for token in itemNotifications { NotificationCenter.default.removeObserver(token) }
    }

    func observeState() async -> AsyncStream<PlaybackState> {
        let id = UUID()
        return AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
            subscribers[id] = continuation
            continuation.yield(machine.state)
            continuation.onTermination = { [weak self] _ in
                Task { @MainActor in self?.subscribers.removeValue(forKey: id) }
            }
        }
    }

    func send(_ command: PlaybackCommand) async {
        let wasPlayRequested = expireSleepTimerIfNeeded()
        switch command {
        case .loadQueue(let tracks, let index, let play):
            saveCurrent(force: true)
            if let sessionID = machine.replaceQueue(tracks, startAt: index, play: play) { activate(sessionID) }
        case .play:
            play()
        case .pause, .timerExpired:
            pause()
        case .toggle:
            if wasPlayRequested { pause() } else { play() }
        case .previous, .next:
            guard let index = machine.state.currentIndex else { return }
            let offset = if case .next = command { 1 } else { -1 }
            select(index: index + offset, play: machine.state.isPlayRequested)
        case .seek(let positionMs):
            await seek(to: positionMs)
        case .setCompletionMode(let mode):
            machine.setCompletionMode(mode)
            publish()
        case .setSleepTimer(let mode):
            setSleepTimer(mode)
        case .cancelSleepTimer:
            setSleepTimer(nil)
        case .checkpoint:
            saveCurrent(force: true)
            await checkpointWrite?.value
        }
    }

    private func select(index: Int, play: Bool, continuesSleepQueue: Bool = false) {
        guard machine.state.queue.indices.contains(index) else { return }
        saveCurrent(force: true)
        if let sessionID = machine.select(index: index, play: play, continuesSleepQueue: continuesSleepQueue) {
            activate(sessionID)
        }
    }

    private func play() {
        guard let index = machine.state.currentIndex else { return }
        if machine.state.status == .ended || machine.state.status == .failed {
            select(index: index, play: true)
            return
        }
        machine.requestPlay()
        resumeIfReady(sessionID: machine.state.sessionID)
        publish()
    }

    private func pause() {
        machine.pause()
        pausePlayer()
        publish()
    }

    private func pausePlayer(restoreVolume: Float? = nil) {
        if let position = milliseconds(from: player.currentTime()) {
            machine.sample(positionMs: position, sessionID: machine.state.sessionID)
        }
        player.pause()
        if let restoreVolume { player.volume = restoreVolume }
        saveCurrent(force: true)
    }

    private func setSleepTimer(_ mode: SleepTimerMode?) {
        guard let update = machine.setSleepTimer(
            mode, nowMs: wallTimeMs(), volume: player.volume, saveDeadline: saveSleepTimerDeadline
        ) else {
            publish()
            return
        }
        applySleepTimerUpdate(update)
    }

    @discardableResult
    private func expireSleepTimerIfNeeded() -> Bool {
        let expiry = machine.expireSleepTimerIfNeeded(nowMs: wallTimeMs(), volume: player.volume)
        if let update = expiry.update { applySleepTimerUpdate(update) }
        return expiry.wasPlayRequested
    }

    private func refreshSleepTimer() {
        let update = machine.updateSleepTimer(nowMs: wallTimeMs(), volume: player.volume)
        applySleepTimerUpdate(update)
    }

    private func applySleepTimerUpdate(_ update: SleepTimer.Update) {
        sleepTimerTick?.cancel()
        sleepTimerTick = update.nextTickMs.map { milliseconds in
            Task { [weak self] in
                do {
                    try await Task.sleep(nanoseconds: UInt64(milliseconds) * 1_000_000)
                } catch {
                    return
                }
                guard !Task.isCancelled else { return }
                self?.refreshSleepTimer()
            }
        }

        switch update.action {
        case .none:
            break
        case .changeVolume(let volume):
            player.volume = volume
        case .pause(let restoreVolume):
            pausePlayer(restoreVolume: restoreVolume)
            try? saveSleepTimerDeadline(nil)
        }
        publish()
    }

    private func activate(_ sessionID: UInt64) {
        preparation?.cancel()
        restoration?.cancel()
        restoration = nil
        artworkLoad?.cancel()
        detachItem()
        artwork = nil
        lastQueuedCheckpoint = nil
        publish()

        guard let track = machine.currentTrack else { return }

        let previousWrite = checkpointWrite
        preparation = Task { [weak self] in
            guard let self else { return }
            await previousWrite?.value
            guard !Task.isCancelled, machine.matches(sessionID) else { return }
            do {
                let position: Int64
                if let pending = pendingCheckpoints[track.location.id] {
                    position = pending.positionMs
                } else if let writingCheckpoint, writingCheckpoint.audioLocationID == track.location.id {
                    position = writingCheckpoint.positionMs
                } else {
                    let saved = try await progress.get(id: track.location.id)
                    guard !Task.isCancelled, machine.matches(sessionID) else { return }
                    if let saved { machine.checkpointSaved(saved) }
                    position = saved?.positionMs ?? 0
                }
                guard !Task.isCancelled, machine.matches(sessionID) else { return }
                machine.restore(positionMs: position, sessionID: sessionID)
                publish()
            } catch {
                if !Task.isCancelled { fail(.unreadableCheckpoint, sessionID: sessionID) }
                return
            }
            guard track.location.isAvailable, case .local(let path) = track.location.address,
                  let url = try? LocalPlaybackLibrary.fileURL(for: path),
                  FileManager.default.fileExists(atPath: url.path) else {
                fail(.unavailableLocation, sessionID: sessionID)
                return
            }
            let asset = AVURLAsset(url: url)
            do {
                let playable = try await asset.load(.isPlayable)
                guard !Task.isCancelled, machine.matches(sessionID) else { return }
                guard playable else { fail(.unreadableAudio, sessionID: sessionID); return }
                attach(AVPlayerItem(asset: asset), sessionID: sessionID)
                loadArtwork(for: asset, path: track.artworkPath, sessionID: sessionID)
            } catch {
                if !Task.isCancelled { fail(.unreadableAudio, sessionID: sessionID) }
            }
        }
    }

    private func attach(_ item: AVPlayerItem, sessionID: UInt64) {
        player.replaceCurrentItem(with: item)
        itemStatus = item.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
            let status = item.status
            Task { @MainActor in self?.itemChanged(status, sessionID: sessionID) }
        }
        transportStatus = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.transportChanged(sessionID: sessionID) }
        }
        let interval = CMTime(value: 1, timescale: 2)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.sample(sessionID: sessionID) }
        }
        itemNotifications = [
            NotificationCenter.default.addObserver(
                forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: item, queue: .main
            ) { [weak self] _ in
                Task { @MainActor in self?.fail(.unreadableAudio, sessionID: sessionID) }
            },
        ]
        observeEnd(of: item, sessionID: sessionID, seekSequence: machine.seekSequence)
    }

    private func observeEnd(of item: AVPlayerItem, sessionID: UInt64, seekSequence: UInt64) {
        removeEndObserver()
        endObserver = NotificationCenter.default.addObserver(
            forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.ended(sessionID: sessionID, seekSequence: seekSequence) }
        }
    }

    private func removeEndObserver() {
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
    }

    private func detachItem() {
        removeEndObserver()
        itemStatus = nil
        transportStatus = nil
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        for token in itemNotifications { NotificationCenter.default.removeObserver(token) }
        itemNotifications.removeAll()
        player.currentItem?.cancelPendingSeeks()
        player.pause()
        player.replaceCurrentItem(with: nil)
    }

    private func itemChanged(_ status: AVPlayerItem.Status, sessionID: UInt64) {
        guard machine.matches(sessionID), machine.state.failure == nil else { return }
        switch status {
        case .failed:
            fail(.unreadableAudio, sessionID: sessionID)
        case .readyToPlay:
            guard !machine.isPrepared, restoration == nil, let item = player.currentItem else { return }
            let duration = milliseconds(from: item.duration) ?? machine.state.durationMs
            let remembered = machine.state.positionMs
            let position = duration.map { min(remembered, max(0, $0 - 1)) } ?? remembered
            restoration = Task { [weak self] in
                guard let self else { return }
                let restored = if position > 0 { await seekPlayer(to: position) } else { true }
                guard !Task.isCancelled, machine.matches(sessionID), machine.state.failure == nil else { return }
                guard restored else { fail(.unreadableAudio, sessionID: sessionID); return }
                machine.prepared(positionMs: position, durationMs: duration, sessionID: sessionID)
                lastQueuedCheckpoint = machine.checkpoint()
                if let locationID = machine.state.locationID { rememberLocation(locationID) }
                resumeIfReady(sessionID: sessionID)
                publish()
            }
        case .unknown:
            break
        @unknown default:
            break
        }
    }

    private func resumeIfReady(sessionID: UInt64) {
        expireSleepTimerIfNeeded()
        guard machine.matches(sessionID), machine.isPrepared, !machine.isSeeking, machine.state.isPlayRequested else { return }
        do {
            try audioSession.setActive(true)
            player.play()
        } catch {
            fail(.unavailableAudioSession, sessionID: sessionID)
        }
    }

    private func seek(to positionMs: Int64) async {
        let sessionID = machine.state.sessionID
        guard let duration = machine.state.durationMs, let item = player.currentItem,
              let sequence = machine.beginSeek(sessionID: sessionID) else { return }
        let position = min(max(0, positionMs), max(0, duration - 1))
        // Rebind before resuming so each end notification belongs to one seek generation.
        removeEndObserver()
        player.pause()
        item.cancelPendingSeeks()
        let finished = await seekPlayer(to: position)
        if machine.finishSeek(sequence: sequence, positionMs: finished ? position : nil, sessionID: sessionID) {
            observeEnd(of: item, sessionID: sessionID, seekSequence: sequence)
            if finished { saveCurrent(force: true) }
            resumeIfReady(sessionID: sessionID)
            publish()
        }
    }

    private func seekPlayer(to positionMs: Int64) async -> Bool {
        await player.seek(to: CMTime(value: positionMs, timescale: 1_000), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private func transportChanged(sessionID: UInt64) {
        guard machine.matches(sessionID), machine.isPrepared else { return }
        machine.transport(isPlaying: player.timeControlStatus == .playing, sessionID: sessionID)
        publish()
    }

    private func sample(sessionID: UInt64) {
        guard machine.matches(sessionID), machine.isPrepared, machine.state.isPlayRequested,
              player.timeControlStatus == .playing,
              let position = milliseconds(from: player.currentTime()) else { return }
        machine.sample(positionMs: position, sessionID: sessionID)
        saveCurrent(force: false)
        publish()
    }

    private func ended(sessionID: UInt64, seekSequence: UInt64) {
        expireSleepTimerIfNeeded()
        let position = player.currentItem.flatMap { milliseconds(from: $0.currentTime()) }
        guard let completion = machine.end(sessionID: sessionID, seekSequence: seekSequence, positionMs: position) else { return }
        player.pause()
        enqueue(completion.checkpoint)
        if let nextIndex = completion.nextIndex {
            select(index: nextIndex, play: true, continuesSleepQueue: completion.continuesSleepQueue)
        } else {
            publish()
        }
    }

    private func fail(_ reason: PlaybackFailure, sessionID: UInt64) {
        guard machine.matches(sessionID), machine.state.status != .ended else { return }
        player.pause()
        machine.fail(reason, sessionID: sessionID)
        publish()
    }

    private func saveCurrent(force: Bool) {
        if let current = machine.checkpoint() {
            let last = lastQueuedCheckpoint?.positionMs ?? 0
            if force || abs(current.positionMs - last) >= 4_000 {
                lastQueuedCheckpoint = current
                enqueue(current)
                return
            }
        }
        if force { startCheckpointWrite() }
    }

    private func enqueue(_ checkpoint: PlaybackProgress) {
        pendingCheckpoints[checkpoint.audioLocationID] = checkpoint
        startCheckpointWrite()
    }

    private func startCheckpointWrite() {
        guard checkpointWrite == nil, !pendingCheckpoints.isEmpty else { return }
        checkpointWrite = Task { [weak self] in await self?.writeCheckpoints() }
    }

    private func writeCheckpoints() async {
        defer {
            writingCheckpoint = nil
            checkpointWrite = nil
        }
        while let (id, checkpoint) = pendingCheckpoints.first {
            pendingCheckpoints.removeValue(forKey: id)
            writingCheckpoint = checkpoint
            do {
                try await progress.save(checkpoint)
                machine.checkpointSaved(checkpoint)
                publish()
            } catch {
                if pendingCheckpoints[id] == nil { pendingCheckpoints[id] = checkpoint }
                return
            }
        }
    }

    private func loadArtwork(for asset: AVURLAsset, path: String?, sessionID: UInt64) {
        artworkLoad = Task { [weak self] in
            if let path, let url = try? LocalPlaybackLibrary.fileURL(for: path),
               let data = try? Data(contentsOf: url), let image = UIImage(data: data),
               !Task.isCancelled, let self, machine.matches(sessionID) {
                artwork = image
                publish()
                return
            }
            guard let metadata = try? await asset.load(.commonMetadata),
                  let entry = AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtwork).first,
                  let data = try? await entry.load(.dataValue), let image = UIImage(data: data),
                  !Task.isCancelled, let self, machine.matches(sessionID) else { return }
            artwork = image
            publish()
        }
    }

    private func publish() {
        let state = machine.state
        for continuation in subscribers.values { continuation.yield(state) }
        system.update(state: state, image: artwork)
    }
}
