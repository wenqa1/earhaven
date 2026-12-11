import CoreData
import EarHavenDomain
import Foundation

extension Creator: CoreDataRecord {
    static let entity = LibraryEntity.creator

    static func read(_ row: NSManagedObject) throws -> Creator {
        try Creator(id: row.identifier(), name: row.required("name"))
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        guard try row.identifier() != Self.uncategorizedID else { throw LibraryStoreError.protectedCreator }
        row.setValue(name, forKey: "name")
    }

    static func remove(_ row: NSManagedObject, in context: NSManagedObjectContext) throws {
        guard try row.identifier() != Creator.uncategorizedID else { throw LibraryStoreError.protectedCreator }
        let uncategorized = try context.require(.creator, id: Creator.uncategorizedID)
        let now = Date()
        for audio in row.many("audioItems") {
            audio.setValue(uncategorized, forKey: "creator")
            audio.setValue(now, forKey: "updatedAt")
        }
        context.delete(row)
    }
}

extension AudioItem: CoreDataRecord {
    static let entity = LibraryEntity.audio

    static func read(_ row: NSManagedObject) throws -> AudioItem {
        try AudioItem(
            id: row.identifier(),
            title: row.required("title"),
            creatorID: row.relatedID("creator"),
            durationMs: row.value(forKey: "durationMs") as? Int64,
            origin: row.rawValue("origin"),
            dedupeKey: row.value(forKey: "dedupeKey") as? String,
            coverMode: row.rawValue("coverMode")
        )
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        if let durationMs, durationMs < 0 { throw LibraryStoreError.invalidValue("durationMs") }
        if let dedupeKey, !dedupeKey.isEmpty {
            let request = NSFetchRequest<NSManagedObject>(entityName: Self.entity.rawValue)
            request.predicate = NSPredicate(format: "dedupeKey == %@", argumentArray: [dedupeKey])
            request.fetchLimit = 2
            if try context.fetch(request).contains(where: { $0 != row }) {
                throw LibraryStoreError.duplicateDedupeKey
            }
        }
        let selectedCover = row.many("covers").first { $0.value(forKey: "isSelected") as? Bool == true }
        let effectiveCoverMode = try selectedCover?.rawValue("kind") ?? coverMode
        row.setValue(title, forKey: "title")
        row.setValue(try context.require(.creator, id: creatorID), forKey: "creator")
        row.setValue(durationMs, forKey: "durationMs")
        row.setValue(origin.rawValue, forKey: "origin")
        row.setValue(dedupeKey, forKey: "dedupeKey")
        row.setValue(effectiveCoverMode.rawValue, forKey: "coverMode")
    }
}

extension AudioLocation: CoreDataRecord {
    static let entity = LibraryEntity.audioLocation

    static func read(_ row: NSManagedObject) throws -> AudioLocation {
        let address: AudioLocationAddress
        if let path = row.value(forKey: "localPath") as? String {
            address = .local(path: path)
        } else {
            address = try .webDAV(url: row.required("webDAVURL"), sourceID: row.relatedID("source"))
        }
        return try AudioLocation(
            id: row.identifier(), audioID: row.relatedID("audio"), address: address,
            isAvailable: row.required("isAvailable")
        )
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        let audio = try context.require(.audio, id: audioID)
        if let currentAudio = row.value(forKey: "audio") as? NSManagedObject, currentAudio != audio {
            throw LibraryStoreError.locationOwnerCannotChange
        }
        switch address {
        case .local(let path):
            guard !path.isEmpty else { throw LibraryStoreError.invalidValue("localPath") }
            if audio.many("locations").contains(where: { $0 != row && $0.value(forKey: "localPath") as? String == path }) {
                throw LibraryStoreError.duplicateLocalPath
            }
            row.setValue(path, forKey: "localPath")
            row.setValue(nil, forKey: "webDAVURL")
            row.setValue(nil, forKey: "source")
        case .webDAV(let url, let sourceID):
            try validateWebDAVURL(url)
            row.setValue(nil, forKey: "localPath")
            row.setValue(url, forKey: "webDAVURL")
            row.setValue(try context.require(.mediaSource, id: sourceID), forKey: "source")
        }
        row.setValue(audio, forKey: "audio")
        row.setValue(isAvailable, forKey: "isAvailable")
    }
}

