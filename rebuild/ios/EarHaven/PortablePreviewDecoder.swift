import Foundation

enum PortablePreviewRejection: Error, Equatable {
    case unsupported, malformed, limit
}

enum PortablePreviewResult {
    case ready(PortableLibraryPreview)
    case rejected(PortablePreviewRejection)
}

/// Anonymous, session-local preview. A nil section means "not supplied", never
/// "clear this section". Old titles, IDs, addresses and settings are not retained.
struct PortableLibraryPreview: CustomStringConvertible, CustomDebugStringConvertible {
    let format: PortableMatchFormat
    let customPlaylists: [[UUID]]
    let skippedPlaylists: Int
    let offline: PortableOfflinePreview?
    fileprivate let rows: [PortableFingerprintRow]

    var description: String { "PortableLibraryPreview" }
    var debugDescription: String { description }

    func matches(local: [PortableFingerprintRow]) throws -> PortableTrackMatches {
        try PortableTrackMatching.preview(format: format, source: rows, local: local)
    }
}

struct PortableOfflinePreview {
    let catalog: [UUID]?
    let favorites: [UUID]?
    let playlists: [[UUID]?]?
    let categories: PortableCategoryPreview?
}

struct PortableCategoryPreview {
    enum Kind: Equatable { case creator, tag }
    struct Assignment {
        let track: UUID
        let creatorIndex: Int?
        let tagIndices: [Int]?
        let unknownGroups: Int
    }
    let groups: [Kind]?
    let assignments: [Assignment]?
}

/// CPU-only. Any future picker must cap reads and decode away from the UI thread.
enum PortablePreviewDecoder {
    static let maxBytes = 2 * 1024 * 1024
    private static let fullKeys: Set<PreviewExactText> = Set([
        "type", "schemaVersion", "createdAt", "appVersion", "prefs", "playlists",
        "recommendationExclusions", "extraStores", "localOffline"
    ].map(PreviewExactText.init))
    private static let mirrorKeys: Set<PreviewExactText> = Set([
        "type", "schemaVersion", "updatedAtMillis", "installSignature", "installMarker", "playlists"
    ].map(PreviewExactText.init))

    static func decode(_ data: Data) -> PortablePreviewResult {
        guard data.count <= maxBytes else { return .rejected(.limit) }
        guard !data.starts(with: [UInt8(0xef), 0xbb, 0xbf]),
              let source = String(data: data, encoding: .utf8) else { return .rejected(.malformed) }
        do {
            var budget = 100_000
            var parser = PreviewJSONParser(source)
            let root = try parser.parse(budget: &budget).object()
            let type = try root["type"].text()
            let version = try root["schemaVersion"].int64()
            let format: PortableMatchFormat
            switch (type, version) {
            case ("lastwave-backup", 10): format = .fullV10
            case ("lastwave-backup", 11), ("earhaven-backup", 11): format = .fullV11
            case ("lastwave-playlists", 4), ("earhaven-playlists", 4): format = .playlistMirrorV4
            default: return .rejected(.unsupported)
            }
            if format == .playlistMirrorV4 {
                try previewCheck(root.keys.allSatisfy(mirrorKeys.contains))
                _ = try root["updatedAtMillis"].int64()
            } else {
                try previewCheck(root.keys.allSatisfy(fullKeys.contains))
                _ = try root["createdAt"].int64()
                _ = try root["appVersion"].text()
                _ = try root["prefs"].object()
            }
            var projection = PreviewProjection(format: format)
            return .ready(try projection.project(root, budget: &budget))
        } catch let reason as PortablePreviewRejection {
            return .rejected(reason)
        } catch {
            return .rejected(.malformed)
        }
    }
}

private struct PreviewProjection {
    let format: PortableMatchFormat
    private var stored: [PreviewExactText: UUID] = [:]
    private var offline: [PreviewExactText: UUID] = [:]
    private var rows: [PortableFingerprintRow] = []
    private let scope = UUID().uuid
    private var count: UInt16 = 0

    init(format: PortableMatchFormat) { self.format = format }

    private mutating func fresh() throws -> UUID {
        try previewBound(Int(count) < PortableTrackMatching.maxRows)
        count += 1
        let s = scope
        return UUID(uuid: (s.0, s.1, s.2, s.3, s.4, s.5, s.6, s.7, s.8, s.9, s.10, s.11, s.12, s.13,
                           UInt8(count >> 8), UInt8(truncatingIfNeeded: count)))
    }

    private mutating func reference(_ key: PreviewExactText) throws -> UUID {
        if let id = offline[key] { return id }
        let id = try fresh()
        offline[key] = id
        return id
    }

