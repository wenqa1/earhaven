import Foundation

struct QueueCheckpoint: Codable, Equatable {
    static let maxEntries = 128
    static let maxMilliseconds: Int64 = 7 * 24 * 60 * 60 * 1_000
    var version = 1
    let ordered: [UUID]
    let current: UUID
    let positionMilliseconds: Int64
    let durationMilliseconds: Int64

    enum Invalid: Error { case content }

    static func capture(ordered: [UUID], current: UUID, seconds: Double, duration: Double) -> Self? {
        guard duration.isFinite, (0...Double(maxMilliseconds) / 1000).contains(duration),
              seconds.isFinite, seconds >= 0, seconds < duration else { return nil }
        let checkpoint = Self(ordered: ordered, current: current,
                              positionMilliseconds: Int64((seconds * 1_000).rounded(.down)),
                              durationMilliseconds: Int64((duration * 1_000).rounded(.down)))
        do { try checkpoint.validate(); return checkpoint }
        catch { return nil }
    }

    func validate() throws {
        guard version == 1, (1...Self.maxEntries).contains(ordered.count),
              Set(ordered).count == ordered.count, ordered.contains(current),
              (1...Self.maxMilliseconds).contains(durationMilliseconds),
              (0..<durationMilliseconds).contains(positionMilliseconds) else { throw Invalid.content }
    }

    func eligibleOrder(_ available: Set<UUID>) -> [UUID]? {
        guard available.contains(current) else { return nil }
        return ordered.filter { available.contains($0) }
    }

    func seekSeconds(duration: Double) -> Double? {
        guard (try? validate()) != nil, duration.isFinite, duration > 0,
              duration <= Double(Self.maxMilliseconds) / 1000,
              abs(duration - Double(durationMilliseconds) / 1000) <= 1 else { return nil }
        let target = Double(positionMilliseconds) / 1000
        return target == 0 || duration - target > 1 ? target : nil
    }

    /// Only previously unavailable IDs stay parked; explicit queue edits remain authoritative.
    func mergingParked(into active: [UUID], parked: Set<UUID>) -> [UUID] {
        let present = Set(active)
        var remaining = active.makeIterator()
        var result: [UUID] = []
        for id in ordered {
            if parked.contains(id), !present.contains(id) { result.append(id) }
            else if let next = remaining.next() { result.append(next) }
        }
        while let next = remaining.next() { result.append(next) }
        return result
    }
}

/// Use through the serialized AudioLibrary actor. No URLs, titles or play intent are persisted.
struct QueueCheckpointStore {
    static let maxBytes = 32 * 1024
    let url: URL

    func read() throws -> QueueCheckpoint? {
        let attributes: [FileAttributeKey: Any]
        do {
            attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        } catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile {
            return nil
        }
        guard attributes[.type] as? FileAttributeType == .typeRegular,
              let size = attributes[.size] as? NSNumber, size.int64Value > 0,
              size.int64Value <= Int64(Self.maxBytes) else { throw QueueCheckpoint.Invalid.content }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let data = try file.read(upToCount: Self.maxBytes + 1) ?? Data()
        guard data.count <= Self.maxBytes,
              let object = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              Set(object.keys) == ["version", "ordered", "current", "positionMilliseconds", "durationMilliseconds"]
        else { throw QueueCheckpoint.Invalid.content }
        let checkpoint = try JSONDecoder().decode(QueueCheckpoint.self, from: data)
        try checkpoint.validate()
        return checkpoint
    }

    func write(_ checkpoint: QueueCheckpoint?) throws {
        let existing = try read() // Invalid/future data is never silently overwritten or deleted.
        guard checkpoint != existing else { return }
        if let checkpoint {
            try checkpoint.validate()
            let data = try JSONEncoder().encode(checkpoint)
            guard data.count <= Self.maxBytes else { throw QueueCheckpoint.Invalid.content }
            try data.write(to: url, options: .atomic)
        } else {
            try FileManager.default.removeItem(at: url)
        }
    }
}
