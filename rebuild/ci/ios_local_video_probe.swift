// QA sidecar, appended only to the disposable simulator copy of ListeningRoom.swift.
// No player, decoder or view is mocked. The harness drives SwiftUI state, not touches.
#if DEBUG && targetEnvironment(simulator)
@MainActor private enum LocalVideoProbe {
    private static var expanded: Binding<Bool>?
    private static var audioOnly: Binding<Bool>?
    static var listenCover: URL?
    static var audioPage: URL?
    private static var started = false
    private static let tmp = FileManager.default.temporaryDirectory

    static func bind(_ size: Binding<Bool>, _ sound: Binding<Bool>) {
        expanded = size
        audioOnly = sound
    }

    private enum Failure: Error { case failed }
    private static func require(_ valid: Bool) throws {
        guard valid else { throw Failure.failed }
    }

    private static func wait(_ check: () -> Bool) async throws {
        for _ in 0..<300 {
            if check() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw Failure.failed
    }

    private static func stage(_ code: String) throws {
        try Data(code.utf8).write(to: tmp.appendingPathComponent("qa-stage"), options: .atomic)
    }

    private static func capture(_ label: String) async throws {
        let ack = tmp.appendingPathComponent("qa-ack-" + label)
        try stage(label)
        try await wait { FileManager.default.fileExists(atPath: ack.path) }
    }

    // A wider frame alone cannot prove the expanded viewport filled the window.
    private static func fillsViewport(_ layer: AVPlayerLayer?) -> Bool {
        guard let layer, let view = layer.delegate as? MovieDisplayView, let window = view.window,
              window.windowScene?.activationState == .foregroundActive, !view.isHidden,
              layer.isReadyForDisplay, layer.videoGravity == .resizeAspect else { return false }
        let area = window.safeAreaLayoutGuide.layoutFrame
        let frame = view.convert(view.bounds, to: window).intersection(area)
        return area.width > 0 && area.height > area.width &&
            frame.width >= area.width - 2 && frame.height >= area.height - 2 &&
            layer.videoRect.width >= area.width - 2 && layer.videoRect.height > 0
    }

    static func run(_ playback: Playback, open: () -> Void) async {
        guard ProcessInfo.processInfo.arguments.contains("--qa-local-video"), !started else { return }
        started = true
        let player = playback.qaMoviePlayer
        var step = "cold"
        do {
            try await wait { !playback.loading && UIApplication.shared.applicationState == .active }
            let idle = {
                player.currentItem == nil && player.rate == 0 && !playback.playing &&
                    !playback.qaMovieRequested && playback.current == nil && playback.qaMovieQueue.isEmpty
            }
            try require(idle() && playback.tracks.isEmpty && playback.canEditLibrary)
            step = "import"
            let names = ["QA-Film.mp4", "QA-Mute.mp4", "QA-Audio.wav"]
            playback.beginImport(names.map { tmp.appendingPathComponent($0) })
            try await wait { !idle() || !playback.importing }
            guard !playback.importing, let result = playback.importStatus, result.ending == .completed,
                  result.imported == 2, result.failed == 1, result.issues.count == 1,
                  result.issues[0].fileName == names[1], result.issues[0].problem == .format,
                  playback.tracks.count == 2,
                  let film = playback.tracks.first(where: { $0.lastPathComponent == names[0] }),
                  let audio = playback.tracks.first(where: { $0.lastPathComponent == names[2] })
            else { throw Failure.failed }
            for _ in 0..<12 {
                try require(idle())
                try await Task.sleep(nanoseconds: 100_000_000)
            }
            playback.dismissImportResult()
            step = "start"
            let order = [film, audio]
            playback.play(film, in: order)
            open()
            try await wait {
                playback.playing && player.currentTime().seconds > 0.2 &&
                    playback.movieSize.width > 0 && playback.qaMovieLayer?.isReadyForDisplay == true
            }
            guard let item = player.currentItem, let generation = playback.movieSurfaceID,
                  let expanded, let audioOnly, let width = playback.qaMovieLayer?.bounds.width,
                  width > 0, !expanded.wrappedValue, !audioOnly.wrappedValue
            else { throw Failure.failed }
            let same = {
                player.currentItem === item && playback.movieSurfaceID == generation &&
                    (item.asset as? AVURLAsset)?.url.standardizedFileURL == film.standardizedFileURL &&
                    playback.current == film && playback.qaMovieQueue == order &&
                    playback.upcoming == [audio] && playback.playbackOrderMode == .inOrder &&
                    !player.allowsExternalPlayback && item.status == .readyToPlay
            }
            let visible = {
                UIApplication.shared.applicationState == .active && listenCover == nil && audioPage == nil &&
                    playback.qaMovieLayer?.player === player && playback.qaMovieLayer?.isReadyForDisplay == true
            }

            step = "seek-cyan"
            playback.pause()
            playback.seek(to: 1)
            try await wait { playback.hasPausedLyricPosition(1) && visible() }
            try require(same())
            try await capture("cyan")
            try require(same() && playback.hasPausedLyricPosition(1))

            // Cross the cut in real time; the host must also see orange in the frame.
            step = "real-time-cut"
            playback.toggle()
            try await wait { playback.playing && player.rate > 0 && item.currentTime().seconds >= 3.4 }
            playback.pause()
            let pauseTime = item.currentTime().seconds
            try require(same() && visible() && pauseTime >= 3.3 && pauseTime < 5.8)
            let paused = {
                same() && player.rate == 0 && !playback.playing && !playback.qaMovieRequested &&
                    abs(item.currentTime().seconds - pauseTime) < 0.20
            }
            try await capture("orange")
            try require(paused() && visible() && !expanded.wrappedValue)
            step = "expand"
            expanded.wrappedValue = true
            let fills = {
                expanded.wrappedValue && visible() && (playback.qaMovieLayer?.bounds.width ?? 0) > width + 10 &&
                    fillsViewport(playback.qaMovieLayer)
            }
            try await wait { fills() }
            try require(paused())
            try await capture("expanded")
            try require(paused() && fills())

            step = "collapse"
            expanded.wrappedValue = false
            try await wait { visible() && abs((playback.qaMovieLayer?.bounds.width ?? 0) - width) < 1 }
            try require(paused())
            step = "listen"
            audioOnly.wrappedValue = true
            let listening = {
                !expanded.wrappedValue && audioOnly.wrappedValue && listenCover == film && audioPage == nil &&
                    playback.qaMovieLayer?.player == nil && UIApplication.shared.applicationState == .active
            }
            try await wait { listening() }
            try require(paused())
            try await capture("listen")
            try require(paused() && listening())
            playback.toggle()
            try await wait { playback.playing && player.rate > 0 && item.currentTime().seconds > pauseTime + 0.8 }
            try require(same() && listening())
            playback.pause()
            step = "seek-back"
            playback.seek(to: 1.5)
            try await wait { playback.hasPausedLyricPosition(1.5) }
            audioOnly.wrappedValue = false
            try await wait { visible() && !audioOnly.wrappedValue && !expanded.wrappedValue }
            try require(same() && playback.hasPausedLyricPosition(1.5))
            try await capture("restored")
            try require(same() && visible() && playback.hasPausedLyricPosition(1.5))

            step = "audio-control"
            playback.step(1)
            try await wait {
                playback.current == audio && playback.playing && player.currentTime().seconds > 0.2 &&
                    audioPage == audio && player.rate > 0
            }
            playback.pause()
            guard let wav = player.currentItem, wav !== item,
                  (wav.asset as? AVURLAsset)?.url.standardizedFileURL == audio.standardizedFileURL
            else { throw Failure.failed }
            let pausedAudio = {
                player.currentItem === wav && wav.status == .readyToPlay && player.rate == 0 &&
                    !playback.playing && !playback.qaMovieRequested && playback.current == audio &&
                    playback.movieSurfaceID != generation && playback.movieSize == .zero &&
                    playback.qaMovieLayer?.player == nil && playback.qaMovieQueue == order &&
                    playback.upcoming.isEmpty && audioPage == audio && listenCover == nil &&
                    UIApplication.shared.applicationState == .active
            }
            try require(pausedAudio())
            try await capture("audio")
            try require(pausedAudio())
            try stage("pass")
        } catch {
            // Only deterministic labels; never persist file URLs or error descriptions.
            try? stage("fail-" + step)
        }
    }
}
#endif
