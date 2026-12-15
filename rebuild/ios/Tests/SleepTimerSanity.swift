import Foundation

@main enum SleepTimerSanity {
    static func main() {
        let minutesCases: [(String, Int?)] = [
            ("", nil), ("1", 1), ("180", 180), ("181", nil), ("0", nil),
            ("0001", nil), ("　２7\n", 27), ("００７", 7), ("1\u{200B}0", nil),
            ("+1", nil), ("-1", nil), ("1.5", nil), ("1 0", nil),
            ("1e2", nil), ("٢", nil), ("1\n2", nil),
            ("1" + String(repeating: " ", count: 64), nil),
            ("1" + String(repeating: "　", count: 22), nil)
        ]
        for (input, expected) in minutesCases {
            precondition(SleepTimer.parseCustomMinutes(input) == expected)
        }
        let epoch = ContinuousClock().now
        func at(_ seconds: Int) -> ContinuousClock.Instant { epoch.advanced(by: .seconds(seconds)) }
        var timer = SleepTimer()
        precondition(timer.secondsRemaining(now: epoch) == nil)
        precondition(!timer.arm(minutes: 0, now: epoch) && !timer.arm(minutes: 181, now: epoch))
        precondition(timer.arm(minutes: 180, now: epoch))
        precondition(timer.secondsRemaining(now: at(0)) == 10_800)
        precondition(timer.arm(minutes: 1, now: at(100)))
        guard case .countdown(let first, _, _) = timer.plan else { preconditionFailure() }
        precondition(timer.secondsRemaining(now: at(105)) == 55)
        precondition(!timer.expireCountdown(now: at(159)))
        precondition(timer.arm(minutes: 2, now: at(125)))
        guard case .countdown(let next, _, _) = timer.plan else { preconditionFailure() }
        precondition(!timer.expireCountdown(now: at(245), ticket: first))
        precondition(timer.expireCountdown(now: at(245), ticket: next))
        precondition(!timer.expireCountdown(now: at(250), ticket: next))
        precondition(timer.arm(minutes: 10, now: at(260)))
        timer.cancel()
        precondition(!timer.expireCountdown(now: at(1_000)))
        let a = UUID(), b = UUID()
        timer.armFinishCurrent(item: a)
        timer.followSelectedItem(b)
        precondition(!timer.completeNaturally(item: a))
        precondition(timer.completeNaturally(item: b))
        precondition(!timer.completeNaturally(item: b))
        let lineage = UUID()
        let start = SleepTimer.QueueBinding(lineage: lineage, track: UUID(), item: a)
        let end = SleepTimer.QueueBinding(lineage: lineage, track: UUID(), item: b)
        let replacement = SleepTimer.QueueBinding(lineage: UUID(), track: end.track, item: b)
        let reopened = SleepTimer.QueueBinding(lineage: lineage, track: end.track, item: UUID())
        precondition(start.matches(queue: lineage, trackID: start.track, readyItem: a))
        precondition(!start.matches(queue: UUID(), trackID: start.track, readyItem: a))
        precondition(!start.matches(queue: lineage, trackID: end.track, readyItem: a))
        precondition(!start.matches(queue: lineage, trackID: start.track, readyItem: b))
        precondition(!start.matches(queue: lineage, trackID: start.track, readyItem: nil))

        timer.armFinishQueue(ready: start)
        timer.keepQueue(lineage)
        precondition(timer.finishesQueue && timer.secondsRemaining(now: epoch) == nil)
        precondition(!timer.expireCountdown(now: at(100_000), ticket: next))
        precondition(!timer.completeNaturally(item: a, decoder: start, exhausted: false))
        timer.followSelectedItem(b) // skip intent alone is not a confirmed open
        precondition(!timer.confirmQueueDecoder(end, ready: nil))
        precondition(!timer.confirmQueueDecoder(start, ready: end))
        precondition(!timer.confirmQueueDecoder(replacement, ready: replacement))
        precondition(timer.plan == .finishQueue(start))
        precondition(timer.confirmQueueDecoder(end, ready: end))
        precondition(!timer.completeNaturally(item: a, decoder: start, exhausted: true))
        precondition(!timer.completeNaturally(item: b, decoder: replacement, exhausted: true))
        precondition(!timer.completeNaturally(item: b, decoder: end, exhausted: false))
        precondition(timer.confirmQueueDecoder(reopened, ready: reopened))
        precondition(!timer.confirmQueueDecoder(end, ready: reopened))
        precondition(!timer.completeNaturally(item: b, decoder: end, exhausted: true))
        precondition(timer.completeNaturally(item: reopened.item, decoder: reopened, exhausted: true))
        precondition(!timer.completeNaturally(item: reopened.item, decoder: reopened, exhausted: true))
        precondition(timer.plan == .off)

        timer.armFinishQueue(ready: end)
        timer.keepQueue(replacement.lineage)
        precondition(timer.plan == .off)
        timer.armFinishQueue(ready: start)
        timer.cancel()
        precondition(!timer.confirmQueueDecoder(end, ready: end))
        timer.armFinishQueue(ready: start)
        precondition(timer.arm(minutes: 1, now: epoch))
        timer.keepQueue(replacement.lineage)
        precondition(!timer.confirmQueueDecoder(end, ready: end))
        precondition(timer.expireCountdown(now: at(60)))
        timer.armFinishCurrent(item: a)
        timer.keepQueue(replacement.lineage)
        precondition(timer.completeNaturally(item: a))
        print("Monotonic sleep timer and natural end rules passed")
    }
}
