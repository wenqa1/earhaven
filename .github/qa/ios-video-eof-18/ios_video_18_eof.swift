// Only injected in the disposable 18.5 simulator build. No synthetic EOF,
// fast-forward, next-track command, queue mutation or replacement AVPlayer.
#if DEBUG && targetEnvironment(simulator)
private extension LocalVideoProbe {
    struct EndReceipt: Encodable {
        let ticket: String
        let duration, midpoint, tail, wallSeconds: Double
        let endEvents: Int
    }

    static func playToEnd(_ playback: Playback, item: AVPlayerItem, isFilm: () -> Bool) async throws {
        let player = playback.qaMoviePlayer
        let duration = item.duration.seconds
        guard let ticket = EditorialVisualProbe.ticket, abs(duration - 48) <= 0.1,
              isFilm(), playback.hasPausedLyricPosition(1.5) else { throw Failure.failed }
        let began = ProcessInfo.processInfo.systemUptime
        var ends = [Double]()
        let observation = NotificationCenter.default.publisher(
            for: AVPlayerItem.didPlayToEndTimeNotification, object: item
        ).receive(on: DispatchQueue.main).sink { _ in
            ends.append(ProcessInfo.processInfo.systemUptime - began)
        }
        defer { observation.cancel() }

        func advancing(_ seconds: Double) -> Bool {
            isFilm() && ends.isEmpty && playback.playing && player.rate == 1 &&
                item.currentTime().seconds >= seconds
        }

        playback.toggle()
        try await wait { advancing(23.5) }
        let midpoint = item.currentTime().seconds
        try require((23.5...25.5).contains(midpoint))
        try await wait { advancing(46) }
        let tail = item.currentTime().seconds
        try require(tail >= 46 && tail < duration)
        try await wait { !ends.isEmpty }
        guard ends.count == 1, let elapsed = ends.first, (45.8...70).contains(elapsed)
        else { throw Failure.failed }
        let result = EndReceipt(ticket: ticket, duration: duration, midpoint: midpoint,
                                tail: tail, wallSeconds: elapsed, endEvents: ends.count)
        try JSONEncoder().encode(result).write(to: tmp.appendingPathComponent("qa-natural-end.json"),
                                                options: .withoutOverwriting)
    }
}
#endif

#if DEBUG && targetEnvironment(simulator) && arch(arm64)
extension EditorialVisualProbe {
    // Read the actual ListeningRoom SwiftUI environment in each of the two
    // clean launches. No override of window or simulator settings.
    static func acceptEOFScene(light: Bool, large: Bool) -> Bool {
        guard let ticket, calibration, !FileManager.default.fileExists(atPath: stageFile.path)
        else { return false }
        guard light && large else {
            try? write(light ? "fail-native-content-size" : "fail-native-appearance", ticket)
            return false
        }
        return true
    }
}
#endif
