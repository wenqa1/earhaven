#if DEBUG && targetEnvironment(simulator)
import AVFoundation
import Combine

/// App-side measurements only. The host independently checks the recorded PNG pixels.
@MainActor
enum EditorialVisualProbe {
    static let calibration = ProcessInfo.processInfo.arguments.contains("--qa-audio-calibration-26")
    static let title = calibration ? "QA-Audio" : "Night Rain over Cedar Woods and an Open Window"
    static let fileName = title + ".wav"
    static let tmp = FileManager.default.temporaryDirectory
    static let stageFile = tmp.appendingPathComponent("qa-editorial-stage")
    private static let homeRoles = ["home.featuredTitle", "home.primaryAction"]
    private static let playerRoles = ["player.immersiveTitle", "player.playPause", "player.seek", "player.exit"]

    static let ticket: String? = {
        let args = ProcessInfo.processInfo.arguments
        guard let i = args.firstIndex(of: "--qa-editorial-visual"), args.indices.contains(i + 1) else { return nil }
        let value = args[i + 1]
        guard value.utf8.count == 32,
              value.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else { return nil }
        return value
    }()

    struct Host {
        let currentRoute: () -> String
        let openPausedPlayer: () -> Void
        let usesSimplifiedChinese: () -> Bool
    }

    struct Frame: Codable {
        let x: Double
        let y: Double
        let width: Double
        let height: Double
        let scale: Double
        let viewWidth: Double
        let viewHeight: Double
    }

    private struct Receipt: Codable {
        let ticket: String
        let frame: String
        let roles: [String: Frame]
    }

    private struct Failure: Error { let reason: String }

    final class Anchor: UIView {
        var exit: (() -> Void)?

        func frameInWindow() -> Frame? {
            guard !bounds.isEmpty, let window, window.isKeyWindow else { return nil }
            let rect = convert(bounds, to: window)
            guard !rect.isEmpty, !rect.isNull else { return nil }
            var allowed = window.bounds
            var view: UIView? = self
            while let candidate = view, candidate !== window {
                guard !candidate.isHidden, candidate.alpha >= 0.1 else { return nil }
                if candidate.clipsToBounds {
                    allowed = allowed.intersection(candidate.convert(candidate.bounds, to: window))
                }
                view = candidate.superview
            }
            // A 1pt tolerance avoids rejecting half-pixel layout quantization only.
            guard !allowed.isNull, allowed.insetBy(dx: -1, dy: -1).contains(rect) else { return nil }
            return Frame(x: Double(rect.minX - window.bounds.minX), y: Double(rect.minY - window.bounds.minY),
                         width: Double(rect.width), height: Double(rect.height), scale: Double(window.screen.scale),
                         viewWidth: Double(window.bounds.width), viewHeight: Double(window.bounds.height))
        }
    }

    private final class WeakAnchor {
        weak var view: Anchor?
        init(_ view: Anchor) { self.view = view }
    }

    private static var points = [String: [WeakAnchor]]()

    static func mount(_ view: Anchor, role: String) {
        guard ticket != nil else { return }
        points[role] = (points[role] ?? []).filter { $0.view != nil } + [WeakAnchor(view)]
    }

    private static func views(for role: String) -> [(Anchor, Frame)] {
        (points[role] ?? []).compactMap { reference in
            guard let view = reference.view, let frame = view.frameInWindow() else { return nil }
            return (view, frame)
        }
    }