extension Tag: CoreDataRecord {
    static let entity = LibraryEntity.tag

    static func read(_ row: NSManagedObject) throws -> Tag {
        try Tag(id: row.identifier(), name: row.required("name"))
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        row.setValue(name, forKey: "name")
    }
}

extension Playlist: CoreDataRecord {
    static let entity = LibraryEntity.playlist

    static func read(_ row: NSManagedObject) throws -> Playlist {
        let entries = try row.many("entries").map { entry in
            try PlaylistEntry(id: entry.identifier(), audioID: entry.relatedID("audio"), position: entry.required("position"))
        }
        return try Playlist(id: row.identifier(), name: row.required("name"), entries: entries)
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        row.setValue(name, forKey: "name")
        let current = try Dictionary(uniqueKeysWithValues: row.many("entries").map { (try $0.identifier(), $0) })
        var entryIDs = Set<String>()
        var positions = Set<Int>()
        for entry in entries {
            let uuid = try libraryUUID(entry.id)
            guard entry.position >= 0, positions.insert(entry.position).inserted,
                  entryIDs.insert(uuid.uuidString).inserted else {
                throw LibraryStoreError.invalidValue("PlaylistEntry")
            }

            let entryRow: NSManagedObject
            if let existing = current[uuid.uuidString] {
                entryRow = existing
            } else {
                guard try context.find(.playlistEntry, uuid: uuid) == nil else {
                    throw LibraryStoreError.invalidValue("PlaylistEntry.id")
                }
                entryRow = context.insert(.playlistEntry, uuid: uuid, now: now)
                entryRow.setValue(row, forKey: "playlist")
            }
            entryRow.setValue(try context.require(.audio, id: entry.audioID), forKey: "audio")
            entryRow.setValue(entry.position, forKey: "position")
            entryRow.setValue(now, forKey: "updatedAt")
        }
        for (id, entry) in current where !entryIDs.contains(id) {
            context.delete(entry)
        }
    }
}

extension PlaybackProgress: CoreDataRecord {
    static let entity = LibraryEntity.playbackProgress

    static func read(_ row: NSManagedObject) throws -> PlaybackProgress {
        try PlaybackProgress(audioLocationID: row.relatedID("location"), positionMs: row.required("positionMs"))
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        guard positionMs >= 0 else { throw LibraryStoreError.invalidValue("positionMs") }
        row.setValue(try context.require(.audioLocation, id: audioLocationID), forKey: "location")
        row.setValue(positionMs, forKey: "positionMs")
    }
}

extension Cover: CoreDataRecord {
    static let entity = LibraryEntity.cover

    static func read(_ row: NSManagedObject) throws -> Cover {
        try Cover(
            id: row.identifier(), audioID: row.relatedID("audio"), kind: row.rawValue("kind"),
            imagePath: row.value(forKey: "imagePath") as? String,
            framePositionMs: row.value(forKey: "framePositionMs") as? Int64, isSelected: row.required("isSelected")
        )
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        if let framePositionMs, framePositionMs < 0 { throw LibraryStoreError.invalidValue("framePositionMs") }
        let audio = try context.require(.audio, id: audioID)
        if row.value(forKey: "isSelected") as? Bool == true,
           let previousAudio = row.value(forKey: "audio") as? NSManagedObject,
           !isSelected || previousAudio != audio {
            Self.updateMode(.auto, for: previousAudio, now: now)
        }
        if isSelected {
            for other in audio.many("covers") where other != row && other.value(forKey: "isSelected") as? Bool == true {
                other.setValue(false, forKey: "isSelected")
                other.setValue(now, forKey: "updatedAt")
            }
            Self.updateMode(kind, for: audio, now: now)
        }
        row.setValue(audio, forKey: "audio")
        row.setValue(kind.rawValue, forKey: "kind")
        row.setValue(imagePath, forKey: "imagePath")
        row.setValue(framePositionMs, forKey: "framePositionMs")
        row.setValue(isSelected, forKey: "isSelected")
    }

