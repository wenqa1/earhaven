import Foundation

/// Process-scoped, using a clock that advances through system sleep without waking the app.
struct SleepTimer: Equatable {
    static let presetMinutes = [10, 15, 20, 30, 60]
    static let minuteRange = 1...180
    typealias Instant = ContinuousClock.Instant

    enum Plan: Equatable {
        case off
        case countdown(ticket: UUID, deadline: Instant, minutes: Int)
        case finishCurrent(item: UUID)
    }

    private(set) var plan: Plan = .off

    @discardableResult
    mutating func arm(minutes: Int, now: Instant) -> Bool {
        guard Self.minuteRange.contains(minutes) else { return false }
        plan = .countdown(ticket: UUID(), deadline: now.advanced(by: .seconds(minutes * 60)), minutes: minutes)
        return true
    }

    mutating func armFinishCurrent(item: UUID) { plan = .finishCurrent(item: item) }
    mutating func cancel() { plan = .off }

    mutating func followSelectedItem(_ item: UUID) {
        if case .finishCurrent = plan { plan = .finishCurrent(item: item) }
    }

    /// A queued wake may affect only the exact countdown that scheduled it.
    mutating func expireCountdown(now: Instant, ticket: UUID? = nil) -> Bool {
        guard case .countdown(let current, let deadline, _) = plan,
              ticket == nil || ticket == current, now >= deadline else { return false }
        cancel()
        return true
    }

    /// Invoked only after the transport distinguishes genuine natural end from seeks and skips.
    mutating func completeNaturally(item: UUID) -> Bool {
        guard case .finishCurrent(let target) = plan, target == item else { return false }
        cancel()
        return true
    }

    func secondsRemaining(now: Instant) -> Int? {
        guard case .countdown(_, let deadline, _) = plan else { return nil }
        guard now < deadline else { return 0 }
        let remaining = now.duration(to: deadline).components
        return Int(remaining.seconds) + (remaining.attoseconds > 0 ? 1 : 0)
    }
}
