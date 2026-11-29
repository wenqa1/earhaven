public protocol PlaybackSession: Sendable {
    /// Each subscription receives the current snapshot followed by updates.
    func observeState() async -> AsyncStream<PlaybackState>
}

public struct PlaybackState: Equatable, Sendable {
    public let queue: [AudioItem]
    public let currentIndex: Int?
    public let positionMs: Int64
    public let durationMs: Int64?
    public let status: PlaybackStatus
    public let sleepTimer: SleepTimerState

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
