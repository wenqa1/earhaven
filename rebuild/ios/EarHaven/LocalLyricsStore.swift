import Foundation

let maxLocalLyricBytes = 256 * 1024

enum LocalLyricsFailure: Error {
    case invalid, storage
}

func readBoundedLyrics(_ handle: FileHandle) throws -> Data {
    var bytes = Data()
    while let chunk = try handle.read(upToCount: min(8192, maxLocalLyricBytes + 1 - bytes.count)), !chunk.isEmpty {
        bytes.append(chunk)
        guard bytes.count <= maxLocalLyricBytes else { throw LocalLyricsFailure.invalid }
    }
    return bytes
}

/// App-owned copies only; the sidecar URL or filename is not kept.
struct LocalLyricsStore {
    let directory: URL

    private func location(_ id: UUID) -> URL { directory.appendingPathComponent(id.uuidString + ".lrc") }

    func read(_ id: UUID) throws -> Data? {
        let url = location(id)
        let attributes: [FileAttributeKey: Any]
        do {
            attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        } catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile {
            return nil
        }
        guard attributes[.type] as? FileAttributeType == .typeRegular,
              let size = attributes[.size] as? NSNumber, (1...maxLocalLyricBytes).contains(size.intValue)
        else { throw LocalLyricsFailure.storage }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        return try readBoundedLyrics(handle)
    }

    func write(_ bytes: Data, for id: UUID) throws {
        guard (1...maxLocalLyricBytes).contains(bytes.count) else { throw LocalLyricsFailure.invalid }
        let files = FileManager.default
        var owned = directory
        try files.createDirectory(at: owned, withIntermediateDirectories: true)
        let attributes = try owned.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard attributes.isDirectory == true, attributes.isSymbolicLink != true else { throw LocalLyricsFailure.storage }
        var privacy = URLResourceValues()
        privacy.isExcludedFromBackup = true
        try owned.setResourceValues(privacy)
        var staged = owned.appendingPathComponent(UUID().uuidString + ".pending")
        defer { try? files.removeItem(at: staged) }
        try bytes.write(to: staged, options: .atomic)
        try staged.setResourceValues(privacy)
        let target = location(id)
        if files.fileExists(atPath: target.path) {
            _ = try files.replaceItemAt(target, withItemAt: staged, backupItemName: nil, options: .usingNewMetadataOnly)
        } else {
            try files.moveItem(at: staged, to: target)
        }
    }

    func remove(_ id: UUID) throws {
        do { try FileManager.default.removeItem(at: location(id)) }
        catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile { }
    }
}
