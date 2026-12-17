// Appended to Playback.swift in a disposable Debug Simulator copy ONLY.
// Play production media to its actual end. Nothing here calls next/seek,
// constructs an AVPlayer, posts a notification or changes a queue after play.
#if DEBUG && targetEnvironment(simulator) && arch(arm64)
@MainActor enum EOFClock {
    static var started = false
    static var moviePage: URL?
    static var audioPage: URL?

    enum Failure: Error { case rejected }
    static var now: Double { ProcessInfo.processInfo.systemUptime }

    static func check(_ value: Bool) throws {
        guard value else { throw Failure.rejected }
    }

    static func until(_ deadline: Double, _ ready: () -> Bool) async throws {
        while now < deadline {
            if ready() { try check(now < deadline); return }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        throw Failure.rejected
    }

    struct Receipt: Encodable {
        let ticket: String
        let pid, items, ends: Int
        let clock: [String: Double]
    }
}

extension Playback {
    func qaEOFClock(open: () -> Void) async {
        let process = ProcessInfo.processInfo
        guard !EOFClock.started, let flag = process.arguments.firstIndex(of: "--qa-eof-clock"),
              let ticket = process.arguments.dropFirst(flag + 1).first, ticket.count == 32 else { return }
        EOFClock.started = true
        let tmp = FileManager.default.temporaryDirectory
        var stage = "launch"
        var clock = [String: Double]()
        func report(_ name: String) throws {
            stage = name
            try Data((ticket + ":" + name).utf8).write(to: tmp.appendingPathComponent("qa-clock-stage"),
                                                       options: .atomic)
        }
        do {
            try report("cold")
            try EOFClock.check(UIDevice.current.systemVersion == "18.5")
            try await EOFClock.until(EOFClock.now + 20) { !self.loading && self.foreground }
            let session = player
            var observations = [AVPlayerItem]()
            let swaps = session.publisher(for: \.currentItem, options: [.initial, .new])
                .receive(on: DispatchQueue.main).sink { item in
                    if let item, observations.last !== item { observations.append(item) }
                }
            defer { swaps.cancel() }
            func idle() -> Bool {
                session.currentItem == nil && session.rate == 0 && !playing && !requestedPlayback &&
                    current == nil && queue.snapshot.isEmpty && observations.isEmpty
            }
            try EOFClock.check(idle() && tracks.isEmpty && canEditLibrary)
            try report("import")
            let files = ["QA-Film.mp4", "QA-Mute.mp4", "QA-Audio.wav"]
            beginImport(files.map { tmp.appendingPathComponent($0) })
            try await EOFClock.until(EOFClock.now + 25) { !self.importing || !idle() }
            guard !importing, let result = importStatus, result.ending == .completed,
                  result.imported == 2, result.failed == 1, result.issues.count == 1,
                  result.issues[0].fileName == files[1], result.issues[0].problem == .format,
                  tracks.count == 2, let film = tracks.first(where: { $0.lastPathComponent == files[0] }),
                  let wave = tracks.first(where: { $0.lastPathComponent == files[2] }),
                  let filmID = playlistTrackID(film), let waveID = playlistTrackID(wave), filmID != waveID
            else { throw EOFClock.Failure.rejected }
            let library = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                      appropriateFor: nil, create: false)
                .appendingPathComponent("Audio", isDirectory: true)
            try EOFClock.check(film.standardizedFileURL == library.appendingPathComponent(files[0]).standardizedFileURL &&
                               wave.standardizedFileURL == library.appendingPathComponent(files[2]).standardizedFileURL)
            try await Task.sleep(nanoseconds: 1_200_000_000)
            try EOFClock.check(idle())
            dismissImportResult()

            try report("film-start")
            let order = [film, wave]
            let start = EOFClock.now
            play(film, in: order)
            open()
            guard let movie = session.currentItem, let filmToken = movieSurfaceID
            else { throw EOFClock.Failure.rejected }
            let lineage = queue.lineage
            var ends = [Double]()
            let end = NotificationCenter.default.publisher(
                for: AVPlayerItem.didPlayToEndTimeNotification, object: movie
            ).receive(on: DispatchQueue.main).sink { _ in ends.append(EOFClock.now - start) }
            defer { end.cancel() }
            func bound(_ item: AVPlayerItem, to url: URL, id: UUID, token: UUID) -> Bool {
                player === session && session.currentItem === item &&
                    item.status == .readyToPlay && item.error == nil &&
                    (item.asset as? AVURLAsset)?.url.standardizedFileURL == url.standardizedFileURL &&
                    current == url && playlistTrackID(url) == id && movieSurfaceID == token &&
                    queueDecoder?.matches(queue: lineage, trackID: id, readyItem: token) == true &&
                    queue.lineage == lineage && queue.snapshot == order && playbackOrderMode == .inOrder &&
                    pendingSeek == nil && foreground
            }
            func running(_ item: AVPlayerItem) -> Bool {
                requestedPlayback && playing && session.rate == 1 && session.timeControlStatus == .playing &&
                    abs(session.currentTime().seconds - item.currentTime().seconds) <= 0.1
            }
            func inFilm() -> Bool {
                bound(movie, to: film, id: filmID, token: filmToken) && running(movie) &&
                    observations.count == 1 && observations.first === movie && ends.isEmpty &&
                    upcoming == [wave] && !session.allowsExternalPlayback && movieSize != .zero &&
                    movieLayer?.player === session && movieLayer?.isReadyForDisplay == true &&
                    EOFClock.moviePage == film && EOFClock.audioPage == nil
            }
            try await EOFClock.until(start + 20) { inFilm() && movie.currentTime().seconds >= 0.25 }
            let duration = movie.duration.seconds
            let first = movie.currentTime().seconds
            try EOFClock.check(abs(duration - 48) <= 0.1 && (0.25...5).contains(first))
            clock["duration"] = duration
            clock["filmStart"] = first
            for (label, point) in [("midpoint", 23.5), ("tail", 46.0)] {
                try report(label)
                try await EOFClock.until(start + 70) { movie.currentTime().seconds >= point || !ends.isEmpty }
                let position = movie.currentTime().seconds
                try EOFClock.check(inFilm() && position >= point && position < duration && position <= point + 2)
                clock[label] = position
                clock[label + "Wall"] = EOFClock.now - start
            }
            guard let filmLayer = movieLayer, filmLayer.player === session else { throw EOFClock.Failure.rejected }
            try report("film-end")
            try await EOFClock.until(start + 70) { !ends.isEmpty }
            guard ends.count == 1, let eof = ends.first, (47.8...70).contains(eof)
            else { throw EOFClock.Failure.rejected }
            clock["eofWall"] = eof

            // No replacement player, explicit skip, synthetic transition or post-EOF seek.
            try report("wav-selection")
            try await EOFClock.until(start + eof + 5) { self.current == wave && observations.count >= 2 }
            try report("wav-identity")
            guard let wav = session.currentItem, wav !== movie, observations.count == 2, observations.last === wav,
                  let waveToken = movieSurfaceID, waveToken != filmToken, queue.lineage == lineage,
                  queueDecoder?.matches(queue: lineage, trackID: waveID, readyItem: waveToken) == true,
                  movieLayer == nil, filmLayer.player == nil,
                  (wav.asset as? AVURLAsset)?.url.standardizedFileURL == wave.standardizedFileURL
            else { throw EOFClock.Failure.rejected }
            func inWave() -> Bool {
                bound(wav, to: wave, id: waveID, token: waveToken) && observations.count == 2 &&
                    observations.first === movie && observations.last === wav && ends.count == 1 &&
                    upcoming.isEmpty && movieSize == .zero && movieLayer == nil &&
                    filmLayer.player == nil && session.allowsExternalPlayback
            }
            try report("wav-start")
            try await EOFClock.until(start + eof + 7) {
                inWave() && running(wav) && wav.currentTime().seconds >= 0.25
            }
            let a = wav.currentTime().seconds
            let at = EOFClock.now - start
            try EOFClock.check(abs(wav.duration.seconds - 12) <= 0.1 && (0.25...2.5).contains(a))
            clock["wavDuration"] = wav.duration.seconds
            clock["wavFirst"] = a
            clock["wavFirstWall"] = at
            try report("wav-advance")
            try await EOFClock.until(start + at + 2.5) { wav.currentTime().seconds >= a + 1 }
            let b = wav.currentTime().seconds
            let bt = EOFClock.now - start
            try EOFClock.check(inWave() && running(wav) && b >= a + 1 && abs((b - a) - (bt - at)) <= 0.3)
            clock["wavAdvanced"] = b
            clock["wavAdvancedWall"] = bt

            try report("wav-pause")
            pause()
            func paused() -> Bool {
                inWave() && !playing && !requestedPlayback && session.rate == 0 &&
                    session.timeControlStatus == .paused &&
                    abs(session.currentTime().seconds - wav.currentTime().seconds) <= 0.05
            }
            try await EOFClock.until(start + bt + 2) { paused() }
            let stopped = wav.currentTime().seconds
            let since = EOFClock.now
            try EOFClock.check(abs(stopped - b) <= 0.25)
            clock["paused"] = stopped
            clock["pausedWall"] = since - start
            try report("wav-hold")
            try await EOFClock.until(since + 3) {
                !paused() || abs(wav.currentTime().seconds - stopped) > 0.05 || EOFClock.now - since >= 1.25
            }
            try EOFClock.check(paused() && EOFClock.now - since >= 1.25 &&
                               abs(wav.currentTime().seconds - stopped) <= 0.05)
            clock["held"] = wav.currentTime().seconds
            clock["heldWall"] = EOFClock.now - start

            // Mount check is deliberately last: a stale view cannot hide which media evidence passed.
            try report("wav-route")
            try EOFClock.check(EOFClock.audioPage == wave && EOFClock.moviePage == nil && paused())
            let receipt = EOFClock.Receipt(ticket: ticket, pid: Int(process.processIdentifier),
                                          items: observations.count, ends: ends.count, clock: clock)
            try JSONEncoder().encode(receipt).write(to: tmp.appendingPathComponent("qa-clock.json"),
                                                     options: .withoutOverwriting)
            try report("done")
        } catch {
            try? report("fail-" + stage)
        }
    }
}
#endif