    private mutating func reference(_ value: PreviewJSON) throws -> UUID {
        try reference(value.reference())
    }

    mutating func project(_ root: PreviewJSONObject, budget: inout Int) throws -> PortableLibraryPreview {
        let mirror = format == .playlistMirrorV4
        let all = try root["playlists"].array()
        try previewBound(all.count <= 256)
        var ids = Set<Int64>()
        var custom: [[UUID]] = []
        for item in all {
            let list = try item.object()
            try previewCheck(ids.insert(list["id"].int64()).inserted)
            _ = try list["title"].text()
            _ = try list["subtitle"].text()
            _ = try list["createdAtMillis"].int64()
            let mode = try list["mode"].reference()
            let tracks: [PreviewJSON]
            if mirror {
                try previewCheck(!list.has("tracksJson"))
                tracks = try list["tracks"].array()
            } else {
                try previewCheck(!list.has("tracks"))
                var parser = PreviewJSONParser(try list["tracksJson"].text())
                tracks = try parser.parse(budget: &budget).array()
            }
            // Built-in, remote and generated lists are never interpreted as instructions.
            if mode != PreviewExactText("custom") {
                for row in tracks { _ = try row.object() }
                continue
            }
            var order: [UUID] = []
            for row in tracks { order.append(try storedID(row)) }
            custom.append(previewDistinct(order))
        }
        var local: PortableOfflinePreview? = nil
        if let offlineSection = root["localOffline"].nonNull,
           let librarySection = try offlineSection.object()["library"].nonNull {
            local = try library(librarySection.object())
        }
        return PortableLibraryPreview(format: format, customPlaylists: custom, skippedPlaylists: all.count - custom.count,
                                      offline: local, rows: rows)
    }

    private mutating func storedID(_ row: PreviewJSON) throws -> UUID {
        let track = try row.object()
        let url = try track["url"].nonNull?.text()
        var key: PreviewExactText? = nil
        if let url, !previewBlank(url) { key = try PreviewJSON.string(url).reference() }
        if let key, let id = stored[key] { return id }
        let id = try fresh()
        if let key { stored[key] = id }
        rows.append(PortableFingerprintRow(id: id, fingerprint: nil))
        return id
    }

    private mutating func library(_ section: PreviewJSONObject) throws -> PortableOfflinePreview {
        let catalog = try section["pendingMedia"].nonNull.map { value -> [UUID] in
            let entries = try value.object()
            return try entries.keys.map { key in
                let id = try reference(PreviewJSON.string(key.value))
                let media = try entries[key].object()
                _ = try media["title"].text()
                _ = try media["artist"].text()
                var mark: PortableFingerprint? = nil
                if format == .fullV11 {
                    let bytes = try media["contentSizeBytes"].nonNull?.int64()
                    try previewCheck(bytes.map { $0 > 0 } ?? true)
                    if let hash = media["contentSha256"].nonNull {
                        try previewCheck(previewPendingKey(key.value))
                        guard let fingerprint = PortableFingerprint(try hash.text(), sizeBytes: bytes) else {
                            throw PortablePreviewRejection.malformed
                        }
                        mark = fingerprint
                    }
                }
                rows.append(PortableFingerprintRow(id: id, fingerprint: mark))
                return id
            }
        }
        // All other references remain UnknownReference if they lack a catalog row.
        let favorites = try orderedReferences(section["likedUrls"])
        let playlists = try section["playlists"].nonNull.map { value -> [[UUID]?] in
            let lists = try value.array()
            try previewBound(lists.count <= 256)
            var ids = Set<PreviewExactText>()
            return try lists.map { item in
                let list = try item.object()
                try previewCheck(ids.insert(list["id"].reference()).inserted)
                _ = try list["name"].text()
                return try orderedReferences(list["trackUrls"])
            }
        }
        let categoryPreview = try section["categories"].nonNull.map { try categories($0.object()) }
        return PortableOfflinePreview(catalog: catalog, favorites: favorites, playlists: playlists, categories: categoryPreview)
    }

    private mutating func orderedReferences(_ value: PreviewJSON) throws -> [UUID]? {
        guard let supplied = value.nonNull else { return nil }
        var order: [UUID] = []
        for item in try supplied.array() { order.append(try reference(item)) }
        return previewDistinct(order)
    }

