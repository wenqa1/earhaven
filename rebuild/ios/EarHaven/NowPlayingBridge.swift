import Combine
import Foundation
import MediaPlayer

/// Owned by the app's single Playback, not by a window or a player view.
@MainActor
final class NowPlayingBridge {
    private weak var playback: Playback?
    private var changes: AnyCancellable?
    private var targets: [(MPRemoteCommand, Any)] = []
    private var current: URL?
    private var published: Publication?

    init(playback: Playback) {
        self.playback = playback
        // objectWillChange precedes the mutations. Read the committed state on the
        // next main-queue turn, including queue edits and audio interruptions.
        changes = playback.objectWillChange
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.update() }
    }

    deinit {
        for (command, token) in targets { command.removeTarget(token) }
        if published != nil { MPNowPlayingInfoCenter.default().nowPlayingInfo = nil }
    }

    private func update() {
        guard let playback, playback.remoteEnabled, let url = playback.current else {
            clear()
            return
        }
        if current != url {
            current = url
            published = nil
        }
        // The system media session is visible on the lock screen and accessories.
        // Do not derive any of its text from a URL, file, or embedded tag.
        let title = NSLocalizedString("system.local_audio", value: "Local audio", comment: "Generic title shown by system playback controls")

        let commands = MPRemoteCommandCenter.shared()
        if targets.isEmpty {
            register(commands.playCommand) { player, _ in player.remotePlay() }
            register(commands.pauseCommand) { player, _ in player.remotePause() }
            register(commands.togglePlayPauseCommand) { player, _ in player.remoteToggle() }
            register(commands.previousTrackCommand) { player, _ in player.remoteStep(-1) }
            register(commands.nextTrackCommand) { player, _ in player.remoteStep(1) }
            register(commands.changePlaybackPositionCommand) { player, position in
                guard let position, position.isFinite else { return false }
                return player.remoteSeek(to: position)
            }
        }
        let duration = playback.duration.isFinite ? max(0, playback.duration) : 0
        let elapsed = playback.elapsed.isFinite ? max(0, playback.elapsed) : 0
        let rate = playback.remoteRate.isFinite ? max(0, playback.remoteRate) : 0
        enable(commands.playCommand, true)
        enable(commands.pauseCommand, true)
        enable(commands.togglePlayPauseCommand, true)
        enable(commands.previousTrackCommand, playback.canStep(-1))
        enable(commands.nextTrackCommand, playback.canStep(1))
        enable(commands.changePlaybackPositionCommand, duration > 0)

        let position = duration > 0 ? min(elapsed, duration) : elapsed
        let now = Date()
        // MediaPlayer advances elapsed time from the rate. Don't republish on
        // every periodic tick; resync on track/state changes and discontinuities.
        if let old = published, old.title == title, old.duration == duration, old.rate == rate {
            let expected = old.position + rate * now.timeIntervalSince(old.time)
            if abs(position - expected) <= (rate == 0 ? 0 : 0.5) { return }
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: rate
        ]
        if duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = duration }
        if #available(iOS 18.0, *) { info[MPNowPlayingInfoPropertyExcludeFromSuggestions] = true }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        published = Publication(title: title, duration: duration, position: position, rate: rate, time: now)
    }

    private func clear() {
        guard current != nil else { return }
        current = nil
        published = nil
        for (command, _) in targets { enable(command, false) }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }

    private func enable(_ command: MPRemoteCommand, _ enabled: Bool) {
        if command.isEnabled != enabled { command.isEnabled = enabled }
    }

    private typealias Action = @MainActor (Playback, Double?) -> Bool

    private func register(_ command: MPRemoteCommand, action: @escaping Action) {
        guard let playback else { return }
        let token = command.addTarget(handler: Self.handler(playback, action: action))
        targets.append((command, token))
    }

    // MediaPlayer expects a synchronous result. Transfer only the numeric
    // position, never the event or a second AVPlayer, to the main actor.
    private nonisolated static func handler(_ playback: Playback, action: @escaping Action)
        -> (MPRemoteCommandEvent) -> MPRemoteCommandHandlerStatus {
        { [weak playback] event in
            guard let playback else { return .commandFailed }
            let position = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime
            let invoke: @MainActor () -> Bool = {
                playback.remoteEnabled && action(playback, position)
            }
            let accepted: Bool
            if Thread.isMainThread {
                accepted = MainActor.assumeIsolated { invoke() }
            } else {
                accepted = DispatchQueue.main.sync { MainActor.assumeIsolated { invoke() } }
            }
            return accepted ? .success : .commandFailed
        }
    }

    private struct Publication {
        let title: String
        let duration: Double
        let position: Double
        let rate: Double
        let time: Date
    }
}
