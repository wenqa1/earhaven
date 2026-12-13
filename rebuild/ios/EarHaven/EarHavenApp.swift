import SwiftUI

@main
@MainActor
struct EarHavenApp: App {
    @StateObject private var playback = Playback()
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.language") private var language: InterfaceLanguage = .system
    @Environment(\.scenePhase) private var phase
    @Environment(\.locale) private var locale
    @Environment(\.colorScheme) private var scheme

    var body: some Scene {
        WindowGroup {
            ListeningRoom()
                .environmentObject(playback)
                .environment(\.locale, language.resolved(fallback: locale))
                .tint(palette.accent(in: scheme))
                .task { await playback.openLibrary() }
                .onChange(of: phase) { value in
                    // Do not resume or advance on return from an interruption.
                    if value != .active { playback.pause() }
                }
        }
    }
}