    private mutating func categories(_ section: PreviewJSONObject) throws -> PortableCategoryPreview {
        var indices: [PreviewExactText: Int] = [:]
        let groups = try section["groups"].nonNull.map { value -> [PortableCategoryPreview.Kind] in
            let list = try value.array()
            try previewBound(list.count <= 256)
            return try list.enumerated().map { index, item in
                let group = try item.object()
                let key = try group["id"].reference()
                try previewCheck(indices.updateValue(index, forKey: key) == nil)
                _ = try group["name"].text()
                switch try group["kind"].text() {
                case "CREATOR": return .creator
                case "TAG": return .tag
                default: throw PortablePreviewRejection.malformed
                }
            }
        }
        let assignments = try section["tracks"].nonNull.map { value -> [PortableCategoryPreview.Assignment] in
            let tracks = try value.object()
            return try tracks.keys.map { key in
                let item = try tracks[key].object()
                var unknown = 0
                func resolve(_ id: PreviewJSON, _ kind: PortableCategoryPreview.Kind) throws -> Int? {
                    guard let index = indices[try id.reference()] else { unknown += 1; return nil }
                    try previewCheck(groups?[index] == kind)
                    return index
                }
                let creator = try item["creatorId"].nonNull.flatMap { try resolve($0, .creator) }
                let tags = try item["tagIds"].nonNull.map { value in
                    previewDistinct(try value.array().compactMap { try resolve($0, .tag) })
                }
                let track = try reference(PreviewJSON.string(key.value))
                return PortableCategoryPreview.Assignment(track: track, creatorIndex: creator, tagIndices: tags,
                                                          unknownGroups: unknown)
            }
        }
        return PortableCategoryPreview(groups: groups, assignments: assignments)
    }
}

private func previewDistinct<T: Hashable>(_ list: [T]) -> [T] {
    var seen = Set<T>()
    return list.filter { seen.insert($0).inserted }
}

private func previewCheck(_ condition: Bool) throws {
    guard condition else { throw PortablePreviewRejection.malformed }
}

private func previewBound(_ condition: Bool) throws {
    guard condition else { throw PortablePreviewRejection.limit }
}

private func previewPendingKey(_ value: String) -> Bool {
    let prefix = Array("pending-local:".utf8)
    let bytes = Array(value.utf8)
    guard bytes.count == prefix.count + 36, bytes.starts(with: prefix) else { return false }
    return bytes.dropFirst(prefix.count).enumerated().allSatisfy { index, byte in
        if index == 8 || index == 13 || index == 18 || index == 23 { return byte == 45 }
        return (48...57).contains(byte) || (97...102).contains(byte)
    }
}

private func previewBlank(_ value: String) -> Bool {
    value.utf16.allSatisfy {
        switch $0 {
        case 9...13, 0x1c...0x20, 0x00a0, 0x1680, 0x2000...0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000:
            return true
        default: return false
        }
    }
}

/// Match JSON's decoded code-unit identity rather than Swift String's canonical equivalence.
private struct PreviewExactText: Hashable {
    let value: String
    private let bytes: Data

    init(_ value: String) {
        self.value = value
        self.bytes = Data(value.utf8)
    }

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.bytes == rhs.bytes }
    func hash(into hasher: inout Hasher) { hasher.combine(bytes) }
}

private struct PreviewJSONObject {
    var keys: [PreviewExactText] = []
    var values: [PreviewExactText: PreviewJSON] = [:]

    subscript(_ key: String) -> PreviewJSON { self[PreviewExactText(key)] }
    subscript(_ key: PreviewExactText) -> PreviewJSON { values[key] ?? .null }
    func has(_ key: String) -> Bool { values[PreviewExactText(key)] != nil }
}

private enum PreviewJSON {
    case null, bool, string(String), number(String)
    case object(PreviewJSONObject), array([PreviewJSON])

    var nonNull: Self? { if case .null = self { return nil }; return self }
    func text() throws -> String {
        guard case let .string(value) = self else { throw PortablePreviewRejection.malformed }
        return value
    }
    func int64() throws -> Int64 {
        guard case let .number(value) = self, let integer = Int64(value) else {
            throw PortablePreviewRejection.malformed
        }
        return integer
    }
    func object() throws -> PreviewJSONObject {
        guard case let .object(value) = self else { throw PortablePreviewRejection.malformed }
        return value
    }
    func array() throws -> [PreviewJSON] {
        guard case let .array(value) = self else { throw PortablePreviewRejection.malformed }
        return value
    }
    func reference() throws -> PreviewExactText {
        let value = try text()
        try previewBound(value.utf16.count <= 4096)
        try previewCheck(!previewBlank(value))
        return PreviewExactText(value)
    }
}

/// Foundation JSON readers discard duplicate keys. Apply one strict grammar to
/// both layers, and share the same value budget across nested tracksJson strings.
private struct PreviewJSONParser {
    private let units: [UInt16]
    private var offset = 0

