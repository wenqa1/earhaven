import AVFAudio
import EarHavenData
import EarHavenDomain
import SwiftUI

@main
struct EarHavenApp: App {
    private let repositories = RepositoryDependencies(
        audio: InMemoryRepository<AudioItem>(),
        creators: InMemoryRepository<Creator>(),
        tags: InMemoryRepository<Tag>(),
        playlists: InMemoryRepository<Playlist>(),
        playbackProgress: InMemoryRepository<PlaybackProgress>(),
        covers: InMemoryRepository<Cover>(),
        importJobs: InMemoryRepository<ImportJob>(),
        mediaSources: InMemoryRepository<MediaSource>(),
        settings: InMemorySettingsRepository(),
        themes: InMemoryRepository<Theme>()
    )
    private let playbackSetupMessage: String?

    init() {
        do {
            try AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
            playbackSetupMessage = nil
        } catch {
            playbackSetupMessage = "后台音频暂不可用，请重新打开应用。"
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView(playbackSetupMessage: playbackSetupMessage)
                .environment(\.repositories, repositories)
        }
    }
}
