import EarHavenData
import Foundation
import SwiftUI

@main
@MainActor
struct EarHavenApp: App {
    private let repositories: RepositoryDependencies?
    private let model: PlaybackHomeModel?
    private let playbackSetupMessage: String?

    init() {
        guard let persistent = try? PersistentRepositories() else {
            repositories = nil
            model = nil
            playbackSetupMessage = nil
            return
        }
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
        let library = LocalPlaybackLibrary(
            audio: persistent.audio, locations: persistent.audioLocations,
            covers: persistent.covers, jobs: persistent.importJobs,
            saveImportBatch: { try await persistent.saveImportBatch($0) },
            saveTrack: { try await persistent.saveImportedTrack($0, cover: $1, completedJob: $2) }
        )
        let lastLocationKey = "lastPlaybackLocationID"
        let legacyDeadlineKey = "sleepTimerDeadlineMs"
        let deadlineFile = SleepTimerDeadlineFile(url: URL.applicationSupportDirectory.appendingPathComponent("SleepTimerDeadline"))
        let legacyDeadlineMs = Int64(UserDefaults.standard.integer(forKey: legacyDeadlineKey))
        do {
            let session = try AVPlayerPlaybackSession(
                progress: persistent.playbackProgress,
                sleepTimerDeadlineMs: try? deadlineFile.load(legacyDeadlineMs: legacyDeadlineMs),
                saveSleepTimerDeadline: { deadlineMs in
                    try deadlineFile.save(deadlineMs)
                    UserDefaults.standard.removeObject(forKey: legacyDeadlineKey)
                }
            ) { locationID in
                UserDefaults.standard.set(locationID, forKey: lastLocationKey)
            }
            model = PlaybackHomeModel(
                session: session, library: library,
                lastLocation: { UserDefaults.standard.string(forKey: lastLocationKey) }
            )
            playbackSetupMessage = nil
        } catch {
            model = nil
            playbackSetupMessage = "后台音频暂不可用，请重新打开应用。"
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView(
                model: model,
                playbackSetupMessage: playbackSetupMessage,
                storageSetupMessage: repositories == nil ? "无法打开本地资料库，请重新打开应用。" : nil
            )
            .environment(\.repositories, repositories)
        }
    }
}