    static func run(_ playback: Playback, host: Host) async {
        guard let ticket, !FileManager.default.fileExists(atPath: stageFile.path) else { return }
        var unexpectedPlay = false
        let observation = playback.$playing.sink { if $0 { unexpectedPlay = true } }
        defer { observation.cancel() }

        func quiet() -> Bool { !unexpectedPlay && playback.editorialVisualQuiet }
        do {
            try write("started", ticket)
            try await wait("host-ready", ticks: 1050) { signal("ready", ticket) }
            try await wait("startup") { !playback.loading && playback.canEditLibrary &&
                UIApplication.shared.applicationState == .active && host.currentRoute() == "home" }
            let runtime = calibration ? "26.5" : "18.5"
            guard UIDevice.current.systemVersion == runtime, playback.tracks.isEmpty,
                  playback.current == nil, quiet() else { throw Failure(reason: "clean-home") }
            if calibration, !host.usesSimplifiedChinese() { throw Failure(reason: "calibration-locale") }

            let original = tmp.appendingPathComponent(fileName)
            playback.beginImport([original])
            try await wait("import") { !playback.importing && playback.importStatus != nil }
            guard let report = playback.importStatus, report.ending == .completed, report.imported == 1,
                  report.failed == 0, report.conflicts == 0, playback.current == nil, quiet(),
                  playback.tracks.count == 1, let track = playback.tracks.first,
                  track.lastPathComponent == fileName else { throw Failure(reason: "one-real-import") }
            playback.dismissImportResult()

            if !calibration {
                try await wait("home-mount") { host.currentRoute() == "home" && homeRoles.allSatisfy { views(for: $0).count == 1 } }
                try await capture("01-home", roles: homeRoles, ticket: ticket) {
                    host.currentRoute() == "home" && playback.current == nil && quiet()
                }
            }

            guard playback.editorialVisualPark(track), let item = playback.editorialVisualItem else {
                throw Failure(reason: "paused-selection")
            }
            host.openPausedPlayer()
            try await wait("player-ready") { playback.duration > 10 && playback.editorialVisualItem?.status == .readyToPlay }
            playback.seek(to: 4, saveCheckpoint: false)
            func samePausedItem() -> Bool {
                quiet() && playback.current == track && playback.editorialVisualItem === item &&
                    playback.editorialVisualQueue == [track] && playback.hasPausedLyricPosition(4)
            }
            if calibration {
                let roles = playerRoles + ["player.mediaFormat"]
                func calibrationState() -> Bool {
                    host.currentRoute() == "immersive" && host.usesSimplifiedChinese() &&
                        UIApplication.shared.applicationState == .active && samePausedItem() &&
                        playback.editorialVisualNoMovie &&
                        (item.asset as? AVURLAsset)?.url.standardizedFileURL == track.standardizedFileURL
                }
                try await wait("calibration-mount") {
                    calibrationState() && roles.allSatisfy { views(for: $0).count == 1 }
                }
                try await capture("qa-audio", roles: roles, ticket: ticket, stillExpected: calibrationState)
                try write("pass", ticket) // App-state acknowledgement, not a video proof.
                return
            }
            try await wait("immersive-mount") { host.currentRoute() == "immersive" && samePausedItem() &&
                playerRoles.allSatisfy { views(for: $0).count == 1 } }
            try await capture("02-immersive", roles: playerRoles, ticket: ticket) {
                host.currentRoute() == "immersive" && samePausedItem()
            }

            guard let exit = views(for: "player.exit").first?.0.exit else {
                throw Failure(reason: "real-exit-action")
            }
            exit()
            try await wait("return-home") { host.currentRoute() == "home" && samePausedItem() &&
                views(for: "home.primaryAction").count == 1 && views(for: "player.exit").isEmpty }
            try write("pass", ticket)
        } catch {
            try? write("fail-" + ((error as? Failure)?.reason ?? "operation"), ticket)
        }
    }

    private static func signal(_ name: String, _ ticket: String) -> Bool {
        (try? String(contentsOf: tmp.appendingPathComponent("qa-editorial-" + name), encoding: .utf8)) == ticket
    }

    private static func capture(_ label: String, roles: [String], ticket: String,
                                stillExpected: () -> Bool) async throws {
        try await Task.sleep(nanoseconds: 650_000_000)
        guard stillExpected() else { throw Failure(reason: "capture-route-or-playback") }
        var result = [String: Frame]()
        for role in roles {
            let matches = views(for: role)
            guard matches.count == 1, let frame = matches.first?.1 else {
                throw Failure(reason: "capture-geometry")
            }
            result[role] = frame
        }
        let receipt = try JSONEncoder().encode(Receipt(ticket: ticket, frame: label, roles: result))
        try receipt.write(to: tmp.appendingPathComponent("qa-editorial-" + label + ".json"), options: .atomic)
        try write(label, ticket)
        try await wait("frame-ack", ticks: 1200) { signal("ack-" + label, ticket) }
        guard stillExpected() else { throw Failure(reason: "capture-route-or-playback") }
    }

    private static func wait(_ reason: String, ticks: Int = 260, until ready: () -> Bool) async throws {
        for _ in 0..<ticks {
            if ready() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw Failure(reason: reason)
    }

    private static func write(_ code: String, _ ticket: String) throws {
        try Data((ticket + ":" + code).utf8).write(to: stageFile, options: .atomic)
    }
}

struct EditorialVisualBounds: UIViewRepresentable {
    let role: String
    var exit: (() -> Void)? = nil

    func makeUIView(context: Context) -> EditorialVisualProbe.Anchor {
        let view = EditorialVisualProbe.Anchor(frame: .zero)
        view.isUserInteractionEnabled = false
        view.accessibilityElementsHidden = true
        EditorialVisualProbe.mount(view, role: role)
        return view
    }

    func updateUIView(_ view: EditorialVisualProbe.Anchor, context: Context) { view.exit = exit }
}
#endif
