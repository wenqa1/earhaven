import EarHavenDomain
import XCTest

final class PlaybackMachineTests: XCTestCase {
    func testLateLoadTimeAndFailureFromOldSessionCannotChangeNewTrack() throws {
        var machine = PlaybackMachine()
        let tracks = [track("a"), track("b")]
        let previous = try XCTUnwrap(machine.replaceQueue(tracks, startAt: 0, play: true))
        machine.prepared(positionMs: 3_000, durationMs: 8_000, sessionID: previous)
        let seek = try XCTUnwrap(machine.beginSeek(sessionID: previous))
        let current = try XCTUnwrap(machine.select(index: 1, play: true))
        machine.restore(positionMs: 2_000, sessionID: current)
        let expected = machine.state

        machine.restore(positionMs: 7_000, sessionID: previous)
        machine.prepared(positionMs: 7_000, durationMs: 8_000, sessionID: previous)
        machine.transport(isPlaying: true, sessionID: previous)
        machine.sample(positionMs: 7_000, sessionID: previous)
        machine.fail(.unreadableAudio, sessionID: previous)
        XCTAssertFalse(machine.finishSeek(sequence: seek, positionMs: 7_000, sessionID: previous))
        XCTAssertNil(machine.end(sessionID: previous))
        XCTAssertEqual(machine.state, expected)
        XCTAssertNil(machine.checkpoint())
    }

    func testSavedLocationCheckpointIsRetainedDuringLoadAndFailure() throws {
        var machine = PlaybackMachine()
        let old = try XCTUnwrap(machine.replaceQueue([track("a")], startAt: 0, play: true))
        machine.restore(positionMs: 4_000, sessionID: old)
        machine.sample(positionMs: 0, sessionID: old)
        XCTAssertEqual(machine.state.positionMs, 4_000)
        XCTAssertNil(machine.checkpoint())

        machine.fail(.unreadableAudio, sessionID: old)
        XCTAssertEqual(machine.state.positionMs, 4_000)
        XCTAssertNil(machine.checkpoint())
        let retry = try XCTUnwrap(machine.select(index: 0, play: true))
        XCTAssertEqual(machine.state.positionMs, 4_000)
        machine.prepared(positionMs: 4_000, durationMs: 8_000, sessionID: retry)
        XCTAssertEqual(machine.checkpoint(), PlaybackProgress(audioLocationID: "a-location", positionMs: 4_000))
    }

    func testPauseDuringLoadingRequiresAnExplicitPlayAfterReady() throws {
        var machine = PlaybackMachine()
        let session = try XCTUnwrap(machine.replaceQueue([track("a")], startAt: 0, play: true))
        machine.pause()
        machine.prepared(positionMs: 2_000, durationMs: 8_000, sessionID: session)
        machine.transport(isPlaying: true, sessionID: session)
        XCTAssertFalse(machine.state.isPlayRequested)
        XCTAssertEqual(machine.state.status, .paused)
        XCTAssertEqual(machine.checkpoint()?.positionMs, 2_000)

        machine.requestPlay()
        machine.transport(isPlaying: true, sessionID: session)
        XCTAssertTrue(machine.state.isPlayRequested)
        XCTAssertEqual(machine.state.status, .playing)
    }

    func testDefaultSingleCompletionWritesZeroAndIgnoresLateSamples() throws {
        var machine = PlaybackMachine()
        let session = try start(&machine)
        let completion = try XCTUnwrap(machine.end(sessionID: session))
        XCTAssertEqual(completion.checkpoint, PlaybackProgress(audioLocationID: "a-location", positionMs: 0))
        XCTAssertNil(completion.nextIndex)
        machine.sample(positionMs: 8_000, sessionID: session)
        machine.transport(isPlaying: true, sessionID: session)
        XCTAssertEqual(machine.state.status, .ended)
        XCTAssertEqual(machine.state.positionMs, 0)
        XCTAssertNil(machine.checkpoint())
    }

    func testCompletionModesAndExplicitPauseControlAutomaticPlayback() throws {
        var machine = PlaybackMachine()
        machine.setCompletionMode(.continuous)
        var session = try start(&machine)
        XCTAssertEqual(machine.end(sessionID: session)?.nextIndex, 1)
        session = try XCTUnwrap(machine.select(index: 1, play: true))
        machine.prepared(positionMs: 4_000, durationMs: 8_000, sessionID: session)
        let final = try XCTUnwrap(machine.end(sessionID: session))
        XCTAssertEqual(final.checkpoint.audioLocationID, "b-location")
        XCTAssertNil(final.nextIndex)

        machine.setCompletionMode(.repeatOne)
        session = try start(&machine)
        XCTAssertEqual(machine.end(sessionID: session)?.nextIndex, 0)
        session = try start(&machine)
        machine.pause()
        let paused = try XCTUnwrap(machine.end(sessionID: session))
        XCTAssertEqual(paused.checkpoint.positionMs, 0)
        XCTAssertNil(paused.nextIndex)
    }

    func testOnlyLatestSeekCanCommitAndPendingSamplesCannotOverwrite() throws {
        var machine = PlaybackMachine()
        let session = try start(&machine)
        let first = try XCTUnwrap(machine.beginSeek(sessionID: session))
        let latest = try XCTUnwrap(machine.beginSeek(sessionID: session))
        machine.sample(positionMs: 0, sessionID: session)
        XCTAssertNil(machine.checkpoint())
        XCTAssertEqual(machine.state.positionMs, 4_000)
        XCTAssertFalse(machine.finishSeek(sequence: first, positionMs: 0, sessionID: session))
        XCTAssertTrue(machine.finishSeek(sequence: latest, positionMs: 3_000, sessionID: session))
        XCTAssertEqual(machine.checkpoint()?.positionMs, 3_000)

        let interruptedByEnd = try XCTUnwrap(machine.beginSeek(sessionID: session))
        XCTAssertEqual(machine.end(sessionID: session)?.checkpoint.positionMs, 0)
        XCTAssertFalse(machine.finishSeek(sequence: interruptedByEnd, positionMs: 4_000, sessionID: session))
        XCTAssertEqual(machine.state.positionMs, 0)
    }

    private func start(_ machine: inout PlaybackMachine) throws -> UInt64 {
        let session = try XCTUnwrap(machine.replaceQueue([track("a"), track("b")], startAt: 0, play: true))
        machine.prepared(positionMs: 4_000, durationMs: 8_000, sessionID: session)
        machine.transport(isPlaying: true, sessionID: session)
        return session
    }

    private func track(_ id: String) -> PlaybackTrack {
        let audio = AudioItem(id: id, title: id, durationMs: 8_000)
        let location = AudioLocation(id: "\(id)-location", audioID: id, address: .local(path: "\(id).wav"))
        return PlaybackTrack(audio: audio, location: location)
    }
}
