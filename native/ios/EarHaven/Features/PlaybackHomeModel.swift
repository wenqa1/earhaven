import Combine
import EarHavenDomain
import Foundation

@MainActor
final class PlaybackHomeModel: ObservableObject {
    @Published private(set) var state = PlaybackState()
    @Published private(set) var tracks: [PlaybackTrack] = []
    @Published private(set) var isImporting = false
    @Published private(set) var libraryMessage: String?
    private let session: any PlaybackSession
    private let loadTracks: @Sendable () async throws -> [PlaybackTrack]
    private let importAudio: @Sendable (URL) async throws -> Void
    private let lastLocation: @MainActor () -> String?
    private var didStart = false

    init(
        session: any PlaybackSession,
        loadTracks: @escaping @Sendable () async throws -> [PlaybackTrack],
        importAudio: @escaping @Sendable (URL) async throws -> Void,
        lastLocation: @escaping @MainActor () -> String?
    ) {
        self.session = session
        self.loadTracks = loadTracks
        self.importAudio = importAudio
        self.lastLocation = lastLocation
    }

    func observe() async {
        for await snapshot in await session.observeState() {
            state = snapshot
        }
    }

    func start() async {
        guard !didStart else { return }
        didStart = true
        await refreshTracks()
        if let location = lastLocation(), let index = tracks.firstIndex(where: { $0.location.id == location }) {
            await send(.loadQueue(tracks, startAt: index, play: false))
        }
    }

    func importFiles(_ result: Result<[URL], Error>) async {
        guard !isImporting else { return }
        switch result {
        case .failure:
            libraryMessage = "无法读取所选文件。"
        case .success(let files):
            guard !files.isEmpty else { return }
            isImporting = true
            libraryMessage = nil
            defer { isImporting = false }
            var failed = 0
            for file in files {
                do { try await importAudio(file) }
                catch { failed += 1 }
            }
            await refreshTracks()
            if failed > 0 { libraryMessage = "有 \(failed) 个文件无法导入。" }
        }
    }

    func play(_ track: PlaybackTrack) async {
        guard let index = tracks.firstIndex(of: track) else { return }
        await send(.loadQueue(tracks, startAt: index, play: true))
    }

    func send(_ command: PlaybackCommand) async {
        await session.send(command)
    }

    private func refreshTracks() async {
        do { tracks = try await loadTracks() }
        catch { libraryMessage = "无法读取资料库。" }
    }
}
