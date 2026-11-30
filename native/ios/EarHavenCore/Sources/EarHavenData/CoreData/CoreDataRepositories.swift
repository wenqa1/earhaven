import CoreData
import EarHavenDomain
import Foundation

public struct PersistentRepositories: Sendable {
    private let store: LibraryStore
    public let audio: any AudioRepository
    public let audioLocations: any AudioLocationRepository
    public let creators: any CreatorRepository
    public let tags: any TagRepository
    public let playlists: any PlaylistRepository
    public let playbackProgress: any PlaybackProgressRepository
    public let covers: any CoverRepository
    public let importJobs: any ImportJobRepository
    public let mediaSources: any MediaSourceRepository
    public let settings: any SettingsRepository
    public let themes: any ThemeRepository

    public init() throws {
        self.init(store: try LibraryStore(url: LibraryStore.defaultURL()))
    }

    init(store: LibraryStore) {
        self.store = store
        audio = CoreDataRepository<AudioItem>(store: store)
        audioLocations = CoreDataRepository<AudioLocation>(store: store)
        creators = CoreDataRepository<Creator>(store: store)
        tags = CoreDataRepository<Tag>(store: store)
        playlists = CoreDataRepository<Playlist>(store: store)
        playbackProgress = CoreDataRepository<PlaybackProgress>(store: store)
        covers = CoreDataRepository<Cover>(store: store)
        importJobs = CoreDataRepository<ImportJob>(store: store)
        mediaSources = CoreDataRepository<MediaSource>(store: store)
        settings = CoreDataSettingsRepository(store: store)
        themes = CoreDataRepository<Theme>(store: store)
    }

    public func saveImportBatch(_ jobs: [ImportJob]) async throws {
        try await store.write { context in
            let now = Date()
            for job in jobs { try context.persist(job, now: now) }
        }
    }

    public func saveImportedTrack(
        _ track: PlaybackTrack, cover: Cover? = nil, completedJob: ImportJob? = nil
    ) async throws {
        let audioID = try libraryUUID(track.audio.id)
        guard try audioID == libraryUUID(track.location.audioID) else {
            throw LibraryStoreError.invalidValue("AudioLocation.audioID")
        }
        if let cover, try libraryUUID(cover.audioID) != audioID {
            throw LibraryStoreError.invalidValue("Cover.audioID")
        }
        if let completedJob, completedJob.stage != .done || completedJob.id != track.audio.id {
            throw LibraryStoreError.invalidValue("ImportJob completion")
        }
        try await store.write { context in
            let now = Date()
            try context.persist(track.audio, now: now)
            try context.persist(track.location, now: now)
            if let cover { try context.persist(cover, now: now) }
            if let completedJob { try context.persist(completedJob, now: now) }
        }
    }
}

protocol CoreDataRecord: Identifiable, Sendable where ID == String {
    static var entity: LibraryEntity { get }
    static func read(_ row: NSManagedObject) throws -> Self
    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws
    static func remove(_ row: NSManagedObject, in context: NSManagedObjectContext) throws
}

extension CoreDataRecord {
    static func remove(_ row: NSManagedObject, in context: NSManagedObjectContext) throws {
        context.delete(row)
    }
}

struct CoreDataRepository<Record: CoreDataRecord>: Repository {
    let store: LibraryStore

    func get(id: String) async throws -> Record? {
        try await store.read { context in
            try context.find(Record.entity, uuid: libraryUUID(id)).map(Record.read)
        }
    }

    func list() async throws -> [Record] {
        try await store.read { context in
            let request = NSFetchRequest<NSManagedObject>(entityName: Record.entity.rawValue)
            return try context.fetch(request).map(Record.read).sorted { $0.id < $1.id }
        }
    }

    func save(_ record: Record) async throws {
        try await store.write { context in
            try context.persist(record, now: Date())
        }
    }

    func remove(id: String) async throws {
        try await store.write { context in
            if let row = try context.find(Record.entity, uuid: libraryUUID(id)) {
                try Record.remove(row, in: context)
            }
        }
    }
}

extension CoreDataRepository: AudioRepository where Record == AudioItem {}
extension CoreDataRepository: AudioLocationRepository where Record == AudioLocation {}
extension CoreDataRepository: CreatorRepository where Record == Creator {}
extension CoreDataRepository: PlaylistRepository where Record == Playlist {}
extension CoreDataRepository: PlaybackProgressRepository where Record == PlaybackProgress {}
extension CoreDataRepository: CoverRepository where Record == Cover {}
extension CoreDataRepository: ImportJobRepository where Record == ImportJob {}
extension CoreDataRepository: MediaSourceRepository where Record == MediaSource {}
extension CoreDataRepository: ThemeRepository where Record == Theme {}

extension CoreDataRepository: TagRepository where Record == Tag {
    func tags(forAudioID audioID: String) async throws -> [Tag] {
        try await store.read { context in
            let audio = try context.require(.audio, id: audioID)
            return try audio.many("audioTags").map { link in
                try Tag.read(link.required("tag"))
            }.sorted { $0.id < $1.id }
        }
    }

    func attach(tagID: String, toAudioID audioID: String) async throws {
        try await store.write { context in
            let audio = try context.require(.audio, id: audioID)
            let tag = try context.require(.tag, id: tagID)
            if audio.many("audioTags").contains(where: { $0.value(forKey: "tag") as? NSManagedObject == tag }) {
                return
            }
            let link = context.insert(.audioTag, uuid: UUID(), now: Date())
            link.setValue(audio, forKey: "audio")
            link.setValue(tag, forKey: "tag")
        }
    }

    func detach(tagID: String, fromAudioID audioID: String) async throws {
        try await store.write { context in
            let audio = try context.require(.audio, id: audioID)
            guard let tag = try context.find(.tag, uuid: libraryUUID(tagID)) else { return }
            for link in audio.many("audioTags") where link.value(forKey: "tag") as? NSManagedObject == tag {
                context.delete(link)
            }
        }
    }

    func merge(sourceID: String, into targetID: String) async throws {
        try await store.write { context in
            let source = try context.require(.tag, id: sourceID)
            let target = try context.require(.tag, id: targetID)
            guard source != target else { return }

            var targetAudio = Set(try target.many("audioTags").map { try $0.required("audio", as: NSManagedObject.self) })
            let now = Date()
            for link in source.many("audioTags") {
                let audio = try link.required("audio", as: NSManagedObject.self)
                if targetAudio.insert(audio).inserted {
                    link.setValue(target, forKey: "tag")
                    link.setValue(now, forKey: "updatedAt")
                } else {
                    context.delete(link)
                }
            }
            target.setValue(now, forKey: "updatedAt")
            context.delete(source)
        }
    }
}

private struct CoreDataSettingsRepository: SettingsRepository {
    private static let settingsID = "00000000-0000-0000-0000-000000000002"
    let store: LibraryStore

    func get() async throws -> Settings {
        try await store.read { context in
            let row = try context.find(.sleepSettings, uuid: libraryUUID(Self.settingsID))
            return Settings(defaultSleepMinutes: row?.value(forKey: "defaultSleepMinutes") as? Int)
        }
    }

    func save(_ settings: Settings) async throws {
        try await store.write { context in
            let row = try context.upsert(.sleepSettings, id: Self.settingsID, now: Date())
            row.setValue(settings.defaultSleepMinutes, forKey: "defaultSleepMinutes")
        }
    }
}

private extension NSManagedObjectContext {
    func persist<Record: CoreDataRecord>(_ record: Record, now: Date) throws {
        let row = try upsert(Record.entity, id: record.id, now: now)
        try record.write(to: row, in: self, now: now)
    }
}
