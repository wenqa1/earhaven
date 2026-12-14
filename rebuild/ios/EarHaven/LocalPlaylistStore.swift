import Foundation

struct LocalPlaylist: Codable, Equatable, Identifiable {
    let id: UUID
    var name: String
    var members: [UUID] = []

    func availableMembers(in available: Set<UUID>) -> [UUID] {
        members.filter { available.contains($0) }
    }

    func neighbor(of member: UUID, direction: PlaylistMoveDirection) -> UUID? {
        guard let from = members.firstIndex(of: member) else { return nil }
        let to = from + direction.offset
        return members.indices.contains(to) ? members[to] : nil
    }
}

enum PlaylistProblem: Error, Equatable {
    case invalidName, duplicateName, listLimit, memberLimit, unavailable, storage, busy, changed
}

enum PlaylistMoveDirection: Equatable {
    case up, down
    var offset: Int { self == .up ? -1 : 1 }
}

enum PlaylistEdit {
    case create(String)
    case rename(UUID, String)
    case add(UUID, UUID)
    case remove(UUID, UUID)
    case move(UUID, member: UUID, expectedNeighbor: UUID, direction: PlaylistMoveDirection)
    case delete(UUID, confirmedName: String)
}

struct PlaylistSnapshot: Codable, Equatable {
    static let maxLists = 48
    static let maxMembers = 128
    static let maxNameScalars = 80
    var version = 1
    var playlists: [LocalPlaylist] = []

    static func normalizedName(_ raw: String) throws -> String {
        guard raw.utf16.count <= 320, raw.unicodeScalars.allSatisfy({ scalar in
            if scalar.value == 0x200c || scalar.value == 0x200d { return true }
            switch scalar.properties.generalCategory {
            case .control, .format, .lineSeparator, .paragraphSeparator: return false
            default: return true
            }
        }) else { throw PlaylistProblem.invalidName }
        var collapsed = ""
        for scalar in raw.unicodeScalars {
            if scalar.properties.generalCategory == .spaceSeparator { collapsed.append(" ") }
            else { collapsed.unicodeScalars.append(scalar) }
        }
        let name = collapsed.split(separator: " ").joined(separator: " ")
        guard !name.isEmpty, name.unicodeScalars.count <= maxNameScalars,
              name.unicodeScalars.contains(where: { $0.properties.generalCategory != .format && $0.value != 0x20 })
        else { throw PlaylistProblem.invalidName }
        return name
    }

    private static func nameKey(_ name: String) -> String {
        name.precomposedStringWithCanonicalMapping.lowercased().precomposedStringWithCanonicalMapping
    }

    private func checkedName(_ raw: String, excluding id: UUID? = nil) throws -> String {
        let name = try Self.normalizedName(raw)
        let key = Self.nameKey(name)
        guard !playlists.contains(where: { $0.id != id && Self.nameKey($0.name) == key }) else {
            throw PlaylistProblem.duplicateName
        }
        return name
    }

    private func index(of id: UUID) throws -> Int {
        guard let index = playlists.firstIndex(where: { $0.id == id }) else { throw PlaylistProblem.unavailable }
        return index
    }

    mutating func apply(_ edit: PlaylistEdit, availableIDs: Set<UUID>) throws {
        switch edit {
        case .create(let raw):
            guard playlists.count < Self.maxLists else { throw PlaylistProblem.listLimit }
            let name = try checkedName(raw)
            playlists.append(LocalPlaylist(id: UUID(), name: name))
        case .rename(let id, let raw):
            let index = try index(of: id)
            let name = try checkedName(raw, excluding: id)
            playlists[index].name = name
        case .add(let id, let track):
            let index = try index(of: id)
            guard availableIDs.contains(track) else { throw PlaylistProblem.unavailable }
            guard !playlists[index].members.contains(track) else { return }
            guard playlists[index].members.count < Self.maxMembers else { throw PlaylistProblem.memberLimit }
            playlists[index].members.append(track)
        case .remove(let id, let track):
            let index = try index(of: id)
            playlists[index].members.removeAll { $0 == track }
        case .move(let id, let member, let expectedNeighbor, let direction):
            let index = try index(of: id)
            guard let from = playlists[index].members.firstIndex(of: member) else { throw PlaylistProblem.unavailable }
            let to = from + direction.offset
            guard playlists[index].members.indices.contains(to),
                  playlists[index].members[to] == expectedNeighbor else { throw PlaylistProblem.changed }
            playlists[index].members.swapAt(from, to)
        case .delete(let id, let confirmedName):
            let index = try index(of: id)
            guard Data(playlists[index].name.utf8) == Data(confirmedName.utf8) else { throw PlaylistProblem.changed }
            playlists.remove(at: index)
        }
    }

    func validate() throws {
        guard version == 1, playlists.count <= Self.maxLists,
              Set(playlists.map(\.id)).count == playlists.count,
              Set(playlists.map { Self.nameKey($0.name) }).count == playlists.count else {
            throw PlaylistProblem.storage
        }
        for list in playlists {
            guard (try? Self.normalizedName(list.name)).map({ Data($0.utf8) == Data(list.name.utf8) }) == true,
                  list.members.count <= Self.maxMembers,
                  Set(list.members).count == list.members.count else { throw PlaylistProblem.storage }
        }
    }
}

/// Serialized by the app's AudioLibrary actor. Kept separate from the media catalog.
struct LocalPlaylistStore {
    static let maxBytes = 256 * 1024
    let url: URL

    func load() throws -> PlaylistSnapshot {
        let attributes: [FileAttributeKey: Any]
        do {
            attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        } catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile {
            return PlaylistSnapshot()
        }
        guard attributes[.type] as? FileAttributeType == .typeRegular,
              let size = attributes[.size] as? NSNumber, size.int64Value > 0,
              size.int64Value <= Int64(Self.maxBytes) else { throw PlaylistProblem.storage }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let data = try file.read(upToCount: Self.maxBytes + 1) ?? Data()
        guard data.count <= Self.maxBytes else { throw PlaylistProblem.storage }
        let snapshot = try JSONDecoder().decode(PlaylistSnapshot.self, from: data)
        try snapshot.validate()
        return snapshot
    }

    func update(_ edit: PlaylistEdit, availableIDs: Set<UUID> = []) throws -> PlaylistSnapshot {
        let old = try load()
        var edited = old
        try edited.apply(edit, availableIDs: availableIDs)
        if edited != old {
            try edited.validate()
            let data = try JSONEncoder().encode(edited)
            guard data.count <= Self.maxBytes else { throw PlaylistProblem.storage }
            try data.write(to: url, options: .atomic)
        }
        return edited
    }
}
