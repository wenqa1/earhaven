import Foundation

@main
enum LocalPlaylistStoreSanity {
    static func reject(_ issue: PlaylistProblem? = nil, _ run: () throws -> Void) {
        do {
            try run()
            preconditionFailure("Invalid mutation was accepted")
        } catch {
            if let issue { precondition(error as? PlaylistProblem == issue) }
        }
    }

    static func main() throws {
        let files = FileManager.default
        let directory = files.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: directory) }
        let store = LocalPlaylistStore(url: directory.appendingPathComponent("lists.json"))
        let source = directory.appendingPathComponent("local-media-fixture")
        let original = Data([0, 1, 2, 3])
        try original.write(to: source)
        let empty = try store.load()
        precondition(empty.playlists.isEmpty && !files.fileExists(atPath: store.url.path))

        let one = try store.update(.create("  Cafe\u{0301}\u{3000} 夜  ")).playlists[0]
        precondition(one.name == "Café 夜")
        reject(.duplicateName) { _ = try store.update(.create("CAFÉ 夜")) }
        for invalid in ["", "　 ", "\u{200d}", "夜\n航", "夜\u{2028}航", "夜\u{202e}航", String(repeating: "长", count: 81)] {
            reject(.invalidName) { _ = try store.update(.create(invalid)) }
        }
        let two = try store.update(.create("Cafe 夜 👩‍🎤")).playlists[1]
        let a = UUID(), b = UUID(), replaced = UUID()
        let available: Set<UUID> = [a, b]
        reject(.unavailable) { _ = try store.update(.add(one.id, replaced), availableIDs: available) }
        _ = try store.update(.add(one.id, b), availableIDs: available)
        _ = try store.update(.add(one.id, a), availableIDs: available)
        _ = try store.update(.add(one.id, b), availableIDs: available)
        _ = try store.update(.add(two.id, a), availableIDs: available)
        let renamed = try store.update(.rename(one.id, "CAFÉ 夜"))
        precondition(renamed.playlists[0].id == one.id && renamed.playlists[0].name == "CAFÉ 夜")
        let snapshotOrder = renamed.playlists[0].availableMembers(in: available)
        precondition(snapshotOrder == [b, a])
        _ = try store.update(.remove(one.id, a))
        let reopened = try LocalPlaylistStore(url: store.url).load()
        precondition(reopened.playlists[0].members == [b] && reopened.playlists[1].members == [a] && snapshotOrder == [b, a])
        precondition(reopened.playlists[0].availableMembers(in: [replaced]).isEmpty)
        let unchanged = try Data(contentsOf: source)
        precondition(unchanged == original)

        let parked = UUID()
        _ = try store.update(.add(one.id, parked), availableIDs: [parked])
        _ = try store.update(.add(one.id, a), availableIDs: available)
        let beforeMove = try store.load()
        let playingSnapshot = beforeMove.playlists[0].availableMembers(in: available)
        precondition(beforeMove.playlists[0].members == [b, parked, a] && playingSnapshot == [b, a])
        let moved = try store.update(.move(one.id, member: b, expectedNeighbor: parked, direction: .down))
        precondition(moved.playlists[0].members == [parked, b, a] && moved.playlists[1].members == [a])
        let durable = try Data(contentsOf: store.url)
        reject(.changed) { _ = try store.update(.move(one.id, member: b, expectedNeighbor: parked, direction: .down)) }
        reject(.changed) { _ = try store.update(.move(one.id, member: parked, expectedNeighbor: b, direction: .up)) }
        reject(.unavailable) { _ = try store.update(.move(two.id, member: b, expectedNeighbor: a, direction: .up)) }
        let unchangedAfterStale = try Data(contentsOf: store.url)
        precondition(unchangedAfterStale == durable)
        _ = try store.update(.move(one.id, member: a, expectedNeighbor: b, direction: .up))
        let movedParked = try store.update(.move(one.id, member: parked, expectedNeighbor: a, direction: .down))
        precondition(movedParked.playlists[0].members == [a, parked, b])
        precondition(movedParked.playlists[0].availableMembers(in: available) == [a, b] && playingSnapshot == [b, a])
        let oldName = movedParked.playlists[0].name
        _ = try store.update(.rename(one.id, "新名称"))
        let beforeRejectedDelete = try Data(contentsOf: store.url)
        reject(.changed) { _ = try store.update(.delete(one.id, confirmedName: oldName)) }
        let afterRejectedDelete = try Data(contentsOf: store.url)
        precondition(afterRejectedDelete == beforeRejectedDelete)
        _ = try store.update(.delete(one.id, confirmedName: "新名称"))
        let afterDelete = try LocalPlaylistStore(url: store.url).load()
        precondition(afterDelete.playlists.count == 1 && afterDelete.playlists[0].id == two.id &&
                     afterDelete.playlists[0].members == [a] && playingSnapshot == [b, a])
        reject(.unavailable) { _ = try store.update(.delete(one.id, confirmedName: "新名称")) }
        let sourceAfter = try Data(contentsOf: source)
        precondition(sourceAfter == original)

        var limit = PlaylistSnapshot()
        for index in 0..<PlaylistSnapshot.maxLists { try limit.apply(.create("Set \(index)"), availableIDs: []) }
        reject(.listLimit) { try limit.apply(.create("Extra"), availableIDs: []) }
        let songs = (0...PlaylistSnapshot.maxMembers).map { _ in UUID() }
        let whole = Set(songs), playlistID = limit.playlists[0].id
        for song in songs.dropLast() { try limit.apply(.add(playlistID, song), availableIDs: whole) }
        reject(.memberLimit) { try limit.apply(.add(playlistID, songs[PlaylistSnapshot.maxMembers]), availableIDs: whole) }
        try limit.validate()

        var future = reopened, duplicate = reopened
        future.version = 2
        duplicate.playlists.append(reopened.playlists[0])
        let protected = [try JSONEncoder().encode(future), try JSONEncoder().encode(duplicate),
                         Data("{".utf8), Data(repeating: 0, count: LocalPlaylistStore.maxBytes + 1)]
        for bytes in protected {
            try bytes.write(to: store.url, options: .atomic)
            reject { _ = try store.update(.create("Must not overwrite")) }
            let actual = try Data(contentsOf: store.url)
            precondition(actual == bytes)
        }
        print("Local playlist identity, limits, persistence, and failure isolation passed")
    }
}
