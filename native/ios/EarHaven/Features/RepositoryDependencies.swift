import EarHavenDomain
import SwiftUI

struct RepositoryDependencies: Sendable {
    let audio: any AudioRepository
    let audioLocations: any AudioLocationRepository
    let creators: any CreatorRepository
    let tags: any TagRepository
    let playlists: any PlaylistRepository
    let playbackProgress: any PlaybackProgressRepository
    let covers: any CoverRepository
    let importJobs: any ImportJobRepository
    let mediaSources: any MediaSourceRepository
    let settings: any SettingsRepository
    let themes: any ThemeRepository
}

private struct RepositoryDependenciesKey: EnvironmentKey {
    static let defaultValue: RepositoryDependencies? = nil
}

extension EnvironmentValues {
    var repositories: RepositoryDependencies? {
        get { self[RepositoryDependenciesKey.self] }
        set { self[RepositoryDependenciesKey.self] = newValue }
    }
}
