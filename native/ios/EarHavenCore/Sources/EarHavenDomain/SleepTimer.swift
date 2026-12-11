public enum SleepTimerMode: Equatable, Sendable {
    case countdown(minutes: Int)
    case endOfCurrent
    case endOfQueue
}

public struct SleepTimer: Sendable {
    public static let presetMinutes = [10, 15, 20, 30, 60]
    public static let minuteRange = 1...180

    private static let fadeMs: Int64 = 10_000

    private enum Plan: Sendable {
        case countdown(deadlineMs: Int64)
        case endOfCurrent
        case endOfQueue
    }

    public enum Action: Equatable, Sendable {
        case none
        case changeVolume(Float)
        case pause(restoreVolume: Float?)
    }

    public struct Update: Equatable, Sendable {
        public let state: SleepTimerState
        public let action: Action
        public let nextTickMs: Int64?
    }

    private var plan: Plan?
    private var volumeBeforeFade: Float?

    public init(deadlineMs: Int64? = nil) {
        if let deadlineMs, deadlineMs > 0 { plan = .countdown(deadlineMs: deadlineMs) }
    }

    public var deadlineMs: Int64? {
        if case .countdown(let deadlineMs) = plan { return deadlineMs }
        return nil
    }

    public mutating func start(_ mode: SleepTimerMode, nowMs: Int64) -> Bool {
        switch mode {
        case .countdown(let minutes):
            guard Self.minuteRange.contains(minutes), nowMs >= 0 else { return false }
            let (deadline, overflow) = nowMs.addingReportingOverflow(Int64(minutes) * 60_000)
            guard !overflow else { return false }
            plan = .countdown(deadlineMs: deadline)
        case .endOfCurrent:
            plan = .endOfCurrent
        case .endOfQueue:
            plan = .endOfQueue
        }
        return true
    }

    public mutating func cancel() { plan = nil }

    public mutating func update(nowMs: Int64, currentVolume: Float) -> Update {
        switch plan {
        case .countdown(let deadline):
            let remaining = deadline - max(0, nowMs)
            if remaining <= 0 {
                plan = nil
                return Update(state: .off, action: .pause(restoreVolume: takeVolumeBeforeFade()), nextTickMs: nil)
            }
            let state = SleepTimerState.countdown(remainingMs: remaining)
            if remaining > Self.fadeMs {
                let action = takeVolumeBeforeFade().map(Action.changeVolume) ?? .none
                return Update(state: state, action: action, nextTickMs: min(1_000, remaining - Self.fadeMs))
            }
            let original = volumeBeforeFade ?? currentVolume
            volumeBeforeFade = original
            let factor = Float(remaining) / Float(Self.fadeMs)
            return Update(state: state, action: .changeVolume(original * factor), nextTickMs: min(250, remaining))
        case .endOfCurrent:
            return inactiveCountdown(state: .endOfCurrent)
        case .endOfQueue:
            return inactiveCountdown(state: .endOfQueue)
        case nil:
            return inactiveCountdown(state: .off)
        }
    }

    private mutating func inactiveCountdown(state: SleepTimerState) -> Update {
        let action = takeVolumeBeforeFade().map(Action.changeVolume) ?? .none
        return Update(state: state, action: action, nextTickMs: nil)
    }

    private mutating func takeVolumeBeforeFade() -> Float? {
        defer { volumeBeforeFade = nil }
        return volumeBeforeFade
    }
}
