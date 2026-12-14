import Foundation

@main
struct MediaIdentityMigrationSanity {
    struct CheckFailed: Error { let message: String }

    static func require(_ condition: @autoclosure () throws -> Bool, _ message: String) throws {
        if try !condition() { throw CheckFailed(message: message) }
    }

    static func rejects(_ message: String, _ operation: () throws -> Void) throws {
        do { try operation() }
        catch { return }
        throw CheckFailed(message: message)
    }

    static func main() throws {
        let files = FileManager.default
        let directory = files.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: directory) }
        let store = MediaIdentityStore(url: directory.appendingPathComponent("identity.json"))
        let composed = "caf\u{00e9}.wav"
        let decomposed = "cafe\u{0301}.wav"
        let names = ["Same.wav", "same.wav", composed, decomposed, "副本.wav", "Same.wav", "../escape"]
        let old: [Any] = ["Same.wav", "Same.wav", decomposed, "missing.wav", "../escape", 42, ""]
        let initial = try store.open(fileNames: names, legacyFavorites: old)
        guard let first = initial.id(for: "Same.wav"), let other = initial.id(for: "same.wav"),
              let changedBytes = initial.id(for: decomposed) else { throw CheckFailed(message: "missing ID") }
        try require(initial.entries.count == 5, "unsafe or duplicate locator accepted")
        try require(first != other && initial.id(for: composed) != changedBytes, "a nonexact name matched")
        try require(initial.favorites == [first, changedBytes], "unmatched legacy favorite imported")
        try require(try store.open(fileNames: Array(names.reversed()), legacyFavorites: []) == initial,
                    "ID changed when reopening without reading legacy values")
        let missing = try store.open(fileNames: names.filter { $0 != "Same.wav" }, legacyFavorites: old)
        try require(missing == initial, "missing copy lost its reserved ID and favorite")
        var next = missing
        try rejects("reserved filename reused") { _ = try next.append("Same.wav") }
        let replacement = try next.append("Same (2).wav")
        try require(replacement.id != first && !next.favorites.contains(replacement.id), "new import inherited stale favorite")
        try next.toggle(other)
        try store.save(next)
        next = try store.open(fileNames: names + [replacement.fileName], legacyFavorites: [])
        try require(next.favorites.contains(other), "new UUID favorite not persisted")
        try next.toggle(other)
        next.remove(first)
        try store.save(next)
        let after = try store.open(fileNames: names.filter { $0 != "Same.wav" } + [replacement.fileName], legacyFavorites: old)
        try require(after == next && after.id(for: "Same.wav") == nil && !after.favorites.contains(first),
                    "removal/toggle not persisted or old favorite retriggered")

        var invalid = next
        invalid.entries.append(invalid.entries[0])
        try rejects("duplicate catalog entry was saved") { try store.save(invalid) }
        invalid = next
        invalid.favorites.insert(UUID())
        try rejects("dangling favorite was saved") { try store.save(invalid) }
        invalid = next
        invalid.version = 2
        let future = try JSONEncoder().encode(invalid)
        try future.write(to: store.url)
        try rejects("future schema was opened") { _ = try store.open(fileNames: names, legacyFavorites: old) }
        try require(try Data(contentsOf: store.url) == future, "future store overwritten")
        let corrupt = Data("truncated-json{".utf8)
        try corrupt.write(to: store.url)
        try rejects("corrupt schema was opened") { _ = try store.open(fileNames: names, legacyFavorites: old) }
        try require(try Data(contentsOf: store.url) == corrupt, "corrupt store overwritten")

        let unprepared = directory.appendingPathComponent("missing-parent", isDirectory: true)
        let retry = MediaIdentityStore(url: unprepared.appendingPathComponent("identity.json"))
        try rejects("store write falsely reported success") { _ = try retry.open(fileNames: names, legacyFavorites: old) }
        try files.createDirectory(at: unprepared, withIntermediateDirectories: false)
        let retried = try retry.open(fileNames: names, legacyFavorites: old)
        try require(retried.entries.count == 5 && retried.favorites.count == 2, "write failure prevented real migration retry")
        print("Media identity migration sanity passed")
    }
}
