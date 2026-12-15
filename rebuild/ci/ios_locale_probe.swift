// Appended only to a throwaway copy of Appearance.swift by ios_locale_smoke.py.
// Drive the actual menu's binding, not taps. Verify the inherited SwiftUI locale
// separately from the bundle's resource selection for an unsupported language.
#if DEBUG && targetEnvironment(simulator)
import Combine
import UIKit

@MainActor enum LocaleProbe {
    static var inherited: Locale?
    static var observed: Locale?
    static var started = false
    private static let tmp = FileManager.default.temporaryDirectory
    private enum Failure: String, Error {
        case startup, baseline, resources, start, locale, progress, preference
        case ack, interruption, identity, regression, io
    }

    private static func write(_ value: String) throws {
        try Data(value.utf8).write(to: tmp.appendingPathComponent("qa-language"), options: .atomic)
    }

    private static func wait(_ failure: @autoclosure () -> Failure, ticks: Int = 200,
                             _ condition: () -> Bool) async throws {
        for _ in 0..<ticks {
            if condition() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw failure()
    }

    static func run(_ binding: Binding<InterfaceLanguage>, playback: Playback,
                    large: Bool, scroll: ScrollViewProxy) async {
        guard !started else { return }
        started = true
        let fallback = ProcessInfo.processInfo.arguments.contains("--qa-fallback")
        var step = "system"
        do {
            try await wait(.startup) {
                !playback.loading && inherited != nil && UIApplication.shared.applicationState == .active
            }
            guard let inherited, observed == inherited, binding.wrappedValue == .system,
                  large == fallback, playback.current == nil, playback.tracks.count == 1,
                  let file = playback.tracks.first, file.lastPathComponent == "QA-Locale.wav",
                  let preferred = Bundle.main.preferredLocalizations.first else { throw Failure.baseline }
            if fallback {
                guard Locale.preferredLanguages.first?.hasPrefix("fr") == true,
                      ["en", "en-US"].contains(preferred),
                      Bundle.main.localizedString(forKey: "settings.palette", value: nil, table: nil) == "Color"
                else { throw Failure.resources }
            } else {
                guard preferred == "en-GB",
                      Bundle.main.localizedString(forKey: "settings.palette", value: nil, table: nil) == "Colour"
                else { throw Failure.resources }
            }

            step = "audio"
            playback.play(file)
            try await wait(.start) {
                playback.playing && playback.remoteRate > 0 && playback.elapsed > 0
            }
            // Playback's selection UUID applies to WAV as well as video.
            guard let generation = playback.movieSurfaceID else { throw Failure.identity }
            var interrupted = false
            let token = playback.$playing.sink { if !$0 { interrupted = true } }
            defer { token.cancel(); playback.pause() }
            let cases: [(InterfaceLanguage, String?, String)] = fallback
                ? [(.system, nil, "fallback-ax"), (.korean, "ko", "ko-ax"), (.system, nil, "restore-ax")]
                : [(.simplifiedChinese, "zh-Hans", "zh-Hans"), (.traditionalChinese, "zh-Hant", "zh-Hant"),
                   (.english, "en-US", "en-US"),
                   (.britishEnglish, "en-GB", "en-GB"), (.japanese, "ja", "ja"),
                   (.korean, "ko", "ko"), (.system, nil, "system-GB")]
            for (choice, code, label) in cases {
                step = label
                let start = playback.elapsed
                binding.wrappedValue = choice
                let target = code.map { Locale(identifier: $0) } ?? inherited
                let localeMatches = {
                    binding.wrappedValue == choice && observed?.identifier == target.identifier
                }
                try await wait(.locale, localeMatches)
                try await wait(.progress) { playback.elapsed >= start + 0.35 }
                guard localeMatches() else { throw Failure.locale }
                if choice != .system && UserDefaults.standard.string(forKey: "appearance.language") != choice.rawValue {
                    throw Failure.preference
                }
                let requireContinuity = {
                    guard !interrupted, playback.playing, playback.remoteRate > 0
                    else { throw Failure.interruption }
                    guard playback.movieSurfaceID == generation, playback.current == file, playback.upcoming.isEmpty
                    else { throw Failure.identity }
                    guard playback.elapsed >= start + 0.35, localeMatches()
                    else { throw Failure.regression }
                }
                try requireContinuity()
                scroll.scrollTo("qa-picker", anchor: .bottom)
                try await Task.sleep(nanoseconds: 400_000_000)
                try write(label)
                let ack = tmp.appendingPathComponent("qa-locale-ack-" + label)
                // The host screenshot allows up to 30s. Leave time to publish
                // its ACK after the file has been written.
                try await wait(.ack, ticks: 400) { FileManager.default.fileExists(atPath: ack.path) }
                try requireContinuity()
            }
            try write("pass")
        } catch {
            let reason = (error as? Failure) ?? .io
            try? write("fail-" + step + ":" + reason.rawValue)
        }
    }
}
#endif
