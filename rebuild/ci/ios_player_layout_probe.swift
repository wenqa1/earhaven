// Appended to the scratch Debug ListeningRoom.swift only; never part of a release target.
#if DEBUG && targetEnvironment(simulator)
import Combine

@MainActor
enum PlayerLayoutProbe {
    struct State {
        let pending: PlayerLayout?
        let playerVisible: Bool
        let settingsVisible: Bool
    }

    struct Host {
        let state: () -> State
        let openPlayer: () -> Void
        let openSettings: () -> Void
        let closeSettings: () -> Void
    }

    private struct AudioView {
        let track: URL
        let layout: PlayerLayout
        let close: () -> Void
    }

    private struct Banner {
        let layout: PlayerLayout
        let apply: () -> Void
        let cancel: () -> Void
    }

    struct SettingsMount {
        let id: UUID
        let picker: Binding<PlayerLayout>
        let applied: PlayerLayout
        let preview: ((PlayerLayout) -> Void)?
        let apply: (PlayerLayout) -> Void
        let reset: () -> Void
    }

    private enum SettingsCommand { case preview, apply, reset }

    private struct Failure: Error { let reason: String }
    static let enabled = ProcessInfo.processInfo.arguments.contains("--qa-player-layout")
    private static let tmp = FileManager.default.temporaryDirectory
    private static let mainName = "夜灯来信.wav"
    private static let nextName = "暮潮余响.wav"
    private static let firstLine = "潮声停在窗外"
    private static let secondLine = "灯影落入深蓝"
    private static var started = false
    private static var audio: AudioView?
    private static var immersiveArt: URL?
    private static var compactArt: URL?
    private static var lyric: (URL, String)?
    private static var settings: SettingsMount?
    private static var reportedApplied: PlayerLayout?
    private static var banner: Banner?

    static func noteAudio(_ track: URL, _ layout: PlayerLayout, close: @escaping () -> Void) {
        if enabled { audio = AudioView(track: track, layout: layout, close: close) }
    }

    static func removeAudio(_ track: URL) {
        if audio?.track == track { audio = nil }
    }

    static func noteArt(_ track: URL, layout: PlayerLayout, visible: Bool) {
        guard enabled else { return }
        if layout == .immersive {
            if visible { immersiveArt = track }
            else if immersiveArt == track { immersiveArt = nil }
        } else if layout == .compact {
            if visible { compactArt = track }
            else if compactArt == track { compactArt = nil }
        }
    }

    static func noteLyric(_ track: URL, _ line: String?, visible: Bool) {
        guard enabled, let line else { return }
        if visible { lyric = (track, line) }
        else if lyric?.0 == track && lyric?.1 == line { lyric = nil }
    }

    static func noteSettings(_ mount: SettingsMount) {
        if enabled { settings = mount }
    }

    static func removeSettings(_ id: UUID) {
        if settings?.id == id { settings = nil }
    }

    static func noteApplied(_ layout: PlayerLayout) {
        if enabled { reportedApplied = layout }
    }

    static func noteBanner(_ layout: PlayerLayout, apply: @escaping () -> Void, cancel: @escaping () -> Void) {
        if enabled { banner = Banner(layout: layout, apply: apply, cancel: cancel) }
    }

    static func removeBanner(_ layout: PlayerLayout) {
        if banner?.layout == layout { banner = nil }
    }

    private static func require(_ condition: Bool, _ reason: String) throws {
        guard condition else { throw Failure(reason: reason) }
    }

