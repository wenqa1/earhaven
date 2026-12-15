import Foundation

/// Version 1 is a private adjunct, not a media-catalog or legacy backup importer.
enum LocalUserTagCodec {
    static let maxBytes = 1_600_000

    static func parse(_ data: Data) throws -> LocalTagSnapshot {
        let fields = try fieldCount(data)
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              Set(root.keys) == ["version", "tags", "tracks"],
              let version = root["version"] as? NSNumber,
              ["i", "l", "q"].contains(String(cString: version.objCType)),
              let tags = root["tags"] as? [[String: Any]], tags.count <= LocalTagSnapshot.maxTags,
              let tracks = root["tracks"] as? [[String: Any]], tracks.count <= LocalTagSnapshot.maxTracks,
              fields == 3 + tags.count * 2 + tracks.count * 3 else { throw LocalTagIssue.invalidSnapshot }
        guard version.int64Value == Int64(LocalTagSnapshot.schema) else { throw LocalTagIssue.unsupportedVersion }

        var result = LocalTagSnapshot()
        for tag in tags {
            guard Set(tag.keys) == ["id", "name"], let name = tag["name"] as? String else {
                throw LocalTagIssue.invalidSnapshot
            }
            let id = LocalUserTagID(value: try uuid(tag["id"]))
            result.tags.append(LocalUserTag(id: id, name: name))
        }
        for row in tracks {
            guard Set(row.keys) == ["id", "creatorId", "tagIds"],
                  let members = row["tagIds"] as? [String], members.count <= LocalTagSnapshot.maxTags else {
                throw LocalTagIssue.invalidSnapshot
            }
            let track = try uuid(row["id"])
            guard result.tracks[track] == nil else { throw LocalTagIssue.invalidSnapshot }
            let creator: LocalCreatorID?
            if row["creatorId"] is NSNull { creator = nil }
            else { creator = LocalCreatorID(value: try uuid(row["creatorId"])) }
            let ids = try Set(members.map { LocalUserTagID(value: try uuid($0)) })
            guard ids.count == members.count else { throw LocalTagIssue.invalidSnapshot }
            result.tracks[track] = LocalTrackOrganization(creatorID: creator, tagIDs: ids)
        }
        try LocalUserTagEdits.validate(result)
        return result
    }

    static func encode(_ state: LocalTagSnapshot) throws -> Data {
        try LocalUserTagEdits.validate(state)
        let tags = state.tags.map { ["id": string($0.id.value), "name": $0.name] }
        let tracks = state.tracks.sorted { string($0.key) < string($1.key) }.map { pair -> [String: Any] in
            let creator: Any = pair.value.creatorID.map { string($0.value) as Any } ?? NSNull()
            return ["id": string(pair.key), "creatorId": creator,
                    "tagIds": pair.value.tagIDs.map { string($0.value) }.sorted()]
        }
        let root: [String: Any] = ["version": state.version, "tags": tags, "tracks": tracks]
        let data = try JSONSerialization.data(withJSONObject: root, options: [.sortedKeys])
        guard data.count <= maxBytes else { throw LocalTagIssue.invalidSnapshot }
        return data
    }

    private static func string(_ id: UUID) -> String { id.uuidString.lowercased() }

    private static func uuid(_ raw: Any?) throws -> UUID {
        guard let value = raw as? String, value.utf8.count == 36,
              let id = UUID(uuidString: value), string(id) == value else { throw LocalTagIssue.invalidSnapshot }
        return id
    }

