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
    private enum Failure: Error { case mismatch }

    private static func write(_ value: String) throws {
        try Data(value.utf8).write(to: tmp.appendingPathComponent("qa-language"), options: .atomic)
    }

    private static func wait(_ condition: () -> Bool) async throws {
        for _ in 0..<200 {
            if condition() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw Failure.mismatch
    }

    static func run(_ binding: Binding<InterfaceLanguage>, playback: Playback,
                    large: Bool, scroll: ScrollViewProxy) async {
        guard !started else { return }
        started = true
        let fallback = ProcessInfo.processInfo.arguments.contains("--qa-fallback")
        var step = "system"
        do {
            try await wait { !playback.loading && inherited != nil && UIApplication.shared.applicationState == .active }
            guard let inherited, observed == inherited, binding.wrappedValue == .system,
                  large == fallback, playback.current == nil, playback.tracks.count == 1,
                  let file = playback.tracks.first, file.lastPathComponent == "QA-Locale.wav",
                  let preferred = Bundle.main.preferredLocalizations.first else { throw Failure.mismatch }
            if fallback {
                guard Locale.preferredLanguages.first?.hasPrefix("fr") == true,
                      ["en", "en-US"].contains(preferred),
                      Bundle.main.localizedString(forKey: "settings.palette", value: nil, table: nil) == "Color"
                else { throw Failure.mismatch }
            } else {
                guard preferred == "en-GB",
                      Bundle.main.localizedString(forKey: "settings.palette", value: nil, table: nil) == "Colour"
                else { throw Failure.mismatch }
            }

            step = "audio"
            playback.play(file)
            try await wait { playback.playing && playback.remoteRate > 0 && playback.elapsed > 0 }
            var interrupted = false
            let token = playback.$playing.sink { if !$0 { interrupted = true } }
            defer { token.cancel(); playback.pause() }
            let cases: [(InterfaceLanguage, String?, String)] = fallback
                ? [(.system, nil, "fallback-ax"), (.korean, "ko", "ko-ax"), (.system, nil, "restore-ax")]
                : [(.simplifiedChinese, "zh-Hans", "zh-Hans"), (.english, "en-US", "en-US"),
                   (.britishEnglish, "en-GB", "en-GB"), (.japanese, "ja", "ja"),
                   (.korean, "ko", "ko"), (.system, nil, "system-GB")]
            for (choice, code, label) in cases {
                step = label
                let start = playback.elapsed
                binding.wrappedValue = choice
                let target = code.map { Locale(identifier: $0) } ?? inherited
                try await wait {
                    binding.wrappedValue == choice && observed?.identifier == target.identifier &&
                        playback.elapsed >= start + 0.35
                }
                if choice != .system && UserDefaults.standard.string(forKey: "appearance.language") != choice.rawValue {
                    throw Failure.mismatch
                }
                scroll.scrollTo("qa-picker", anchor: .bottom)
                try await Task.sleep(nanoseconds: 400_000_000)
                try write(label)
                let ack = tmp.appendingPathComponent("qa-locale-ack-" + label)
                try await wait { FileManager.default.fileExists(atPath: ack.path) }
                guard !interrupted, playback.current == file, playback.upcoming.isEmpty,
                      playback.playing, playback.remoteRate > 0, observed?.identifier == target.identifier
                else { throw Failure.mismatch }
            }
            try write("pass")
        } catch {
            try? write("fail-" + step)
        }
    }
}
#endif
