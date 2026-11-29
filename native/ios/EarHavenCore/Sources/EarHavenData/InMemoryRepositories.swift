import EarHavenDomain

public actor InMemoryRepository<Record: Identifiable & Sendable>: Repository where Record.ID == String {
    private var records: [String: Record] = [:]

    public init() {}

    public func get(id: String) -> Record? {
        records[id]
    }

    public func list() -> [Record] {
        records.values.sorted { $0.id < $1.id }
    }

    public func save(_ record: Record) {
        records[record.id] = record
    }

    public func remove(id: String) {
        records.removeValue(forKey: id)
    }
}

extension InMemoryRepository: AudioRepository where Record == AudioItem {}
extension InMemoryRepository: CreatorRepository where Record == Creator {}
extension InMemoryRepository: TagRepository where Record == Tag {}
extension InMemoryRepository: PlaylistRepository where Record == Playlist {}
extension InMemoryRepository: PlaybackProgressRepository where Record == PlaybackProgress {}
extension InMemoryRepository: CoverRepository where Record == Cover {}
extension InMemoryRepository: ImportJobRepository where Record == ImportJob {}
extension InMemoryRepository: MediaSourceRepository where Record == MediaSource {}
extension InMemoryRepository: ThemeRepository where Record == Theme {}

public actor InMemorySettingsRepository: SettingsRepository {
    private var settings = Settings()

    public init() {}

    public func get() -> Settings {
        settings
    }

    public func save(_ settings: Settings) {
        self.settings = settings
    }
}