    // Foundation can collapse duplicate keys or tolerate trailing commas. Count the actual
    // member separators before decoding, then compare with the exact v1 field sets above.
    private static func fieldCount(_ data: Data) throws -> Int {
        guard (1...maxBytes).contains(data.count), String(data: data, encoding: .utf8) != nil else {
            throw LocalTagIssue.invalidSnapshot
        }
        var quoted = false, escaped = false, fields = 0, depth = 0
        var previous: UInt8 = 0
        for byte in data {
            if quoted {
                if escaped { escaped = false }
                else if byte == 92 { escaped = true }
                else if byte == 34 { quoted = false }
                continue
            }
            switch byte {
            case 9, 10, 13, 32: continue
            case 34: quoted = true
            case 58: fields += 1
            case 91, 123:
                depth += 1
                guard depth <= 4 else { throw LocalTagIssue.invalidSnapshot }
            case 93, 125:
                guard previous != 44 else { throw LocalTagIssue.invalidSnapshot }
                depth -= 1
            case 0: throw LocalTagIssue.invalidSnapshot
            default: break
            }
            previous = byte
        }
        return fields
    }
}

/// One instance per catalog, retained and serialized by its owner (AudioLibrary).
/// No caller may write through an unconfirmed, stale, damaged or unsupported snapshot.
final class LocalUserTagStore {
    private let readEncoded: () throws -> Data?
    private let commitEncoded: (Data) throws -> Bool
    private var confirmed: LocalTagSnapshot?
    private var confirmedBytes: Data?
    private var blocked = false

    init(readEncoded: @escaping () throws -> Data?, commitEncoded: @escaping (Data) throws -> Bool) {
        self.readEncoded = readEncoded
        self.commitEncoded = commitEncoded
    }

    convenience init(catalogURL: URL) {
        let url = Self.location(for: catalogURL)
        self.init(readEncoded: { try LocalUserTagStore.read(url) }, commitEncoded: { data in
            try data.write(to: url, options: .atomic)
            return true
        })
    }

    static func location(for catalogURL: URL) -> URL { catalogURL.appendingPathExtension("user-tags-v1") }

    func load() throws -> LocalTagSnapshot {
        guard !blocked else { throw LocalTagIssue.storage }
        if let confirmed { return confirmed }
        do {
            let bytes = try readEncoded()
            let state = try bytes.map(LocalUserTagCodec.parse) ?? LocalTagSnapshot()
            confirmed = state
            confirmedBytes = bytes
            return state
        } catch {
            blocked = true
            throw LocalTagIssue.storage
        }
    }

    func loadVerified() throws -> LocalTagSnapshot {
        let wasLoaded = confirmed != nil
        let state = try load()
        guard wasLoaded else { return state }
        do {
            guard try readEncoded() == confirmedBytes else { throw LocalTagIssue.storage }
            return state
        } catch {
            blocked = true
            throw LocalTagIssue.storage
        }
    }

    func edit(_ edit: LocalTagEdit, retained: Set<UUID>) throws -> LocalTagChange {
        let before = try load()
        let result = try LocalUserTagEdits.apply(edit, to: before, retained: retained)
        guard result.changed else { return result }
        do {
            let bytes = try LocalUserTagCodec.encode(result.snapshot)
            guard try readEncoded() == confirmedBytes,
                  try commitEncoded(bytes), try readEncoded() == bytes else { throw LocalTagIssue.storage }
            confirmed = result.snapshot
            confirmedBytes = bytes
            return result
        } catch {
            blocked = true
            throw LocalTagIssue.storage
        }
    }

    private static func read(_ url: URL) throws -> Data? {
        let attributes: [FileAttributeKey: Any]
        do {
            attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        } catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile {
            return nil
        }
        let limit = LocalUserTagCodec.maxBytes
        guard attributes[.type] as? FileAttributeType == .typeRegular,
              let size = attributes[.size] as? NSNumber, (1...limit).contains(size.intValue) else {
            throw LocalTagIssue.storage
        }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var data = Data()
        while let chunk = try file.read(upToCount: min(8192, limit + 1 - data.count)), !chunk.isEmpty {
            data.append(chunk)
            guard data.count <= limit else { throw LocalTagIssue.storage }
        }
        guard data.count == size.intValue else { throw LocalTagIssue.storage }
        return data
    }
}
