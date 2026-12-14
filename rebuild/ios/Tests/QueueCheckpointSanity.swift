import Foundation

@main enum QueueCheckpointSanity {
    static func main() throws {
        let a = UUID(), current = UUID(), c = UUID(), replacement = UUID()
        guard let snapshot = QueueCheckpoint.capture(ordered: [a, current, c],
              current: current, seconds: 32.125, duration: 60) else { preconditionFailure("Valid cue rejected") }
        precondition(snapshot.positionMilliseconds == 32_125 && snapshot.durationMilliseconds == 60_000)
        precondition(snapshot.eligibleOrder([replacement, a, c]) == nil)
        precondition(snapshot.eligibleOrder([c, current]) == [current, c])
        precondition(snapshot.ordered == [a, current, c])
        precondition(snapshot.mergingParked(into: [current, c], parked: [a]) == [a, current, c])
        precondition(snapshot.seekSeconds(duration: 60.8) == 32.125)
        for duration in [58.8, 61.2, .nan, .infinity, 0] { precondition(snapshot.seekSeconds(duration: duration) == nil) }
        let nearEnd = QueueCheckpoint.capture(ordered: [current], current: current, seconds: 59.2, duration: 60)
        precondition(nearEnd != nil && nearEnd?.seekSeconds(duration: 60) == nil)
        precondition(QueueCheckpoint.capture(ordered: [current, current], current: current, seconds: 0, duration: 60) == nil)
        precondition(QueueCheckpoint.capture(ordered: [a], current: current, seconds: 0, duration: 60) == nil)
        precondition(QueueCheckpoint.capture(ordered: [current], current: current, seconds: -.infinity, duration: 60) == nil)
        precondition(QueueCheckpoint.capture(ordered: [current], current: current, seconds: 0, duration: .nan) == nil)
        let tooMany = [current] + (0..<QueueCheckpoint.maxEntries).map { _ in UUID() }
        precondition(QueueCheckpoint.capture(ordered: tooMany, current: current, seconds: 0, duration: 60) == nil)

        let files = FileManager.default
        let folder = files.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: folder) }
        let store = QueueCheckpointStore(url: folder.appendingPathComponent("checkpoint.json"))
        let empty = try store.read()
        precondition(empty == nil && !files.fileExists(atPath: store.url.path))
        try store.write(snapshot)
        let read = try QueueCheckpointStore(url: store.url).read()
        precondition(read == snapshot)
        let object = try JSONSerialization.jsonObject(with: Data(contentsOf: store.url)) as? [String: Any]
        precondition(Set(object?.keys.map { $0 } ?? []) == ["version", "ordered", "current", "positionMilliseconds", "durationMilliseconds"])
        try store.write(nil)
        let cleared = try store.read()
        precondition(cleared == nil)
        var future = snapshot
        future.version = 2
        var excess = object ?? [:]
        excess["path"] = "/private/never-write"
        for protected in [try JSONEncoder().encode(future), try JSONSerialization.data(withJSONObject: excess),
                          Data("{".utf8), Data(repeating: 0, count: QueueCheckpointStore.maxBytes + 1)] {
            try protected.write(to: store.url, options: .atomic)
            for requested in [snapshot as QueueCheckpoint?, nil] {
                do { try store.write(requested); preconditionFailure("Unsafe overwrite") }
                catch { let actual = try Data(contentsOf: store.url); precondition(actual == protected) }
            }
        }
        print("Queue checkpoint order, bounded seek, schema and safe reopen passed")
    }
}
