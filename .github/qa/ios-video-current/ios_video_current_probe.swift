// Appended only to the disposable simulator copy of ListeningRoom.swift.
// The same binary gets two fresh containers. Exactly one import driver is allowed.
#if DEBUG && targetEnvironment(simulator)
extension EditorialVisualProbe {
    static func runCurrentLane(_ playback: Playback, host: Host) async {
        guard let ticket, calibration, !FileManager.default.fileExists(atPath: stageFile.path) else { return }
        if !ProcessInfo.processInfo.arguments.contains("--qa-local-video") {
            await run(playback, host: host)
            return
        }
        do {
            try write("started", ticket)
            try await wait("host-ready", ticks: 1050) { signal("ready", ticket) }
            guard UIDevice.current.systemVersion == "26.5", host.usesSimplifiedChinese(),
                  host.currentRoute() == "home" else { throw Failure(reason: "video-host") }
            await LocalVideoProbe.run(playback, host: host)
        } catch {
            try? write("fail-video-host", ticket)
        }
    }

    static func returnedWAV(_ playback: Playback, host: Host, stillPaused: () -> Bool) async throws {
        guard let ticket, calibration, stillPaused() else { throw Failure(reason: "wav-transition") }
        // Only after the original probe has stepped from the movie, observed
        // advancing WAV playback, paused it, and checked the replacement item.
        // The independent calibration seeks to 4s. 6s puts the genuine
        // scrubber at a different position, rejecting a reused frame.
        playback.seek(to: 6, saveCheckpoint: false)
        let roles = playerRoles + ["player.mediaFormat"]
        func same() -> Bool {
            stillPaused() && host.currentRoute() == "immersive" && host.usesSimplifiedChinese() &&
                playback.editorialVisualNoMovie && playback.hasPausedLyricPosition(6) &&
                playback.current?.lastPathComponent == fileName &&
                (playback.editorialVisualItem?.asset as? AVURLAsset)?.url.standardizedFileURL ==
                    playback.current?.standardizedFileURL
        }
        try await wait("wav-mount") { same() && roles.allSatisfy { views(for: $0).count == 1 } }
        // Vision uses the editorial protocol's bounded, ticketed ACK, not an
        // extension of any of the five movie frames' 30-second deadlines.
        try await capture("qa-audio", roles: roles, ticket: ticket, stillExpected: same)
        guard same() else { throw Failure(reason: "wav-post-ack") }
        try write("pass", ticket)
    }
}
#endif
