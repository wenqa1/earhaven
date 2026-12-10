import EarHavenDomain

public actor InMemoryRepository<Record: Identifiable & Sendable>: Repository where Record.ID == String {
    private var records: [String: Record] = [:]
    private var audioIDsByTag: [String: Set<String>] = [:]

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
        audioIDsByTag.removeValue(forKey: id)
    }
}

extension InMemoryRepository: AudioRepository where Record == AudioItem {}
extension InMemoryRepository: AudioLocationRepository where Record == AudioLocation {}
extension InMemoryRepository: CreatorRepository where Record == Creator {}
extension InMemoryRepository: TagRepository where Record == Tag {
    public func tags(forAudioID audioID: String) -> [Tag] {
        list().filter { audioIDsByTag[$0.id]?.contains(audioID) == true }
    }

    public func attach(tagID: String, toAudioID audioID: String) throws {
        guard records[tagID] != nil else { throw LibraryStoreError.missingRecord(.tag, tagID) }
        audioIDsByTag[tagID, default: []].insert(audioID)
    }

    public func detach(tagID: String, fromAudioID audioID: String) {
        audioIDsByTag[tagID]?.remove(audioID)
    }

    public func merge(sourceID: String, into targetID: String) throws {
        guard records[sourceID] != nil else { throw LibraryStoreError.missingRecord(.tag, sourceID) }
        guard records[targetID] != nil else { throw LibraryStoreError.missingRecord(.tag, targetID) }
        guard sourceID != targetID else { return }
        audioIDsByTag[targetID, default: []].formUnion(audioIDsByTag[sourceID] ?? [])
        remove(id: sourceID)
    }
}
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
