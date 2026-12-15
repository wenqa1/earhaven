import Foundation

/// Process-scoped, using a clock that advances through system sleep without waking the app.
struct SleepTimer: Equatable {
    static let presetMinutes = [10, 15, 20, 30, 60]
    static let minuteRange = 1...180
    /// Bounded whole-minute entry, matching Android's ASCII/fullwidth policy.
    static func parseCustomMinutes(_ raw: String) -> Int? {
        guard raw.utf8.prefix(65).count <= 64 else { return nil }
        let edges = CharacterSet(charactersIn: " \t\r\n\u{3000}")
        let digits = raw.trimmingCharacters(in: edges).unicodeScalars
        guard (1...3).contains(digits.count) else { return nil }
        var minutes = 0
        for scalar in digits {
            switch scalar.value {
            case 0x30...0x39: minutes = minutes * 10 + Int(scalar.value - 0x30)
            case 0xFF10...0xFF19: minutes = minutes * 10 + Int(scalar.value - 0xFF10)
            default: return nil
            }
        }
        return minuteRange.contains(minutes) ? minutes : nil
    }

    typealias Instant = ContinuousClock.Instant

    /// Process-only identity captured on decoder open. Never serialize this to a checkpoint.
    struct QueueBinding: Equatable {
        let lineage: UUID
        let track: UUID
        let item: UUID

        func matches(queue: UUID, trackID: UUID?, readyItem: UUID?) -> Bool {
            lineage == queue && track == trackID && item == readyItem
        }
    }

    enum Plan: Equatable {
        case off
        case countdown(ticket: UUID, deadline: Instant, minutes: Int)
        case finishCurrent(item: UUID)
        case finishQueue(QueueBinding)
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

    var finishesQueue: Bool {
        if case .finishQueue = plan { return true }
        return false
    }

    mutating func armFinishQueue(ready binding: QueueBinding) { plan = .finishQueue(binding) }

    mutating func keepQueue(_ lineage: UUID) {
        if case .finishQueue(let previous) = plan, previous.lineage != lineage { cancel() }
    }

    /// Only the transport's live, ready binding may move a timer to the new item.
    /// In particular, a pending open, skip or callback from the old decoder cannot.
    @discardableResult
    mutating func confirmQueueDecoder(_ opened: QueueBinding?, ready: QueueBinding?) -> Bool {
        guard case .finishQueue(let previous) = plan,
              let opened, opened == ready, previous.lineage == opened.lineage else { return false }
        plan = .finishQueue(opened)
        return true
    }

    /// A queued wake may affect only the exact countdown that scheduled it.
    mutating func expireCountdown(now: Instant, ticket: UUID? = nil) -> Bool {
        guard case .countdown(let current, let deadline, _) = plan,
              ticket == nil || ticket == current, now >= deadline else { return false }
        cancel()
        return true
    }

    /// Invoked only after the transport distinguishes genuine natural end from seeks and skips.
    mutating func completeNaturally(item: UUID, decoder: QueueBinding? = nil, exhausted: Bool = false) -> Bool {
        switch plan {
        case .finishCurrent(let target):
            guard target == item else { return false }
        case .finishQueue(let bound):
            guard exhausted, bound.item == item, bound == decoder else { return false }
        case .off, .countdown:
            return false
        }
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
