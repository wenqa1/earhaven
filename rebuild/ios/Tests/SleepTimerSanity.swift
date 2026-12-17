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

        // Same recording and decoder, explicitly selected in another queue.
        let retainedLineage = UUID()
        guard let retained = start.reusingDecoder(in: retainedLineage, trackID: start.track, itemGeneration: a) else {
            preconditionFailure("Changing the queue hid a retained decoder")
        }
        precondition(retained.matches(queue: retainedLineage, trackID: start.track, readyItem: a))
        precondition(!start.matches(queue: retainedLineage, trackID: start.track, readyItem: a))
        precondition(start.reusingDecoder(in: retainedLineage, trackID: end.track, itemGeneration: a) == nil)
        precondition(start.reusingDecoder(in: retainedLineage, trackID: start.track, itemGeneration: b) == nil)
        precondition(start.reusingDecoder(in: retainedLineage, trackID: nil, itemGeneration: a) == nil)
        precondition(start.reusingDecoder(in: retainedLineage, trackID: start.track, itemGeneration: nil) == nil)
        timer.armFinishQueue(ready: start)
        timer.keepQueue(retainedLineage)
        precondition(timer.plan == .off) // No timer transferred by rebinding an item.
        timer.armFinishQueue(ready: retained) // Explicitly arm from the new queue.
        precondition(!timer.confirmQueueDecoder(start, ready: retained))
        precondition(!timer.completeNaturally(item: a, decoder: start, exhausted: true))
        precondition(timer.confirmQueueDecoder(retained, ready: retained))
        precondition(!timer.completeNaturally(item: a, decoder: retained, exhausted: false))
        precondition(timer.completeNaturally(item: a, decoder: retained, exhausted: true))
        precondition(!timer.completeNaturally(item: a, decoder: retained, exhausted: true))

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

        // No polling until the last ten seconds, no compounding, no second clock.
        var fade = SleepTimer.Fade()
        func ms(_ value: Int) -> SleepTimer.Instant { epoch.advanced(by: .milliseconds(value)) }
        func checkGain(_ expected: Float) {
            precondition(abs(fade.volume(baseGain: 0.8) - expected) < 0.00001)
            precondition(fade.volume(baseGain: 0) == 0 && fade.volume(baseGain: .nan) == 0)
        }
        precondition(timer.arm(minutes: 1, now: epoch))
        let original = timer.plan
        precondition(fade.step(plan: original, now: epoch, playing: true) == at(50))
        precondition(fade.step(plan: original, now: at(50), playing: true) == ms(50_100))
        checkGain(0.8)
        precondition(fade.step(plan: original, now: at(55), playing: true) == ms(55_100))
        checkGain(0.4)
        precondition(fade.volume(baseGain: 0.2) == 0.1)
        precondition(!timer.arm(minutes: 181, now: at(55)) && timer.plan == original)
        precondition(fade.step(plan: original, now: ms(57_500), playing: true) == ms(57_600))
        checkGain(0.2)
        precondition(fade.step(plan: original, now: ms(59_975), playing: true) == at(60))
        checkGain(0.002)
        precondition(timer.expireCountdown(now: at(60)))
        precondition(fade.step(plan: timer.plan, now: at(60), playing: false) == nil)
        checkGain(0.8)

        // Mid-fade cancellation is smooth while playing; a pause restores immediately.
        for replacement in [SleepTimer.Plan.off, .finishCurrent(item: a), .finishQueue(start)] {
            _ = fade.step(plan: original, now: at(55), playing: true)
            precondition(fade.step(plan: replacement, now: at(55), playing: true) == ms(55_020))
            checkGain(0.4)
            precondition(fade.step(plan: replacement, now: ms(55_250), playing: true) == ms(55_270))
            checkGain(0.6)
            precondition(fade.step(plan: replacement, now: ms(55_500), playing: true) == nil)
            checkGain(0.8)
            _ = fade.step(plan: original, now: at(59), playing: false)
            precondition(fade.step(plan: replacement, now: at(59), playing: false) == nil)
            checkGain(0.8)
        }

        // Re-arm during release without restarting the ramp or losing the new wake.
        _ = fade.step(plan: original, now: at(59), playing: true)
        _ = fade.step(plan: .off, now: at(59), playing: true)
        precondition(timer.arm(minutes: 2, now: at(59)))
        precondition(fade.step(plan: timer.plan, now: ms(59_250), playing: true) == ms(59_270))
        checkGain(0.44)
        precondition(fade.step(plan: timer.plan, now: ms(59_500), playing: true) == at(169))
        checkGain(0.8)
        precondition(fade.step(plan: timer.plan, now: at(174), playing: true) == ms(174_100))
        checkGain(0.4)
        print("Monotonic sleep timer and natural end rules passed")
    }
}
