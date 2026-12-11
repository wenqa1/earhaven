public protocol PlaybackSession: Sendable {
    /// Each subscription receives the current snapshot followed by updates.
    func observeState() async -> AsyncStream<PlaybackState>
    func send(_ command: PlaybackCommand) async
}

public struct PlaybackTrack: Equatable, Sendable {
    public let audio: AudioItem
    public let location: AudioLocation
    public let artworkPath: String?

    public init(audio: AudioItem, location: AudioLocation, artworkPath: String? = nil) {
        self.audio = audio
        self.location = location
        self.artworkPath = artworkPath
    }
}

public enum PlaybackCommand: Sendable {
    case loadQueue([PlaybackTrack], startAt: Int, play: Bool)
    case play, pause, toggle, previous, next
    case seek(positionMs: Int64)
    case setCompletionMode(PlaybackCompletionMode)
    case setSleepTimer(SleepTimerMode)
    case cancelSleepTimer
    case timerExpired
    case checkpoint
}

public enum PlaybackCompletionMode: Hashable, Sendable {
    case single, continuous, repeatOne
}

public enum PlaybackFailure: Equatable, Sendable {
    case unavailableLocation, unreadableCheckpoint, unreadableAudio, unavailableAudioSession
}

public struct PlaybackState: Equatable, Sendable {
    public internal(set) var queue: [AudioItem]
    public internal(set) var currentIndex: Int?
    public internal(set) var positionMs: Int64
    public internal(set) var durationMs: Int64?
    public internal(set) var status: PlaybackStatus
    public internal(set) var sleepTimer: SleepTimerState
    public internal(set) var sleepTimerSaveFailed = false
    public internal(set) var completionMode: PlaybackCompletionMode = .single
    public internal(set) var locationID: String?
    public internal(set) var persistedPositionMs: Int64?
    public internal(set) var sessionID: UInt64 = 0
    public internal(set) var isPlayRequested = false
    public internal(set) var canSeek = false
    public internal(set) var failure: PlaybackFailure?

    public var current: AudioItem? {
        currentIndex.map { queue[$0] }
    }

    public init(
        queue: [AudioItem] = [],
        currentIndex: Int? = nil,
        positionMs: Int64 = 0,
        durationMs: Int64? = nil,
        status: PlaybackStatus = .idle,
        sleepTimer: SleepTimerState = .off
    ) {
        self.queue = queue
        self.currentIndex = currentIndex.flatMap { queue.indices.contains($0) ? $0 : nil }
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.status = status
        self.sleepTimer = sleepTimer
    }
}

public enum PlaybackStatus: Equatable, Sendable {
    case idle
    case buffering
    case playing
    case paused
    case ended
    case failed
}

public enum SleepTimerState: Equatable, Sendable {
    case off
    case countdown(remainingMs: Int64)
    case endOfCurrent
    case endOfQueue
}
