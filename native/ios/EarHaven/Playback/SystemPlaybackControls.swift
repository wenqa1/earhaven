import AVFAudio
import EarHavenDomain
import Foundation
import MediaPlayer
import UIKit

@MainActor
final class SystemPlaybackControls {
    private let commands = MPRemoteCommandCenter.shared()
    private let nowPlaying = MPNowPlayingInfoCenter.default()
    private let send: @MainActor (PlaybackCommand) async -> Void
    private var targets: [(MPRemoteCommand, Any)] = []
    private var notifications: [NSObjectProtocol] = []
    private var previousImage: UIImage?
    private var currentArtwork: MPMediaItemArtwork?
    private let fallbackArtwork: MPMediaItemArtwork

    init(send: @escaping @MainActor (PlaybackCommand) async -> Void) {
        self.send = send
        let size = CGSize(width: 160, height: 160)
        let fallback = UIGraphicsImageRenderer(size: size).image { context in
            UIColor.systemIndigo.setFill()
            context.cgContext.fill(CGRect(origin: .zero, size: size))
            UIImage(systemName: "waveform")?.withTintColor(.white, renderingMode: .alwaysOriginal)
                .draw(in: CGRect(x: 42, y: 42, width: 76, height: 76))
        }
        fallbackArtwork = Self.artwork(fallback)
        bind(commands.playCommand, to: .play)
        bind(commands.pauseCommand, to: .pause)
        bind(commands.togglePlayPauseCommand, to: .toggle)
        bind(commands.previousTrackCommand, to: .previous)
        bind(commands.nextTrackCommand, to: .next)
        let seek = commands.changePlaybackPositionCommand
        let target = seek.addTarget { event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let position = event.positionTime * 1_000
            guard position.isFinite, position >= 0, position < Double(Int64.max) else { return .commandFailed }
            let positionMs = Int64(position)
            Task { @MainActor in await send(.seek(positionMs: positionMs)) }
            return .success
        }
        targets.append((seek, target))
        observeAudioSession()
    }

    deinit {
        for (command, target) in targets { command.removeTarget(target) }
        for token in notifications { NotificationCenter.default.removeObserver(token) }
    }

    func update(state: PlaybackState, image: UIImage?) {
        let hasTrack = state.current != nil
        commands.playCommand.isEnabled = hasTrack
        commands.pauseCommand.isEnabled = hasTrack
        commands.togglePlayPauseCommand.isEnabled = hasTrack
        commands.previousTrackCommand.isEnabled = (state.currentIndex ?? 0) > 0
        commands.nextTrackCommand.isEnabled = state.currentIndex.map { $0 + 1 < state.queue.count } ?? false
        commands.changePlaybackPositionCommand.isEnabled = state.canSeek
        guard let track = state.current else {
            nowPlaying.nowPlayingInfo = nil
            return
        }
        if previousImage !== image {
            previousImage = image
            currentArtwork = image.map(Self.artwork)
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtwork: currentArtwork ?? fallbackArtwork,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(state.positionMs) / 1_000,
            MPNowPlayingInfoPropertyPlaybackRate: state.status == .playing ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyPlaybackQueueIndex: state.currentIndex ?? 0,
            MPNowPlayingInfoPropertyPlaybackQueueCount: state.queue.count,
        ]
        if let duration = state.durationMs { info[MPMediaItemPropertyPlaybackDuration] = Double(duration) / 1_000 }
        nowPlaying.nowPlayingInfo = info
    }

    private func bind(_ remote: MPRemoteCommand, to command: PlaybackCommand) {
        let send = send
        let target = remote.addTarget { _ in
            Task { @MainActor in await send(command) }
            return .success
        }
        targets.append((remote, target))
    }

    private func observeAudioSession() {
        let center = NotificationCenter.default
        let send = send
        let audioSession = AVAudioSession.sharedInstance()
        notifications = [
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: audioSession, queue: .main) { event in
                guard let type = event.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                      type == AVAudioSession.InterruptionType.began.rawValue else { return }
                Task { @MainActor in await send(.pause) }
            },
            center.addObserver(forName: AVAudioSession.routeChangeNotification, object: audioSession, queue: .main) { event in
                guard let reason = event.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
                      reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue else { return }
                if let oldRoute = event.userInfo?[AVAudioSessionRouteChangePreviousRouteKey] as? AVAudioSessionRouteDescription {
                    let activeOutputs = Set(AVAudioSession.sharedInstance().currentRoute.outputs.map(\.uid))
                    guard oldRoute.outputs.contains(where: { !activeOutputs.contains($0.uid) }) else { return }
                }
                Task { @MainActor in await send(.pause) }
            },
        ]
    }

    private static func artwork(_ image: UIImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }
}