    static func remove(_ row: NSManagedObject, in context: NSManagedObjectContext) throws {
        if row.value(forKey: "isSelected") as? Bool == true {
            updateMode(.auto, for: try row.required("audio"), now: Date())
        }
        context.delete(row)
    }

    private static func updateMode(_ kind: CoverKind, for audio: NSManagedObject, now: Date) {
        audio.setValue(kind.rawValue, forKey: "coverMode")
        audio.setValue(now, forKey: "updatedAt")
    }
}

extension ImportJob: CoreDataRecord {
    static let entity = LibraryEntity.importJob

    static func read(_ row: NSManagedObject) throws -> ImportJob {
        try ImportJob(
            id: row.identifier(), displayName: row.required("displayName"), inputPath: row.value(forKey: "inputPath") as? String,
            stage: row.rawValue("stage"), progress: row.required("progress"),
            candidateFrames: JSONDecoder().decode([ImportFrameCandidate].self, from: row.required("candidateFrames"))
        )
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        guard (0...1).contains(progress), candidateFrames.allSatisfy({ $0.positionMs >= 0 }) else {
            throw LibraryStoreError.invalidValue("ImportJob")
        }
        row.setValue(displayName, forKey: "displayName")
        row.setValue(inputPath, forKey: "inputPath")
        row.setValue(stage.rawValue, forKey: "stage")
        row.setValue(progress, forKey: "progress")
        row.setValue(try JSONEncoder().encode(candidateFrames), forKey: "candidateFrames")
    }
}

extension MediaSource: CoreDataRecord {
    static let entity = LibraryEntity.mediaSource

    static func read(_ row: NSManagedObject) throws -> MediaSource {
        try MediaSource(
            id: row.identifier(), name: row.required("name"),
            baseURL: row.value(forKey: "baseURL") as? String,
            credentialRef: row.value(forKey: "credentialRef") as? String
        )
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        if let baseURL { try validateWebDAVURL(baseURL) }
        row.setValue(name, forKey: "name")
        row.setValue(baseURL, forKey: "baseURL")
        row.setValue(credentialRef, forKey: "credentialRef")
    }
}

extension Theme: CoreDataRecord {
    static let entity = LibraryEntity.themeDefinition

    static func read(_ row: NSManagedObject) throws -> Theme {
        let decoder = JSONDecoder()
        return try Theme(
            id: row.identifier(), name: row.required("name"), material: row.rawValue("material"), base: row.rawValue("base"),
            accentHex: row.value(forKey: "accentHex") as? String,
            homeWallpaper: decoder.decode(ThemeWallpaper.self, from: row.required("homeWallpaper")),
            playerWallpaper: decoder.decode(ThemeWallpaper.self, from: row.required("playerWallpaper")),
            playerSkin: row.rawValue("playerSkin"), grain: row.required("grain")
        )
    }

    func write(to row: NSManagedObject, in context: NSManagedObjectContext, now: Date) throws {
        let encoder = JSONEncoder()
        row.setValue(name, forKey: "name")
        row.setValue(material.rawValue, forKey: "material")
        row.setValue(base.rawValue, forKey: "base")
        row.setValue(accentHex, forKey: "accentHex")
        row.setValue(try encoder.encode(homeWallpaper), forKey: "homeWallpaper")
        row.setValue(try encoder.encode(playerWallpaper), forKey: "playerWallpaper")
        row.setValue(playerSkin.rawValue, forKey: "playerSkin")
        row.setValue(grain, forKey: "grain")
    }
}

private extension NSManagedObject {
    func relatedID(_ key: String) throws -> String {
        try required(key, as: NSManagedObject.self).identifier()
    }

    func rawValue<Value: RawRepresentable>(_ key: String) throws -> Value where Value.RawValue == String {
        guard let value = try Value(rawValue: required(key)) else { throw LibraryStoreError.invalidValue(key) }
        return value
    }
}

private func validateWebDAVURL(_ address: String) throws {
    guard let url = URLComponents(string: address),
          let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
          let host = url.host, !host.isEmpty, url.url != nil,
          url.user == nil, url.password == nil else {
        throw LibraryStoreError.invalidValue("WebDAV URL")
    }
}