    private static func wait(_ reason: @autoclosure () -> String, ticks: Int = 250,
                             _ condition: () -> Bool) async throws {
        for _ in 0..<ticks {
            if condition() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw Failure(reason: reason())
    }

    private static func write(_ stage: String) throws {
        try Data(stage.utf8).write(to: tmp.appendingPathComponent("qa-layout-stage"), options: .atomic)
    }

    private static func capture(_ label: String) async throws {
        // Let the view finish transition work before the host asks for a frame.
        try await Task.sleep(nanoseconds: 500_000_000)
        try write(label)
        let ack = tmp.appendingPathComponent("qa-layout-ack-" + label)
        try await wait("ack", ticks: 400) { FileManager.default.fileExists(atPath: ack.path) }
    }

    private static func openSettings(_ host: Host) async throws {
        // Never reuse a dismissed sheet or its state storage.
        try await wait("settings") { !host.state().settingsVisible && settings == nil }
        host.openSettings()
        try await wait("settings") {
            host.state().settingsVisible && settings?.preview != nil &&
                settings?.applied == reportedApplied
        }
    }

    private static func choose(_ layout: PlayerLayout) async throws {
        guard let mount = settings else { throw Failure(reason: "settings") }
        mount.picker.wrappedValue = layout
        try await wait("settings-selection") {
            settings?.id == mount.id && settings?.picker.wrappedValue == layout
        }
    }

    private static func useSelection(_ command: SettingsCommand,
                                     expected: PlayerLayout, host: Host) throws {
        guard host.state().settingsVisible, let mount = settings, mount.applied == reportedApplied
        else { throw Failure(reason: "settings") }

        // Use the actual current Picker binding and the exact typed handler
        // used by the scratch copy's real button. No stored draft snapshot.
        let selection = mount.picker.wrappedValue
        try require(selection == expected, "settings-selection")
        switch command {
        case .preview:
            guard selection != mount.applied, let preview = mount.preview
            else { throw Failure(reason: "settings-selection") }
            preview(selection)
        case .apply:
            try require(selection != mount.applied, "settings-selection")
            mount.apply(selection)
        case .reset:
            try require(mount.applied != .immersive || selection != .immersive, "settings-selection")
            mount.reset()
        }
    }

    private static func saved() -> String? {
        UserDefaults.standard.string(forKey: PlayerLayout.preferenceKey)
    }

    private static func waitPreference(_ expected: PlayerLayout) async throws {
        // The timeout stays the same, but disambiguate defaults from the
        // applied value reported by a fresh render of the production root.
        try await wait(saved() == expected.rawValue ? "rendered-preference" : "persisted-preference") {
            saved() == expected.rawValue && reportedApplied == expected
        }
    }

    static func run(_ playback: Playback, host: Host) async {
        guard enabled, !started else { return }
        started = true
        let player = playback.qaLayoutPlayer
        var stage = "cold"
        do {
            try await wait("startup") {
                !playback.loading && UIApplication.shared.applicationState == .active && playback.canEditLibrary &&
                    reportedApplied != nil
            }
            let idle = {
                playback.current == nil && playback.qaLayoutQueue.isEmpty && player.currentItem == nil &&
                    player.rate == 0 && !playback.playing && !playback.qaLayoutRequested
            }
            try require(playback.tracks.isEmpty && idle() && !host.state().playerVisible &&
                        reportedApplied == .immersive && host.state().pending == nil, "state")
            let themeKeys = ["appearance.palette", "appearance.style", "appearance.language",
                             "appearance.glass", "appearance.frost", "appearance.edge"]
            let appearance = themeKeys.map { UserDefaults.standard.string(forKey: $0) }

            stage = "import"
            playback.beginImport([mainName, nextName].map { tmp.appendingPathComponent($0) })
            try await wait("import") { !idle() || !playback.importing }
            guard idle(), !playback.importing, let report = playback.importStatus, report.ending == .completed,
                  report.imported == 2, report.failed == 0, report.conflicts == 0, playback.tracks.count == 2,
                  let first = playback.tracks.first(where: { $0.lastPathComponent == mainName }),
                  let next = playback.tracks.first(where: { $0.lastPathComponent == nextName }),
                  let trackID = playback.playlistTrackID(first)
            else { throw Failure(reason: "import") }
            playback.dismissImportResult()

            stage = "attach-lyrics"
            let selectionToken = playback.beginLyricsSelection()
            try await playback.attachLyrics(tmp.appendingPathComponent("QA-Layouts.lrc"),
                                            trackID: trackID, selection: selectionToken)
            guard let lyrics = try await playback.readLyrics(for: trackID),
                  lyrics.isTimed, lyrics.cues.map(\.lines) == [[firstLine], [secondLine]], idle()
            else { throw Failure(reason: "lyrics") }

            stage = "start"
            let queue = [first, next]
            playback.play(first, in: queue)
            host.openPlayer()
            try await wait("playing") {
                playback.playing && player.rate > 0 && player.currentTime().seconds > 0.25 &&
                    audio?.track == first && audio?.layout == .immersive && immersiveArt == first
            }
            guard let item = player.currentItem, let generation = playback.movieSurfaceID
            else { throw Failure(reason: "identity") }
            let same = {
                player.currentItem === item && item.status == .readyToPlay &&
                    (item.asset as? AVURLAsset)?.url.standardizedFileURL == first.standardizedFileURL &&
                    playback.movieSurfaceID == generation && playback.current == first &&
                    playback.playlistTrackID(first) == trackID && playback.qaLayoutQueue == queue &&
                    playback.upcoming == [next] && playback.movieSize == .zero && playback.problem == nil
            }
            let rendered = { (layout: PlayerLayout, pending: PlayerLayout?) -> Bool in
                let state = host.state()
                return state.playerVisible && !state.settingsVisible && state.pending == pending &&
                    audio?.track == first && audio?.layout == layout && banner?.layout == pending &&
                    UIApplication.shared.applicationState == .active
            }
            var unexpectedPlay = false
            let quiet = { (time: Double) -> Bool in
                let position = item.currentTime().seconds
                return same() && !unexpectedPlay && !playback.playing && !playback.qaLayoutRequested && player.rate == 0 &&
                    player.timeControlStatus == .paused && position.isFinite && abs(position - time) < 0.20
            }
            let waitClean = { (layout: PlayerLayout) async throws in
                try await wait("render") {
                    guard rendered(layout, nil) && reportedApplied == layout else { return false }
                    switch layout {
                    case .immersive: return immersiveArt == first && compactArt == nil && lyric == nil
                    case .compact: return compactArt == first && immersiveArt == nil && lyric == nil
                    case .lyricsFirst: return immersiveArt == nil && compactArt == nil && lyric?.0 == first
                    }
                }
            }

            stage = "immersive"
            playback.pause()
            playback.seek(to: 1)
            try await wait("paused") { playback.hasPausedLyricPosition(1) && quiet(1) }
            let pauseObserver = playback.$playing.sink { if $0 { unexpectedPlay = true } }
            defer { pauseObserver.cancel() }
            try require(rendered(.immersive, nil) && immersiveArt == first && compactArt == nil && lyric == nil, "render")
            try await capture("01-immersive")
            try require(quiet(1) && rendered(.immersive, nil), "paused")

            stage = "preview-cancel"
            let initialPreference = saved()
            try require(initialPreference == nil || initialPreference == PlayerLayout.immersive.rawValue, "preference")
            try await openSettings(host)
            try await choose(.compact)
            try useSelection(.preview, expected: .compact, host: host)
            try await wait("render") { rendered(.compact, .compact) && compactArt == first }
            try require(reportedApplied == .immersive && saved() == initialPreference && quiet(1), "paused")
            guard let cancel = banner?.cancel else { throw Failure(reason: "render") }
            cancel()
            try await waitClean(.immersive)
            try require(saved() == initialPreference && quiet(1), "paused")

            stage = "preview-exit"
            try await openSettings(host)
            try await choose(.lyricsFirst)
            try useSelection(.preview, expected: .lyricsFirst, host: host)
            try await wait("lyrics") { rendered(.lyricsFirst, .lyricsFirst) && lyric?.0 == first && lyric?.1 == firstLine }
            guard let close = audio?.close else { throw Failure(reason: "render") }
            close()
            try await wait("render") { !host.state().playerVisible && host.state().pending == nil && banner == nil }
            try require(saved() == initialPreference && quiet(1), "paused")
            host.openPlayer()
            try await waitClean(.immersive)

            stage = "compact"
            try await openSettings(host)
            try await choose(.compact)
            try useSelection(.apply, expected: .compact, host: host)
            try await waitPreference(.compact)
            host.closeSettings()
            try await waitClean(.compact)
            try require(compactArt == first && immersiveArt == nil && lyric == nil && quiet(1), "render")
            try await capture("02-compact")
            try require(quiet(1) && rendered(.compact, nil) && saved() == PlayerLayout.compact.rawValue, "paused")

            stage = "lyrics-first"
            pauseObserver.cancel()
            playback.toggle()
            try await wait("playing") { same() && playback.playing && player.rate > 0 && item.currentTime().seconds >= 1.4 }
            var interrupted = false
            let playObserver = playback.$playing.sink { if !$0 { interrupted = true } }
            defer { playObserver.cancel() }
            try await openSettings(host)
            try await choose(.lyricsFirst)
            try useSelection(.preview, expected: .lyricsFirst, host: host)
            try await wait("render") { rendered(.lyricsFirst, .lyricsFirst) }
            try require(saved() == PlayerLayout.compact.rawValue, "preference")
            guard let apply = banner?.apply else { throw Failure(reason: "render") }
            apply()
            try await waitPreference(.lyricsFirst)
            try await waitClean(.lyricsFirst)
            try await wait("lyrics") {
                lyric?.0 == first && lyric?.1 == secondLine && item.currentTime().seconds >= 3.15
            }
            let advanced = item.currentTime().seconds
            try require(!interrupted && same() && playback.playing && playback.qaLayoutRequested &&
                        player.rate > 0 && saved() == PlayerLayout.lyricsFirst.rawValue, "playing")
            try await capture("03-lyrics-first")
            try await wait("playing") { item.currentTime().seconds > advanced + 0.25 }
            try require(!interrupted && same() && rendered(.lyricsFirst, nil) && lyric?.1 == secondLine, "playing")
            playObserver.cancel()

            stage = "reset"
            playback.pause()
            let parked = item.currentTime().seconds
            try await wait("paused") { quiet(parked) }
            let resetObserver = playback.$playing.sink { if $0 { unexpectedPlay = true } }
            defer { resetObserver.cancel() }
            try await openSettings(host)
            try useSelection(.reset, expected: .lyricsFirst, host: host)
            try await waitPreference(.immersive)
            host.closeSettings()
            try await waitClean(.immersive)
            try require(immersiveArt == first && compactArt == nil && lyric == nil && quiet(parked) &&
                        themeKeys.map { UserDefaults.standard.string(forKey: $0) } == appearance, "state")
            try write("pass")
        } catch {
            try? write("fail-" + stage + ":" + ((error as? Failure)?.reason ?? "operation"))
        }
    }
}
#endif
