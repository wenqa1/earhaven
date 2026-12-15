// Appended to the disposable Debug simulator copy of ListeningRoom.swift only.
#if DEBUG && targetEnvironment(simulator)
import Combine

enum GainProofOrigin: String, Hashable { case settings, player }

private struct GainProofOriginKey: EnvironmentKey {
    static let defaultValue: GainProofOrigin = .player
}

extension EnvironmentValues {
    var gainProofOrigin: GainProofOrigin {
        get { self[GainProofOriginKey.self] }
        set { self[GainProofOriginKey.self] = newValue }
    }
}

@MainActor
enum GainProbe {
    struct Host {
        let inSettings: () -> Bool
        let showSettings: () -> Void
        let hideSettings: () -> Void
        let showPlayer: () -> Void
    }

    struct Editor {
        let owner: UUID
        let slider: Binding<Double>
        let controlsAllow: (Int) -> Bool
        let step: (Int) -> Void
    }

    enum EditorAction { case apply, cancel }
    struct Command {
        let id = UUID()
        let kind: EditorAction
        let owner: UUID
    }

    private struct OpenedEditor {
        let control: Editor
        let openerID: UUID
        let priorDismissal: UUID?
        let host: [ObjectIdentifier]
    }

    private struct Opener {
        let id: UUID
        let action: () -> Void
    }

