#if DEBUG && targetEnvironment(simulator)
/// Native debug instrumentation appended only to the disposable simulator build.
@MainActor
enum HomeGlassProbe {
    enum Mode: String { case native, material, opaque }
    enum Screen { case listen, library, playing }
    enum Control: Hashable { case settings, play, showAll }

    static let directory = FileManager.default.temporaryDirectory
    static let marker = directory.appendingPathComponent("qa-home-glass-stage")
    static var enabled: Bool {
        ProcessInfo.processInfo.arguments.contains("--qa-home-glass") &&
            FileManager.default.fileExists(atPath: directory.appendingPathComponent("qa-home-glass-opt-in").path)
    }
    static var rendered: Screen?
    static var buttons = [HomeGlassButtonStyle.Emphasis: Mode]()
    static var bar: Mode?
    static weak var legacyTabBar: UITabBar?
    static var controls = Set<Control>()
    static var toggle: Binding<Bool>?
    static var closeSettings: (() -> Void)?

    static func note(_ control: Control, visible: Bool) {
        guard enabled else { return }
        if visible { controls.insert(control) } else { controls.remove(control) }
    }

    private struct Failure: Error { let step: String }

    private static var savedPreference: Any? {
        // AppStorage's registered fallback is not a persisted user choice.
        UserDefaults.standard.persistentDomain(forName: "com.earhaven.rebuild")?["appearance.glass"]
    }

    static func run(quiet: () -> Bool, openSettings: () -> Void,
                    showAll: () -> Void, select: (Screen) -> Void) async {
        guard enabled, !FileManager.default.fileExists(atPath: marker.path) else { return }
        do {
            try write("started")
            let arguments = ProcessInfo.processInfo.arguments
            let expected: Mode = arguments.contains("--qa-home-glass-native") ? .native : .material
            let runtime = UIDevice.current.systemVersion
            guard (expected == .native && runtime.hasPrefix("26.")) ||
                  (expected == .material && runtime == "18.5") else { throw Failure(step: "runtime") }
            try Data(runtime.utf8).write(to: directory.appendingPathComponent("qa-home-glass-runtime"),
                                         options: .atomic)
            guard savedPreference == nil else { throw Failure(step: "dirty") }

            try await verifyHome(expected, quiet: quiet, showAll: showAll, select: select)
            try await capture("01-home-glass-default", legacy: expected == .material)

            openSettings()
            try await wait("settings") { toggle != nil && closeSettings != nil }
            guard let toggle, toggle.wrappedValue, let closeSettings else { throw Failure(step: "default") }
            toggle.wrappedValue = false
            try await wait("persist") {
                (savedPreference as? Bool) == false
            }
            closeSettings()
            try await wait("dismiss") { self.toggle == nil && self.closeSettings == nil }

            try await verifyHome(.opaque, quiet: quiet, showAll: showAll, select: select)
            try await capture("02-home-glass-off", legacy: expected == .material)
            guard quiet(), (savedPreference as? Bool) == false
            else { throw Failure(step: "quiet") }
            try write("pass")
        } catch let failure as Failure {
            try? write("fail-" + failure.step)
        } catch {
            try? write("fail-interrupted")
        }
    }

    private static func verifyHome(_ mode: Mode, quiet: () -> Bool, showAll: () -> Void,
                                   select: (Screen) -> Void) async throws {
        try await wait("listen") { homeMounted(mode) && quiet() }
        // Show All uses the production action; the other two selections use the
        // same state bound to the native TabView, not simulated touch events.
        showAll()
        try await wait("library") { rendered == .library && quiet() }
        select(.playing)
        try await wait("now-playing") { rendered == .playing && quiet() }
        select(.listen)
        try await wait("return-listen") { homeMounted(mode) && quiet() }
    }

    private static func homeMounted(_ mode: Mode) -> Bool {
        rendered == .listen && controls == [.settings, .play, .showAll] &&
            buttons[.primary] == mode && buttons[.secondary] == mode &&
            buttons[.icon] == mode && bar == mode
    }

    private static func capture(_ label: String, legacy: Bool) async throws {
        // Settle the native tab/sheet animation before allowing the host frame.
        try await Task.sleep(nanoseconds: 850_000_000)
        if legacy { try verifyLegacyAppearance() }
        try write(label)
        let ack = directory.appendingPathComponent("qa-home-glass-ack-" + label)
        try await wait("ack", ticks: 1150) { FileManager.default.fileExists(atPath: ack.path) }
    }

    private static func verifyLegacyAppearance() throws {
        guard let bar = legacyTabBar, bar.window != nil, bar.items?.count == 3,
              let selected = bar.selectedItem else { throw Failure(step: "legacy-tab-scope") }

        let traits = bar.traitCollection
        let expected: CGFloat = traits.userInterfaceStyle == .dark ? 0.82 : 0.30
        func matches(_ color: UIColor?) -> Bool {
            var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
            guard let color, color.resolvedColor(with: traits).getRed(&r, green: &g, blue: &b, alpha: &a)
            else { return false }
            return [r, g, b].allSatisfy { abs($0 - expected) < 0.03 } && a > 0.98
        }
        let standard = selected.standardAppearance ?? bar.standardAppearance
        let edge = selected.scrollEdgeAppearance ?? bar.scrollEdgeAppearance
        for appearance in [standard, edge ?? standard] {
            let states = [appearance.stackedLayoutAppearance.normal, appearance.inlineLayoutAppearance.normal,
                          appearance.compactInlineLayoutAppearance.normal]
            guard states.allSatisfy({
                matches($0.iconColor) && matches($0.titleTextAttributes[.foregroundColor] as? UIColor)
            }) else { throw Failure(step: "legacy-tab-normal") }
        }
    }

    private static func wait(_ step: String, ticks: Int = 220, _ ready: () -> Bool) async throws {
        for _ in 0..<ticks {
            if ready() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw Failure(step: step)
    }

    private static func write(_ value: String) throws {
        try Data(value.utf8).write(to: marker, options: .atomic)
    }
}
#endif
