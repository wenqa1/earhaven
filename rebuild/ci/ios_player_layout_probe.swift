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
        let selection: PlayerLayout
        let canPreview: Bool
    }

    enum SettingsCommand { case preview, apply, reset }
    struct Command {
        let id = UUID()
        let kind: SettingsCommand
        let mount: UUID
        let expected: PlayerLayout
    }

    private enum Phase: String, CaseIterable { case edit, reopen }
    private struct Failure: Error { let reason: String }
    private static let launch: (phase: Phase, ticket: String)? = {
        let arguments = ProcessInfo.processInfo.arguments
        let phases = Phase.allCases.filter { arguments.contains("--qa-player-layout-" + $0.rawValue) }
        let prefix = "--qa-layout-ticket="
        let tickets = arguments.filter { $0.hasPrefix(prefix) }
        guard phases.count == 1, tickets.count == 1 else { return nil }
        let ticket = String(tickets[0].dropFirst(prefix.count))
        guard ticket.utf8.count == 32,
              ticket.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })
        else { return nil }
        return (phases[0], ticket)
    }()
    static var enabled: Bool { launch != nil }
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
    private static var pendingCommand: UUID?
    private static var receivedAction: Bool?
    static let settingsCommands = PassthroughSubject<Command, Never>()

    static func perform(_ command: Command, kind: SettingsCommand, mount: UUID, selection: PlayerLayout,
                        available: Bool, action: () -> Void) {
        guard command.id == pendingCommand, command.kind == kind, command.mount == mount,
              settings?.id == mount else { return }
        pendingCommand = nil
        let accepted = available && command.expected == selection
        if accepted { action() }
        receivedAction = accepted
    }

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
        guard let launch else { throw Failure(reason: "launch") }
        let marker = tmp.appendingPathComponent("qa-layout-stage-" + launch.phase.rawValue)
        try Data((launch.ticket + ":" + stage).utf8).write(to: marker, options: .atomic)
    }

    private static func waitForHostSignal(_ name: String, ticket: String, reason: String,
                                          ticks: Int) async throws {
        let path = tmp.appendingPathComponent(name)
        let expected = Data(ticket.utf8)
        try await wait(reason, ticks: ticks) {
            (try? Data(contentsOf: path, options: .uncached)) == expected
        }
    }

    private static func capture(_ label: String) async throws {
        guard let launch, launch.phase == .edit else { throw Failure(reason: "launch") }
        // Wait for the presenter and let the first stable app frame render.
        try await waitRoot()
        try await Task.sleep(nanoseconds: 500_000_000)
        try write(label)
        // The host confirms an intact PNG, not just submission to simctl.
        // Allow the bounded 28s screenshot and slow runner PNG validation.
        try await waitForHostSignal("qa-layout-ack-" + label, ticket: launch.ticket, reason: "ack", ticks: 900)
    }

    // Observe transition completion, not a fixed delay or a write to a sheet binding.
    private static func settledStack() -> [ObjectIdentifier]? {
        let windows = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .filter { $0.activationState == .foregroundActive }
            .compactMap { $0.keyWindow }
        guard windows.count == 1, let window = windows.first,
              var current = window.rootViewController else { return nil }
        var stack: [ObjectIdentifier] = []
        while true {
            guard !current.isBeingPresented, !current.isBeingDismissed,
                  current.transitionCoordinator == nil else { return nil }
            stack.append(ObjectIdentifier(current))
            guard let next = current.presentedViewController else { break }
            current = next
        }
        guard current.viewIfLoaded?.window === window else { return nil }
        return stack
    }

    private static func waitRoot() async throws {
        try await wait("settings-not-dismissed") { settings == nil && settledStack()?.count == 1 }
    }

    private static func openSettings(_ host: Host) async throws {
        try await waitRoot()
        try require(!host.state().settingsVisible, "settings")
        guard let root = settledStack() else { throw Failure(reason: "settings") }
        host.openSettings()
        try await wait("settings") {
            guard let stack = settledStack(), stack.count == 2, stack.starts(with: root) else { return false }
            return host.state().settingsVisible && settings?.canPreview == true && settings?.applied == reportedApplied
        }
    }

    private static func choose(_ layout: PlayerLayout) async throws {
        guard let mount = settings else { throw Failure(reason: "settings") }
        mount.picker.wrappedValue = layout
        try await wait("settings-selection") {
            settings?.id == mount.id && settings?.selection == layout &&
                settings?.picker.wrappedValue == layout
        }
    }

    private static func useSelection(_ kind: SettingsCommand,
                                     expected: PlayerLayout, host: Host) async throws {
        guard host.state().settingsVisible, let mount = settings, mount.applied == reportedApplied,
              settledStack()?.count == 2 else { throw Failure(reason: "settings") }
        try require(mount.selection == expected && mount.picker.wrappedValue == expected, "settings-selection")
        let command = Command(kind: kind, mount: mount.id, expected: expected)
        pendingCommand = command.id
        receivedAction = nil
        defer { pendingCommand = nil; receivedAction = nil }
        // Use the live mounted button, not a stored action snapshot or a direct preference write.
        settingsCommands.send(command)
        try await wait("settings-action-missing") { receivedAction != nil }
        try require(receivedAction == true, "settings-action-rejected")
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
        guard let launch, !started else { return }
        started = true
        let player = playback.qaLayoutPlayer
        var unexpectedPlay = false
        let pauseObserver = playback.$playing.sink { if $0 { unexpectedPlay = true } }
        defer { pauseObserver.cancel() }
        var stage = "cold"
        do {
            try write("started")
            // simctl launch can spend 75s returning after the app starts.
            // Do not arm the screenshot clock until its caller can capture.
            try await waitForHostSignal("qa-layout-host-ready-" + launch.phase.rawValue,
                                        ticket: launch.ticket, reason: "host-ready", ticks: 1000)
            try await wait("startup") {
                !playback.loading && UIApplication.shared.applicationState == .active && playback.canEditLibrary &&
                    reportedApplied != nil
            }
            let idle = {
                playback.current == nil && playback.qaLayoutQueue.isEmpty && player.currentItem == nil &&
                    player.rate == 0 && player.timeControlStatus == .paused && playback.remoteRate == 0 &&
                    !playback.playing && !playback.qaLayoutRequested && !unexpectedPlay
            }
            let initialPreference = saved()
            let initialLayout: PlayerLayout = launch.phase == .edit ? .immersive : .lyricsFirst
            try require(idle() && !host.state().playerVisible && reportedApplied == initialLayout &&
                        host.state().pending == nil, "state")
            let themeKeys = ["appearance.palette", "appearance.style", "appearance.language",
                             "appearance.glass", "appearance.frost", "appearance.edge"]
            let appearance = themeKeys.map { UserDefaults.standard.string(forKey: $0) }
            if launch.phase == .edit {
                try require(playback.tracks.isEmpty &&
                            (initialPreference == nil || initialPreference == initialLayout.rawValue), "preference")
                stage = "import"
                playback.beginImport([mainName, nextName].map { tmp.appendingPathComponent($0) })
                try await wait("import") { !idle() || !playback.importing }
                guard idle(), !playback.importing, let report = playback.importStatus, report.ending == .completed,
                      report.imported == 2, report.failed == 0, report.conflicts == 0
                else { throw Failure(reason: "import") }
                playback.dismissImportResult()
            } else {
                try require(initialPreference == initialLayout.rawValue, "persisted-preference")
            }
            guard playback.tracks.count == 2,
                  let first = playback.tracks.first(where: { $0.lastPathComponent == mainName }),
                  let next = playback.tracks.first(where: { $0.lastPathComponent == nextName }),
                  let trackID = playback.playlistTrackID(first)
            else { throw Failure(reason: "import") }
            stage = "attach-lyrics"
            if launch.phase == .edit {
                let selectionToken = playback.beginLyricsSelection()
                try await playback.attachLyrics(tmp.appendingPathComponent("QA-Layouts.lrc"),
                                                trackID: trackID, selection: selectionToken)
            }
            guard let lyrics = try await playback.readLyrics(for: trackID),
                  lyrics.isTimed, lyrics.cues.map(\.lines) == [[firstLine], [secondLine]], idle()
            else { throw Failure(reason: "lyrics") }

            stage = "park"
            let queue = [first, next]
            try require(playback.qaParkLayoutFixture(queue), "park")
            host.openPlayer()
            try await wait("park") {
                playback.current == first && player.currentItem?.status == .readyToPlay && playback.duration > 4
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
                return settledStack()?.count == 1 && settings == nil &&
                    state.playerVisible && !state.settingsVisible && state.pending == pending &&
                    audio?.track == first && audio?.layout == layout && banner?.layout == pending &&
                    UIApplication.shared.applicationState == .active
            }
            let quiet = { (time: Double) -> Bool in
                let position = item.currentTime().seconds
                return same() && !unexpectedPlay && !playback.playing && !playback.qaLayoutRequested && player.rate == 0 &&
                    playback.remoteRate == 0 && player.timeControlStatus == .paused &&
                    position.isFinite && abs(position - time) < 0.20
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

            playback.seek(to: 1, saveCheckpoint: false)
            try await wait("paused") { playback.hasPausedLyricPosition(1) && quiet(1) }
            if launch.phase == .reopen {
                stage = "reopen"
                try await waitClean(.lyricsFirst)
                try await wait("lyrics") { lyric?.0 == first && lyric?.1 == firstLine }
                try require(saved() == initialPreference && quiet(1), "paused")

                stage = "reset"
                try await openSettings(host)
                try await useSelection(.reset, expected: .lyricsFirst, host: host)
                try await waitPreference(.immersive)
                host.closeSettings()
                try await waitClean(.immersive)
                try require(quiet(1) && themeKeys.map { UserDefaults.standard.string(forKey: $0) } == appearance, "state")
                try write("pass-reopen")
                return
            }

            stage = "immersive"
            try await waitClean(.immersive)
            try await capture("01-immersive")
            try require(quiet(1) && rendered(.immersive, nil), "paused")

            stage = "preview-cancel"
            try await openSettings(host)
            try await choose(.compact)
            try await useSelection(.preview, expected: .compact, host: host)
            try await wait("render") { rendered(.compact, .compact) && compactArt == first }
            try require(reportedApplied == .immersive && saved() == initialPreference && quiet(1), "paused")
            guard let cancel = banner?.cancel else { throw Failure(reason: "render") }
            cancel()
            try await waitClean(.immersive)
            try require(saved() == initialPreference && quiet(1), "paused")

            stage = "preview-exit"
            try await openSettings(host)
            try await choose(.lyricsFirst)
            try await useSelection(.preview, expected: .lyricsFirst, host: host)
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
            try await useSelection(.apply, expected: .compact, host: host)
            try await waitPreference(.compact)
            host.closeSettings()
            try await waitClean(.compact)
            try require(compactArt == first && immersiveArt == nil && lyric == nil && quiet(1), "render")
            try await capture("02-compact")
            try require(quiet(1) && rendered(.compact, nil) && saved() == PlayerLayout.compact.rawValue, "paused")

            stage = "lyrics-first"
            try await openSettings(host)
            try await choose(.lyricsFirst)
            try await useSelection(.preview, expected: .lyricsFirst, host: host)
            try await wait("lyrics") {
                rendered(.lyricsFirst, .lyricsFirst) && lyric?.0 == first && lyric?.1 == firstLine
            }
            try require(saved() == PlayerLayout.compact.rawValue && quiet(1), "preference")
            guard let apply = banner?.apply else { throw Failure(reason: "render") }
            apply()
            try await waitPreference(.lyricsFirst)
            try await waitClean(.lyricsFirst)
            // Explicit paused seek, not playing or an automatic seek hidden in a layout change.
            playback.seek(to: 4, saveCheckpoint: false)
            try await wait("lyrics") {
                lyric?.0 == first && lyric?.1 == secondLine && playback.hasPausedLyricPosition(4) && quiet(4)
            }
            try await capture("03-lyrics-first")
            try require(quiet(4) && rendered(.lyricsFirst, nil) && lyric?.1 == secondLine &&
                        saved() == PlayerLayout.lyricsFirst.rawValue &&
                        themeKeys.map { UserDefaults.standard.string(forKey: $0) } == appearance, "state")
            try write("pass-edit")
        } catch {
            try? write("fail-" + stage + ":" + ((error as? Failure)?.reason ?? "operation"))
        }
    }
}
#endif