    private struct Failure: Error { let reason: String }
    private static let launch: (phase: String, ticket: String)? = {
        let arguments = ProcessInfo.processInfo.arguments
        let phases = ["edit", "reopen"].filter { arguments.contains("--qa-ios-gain-" + $0) }
        let prefix = "--qa-ios-gain-ticket="
        let tickets = arguments.filter { $0.hasPrefix(prefix) }
        guard phases.count == 1, tickets.count == 1 else { return nil }
        let ticket = String(tickets[0].dropFirst(prefix.count))
        guard ticket.utf8.count == 32,
              ticket.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })
        else { return nil }
        return (phases[0], ticket)
    }()
    static var phase: String? { launch?.phase }
    private static let captureSettings = phase == "edit" &&
        ProcessInfo.processInfo.arguments.contains("--qa-ios-gain-settings-visual")
    private static var overviewVisible = false
    private static var overviewReleased = false

    static func holdOverview() async {
        guard captureSettings, !overviewReleased else { return }
        overviewVisible = true
        defer { overviewVisible = false }
        // Don't move the real Settings ScrollView to its gain row until the
        // host validates the top-of-sheet screenshot. Ordinary gain skips this.
        try? await wait("visual-overview-release", ticks: 1250) { overviewReleased }
    }

    private static let scratch = FileManager.default.temporaryDirectory
    private static let silentName = "QA-Gain-Silence.wav"
    private static var launched = false
    private static var openers: [GainProofOrigin: Opener] = [:]
    private static var editor: Editor?
    private static var steps = Set<Int>()
    private static var stepOwner: UUID?
    private static var sliderOwner: UUID?
    private static var dismissals: [UUID: UUID] = [:]
    private static var pendingCommand: UUID?
    private static var receivedAction: Bool?
    static let editorCommands = PassthroughSubject<Command, Never>()

    static func noteSheetDismissal(_ openerID: UUID) {
        guard phase != nil else { return }
        dismissals[openerID] = UUID()
    }

    static func perform(_ command: Command, kind: EditorAction, owner: UUID, isPresented: Bool,
                        action: () -> Void) {
        guard command.id == pendingCommand, command.kind == kind, command.owner == owner,
              editor?.owner == owner else { return }
        pendingCommand = nil
        if isPresented { action() }
        receivedAction = isPresented
    }

    static func noteOpener(_ origin: GainProofOrigin, id: UUID, action: @escaping () -> Void) {
        if phase != nil { openers[origin] = Opener(id: id, action: action) }
    }

    static func removeOpener(_ origin: GainProofOrigin, id: UUID) {
        if openers[origin]?.id == id { openers[origin] = nil }
    }

    static func noteEditor(_ value: Editor) {
        if phase != nil { editor = value }
    }

    static func removeEditor(_ owner: UUID) {
        if editor?.owner == owner { editor = nil }
        if stepOwner == owner { steps = []; stepOwner = nil }
        if sliderOwner == owner { sliderOwner = nil }
    }

    static func noteStep(_ delta: Int, owner: UUID) {
        guard phase != nil else { return }
        if stepOwner != owner { steps = []; stepOwner = owner }
        steps.insert(delta)
    }

    static func noteSlider(_ owner: UUID) {
        if phase != nil { sliderOwner = owner }
    }

    private static func require(_ valid: Bool, _ reason: String) throws {
        guard valid else { throw Failure(reason: reason) }
    }

    private static func wait(_ reason: String, ticks: Int = 250, _ condition: () -> Bool) async throws {
        for _ in 0..<ticks {
            if condition() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw Failure(reason: reason)
    }

    // SwiftUI onAppear runs before the first frame. A mounted button can receive
    // our command while UIKit is still presenting its sheet and cannot dismiss it.
    // Observe only; don't change animations, bindings or presentation controllers.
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

    private static func open(_ origin: GainProofOrigin, playback: Playback) async throws -> OpenedEditor {
        try await wait("opener") { editor == nil && openers[origin] != nil }
        try await wait("host-not-ready") {
            guard let stack = settledStack() else { return false }
            // Settings is itself a sheet. The audio player is on the root page.
            return origin == .settings ? stack.count > 1 : stack.count == 1
        }
        guard let button = openers[origin], let host = settledStack(), editor == nil
        else { throw Failure(reason: "opener") }
        let priorDismissal = dismissals[button.id]
        button.action()
        try await wait("editor") {
            guard let editor else { return false }
            return stepOwner == editor.owner && sliderOwner == editor.owner && steps == [-1, 1] &&
                playback.listeningGain.isEditing(editor.owner)
        }
        try await wait("sheet-not-ready") {
            guard let stack = settledStack() else { return false }
            return stack.count == host.count + 1 && stack.starts(with: host)
        }
        guard let editor, playback.listeningGain.isEditing(editor.owner)
        else { throw Failure(reason: "editor") }
        return OpenedEditor(control: editor, openerID: button.id, priorDismissal: priorDismissal, host: host)
    }

    private static func close(_ opened: OpenedEditor, by action: EditorAction, playback: Playback,
                              checkResult: () throws -> Void) async throws {
        let owner = opened.control.owner
        let command = Command(kind: action, owner: owner)
        receivedAction = nil
        pendingCommand = command.id
        defer { pendingCommand = nil; receivedAction = nil }
        // The live SwiftUI control handles the same action as a finger tap.
        // Never dismiss by changing the sheet binding from the test.
        editorCommands.send(command)
        try await wait("action-not-received") { receivedAction != nil }
        try require(receivedAction == true, "inactive-sheet")
        try require(!playback.listeningGain.isEditing(owner), "draft-open")
        try checkResult()
        do {
            try await wait("sheet-not-dismissed") { dismissals[opened.openerID] != opened.priorDismissal }
        } catch let failure as Failure {
            // A missing callback is still a failure even if the actual sheet went away.
            if settledStack() == opened.host { throw Failure(reason: "dismiss-signal-missing") }
            throw failure
        }
        try await wait("editor-not-unmounted") { editor == nil }
        try await wait("host-not-restored") { settledStack() == opened.host }
    }

    private static func hostSignal(_ name: String, ticket: String) -> Bool {
        let url = scratch.appendingPathComponent("qa-gain-visual-" + name)
        return (try? Data(contentsOf: url, options: .uncached)) == Data(ticket.utf8)
    }

    private static func capture(_ label: String, stillExpected: () -> Bool) async throws {
        guard captureSettings, let launch else { throw Failure(reason: "visual-state") }
        let marker = scratch.appendingPathComponent("qa-gain-" + launch.phase)
        try await Task.sleep(nanoseconds: 650_000_000)
        try require(stillExpected(), "visual-state")
        try Data((launch.ticket + ":shot-" + label).utf8).write(to: marker, options: .atomic)
        try await wait("visual-ack", ticks: 900) { hostSignal("ack-" + label, ticket: launch.ticket) }
        try require(stillExpected(), "visual-state")
    }

    private static func stored() -> Int? {
        let raw = UserDefaults.standard.object(forKey: ListeningGain.preferenceKey)
        return raw.flatMap { ($0 as? NSNumber)?.intValue }
    }

    static func run(_ playback: Playback, host: Host) async {
        guard let launch, !launched else { return }
        launched = true
        let phase = launch.phase
        let marker = scratch.appendingPathComponent("qa-gain-" + phase)
        func writeReceipt(_ value: String) throws {
            try Data((launch.ticket + ":" + value).utf8).write(to: marker, options: .atomic)
        }
        do { try writeReceipt("started") } catch { return }
        defer { overviewReleased = true }
        let player = playback.qaGainPlayer

        // Read-only, observational simulator evidence, not a hardware audit.
        let system = AVAudioSession.sharedInstance().outputVolume
        let systemStayed = {
            let observed = AVAudioSession.sharedInstance().outputVolume
            return system.isFinite && observed.isFinite && (0...1).contains(system) &&
                (0...1).contains(observed) && abs(observed - system) < 0.0001
        }
        let quiet = { player.rate == 0 && !playback.qaGainRequested && !playback.playing && playback.remoteRate == 0 }
        let noItem = { quiet() && player.currentItem == nil && playback.current == nil }
        let gainIs = { (percent: Int) -> Bool in
            playback.listeningGain.percent == percent && abs(player.volume - Float(percent) / 100) < 0.0001
        }
        let check = { (percent: Int, safe: Bool) throws in
            try require(gainIs(percent), "app-gain")
            try require(systemStayed(), "system-sample")
            try require(safe, "unexpected-playback")
        }

        var checkpoint = "startup"
        do {
            if captureSettings {
                try await wait("visual-host-ready", ticks: 1000) { hostSignal("ready", ticket: launch.ticket) }
            }
            try await wait("startup") {
                !playback.loading && playback.canEditLibrary &&
                    UIApplication.shared.applicationState == .active
            }
            try require(noItem(), "unexpected-playback")
            if phase == "reopen" {
                checkpoint = "reopen"
                try require(stored() == 37 && playback.listeningGain.savedPercent == 37, "persist")
                try check(37, noItem())
                host.showSettings()
                let shown = try await open(.settings, playback: playback)
                try require(shown.control.slider.wrappedValue == 37, "editor")
                try await close(shown, by: .cancel, playback: playback) {
                    try check(37, noItem())
                    try require(stored() == 37, "persist")
                }
                try check(37, noItem())
            } else {
                checkpoint = "settings-upper"
                try require(stored() == nil && playback.tracks.isEmpty, "unclean")
                try check(100, noItem())
                host.showSettings()
                if captureSettings {
                    try await wait("visual-overview") {
                        overviewVisible && host.inSettings() && settledStack()?.count == 2 && editor == nil
                    }
                    guard let settings = settledStack() else { throw Failure(reason: "visual-state") }
                    try await capture("01-settings-overview") {
                        overviewVisible && host.inSettings() && settledStack() == settings &&
                            editor == nil && gainIs(100) && noItem() && systemStayed() && stored() == nil
                    }
                    overviewReleased = true
                }
                let settingsEditor = try await open(.settings, playback: playback)
                let shown = settingsEditor.control
                try require(shown.slider.wrappedValue == 100 && shown.controlsAllow(-1) &&
                            !shown.controlsAllow(1), "boundary")
                shown.step(1) // The real handler/model must not exceed its disabled boundary.
                try check(100, noItem())
                shown.step(-1)
                try check(99, noItem())
                try require(shown.slider.wrappedValue == 99 && shown.controlsAllow(1), "step")
                shown.step(1)
                try check(100, noItem())

                checkpoint = "settings-lower"
                shown.slider.wrappedValue = 1
                try check(1, noItem())
                shown.step(-1)
                try check(0, noItem())
                try require(shown.slider.wrappedValue == 0 && !shown.controlsAllow(-1) &&
                            shown.controlsAllow(1), "boundary")
                if captureSettings {
                    guard let presented = settledStack() else { throw Failure(reason: "visual-state") }
                    try await capture("02-settings-volume-zero") {
                        settledStack() == presented && editor?.owner == shown.owner && host.inSettings() &&
                            shown.slider.wrappedValue == 0 && !shown.controlsAllow(-1) && shown.controlsAllow(1) &&
                            gainIs(0) && noItem() && systemStayed() && stored() == nil
                    }
                }
                shown.step(-1)
                try check(0, noItem())
                shown.step(1)
                try check(1, noItem())

                checkpoint = "settings-cancel"
                try require(stored() == nil && playback.listeningGain.savedPercent == 100, "persist")
                try await close(settingsEditor, by: .cancel, playback: playback) {
                    try check(100, noItem())
                    try require(stored() == nil, "persist")
                }
                try check(100, noItem())
                try require(stored() == nil, "persist")

                checkpoint = "settings-apply"
                let commitEditor = try await open(.settings, playback: playback)
                let commit = commitEditor.control
                try require(commit.owner != shown.owner && commit.slider.wrappedValue == 100, "editor")
                commit.slider.wrappedValue = 39
                commit.step(-1)
                try check(38, noItem())
                try require(stored() == nil, "persist")
                try await close(commitEditor, by: .apply, playback: playback) {
                    try require(stored() == 38 && playback.listeningGain.savedPercent == 38, "persist")
                }
                try check(38, noItem())
                host.hideSettings()
                try await wait("opener") { !host.inSettings() && openers[.settings] == nil }

                checkpoint = "park-silence"
                playback.beginImport([scratch.appendingPathComponent(silentName)])
                try await wait("import") { !playback.importing || !quiet() }
                guard noItem(), !playback.importing, playback.importStatus?.imported == 1,
                      playback.tracks.count == 1, let track = playback.tracks.first,
                      track.lastPathComponent == silentName else { throw Failure(reason: "import") }
                playback.dismissImportResult()
                playback.qaParkGainFixture(track)
                host.showPlayer()
                try await wait("park") { playback.current == track && player.currentItem?.status == .readyToPlay }
                guard let item = player.currentItem, let generation = playback.movieSurfaceID
                else { throw Failure(reason: "park") }
                let parked = {
                    quiet() && player.currentItem === item && playback.movieSurfaceID == generation &&
                        playback.current == track && playback.upcoming.isEmpty &&
                        abs(item.currentTime().seconds) < 0.02
                }
                try check(38, parked())

                checkpoint = "hud-apply"
                let hudEditor = try await open(.player, playback: playback)
                let hud = hudEditor.control
                try require(hud.slider.wrappedValue == 38 && hud.owner != commit.owner, "editor")
                hud.step(1)
                try check(39, parked())
                hud.step(-1)
                try check(38, parked())
                hud.step(-1)
                try check(37, parked())
                try require(stored() == 38, "persist")
                try await close(hudEditor, by: .apply, playback: playback) {
                    try require(stored() == 37 && playback.listeningGain.savedPercent == 37, "persist")
                }
                try check(37, parked())
            }
            try writeReceipt("pass-" + phase)
        } catch {
            let reason = (error as? Failure)?.reason ?? "operation"
            try? writeReceipt("fail-" + checkpoint + ":" + reason)
        }
    }
}
#endif