    init(_ source: String) { units = Array(source.utf16) }

    mutating func parse(budget: inout Int) throws -> PreviewJSON {
        let result = try value(depth: 0, budget: &budget)
        skipSpace()
        try previewCheck(offset == units.count)
        return result
    }

    private var peek: UInt16? { offset < units.count ? units[offset] : nil }
    private mutating func take(_ expected: UInt16) -> Bool {
        guard peek == expected else { return false }
        offset += 1
        return true
    }
    private mutating func expect(_ expected: UInt16) throws { try previewCheck(take(expected)) }
    private mutating func skipSpace() {
        while let unit = peek, unit == 32 || unit == 9 || unit == 10 || unit == 13 { offset += 1 }
    }

    private mutating func value(depth: Int, budget: inout Int) throws -> PreviewJSON {
        try previewBound(budget > 0)
        budget -= 1
        skipSpace()
        switch peek {
        case 123?: return .object(try object(depth: depth, budget: &budget))
        case 91?: return .array(try array(depth: depth, budget: &budget))
        case 34?: return .string(try string(limit: 256 * 1024))
        case 116?: try literal("true"); return .bool
        case 102?: try literal("false"); return .bool
        case 110?: try literal("null"); return .null
        default: return .number(try number())
        }
    }

    private mutating func object(depth: Int, budget: inout Int) throws -> PreviewJSONObject {
        try previewBound(depth < 16)
        offset += 1
        var result = PreviewJSONObject()
        skipSpace()
        if take(125) { return result }
        repeat {
            try previewBound(result.keys.count < PortableTrackMatching.maxRows)
            skipSpace()
            let key = PreviewExactText(try string(limit: 4096))
            try previewCheck(result.values[key] == nil)
            skipSpace()
            try expect(58)
            let member = try value(depth: depth + 1, budget: &budget)
            result.keys.append(key)
            result.values[key] = member
            skipSpace()
        } while take(44)
        try expect(125)
        return result
    }

    private mutating func array(depth: Int, budget: inout Int) throws -> [PreviewJSON] {
        try previewBound(depth < 16)
        offset += 1
        var result: [PreviewJSON] = []
        skipSpace()
        if take(93) { return result }
        repeat {
            try previewBound(result.count < PortableTrackMatching.maxRows)
            result.append(try value(depth: depth + 1, budget: &budget))
            skipSpace()
        } while take(44)
        try expect(93)
        return result
    }

    private mutating func literal(_ word: String) throws {
        for unit in word.utf16 { try expect(unit) }
    }

    private mutating func digits() throws {
        let start = offset
        while let unit = peek, (48...57).contains(unit) { offset += 1 }
        try previewCheck(offset > start)
    }

    private mutating func number() throws -> String {
        let start = offset
        _ = take(45)
        if !take(48) { try digits() }
        if take(46) { try digits() }
        if take(69) || take(101) {
            if !take(43) { _ = take(45) }
            try digits()
        }
        try previewBound(offset - start <= 128)
        return String(decoding: units[start..<offset], as: UTF16.self)
    }

    private mutating func nextUnit() throws -> UInt16 {
        guard let unit = peek else { throw PortablePreviewRejection.malformed }
        offset += 1
        return unit
    }

    private mutating func string(limit: Int) throws -> String {
        try expect(34)
        var decoded: [UInt16] = []
        var needsLow = false
        while !take(34) {
            try previewBound(decoded.count < limit)
            let raw = try nextUnit()
            try previewCheck(raw >= 32)
            let unit: UInt16
            if raw == 92 { unit = try escape() } else { unit = raw }
            try previewCheck(needsLow == (0xdc00...0xdfff).contains(unit))
            needsLow = (0xd800...0xdbff).contains(unit)
            decoded.append(unit)
        }
        try previewCheck(!needsLow)
        return String(decoding: decoded, as: UTF16.self)
    }

    private mutating func escape() throws -> UInt16 {
        let unit = try nextUnit()
        switch unit {
        case 34, 47, 92: return unit
        case 98: return 8
        case 102: return 12
        case 110: return 10
        case 114: return 13
        case 116: return 9
        case 117:
            var result: UInt16 = 0
            for _ in 0..<4 {
                let digit = try nextUnit()
                switch digit {
                case 48...57: result = (result << 4) | (digit - 48)
                case 65...70: result = (result << 4) | (digit - 65 + 10)
                case 97...102: result = (result << 4) | (digit - 97 + 10)
                default: throw PortablePreviewRejection.malformed
                }
            }
            return result
        default: throw PortablePreviewRejection.malformed
        }
    }
}
