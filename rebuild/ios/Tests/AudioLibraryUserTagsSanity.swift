import Foundation

@main
enum AudioLibraryUserTagsSanity {
    static func reject(_ issue: LocalTagIssue, _ run: () async throws -> Void) async {
        do {
            try await run()
            preconditionFailure("Unexpected tag mutation")
        } catch { precondition(error as? LocalTagIssue == issue) }
    }

    static func main() async throws {
        let fm = FileManager.default
        let root = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let audio = root.appendingPathComponent("Audio", isDirectory: true)
        try fm.createDirectory(at: audio, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: root) }
        let catalogURL = root.appendingPathComponent("MediaCatalog.v1.json")
        let tagsURL = LocalUserTagStore.location(for: catalogURL)
        let checkpoints = root.appendingPathComponent("LocalPlayback", isDirectory: true)
        try fm.createDirectory(at: checkpoints, withIntermediateDirectories: true)
        let checkpointURL = checkpoints.appendingPathComponent("MediaCatalog.v1.json.checkpoint-v1")
        let checkpointFixture = Data([5, 7, 9])
        try checkpointFixture.write(to: checkpointURL)

        var catalog = MediaCatalog()
        let a = try catalog.append("a.wav"), b = try catalog.append("b.wav")
        let parked = try catalog.append("not-mounted.wav")
        try catalog.toggle(a.id)
        let store = MediaIdentityStore(url: catalogURL)
        try store.save(catalog)
        let oldCatalog = try Data(contentsOf: catalogURL)
        let fixtures = [a, b].map { audio.appendingPathComponent($0.fileName) }
        let mediaBytes = Data([0, 1, 2, 3])
        for path in fixtures { try mediaBytes.write(to: path) }

        let actor = AudioLibrary(applicationSupport: root)
        let tagID = LocalUserTagID(value: UUID())
        let empty = try await actor.readUserTags(for: a.id)
        precondition(empty == LocalTagSnapshot() && !fm.fileExists(atPath: tagsURL.path))
        _ = try await actor.editUserTags(.create(id: tagID, name: "雨夜"), for: a.id)
        _ = try await actor.editUserTags(.setMembership(id: tagID, trackIDs: [a.id], present: true), for: a.id)
        await reject(.trackNotRetained) {
            _ = try await actor.editUserTags(.setMembership(id: tagID, trackIDs: [b.id], present: true), for: a.id)
        }
        let renamed = try await actor.editUserTags(.rename(id: tagID, name: "夜航"), for: a.id)
        let reopened = AudioLibrary(applicationSupport: root)
        let actual = try await reopened.readUserTagsForFilter()
        let secondTrack = try await reopened.readUserTags(for: b.id)
        precondition(secondTrack == actual && actual.matchesLibraryFilter(tagID, trackID: a.id) &&
                     !actual.matchesLibraryFilter(tagID, trackID: b.id))
        precondition(actual == renamed.snapshot && actual.tracks[a.id]?.tagIDs == [tagID] &&
                     actual.tracks[b.id] == nil && actual.tags[0].id == tagID && actual.tags[0].name == "夜航")
        // Availability does not define identity. A parked ID is still in the durable catalog.
        let retained = try await reopened.readUserTags(for: parked.id)
        precondition(retained == actual)
        let resultCatalog = try Data(contentsOf: catalogURL)
        let resultCheckpoint = try Data(contentsOf: checkpointURL)
        precondition(resultCatalog == oldCatalog && resultCheckpoint == checkpointFixture)
        for path in fixtures {
            let contents = try Data(contentsOf: path)
            precondition(contents == mediaBytes)
        }
        // Retiring the exact ID while a sheet is open cannot edit the tag or rename it globally.
        catalog.remove(a.id)
        let replacement = try catalog.append(a.fileName)
        try store.save(catalog)
        let preFailure = try Data(contentsOf: tagsURL)
        await reject(.trackNotRetained) { _ = try await reopened.editUserTags(.rename(id: tagID, name: "Other"), for: a.id) }
        let verified = try await reopened.readUserTags(for: replacement.id)
        let afterFailure = try Data(contentsOf: tagsURL)
        precondition(afterFailure == preFailure && verified.tracks[replacement.id] == nil)
        // A failed commit may not silently clear an unreadable file, or resume writes in this actor.
        let future = Data(#"{"version":2,"tags":[],"tracks":[]}"#.utf8)
        try future.write(to: tagsURL, options: .atomic)
        await reject(.storage) { _ = try await reopened.readUserTagsForFilter() }
        await reject(.storage) { _ = try await reopened.editUserTags(.rename(id: tagID, name: "Other"), for: b.id) }
        let protected = try Data(contentsOf: tagsURL)
        precondition(protected == future)
        try preFailure.write(to: tagsURL, options: .atomic)
        await reject(.storage) { _ = try await reopened.readUserTags(for: b.id) }

        print("AudioLibrary user tags: exact retained identity, cold store, sibling isolation and protected failure passed")
    }
}
