import Foundation

/// Identity belongs to an owned library copy, not its display name or external path.
struct MediaIdentity: Codable, Equatable {
    let id: UUID
    let fileName: String
}

struct MediaCatalog: Codable, Equatable {
    var version = 1
    var entries: [MediaIdentity] = []
    var favorites: Set<UUID> = []

    enum Invalid: Error { case catalog, fileName }

    static func key(_ name: String) -> Data { Data(name.utf8) }

    static func valid(_ name: String) -> Bool {
        !name.isEmpty && name != "." && name != ".." && name.utf8.count <= 1024 &&
            !name.contains("/") && !name.contains("\0")
    }

    func id(for name: String) -> UUID? {
        let key = Self.key(name)
        return entries.first { Self.key($0.fileName) == key }?.id
    }

    mutating func append(_ filename: String) throws -> MediaIdentity {
        guard Self.valid(filename), id(for: filename) == nil else { throw Invalid.fileName }
        let entry = MediaIdentity(id: UUID(), fileName: filename)
        entries.append(entry)
        return entry
    }

    mutating func toggle(_ id: UUID) throws {
        guard entries.contains(where: { $0.id == id }) else { throw Invalid.catalog }
        if !favorites.insert(id).inserted { favorites.remove(id) }
    }

    mutating func remove(_ id: UUID) {
        entries.removeAll { $0.id == id }
        favorites.remove(id)
    }

    func validate() throws {
        let ids = Set(entries.map(\.id))
        let names = Set(entries.map { Self.key($0.fileName) })
        guard version == 1, ids.count == entries.count, names.count == entries.count,
              entries.allSatisfy({ Self.valid($0.fileName) }), favorites.isSubset(of: ids) else {
            throw Invalid.catalog
        }
    }
}

/// All access is serialized by AudioLibrary, and a favorite and its ID share one atomic file.
struct MediaIdentityStore {
    static let legacyFavoriteKey = "library.favoriteFileNames.v1"
    let url: URL

    func open(fileNames: [String], legacyFavorites: [Any]) throws -> MediaCatalog {
        let existing = try read()
        var catalog = existing ?? MediaCatalog()
        let legacy = Set(legacyFavorites.compactMap { value -> Data? in
            guard let name = value as? String, MediaCatalog.valid(name) else { return nil }
            return MediaCatalog.key(name)
        })
        var known = Set(catalog.entries.map { MediaCatalog.key($0.fileName) })
        for name in fileNames {
            let key = MediaCatalog.key(name)
            guard MediaCatalog.valid(name), known.insert(key).inserted else { continue }
            let entry = MediaIdentity(id: UUID(), fileName: name)
            catalog.entries.append(entry)
            // Legacy favorites apply once, to exact, actual managed copies only.
            if existing == nil && legacy.contains(key) { catalog.favorites.insert(entry.id) }
        }
        if catalog != existing { try save(catalog) }
        return catalog
    }

    func save(_ catalog: MediaCatalog) throws {
        try catalog.validate()
        let data = try JSONEncoder().encode(catalog)
        try data.write(to: url, options: .atomic)
    }

    private func read() throws -> MediaCatalog? {
        let attributes: [FileAttributeKey: Any]
        do {
            attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        } catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile {
            return nil
        }
        guard attributes[.type] as? FileAttributeType == .typeRegular else {
            throw MediaCatalog.Invalid.catalog
        }
        let catalog = try JSONDecoder().decode(MediaCatalog.self, from: Data(contentsOf: url))
        try catalog.validate()
        return catalog
    }
}
