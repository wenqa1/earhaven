public struct PlaybackMachine: Sendable {
    public private(set) var state = PlaybackState()
    public private(set) var isPrepared = false
    public private(set) var seekSequence: UInt64 = 0
    private var tracks: [PlaybackTrack] = []
    private var pendingSeek: UInt64?
    private var sleepTimer: SleepTimer
    private var continuesSleepQueue = false

    public var sleepTimerDeadlineMs: Int64? { sleepTimer.deadlineMs }

    public var isSeeking: Bool { pendingSeek != nil }

    public var currentTrack: PlaybackTrack? {
        state.currentIndex.map { tracks[$0] }
    }

    public init(sleepTimerDeadlineMs: Int64? = nil) {
        sleepTimer = SleepTimer(deadlineMs: sleepTimerDeadlineMs)
    }

    public mutating func replaceQueue(_ queue: [PlaybackTrack], startAt index: Int, play: Bool) -> UInt64? {
        guard queue.indices.contains(index) else { return nil }
        if state.sleepTimer == .endOfQueue, tracks.map(\.location.id) != queue.map(\.location.id) {
            sleepTimer.cancel()
            state.sleepTimer = .off
        }
        tracks = queue
        state.queue = queue.map(\.audio)
        return select(index: index, play: play)
    }

    public mutating func select(index: Int, play: Bool, continuesSleepQueue: Bool = false) -> UInt64? {
        guard tracks.indices.contains(index) else { return nil }
        self.continuesSleepQueue = continuesSleepQueue && state.sleepTimer == .endOfQueue
        let track = tracks[index]
        if state.locationID != track.location.id { state.positionMs = 0 }
        state.sessionID &+= 1
        state.currentIndex = index
        state.locationID = track.location.id
        state.persistedPositionMs = nil
        state.durationMs = track.audio.durationMs
        state.status = .buffering
        state.failure = nil
        state.isPlayRequested = play
        state.canSeek = false
        isPrepared = false
        pendingSeek = nil
        return state.sessionID
    }

    public func matches(_ sessionID: UInt64) -> Bool {
        state.currentIndex != nil && state.sessionID == sessionID
    }

    public mutating func restore(positionMs: Int64, sessionID: UInt64) {
        guard matches(sessionID), !isPrepared, state.status != .failed else { return }
        state.positionMs = max(0, positionMs)
    }

    public mutating func prepared(positionMs: Int64, durationMs: Int64?, sessionID: UInt64) {
        guard matches(sessionID), !isPrepared, state.status != .failed else { return }
        isPrepared = true
        state.durationMs = durationMs ?? state.durationMs
        state.positionMs = clamped(positionMs)
        state.canSeek = (state.durationMs ?? 0) > 0
        state.status = state.isPlayRequested ? .buffering : .paused
    }

    public mutating func requestPlay() {
        guard currentTrack != nil, state.status != .ended, state.status != .failed else { return }
        state.isPlayRequested = true
        if state.status != .playing { state.status = .buffering }
    }

    public mutating func pause() {
        state.isPlayRequested = false
        if state.status == .playing || state.status == .buffering { state.status = .paused }
    }

    public mutating func transport(isPlaying: Bool, sessionID: UInt64) {
        guard matches(sessionID), isPrepared else { return }
        if state.isPlayRequested {
            state.status = isPlaying ? .playing : .buffering
        } else {
            state.status = .paused
        }
    }

    public mutating func sample(positionMs: Int64, sessionID: UInt64) {
        guard matches(sessionID), isPrepared, pendingSeek == nil, positionMs >= 0 else { return }
        state.positionMs = clamped(positionMs)
    }

    public mutating func beginSeek(sessionID: UInt64) -> UInt64? {
        guard matches(sessionID), isPrepared, state.canSeek else { return nil }
        seekSequence &+= 1
        pendingSeek = seekSequence
        return seekSequence
    }

    @discardableResult
    public mutating func finishSeek(sequence: UInt64, positionMs: Int64?, sessionID: UInt64) -> Bool {
        guard matches(sessionID), isPrepared, pendingSeek == sequence else { return false }
        pendingSeek = nil
        if let positionMs { state.positionMs = clamped(positionMs) }
        return true
    }

    public func checkpoint() -> PlaybackProgress? {
        guard isPrepared, pendingSeek == nil, let locationID = state.locationID else { return nil }
        return PlaybackProgress(audioLocationID: locationID, positionMs: state.positionMs)
    }

    public mutating func checkpointSaved(_ progress: PlaybackProgress) {
        guard state.locationID == progress.audioLocationID else { return }
        state.persistedPositionMs = progress.positionMs
    }

    public mutating func fail(_ reason: PlaybackFailure, sessionID: UInt64) {
        guard matches(sessionID), state.status != .ended else { return }
        if continuesSleepQueue {
            sleepTimer.cancel()
            state.sleepTimer = .off
            continuesSleepQueue = false
        }
        state.status = .failed
        state.failure = reason
        state.canSeek = false
        state.isPlayRequested = false
        isPrepared = false
        pendingSeek = nil
    }

    public mutating func setCompletionMode(_ mode: PlaybackCompletionMode) {
        state.completionMode = mode
    }

    public mutating func setSleepTimer(
        _ mode: SleepTimerMode?, nowMs: Int64, volume: Float,
        saveDeadline: (Int64?) throws -> Void = { _ in }
    ) -> SleepTimer.Update? {
        var candidate = sleepTimer
        if let mode {
            switch mode {
            case .endOfCurrent, .endOfQueue:
                guard currentTrack != nil else { return nil }
            case .countdown:
                break
            }
            guard candidate.start(mode, nowMs: nowMs) else { return nil }
        } else {
            candidate.cancel()
        }
        if candidate.deadlineMs != sleepTimer.deadlineMs {
            do { try saveDeadline(candidate.deadlineMs) }
            catch {
                state.sleepTimerSaveFailed = true
                return nil
            }
        }
        sleepTimer = candidate
        state.sleepTimerSaveFailed = false
        continuesSleepQueue = false
        return updateSleepTimer(nowMs: nowMs, volume: volume)
    }

    public mutating func expireSleepTimerIfNeeded(
        nowMs: Int64, volume: Float
    ) -> (wasPlayRequested: Bool, update: SleepTimer.Update?) {
        let wasPlayRequested = state.isPlayRequested
        guard let deadlineMs = sleepTimer.deadlineMs, deadlineMs <= nowMs else { return (wasPlayRequested, nil) }
        return (wasPlayRequested, updateSleepTimer(nowMs: nowMs, volume: volume))
    }

    public mutating func updateSleepTimer(nowMs: Int64, volume: Float) -> SleepTimer.Update {
        let update = sleepTimer.update(nowMs: nowMs, currentVolume: volume)
        state.sleepTimer = update.state
        if case .pause = update.action {
            state.sleepTimerSaveFailed = false
            pause()
        }
        return update
    }

    public struct Completion: Equatable, Sendable {
        public let checkpoint: PlaybackProgress
        public let nextIndex: Int?
        public let continuesSleepQueue: Bool
    }

    public mutating func end(sessionID: UInt64, seekSequence: UInt64, positionMs: Int64?) -> Completion? {
        guard matches(sessionID), isPrepared, pendingSeek == nil, seekSequence == self.seekSequence,
              let index = state.currentIndex, let locationID = state.locationID else { return nil }
        if let duration = state.durationMs, duration > 0 {
            let tolerance = min(50, duration / 10)
            guard let positionMs, positionMs >= duration - tolerance else { return nil }
        }
        let following = tracks.indices.contains(index + 1) ? index + 1 : nil
        let nextIndex: Int?
        switch state.sleepTimer {
        case .endOfCurrent:
            nextIndex = nil
            sleepTimer.cancel()
            state.sleepTimer = .off
        case .endOfQueue:
            nextIndex = state.isPlayRequested ? following : nil
            if following == nil {
                sleepTimer.cancel()
                state.sleepTimer = .off
            }
        case .off, .countdown:
            if state.isPlayRequested {
                switch state.completionMode {
                case .single: nextIndex = nil
                case .continuous: nextIndex = following
                case .repeatOne: nextIndex = index
                }
            } else {
                nextIndex = nil
            }
        }
        state.positionMs = 0
        state.status = .ended
        state.canSeek = false
        state.isPlayRequested = false
        isPrepared = false
        pendingSeek = nil
        return Completion(
            checkpoint: PlaybackProgress(audioLocationID: locationID, positionMs: 0),
            nextIndex: nextIndex,
            continuesSleepQueue: nextIndex != nil && state.sleepTimer == .endOfQueue
        )
    }

    private func clamped(_ positionMs: Int64) -> Int64 {
        let positionMs = max(0, positionMs)
        guard let durationMs = state.durationMs, durationMs > 0 else { return positionMs }
        return min(positionMs, durationMs)
    }
}
