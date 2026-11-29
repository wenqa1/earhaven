import AVFAudio
import EarHavenData
import SwiftUI

@main
struct EarHavenApp: App {
    private let repositories: RepositoryDependencies?
    private let playbackSetupMessage: String?

    init() {
        do {
            let persistent = try PersistentRepositories()
            repositories = RepositoryDependencies(
                audio: persistent.audio,
                audioLocations: persistent.audioLocations,
                creators: persistent.creators,
                tags: persistent.tags,
                playlists: persistent.playlists,
                playbackProgress: persistent.playbackProgress,
                covers: persistent.covers,
                importJobs: persistent.importJobs,
                mediaSources: persistent.mediaSources,
                settings: persistent.settings,
                themes: persistent.themes
            )
        } catch {
            repositories = nil
        }

        do {
            try AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
            playbackSetupMessage = nil
        } catch {
            playbackSetupMessage = "后台音频暂不可用，请重新打开应用。"
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView(
                playbackSetupMessage: playbackSetupMessage,
                storageSetupMessage: repositories == nil ? "无法打开本地资料库，请重新打开应用。" : nil
            )
            .environment(\.repositories, repositories)
        }
    }
}
