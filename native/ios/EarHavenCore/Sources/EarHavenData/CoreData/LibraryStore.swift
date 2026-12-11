import CoreData
import EarHavenDomain
import Foundation

enum LibraryStoreError: Error, Equatable {
    case invalidID(String)
    case missingRecord(LibraryEntity, String)
    case invalidValue(String)
    case duplicateDedupeKey
    case duplicateLocalPath
    case locationOwnerCannotChange
    case protectedCreator
    case unsupportedSchema
}

// All reads and writes are confined to the private context queue. Repositories only return values.
final class LibraryStore: @unchecked Sendable {
    private let context = NSManagedObjectContext(concurrencyType: .privateQueueConcurrencyType)

    static func defaultURL() throws -> URL {
        try FileManager.default.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        ).appendingPathComponent("EarHaven.sqlite")
    }

    // V1 is the first persistent iOS schema. Register frozen source models here for future releases.
    init(
        url: URL,
        model: NSManagedObjectModel = LibrarySchema.version1(),
        previousModels: [NSManagedObjectModel] = []
    ) throws {
        let coordinator = NSPersistentStoreCoordinator(managedObjectModel: model)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Self.migrateIfNeeded(url: url, coordinator: coordinator, previousModels: previousModels)
        try coordinator.addPersistentStore(
            ofType: NSSQLiteStoreType,
            configurationName: nil,
            at: url,
            options: [NSMigratePersistentStoresAutomaticallyOption: false]
        )
        try context.performAndWait { [self] in
            context.persistentStoreCoordinator = coordinator
            let id = try libraryUUID(Creator.uncategorizedID)
            if try context.find(.creator, uuid: id) == nil {
                let creator = context.insert(.creator, uuid: id, now: Date())
                creator.setValue("未归类", forKey: "name")
                try context.save()
            }
            context.reset()
        }
    }

    func read<Value: Sendable>(
        _ action: @escaping @Sendable (NSManagedObjectContext) throws -> Value
    ) async throws -> Value {
        try await context.perform { [self] in
            defer { context.reset() }
            return try action(context)
        }
    }

    func write(_ action: @escaping @Sendable (NSManagedObjectContext) throws -> Void) async throws {
        try await context.perform { [self] in
            defer { context.reset() }
            try action(context)
            if context.hasChanges {
                try context.save()
            }
        }
    }

    private static func migrateIfNeeded(
        url: URL,
        coordinator: NSPersistentStoreCoordinator,
        previousModels: [NSManagedObjectModel]
    ) throws {
        let files = FileManager.default
        guard files.fileExists(atPath: url.path) else { return }
        let readOnly = [NSReadOnlyPersistentStoreOption: true]
        let metadata = try NSPersistentStoreCoordinator.metadataForPersistentStore(
            ofType: NSSQLiteStoreType, at: url, options: readOnly
        )
        let destination = coordinator.managedObjectModel
        if destination.isConfiguration(withName: nil, compatibleWithStoreMetadata: metadata) { return }
        guard let source = previousModels.first(where: {
            $0.isConfiguration(withName: nil, compatibleWithStoreMetadata: metadata)
        }) else {
            throw LibraryStoreError.unsupportedSchema
        }

        let mapping = try NSMappingModel.inferredMappingModel(forSourceModel: source, destinationModel: destination)
        let staging = url.deletingLastPathComponent().appendingPathComponent(".migration-\(UUID().uuidString)", isDirectory: true)
        let migratedURL = staging.appendingPathComponent(url.lastPathComponent)
        try files.createDirectory(at: staging, withIntermediateDirectories: false)
        do {
            let migration = NSMigrationManager(sourceModel: source, destinationModel: destination)
            try migration.migrateStore(
                from: url, sourceType: NSSQLiteStoreType, options: readOnly, with: mapping,
                toDestinationURL: migratedURL, destinationType: NSSQLiteStoreType, destinationOptions: nil
            )
        } catch {
            try? files.removeItem(at: staging)
            throw error
        }
        // Keep the complete staging copy if replacing the original fails.
        try coordinator.replacePersistentStore(at: url, withPersistentStoreFrom: migratedURL, ofType: NSSQLiteStoreType)
        try? files.removeItem(at: staging)
    }
}

func libraryUUID(_ id: String) throws -> UUID {
    guard let uuid = UUID(uuidString: id) else { throw LibraryStoreError.invalidID(id) }
    return uuid
}

extension NSManagedObjectContext {
    func find(_ entity: LibraryEntity, uuid: UUID) throws -> NSManagedObject? {
        let request = NSFetchRequest<NSManagedObject>(entityName: entity.rawValue)
        request.predicate = NSPredicate(format: "id == %@", argumentArray: [uuid as NSUUID])
        request.fetchLimit = 1
        return try fetch(request).first
    }

    func require(_ entity: LibraryEntity, id: String) throws -> NSManagedObject {
        guard let row = try find(entity, uuid: libraryUUID(id)) else {
            throw LibraryStoreError.missingRecord(entity, id)
        }
        return row
    }

    func insert(_ entity: LibraryEntity, uuid: UUID, now: Date) -> NSManagedObject {
        let row = NSEntityDescription.insertNewObject(forEntityName: entity.rawValue, into: self)
        row.setValue(uuid, forKey: "id")
        row.setValue(now, forKey: "createdAt")
        row.setValue(now, forKey: "updatedAt")
        return row
    }

    func upsert(_ entity: LibraryEntity, id: String, now: Date) throws -> NSManagedObject {
        let uuid = try libraryUUID(id)
        let row = try find(entity, uuid: uuid) ?? insert(entity, uuid: uuid, now: now)
        row.setValue(now, forKey: "updatedAt")
        return row
    }
}

extension NSManagedObject {
    func identifier() throws -> String {
        try required("id", as: UUID.self).uuidString
    }

    func required<Value>(_ key: String, as type: Value.Type = Value.self) throws -> Value {
        guard let value = value(forKey: key) as? Value else { throw LibraryStoreError.invalidValue(key) }
        return value
    }

    func many(_ key: String) -> Set<NSManagedObject> {
        value(forKey: key) as? Set<NSManagedObject> ?? []
    }
}
