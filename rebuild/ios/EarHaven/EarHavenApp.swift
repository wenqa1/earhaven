import SwiftUI
#if DEBUG && targetEnvironment(simulator)
import AVFoundation
import MediaPlayer
import UIKit
#endif

@main
@MainActor
struct EarHavenApp: App {
    @StateObject private var playback = Playback()
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.language") private var language: InterfaceLanguage = .system
    @Environment(\.locale) private var locale
    @Environment(\.colorScheme) private var scheme

    var body: some Scene {
        WindowGroup {
            ListeningRoom()
                .environmentObject(playback)
                .environment(\.locale, language.resolved(fallback: locale))
                .tint(palette.accent(in: scheme))
                .task {
                    await playback.openLibrary()
                    #if DEBUG && targetEnvironment(simulator)
                    await SystemMediaPrivacyProbe.runIfRequested(playback)
                    #endif
                }
        }
    }
}

#if DEBUG && targetEnvironment(simulator)
/// Observe the real MediaPlayer setter/getter boundary, not system UI or external command delivery.
@MainActor
private enum SystemMediaPrivacyProbe {
    private static let launchFlag = "--earhaven-probe-system-media"
    private static let marker = FileManager.default.temporaryDirectory
        .appendingPathComponent("earhaven-system-media-proof-stage")
    private static let allowedKeys: Set<String> = {
        var keys: Set<String> = [
            MPMediaItemPropertyTitle, MPMediaItemPropertyPlaybackDuration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime, MPNowPlayingInfoPropertyPlaybackRate,
        ]
        if #available(iOS 18.0, *) { keys.insert(MPNowPlayingInfoPropertyExcludeFromSuggestions) }
        return keys
    }()

    private enum Failure: String, Error {
        case fixtureInvalid = "fixture-invalid"
        case unavailable = "center-unobservable"
        case unexpectedSession = "unexpected-session"
        case nonGeneric = "non-generic-payload"
        case transition = "transition-unconfirmed"
        case interrupted = "probe-interrupted"
    }

    static func runIfRequested(_ playback: Playback) async {
        guard ProcessInfo.processInfo.arguments.contains(launchFlag),
              !FileManager.default.fileExists(atPath: marker.path) else { return }
        do {
            try write("waiting-for-foreground")
            for _ in 0..<120 {
                if !playback.loading && UIApplication.shared.applicationState == .active { break }
                try await Task.sleep(nanoseconds: 75_000_000)
            }
            guard !playback.loading, UIApplication.shared.applicationState == .active,
                  playback.tracks.count == 2,
                  let first = playback.tracks.first, let second = playback.tracks.last,
                  first.lastPathComponent == "01-probe-a.m4a", second.lastPathComponent == "02-probe-b.m4a"
            else { throw Failure.fixtureInvalid }

            for (url, index) in [(first, 1), (second, 2)] {
                let tags = await AudioLibrary.readLibraryTags(url)
                guard tags.title == "Synthetic embedded \(index)",
                      tags.artist == "Synthetic artist",
                      tags.album == "Synthetic album",
                      let metadata = try? await AudioLibrary.localAsset(url).load(.commonMetadata),
                      !AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtwork).isEmpty
                else { throw Failure.fixtureInvalid }
            }
            guard playback.current == nil, !playback.remoteEnabled,
                  (MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]).isEmpty else { throw Failure.unexpectedSession }

            try write("first-play")
            playback.play(first)
            try await expect(playback, track: first, duration: 18, playing: true)

            try write("first-pause")
            guard playback.remotePause() else { throw Failure.transition }
            try await expect(playback, track: first, duration: 18, playing: false)

            try write("paused-next")
            guard playback.remoteStep(1) else { throw Failure.transition }
            try await expect(playback, track: second, duration: 24, playing: false)

            try write("second-play")
            guard playback.remotePlay() else { throw Failure.transition }
            try await expect(playback, track: second, duration: 24, playing: true)
            try write("pass")
        } catch let failure as Failure {
            try? write(failure.rawValue)
        } catch {
            // Do not serialize NSError (it may contain URLs or metadata).
            try? write(Failure.interrupted.rawValue)
        }
    }

    private static func expect(_ playback: Playback, track: URL, duration: Double, playing: Bool) async throws {
        var stableSamples = 0
        var observed = false
        for _ in 0..<120 {
            try await Task.sleep(nanoseconds: 75_000_000)
            guard let info = MPNowPlayingInfoCenter.default().nowPlayingInfo,
                  !info.isEmpty else {
                stableSamples = 0
                continue
            }
            observed = true
            // Compare without recording the observed values, even on a regression.
            guard info[MPMediaItemPropertyTitle] as? String == "Local audio",
                  Set(info.keys).isSubset(of: allowedKeys) else { throw Failure.nonGeneric }
            let length = (info[MPMediaItemPropertyPlaybackDuration] as? NSNumber)?.doubleValue ?? .nan
            let rate = (info[MPNowPlayingInfoPropertyPlaybackRate] as? NSNumber)?.doubleValue ?? .nan
            let elapsed = (info[MPNowPlayingInfoPropertyElapsedPlaybackTime] as? NSNumber)?.doubleValue ?? .nan
            let expectedRate = playing ? 1.0 : 0.0
            if playback.current == track, playback.remoteEnabled, playback.playing == playing,
               abs(length - duration) < 0.25, abs(rate - expectedRate) < 0.01,
               elapsed.isFinite, elapsed >= 0, elapsed <= length {
                stableSamples += 1
                if stableSamples == 14 { return }
            } else {
                stableSamples = 0
            }
        }
        // Missing MediaPlayer data never passes by substituting in-app state or a stub.
        throw observed ? Failure.transition : Failure.unavailable
    }

    private static func write(_ stage: String) throws {
        try Data((stage + "\n").utf8).write(to: marker, options: .atomic)
    }
}
#endif
