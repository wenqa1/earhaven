import EarHavenDomain
import XCTest

final class SleepTimerTests: XCTestCase {
    func testCountdownFadesLinearlyAndPausesOnlyOnceAtDeadline() throws {
        var machine = PlaybackMachine()
        _ = try prepare(&machine)
        let start = try XCTUnwrap(machine.setSleepTimer(.countdown(minutes: 1), nowMs: 1_000, volume: 0.8))
        XCTAssertEqual(start.state, .countdown(remainingMs: 60_000))
        XCTAssertEqual(start.action, .none)
        XCTAssertEqual(start.nextTickMs, 1_000)
        XCTAssertEqual(machine.sleepTimerDeadlineMs, 61_000)

        let beforeFade = machine.updateSleepTimer(nowMs: 50_900, volume: 0.8)
        XCTAssertEqual(beforeFade.action, .none)
        XCTAssertEqual(beforeFade.nextTickMs, 100)
        let fadeStart = machine.updateSleepTimer(nowMs: 51_000, volume: 0.8)
        XCTAssertEqual(fadeStart.action, .changeVolume(0.8))
        XCTAssertEqual(fadeStart.nextTickMs, 250)
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 56_000, volume: 0.8).action, .changeVolume(0.4))
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 58_500, volume: 0.4).action, .changeVolume(0.2))
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 60_950, volume: 0.2).nextTickMs, 50)
        XCTAssertTrue(machine.state.isPlayRequested)

        let expired = machine.updateSleepTimer(nowMs: 61_000, volume: 0.004)
        XCTAssertEqual(expired.action, .pause(restoreVolume: 0.8))
        XCTAssertEqual(expired.state, .off)
        XCTAssertNil(expired.nextTickMs)
        XCTAssertNil(machine.sleepTimerDeadlineMs)
        XCTAssertEqual(machine.state.status, .paused)
        XCTAssertEqual(machine.checkpoint()?.positionMs, 2_000)
        machine.requestPlay()
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 61_001, volume: 0.8).action, .none)
        XCTAssertTrue(machine.state.isPlayRequested)
    }

    func testRestoreUsesTheStoredEpochDeadlineAndClearsExpiredCountdowns() throws {
        let now: Int64 = 1_796_000_000_000
        var machine = PlaybackMachine()
        _ = try prepare(&machine)
        _ = try XCTUnwrap(machine.setSleepTimer(.countdown(minutes: 180), nowMs: now, volume: 0.6))
        let saved = try XCTUnwrap(machine.sleepTimerDeadlineMs)
        XCTAssertEqual(saved, now + 10_800_000)

        var restarted = PlaybackMachine(sleepTimerDeadlineMs: saved)
        let oneMinuteLeft = restarted.updateSleepTimer(nowMs: saved - 60_000, volume: 0.6)
        XCTAssertEqual(oneMinuteLeft.state, .countdown(remainingMs: 60_000))
        XCTAssertEqual(oneMinuteLeft.action, .none)
        XCTAssertFalse(restarted.state.isPlayRequested)
        XCTAssertEqual(restarted.updateSleepTimer(nowMs: saved - 5_000, volume: 0.6).action, .changeVolume(0.3))
        XCTAssertEqual(restarted.updateSleepTimer(nowMs: saved, volume: 0.3).action, .pause(restoreVolume: 0.6))

        var overdue = PlaybackMachine(sleepTimerDeadlineMs: saved)
        XCTAssertEqual(overdue.updateSleepTimer(nowMs: saved + 1, volume: 0.6).action, .pause(restoreVolume: nil))
        XCTAssertNil(overdue.sleepTimerDeadlineMs)
        XCTAssertEqual(overdue.state.sleepTimer, .off)
        XCTAssertFalse(overdue.state.isPlayRequested)
    }

    func testReplacingAndCancellingTimerRestoresVolumeAndClearsDeadline() throws {
        var machine = PlaybackMachine()
        _ = try prepare(&machine)
        _ = machine.setSleepTimer(.countdown(minutes: 1), nowMs: 0, volume: 0.5)
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 55_000, volume: 0.5).action, .changeVolume(0.25))
        let current = try XCTUnwrap(machine.setSleepTimer(.endOfCurrent, nowMs: 55_000, volume: 0.25))
        XCTAssertEqual(current.state, .endOfCurrent)
        XCTAssertEqual(current.action, .changeVolume(0.5))
        XCTAssertNil(current.nextTickMs)
        XCTAssertNil(machine.sleepTimerDeadlineMs)

        let queue = try XCTUnwrap(machine.setSleepTimer(.endOfQueue, nowMs: 55_000, volume: 0.5))
        XCTAssertEqual(queue.state, .endOfQueue)
        XCTAssertEqual(queue.action, .none)
        _ = machine.setSleepTimer(.countdown(minutes: 1), nowMs: 55_000, volume: 0.5)
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 110_000, volume: 0.5).action, .changeVolume(0.25))
        let cancelled = try XCTUnwrap(machine.setSleepTimer(nil, nowMs: 110_000, volume: 0.25))
        XCTAssertEqual(cancelled.state, .off)
        XCTAssertEqual(cancelled.action, .changeVolume(0.5))
        XCTAssertNil(cancelled.nextTickMs)
        XCTAssertNil(machine.sleepTimerDeadlineMs)
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 115_000, volume: 0.5).action, .none)
        XCTAssertTrue(machine.state.isPlayRequested)
    }

    func testStartingNewCountdownAndInvalidInputPreserveOriginalGain() throws {
        var machine = PlaybackMachine()
        XCTAssertNil(machine.setSleepTimer(.endOfCurrent, nowMs: 0, volume: 1))
        XCTAssertNil(machine.setSleepTimer(.endOfQueue, nowMs: 0, volume: 1))
        _ = machine.setSleepTimer(.countdown(minutes: 1), nowMs: 0, volume: 1)
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 55_000, volume: 1).action, .changeVolume(0.5))
        XCTAssertNil(machine.setSleepTimer(.countdown(minutes: 0), nowMs: 55_000, volume: 0.5))
        XCTAssertNil(machine.setSleepTimer(.countdown(minutes: 181), nowMs: 55_000, volume: 0.5))
        XCTAssertEqual(machine.sleepTimerDeadlineMs, 60_000)
        let replacement = try XCTUnwrap(machine.setSleepTimer(.countdown(minutes: 10), nowMs: 55_000, volume: 0.5))
        XCTAssertEqual(replacement.state, .countdown(remainingMs: 600_000))
        XCTAssertEqual(replacement.action, .changeVolume(1))
        XCTAssertEqual(machine.updateSleepTimer(nowMs: 60_000, volume: 1).action, .none)
    }

    func testEndOfCurrentOverridesBothAutoplayModesAndFollowsExplicitTrackChange() throws {
        for completionMode in [PlaybackCompletionMode.continuous, .repeatOne] {
            var machine = PlaybackMachine()
            let first = try prepare(&machine)
            machine.setCompletionMode(completionMode)
            _ = machine.setSleepTimer(.endOfCurrent, nowMs: 0, volume: 1)
            let next = try XCTUnwrap(machine.select(index: 1, play: true))
            machine.prepared(positionMs: 2_000, durationMs: 8_000, sessionID: next)
            XCTAssertNil(machine.end(sessionID: first, seekSequence: machine.seekSequence, positionMs: 8_000))
            XCTAssertEqual(machine.state.sleepTimer, .endOfCurrent)

            let completion = try XCTUnwrap(machine.end(sessionID: next, seekSequence: machine.seekSequence, positionMs: 8_000))
            XCTAssertNil(completion.nextIndex)
            XCTAssertEqual(completion.checkpoint, PlaybackProgress(audioLocationID: "b-location", positionMs: 0))
            XCTAssertEqual(machine.state.sleepTimer, .off)
            XCTAssertEqual(machine.state.status, .ended)
            XCTAssertFalse(machine.state.isPlayRequested)
            XCTAssertEqual(machine.state.completionMode, completionMode)
        }
    }

    func testEndOfQueueAdvancesThenStopsAtTheLastItem() throws {
        for completionMode in [PlaybackCompletionMode.single, .continuous, .repeatOne] {
            var machine = PlaybackMachine()
            let first = try prepare(&machine)
            machine.setCompletionMode(completionMode)
            _ = machine.setSleepTimer(.endOfQueue, nowMs: 0, volume: 1)
            let firstEnd = try XCTUnwrap(machine.end(sessionID: first, seekSequence: machine.seekSequence, positionMs: 8_000))
            XCTAssertEqual(firstEnd.nextIndex, 1)
            XCTAssertEqual(machine.state.sleepTimer, .endOfQueue)

            let last = try XCTUnwrap(machine.select(index: 1, play: true))
            machine.prepared(positionMs: 2_000, durationMs: 8_000, sessionID: last)
            let lastEnd = try XCTUnwrap(machine.end(sessionID: last, seekSequence: machine.seekSequence, positionMs: 8_000))
            XCTAssertNil(lastEnd.nextIndex)
            XCTAssertEqual(lastEnd.checkpoint.audioLocationID, "b-location")
            XCTAssertEqual(machine.state.sleepTimer, .off)
            XCTAssertEqual(machine.state.completionMode, completionMode)
        }
    }

    func testEndOfQueueRespectsExplicitPauseAndCancelsForADifferentQueue() throws {
        var machine = PlaybackMachine()
        let session = try prepare(&machine)
        _ = machine.setSleepTimer(.endOfQueue, nowMs: 0, volume: 1)
        machine.pause()
        let delayedEnd = try XCTUnwrap(machine.end(sessionID: session, seekSequence: machine.seekSequence, positionMs: 8_000))
        XCTAssertNil(delayedEnd.nextIndex)
        XCTAssertEqual(machine.state.sleepTimer, .endOfQueue)

        _ = try XCTUnwrap(machine.replaceQueue([track("a"), track("b")], startAt: 1, play: false))
        XCTAssertEqual(machine.state.sleepTimer, .endOfQueue)
        _ = try XCTUnwrap(machine.replaceQueue([track("c")], startAt: 0, play: false))
        XCTAssertEqual(machine.state.sleepTimer, .off)
    }

    func testExpiryPreservesThePauseIntentOfASimultaneousToggle() throws {
        var machine = PlaybackMachine()
        let session = try prepare(&machine)
        machine.setCompletionMode(.repeatOne)
        _ = machine.setSleepTimer(.countdown(minutes: 1), nowMs: 0, volume: 0.8)
        XCTAssertNil(machine.expireSleepTimerIfNeeded(nowMs: 59_999, volume: 0.8).update)

        let expiry = machine.expireSleepTimerIfNeeded(nowMs: 60_000, volume: 0.4)
        XCTAssertTrue(expiry.wasPlayRequested)
        XCTAssertEqual(expiry.update?.action, .pause(restoreVolume: nil))
        XCTAssertFalse(machine.state.isPlayRequested)
        let completion = try XCTUnwrap(machine.end(sessionID: session, seekSequence: machine.seekSequence, positionMs: 8_000))
        XCTAssertNil(completion.nextIndex)
    }

    func testFailureCancelsTheQueueTimerThatRequestedTheFailedContinuation() throws {
        for replacesTimer in [false, true] {
            var machine = PlaybackMachine()
            let session = try prepare(&machine)
            _ = machine.setSleepTimer(.endOfQueue, nowMs: 0, volume: 1)
            let completion = try XCTUnwrap(machine.end(sessionID: session, seekSequence: machine.seekSequence, positionMs: 8_000))
            XCTAssertTrue(completion.continuesSleepQueue)
            let continuation = try XCTUnwrap(machine.select(
                index: try XCTUnwrap(completion.nextIndex), play: true, continuesSleepQueue: completion.continuesSleepQueue
            ))
            if replacesTimer {
                _ = machine.setSleepTimer(.endOfQueue, nowMs: 1, volume: 1)
            }
            machine.fail(.unavailableLocation, sessionID: session)
            XCTAssertEqual(machine.state.sleepTimer, .endOfQueue)
            machine.fail(.unavailableLocation, sessionID: continuation)
            XCTAssertEqual(machine.state.sleepTimer, replacesTimer ? .endOfQueue : .off)
            XCTAssertEqual(machine.state.status, .failed)
            XCTAssertEqual(machine.state.failure, .unavailableLocation)
        }
    }

    func testFailedDeadlineWriteRetainsTheConfirmedTimerAndFade() throws {
        struct CannotWrite: Error {}
        var machine = PlaybackMachine()
        _ = try prepare(&machine)
        var savedDeadline: Int64?
        _ = try XCTUnwrap(machine.setSleepTimer(.countdown(minutes: 1), nowMs: 0, volume: 0.8) {
            savedDeadline = $0
        })
        XCTAssertEqual(savedDeadline, 60_000)
        let fading = machine.updateSleepTimer(nowMs: 55_000, volume: 0.8)
        XCTAssertEqual(fading.action, .changeVolume(0.4))

        for mode in [nil, SleepTimerMode.endOfCurrent, .countdown(minutes: 10)] {
            XCTAssertNil(machine.setSleepTimer(mode, nowMs: 55_000, volume: 0.4) { _ in throw CannotWrite() })
            XCTAssertEqual(machine.state.sleepTimer, .countdown(remainingMs: 5_000))
            XCTAssertEqual(machine.sleepTimerDeadlineMs, savedDeadline)
            XCTAssertTrue(machine.state.sleepTimerSaveFailed)
        }
        let cancelled = try XCTUnwrap(machine.setSleepTimer(nil, nowMs: 55_000, volume: 0.4) {
            savedDeadline = $0
        })
        XCTAssertNil(savedDeadline)
        XCTAssertFalse(machine.state.sleepTimerSaveFailed)
        XCTAssertEqual(cancelled.action, .changeVolume(0.8))
    }

    private func prepare(_ machine: inout PlaybackMachine) throws -> UInt64 {
        let session = try XCTUnwrap(machine.replaceQueue([track("a"), track("b")], startAt: 0, play: true))
        machine.prepared(positionMs: 2_000, durationMs: 8_000, sessionID: session)
        machine.transport(isPlaying: true, sessionID: session)
        return session
    }

    private func track(_ id: String) -> PlaybackTrack {
        let audio = AudioItem(id: id, title: id, durationMs: 8_000)
        let location = AudioLocation(id: "\(id)-location", audioID: id, address: .local(path: "\(id).wav"))
        return PlaybackTrack(audio: audio, location: location)
    }
}
