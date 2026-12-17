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

    /// Process-only identity tied to a decoder open. Never serialize this to a checkpoint.
    struct QueueBinding: Equatable {
        let lineage: UUID
        let track: UUID
        let item: UUID

        func matches(queue: UUID, trackID: UUID?, readyItem: UUID?) -> Bool {
            lineage == queue && track == trackID && item == readyItem
        }

        /// A new queue may retain the current decoder. Rebind its context, not
        /// its identity, and never adopt a new catalog ID or decoder generation.
        func reusingDecoder(in queue: UUID, trackID: UUID?, itemGeneration: UUID?) -> Self? {
            guard track == trackID, item == itemGeneration else { return nil }
            return Self(lineage: queue, track: track, item: item)
        }
    }

    enum Plan: Equatable {
        case off
        case countdown(ticket: UUID, deadline: Instant, minutes: Int)
        case finishCurrent(item: UUID)
        case finishQueue(QueueBinding)
    }

    /// Process-only gain. Keep it out of the published plan and never touch system volume.
    struct Fade {
        private static let window = Duration.seconds(10)
        private static let release = Duration.milliseconds(500)
        private var recovery: (start: Instant, from: Float)?
        private(set) var multiplier: Float = 1

        func volume(baseGain: Float) -> Float {
            baseGain.isFinite ? min(1, max(0, baseGain)) * multiplier : 0
        }

        /// Use the absolute deadline, not the last volume or a count of successful ticks.
        /// The transport consumes an expired countdown before restoring the gain.
        mutating func step(plan: Plan, now: Instant, playing: Bool) -> Instant? {
            var wake: Instant?
            if case .countdown(_, let deadline, _) = plan {
                let remaining = now.duration(to: deadline)
                if remaining <= Self.window {
                    recovery = nil
                    multiplier = max(0, Float(remaining / Self.window))
                    return min(deadline, now.advanced(by: .milliseconds(100)))
                }
                wake = deadline.advanced(by: .zero - Self.window)
            }

            // Cancellation or replacement should not jump from nearly silent to full level.
            if playing && multiplier < 1 {
                let ramp = recovery ?? (start: now, from: multiplier)
                recovery = ramp
                let end = ramp.start.advanced(by: Self.release)
                if now < end {
                    let progress = max(0, Float(ramp.start.duration(to: now) / Self.release))
                    multiplier = ramp.from + (1 - ramp.from) * progress
                    return min(end, now.advanced(by: .milliseconds(20)))
                }
            }
            recovery = nil
            multiplier = 1
            return wake
        }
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
