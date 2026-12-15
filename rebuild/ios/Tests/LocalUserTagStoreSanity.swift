import Foundation

@main
enum LocalUserTagStoreSanity {
    static let dream = LocalUserTagID(value: UUID(uuidString: "aaaaaaaa-0000-0000-0000-000000000001")!)
    static let rain = LocalUserTagID(value: UUID())
    static let extra = LocalUserTagID(value: UUID())
    static let a = UUID(), b = UUID(), parked = UUID()
    static let retained: Set<UUID> = [a, b]
    static let creator = LocalCreatorID(value: dream.value)
    static let base = LocalTagSnapshot(
        tags: [LocalUserTag(id: dream, name: "Café Rock"), LocalUserTag(id: rain, name: "雨夜")],
        tracks: [a: LocalTrackOrganization(creatorID: creator, tagIDs: [rain]),
                 parked: LocalTrackOrganization(tagIDs: [dream])]
    )

    static func reject(_ issue: LocalTagIssue, _ operation: () throws -> Void) {
        do {
            try operation()
            preconditionFailure("Invalid operation accepted")
        } catch { precondition(error as? LocalTagIssue == issue) }
    }

    static func apply(_ edit: LocalTagEdit, to state: LocalTagSnapshot = base) throws -> LocalTagChange {
        try LocalUserTagEdits.apply(edit, to: state, retained: retained)
    }

    static func names() throws {
        let add = LocalTagEdit.create(id: extra, name: "  夜间\u{3000}现场  ")
        let added = try apply(add)
        precondition(added.changed && added.snapshot.tags == base.tags + [LocalUserTag(id: extra, name: "夜间 现场")])
        precondition(added.snapshot.tracks == base.tracks)
        let replay = try apply(add, to: added.snapshot)
        precondition(!replay.changed && replay.snapshot == added.snapshot)
        reject(.idConflict) { _ = try apply(.create(id: extra, name: "Another"), to: added.snapshot) }
        reject(.missingTag) { _ = try apply(.rename(id: extra, name: "Other")) }
        reject(.duplicateName) { _ = try apply(.rename(id: dream, name: "  雨夜 ")) }
        reject(.duplicateName) { _ = try apply(.create(id: extra, name: "cafe\u{0301} rock")) }
        let same = try apply(.rename(id: dream, name: "Cafe\u{0301} Rock"))
        precondition(!same.changed)
        let upper = try apply(.rename(id: dream, name: "CAFÉ ROCK"))
        precondition(upper.changed && upper.snapshot.tags[0] == LocalUserTag(id: dream, name: "CAFÉ ROCK"))
        precondition(upper.snapshot.tracks == base.tracks)
        for name in ["Cafe Rock", "Ｃafé Rock", "👩\u{200d}🎧", String(repeating: "夜", count: 80)] {
            let valid = try apply(.create(id: extra, name: name))
            precondition(valid.changed)
        }
        for bad in ["", "　", "\u{200c}", "a\u{0000}b", "a\nb", "a\u{2028}b", "a\u{202e}b",
                    String(repeating: " ", count: 320) + "a", String(repeating: "🎵", count: 81)] {
            reject(.invalidName) { _ = try apply(.create(id: extra, name: bad)) }
        }
        var invalid = base
        invalid.version += 1
        reject(.unsupportedVersion) { _ = try apply(add, to: invalid) }
        invalid = base
        invalid.tags.append(LocalUserTag(id: dream, name: "Another"))
        reject(.invalidSnapshot) { _ = try apply(add, to: invalid) }
        invalid = base
        invalid.tags[0].name = "Cafe\u{0301} Rock"
        reject(.invalidSnapshot) { _ = try apply(add, to: invalid) }
        invalid = base
        invalid.tracks[b] = LocalTrackOrganization(tagIDs: [extra])
        reject(.invalidSnapshot) { _ = try apply(add, to: invalid) }
    }

    static func membersAndBounds() throws {
        let add = LocalTagEdit.setMembership(id: dream, trackIDs: [a, b, a], present: true)
        let added = try apply(add).snapshot
        precondition(added.tracks[a] == LocalTrackOrganization(creatorID: creator, tagIDs: [rain, dream]))
        precondition(added.tracks[b] == LocalTrackOrganization(tagIDs: [dream]))
        precondition(added.tracks[parked] == base.tracks[parked] && added.tags == base.tags)
        let same = try apply(add, to: added)
        precondition(!same.changed)
        let remove = LocalTagEdit.setMembership(id: dream, trackIDs: [b, a], present: false)
        let restored = try apply(remove, to: added)
        let repeated = try apply(remove, to: restored.snapshot)
        precondition(restored.snapshot == base && !repeated.changed)
        let creatorOnly = try apply(.setMembership(id: rain, trackIDs: [a], present: false))
        precondition(creatorOnly.snapshot.tracks[a] == LocalTrackOrganization(creatorID: creator))
        for present in [true, false] {
            reject(.trackNotRetained) { _ = try apply(.setMembership(id: dream, trackIDs: [a, parked], present: present)) }
        }
        reject(.emptySelection) { _ = try apply(.setMembership(id: rain, trackIDs: [], present: true)) }
        reject(.missingTag) { _ = try apply(.setMembership(id: extra, trackIDs: [a], present: true)) }
        let many = Array(repeating: a, count: 129)
        reject(.capacity) { _ = try apply(.setMembership(id: dream, trackIDs: many, present: true)) }
        let tags = (0..<128).map { LocalUserTag(id: LocalUserTagID(value: UUID()), name: "Tag \($0)") }
        let all = Set(tags.map(\.id))
        var full = LocalTagSnapshot(tags: tags)
        for _ in 0..<256 { full.tracks[UUID()] = LocalTrackOrganization(creatorID: creator, tagIDs: all) }
        reject(.capacity) { _ = try apply(.create(id: extra, name: "New"), to: full) }
        reject(.capacity) { _ = try apply(.setMembership(id: tags[0].id, trackIDs: [a, b], present: true), to: full) }
        let replay = try apply(.create(id: tags[0].id, name: "Tag 0"), to: full)
        precondition(!replay.changed)
        let roundTrip = try LocalUserTagCodec.parse(LocalUserTagCodec.encode(full))
        precondition(roundTrip == full)
    }

    static func wire() throws {
        let tagID = dream.value.uuidString.lowercased(), trackID = a.uuidString.lowercased()
        let tag = #"{"id":"\#(tagID)","name":"Café"}"#
        let row = #"{"id":"\#(trackID)","creatorId":null,"tagIds":["\#(tagID)"]}"#
        let good = #"{"version":1,"tags":[\#(tag)],"tracks":[\#(row)]}"#
        let decoded = try LocalUserTagCodec.parse(Data(good.utf8))
        precondition(decoded.tracks[a] == LocalTrackOrganization(tagIDs: [dream]))
        let special = try apply(.create(id: extra, name: " 🎤 : \" , ] } \\ ")).snapshot
        let encoded = try LocalUserTagCodec.encode(special)
        let parsed = try LocalUserTagCodec.parse(encoded)
        let reencoded = try LocalUserTagCodec.encode(parsed)
        precondition(parsed == special && reencoded == encoded)
        let bad = [
            good + "!", good.replacingOccurrences(of: "version", with: "path"),
            good.replacingOccurrences(of: "Café", with: "Cafe\u{0301}"),
            good.replacingOccurrences(of: tagID, with: tagID.uppercased()),
            good.replacingOccurrences(of: trackID, with: "not-a-uuid"),
            good.replacingOccurrences(of: "null", with: "false"),
            good.replacingOccurrences(of: tag, with: tag + "," + tag),
            good.replacingOccurrences(of: row, with: row + "," + row),
            good.replacingOccurrences(of: row, with: row + ","),
            good.replacingOccurrences(of: #""creatorId":null,"#, with: ""),
            good.replacingOccurrences(of: #""name":"#, with: #""uri":1,"name":"#),
            good.replacingOccurrences(of: #""version":1"#, with: #""version":2,"version":1"#),
            good.replacingOccurrences(of: #"["\#(tagID)"]"#, with: #"["\#(tagID)","\#(tagID)"]"#),
            good.replacingOccurrences(of: #"["\#(tagID)"]"#, with: "[]")
        ] + ["2", "true", "1.0", "\"1\""].map { good.replacingOccurrences(of: ":1,", with: ":\($0),") }
        for value in bad {
            let store = LocalUserTagStore(readEncoded: { Data(value.utf8) },
                                          commitEncoded: { _ in preconditionFailure("Unexpected write") })
            reject(.storage) { _ = try store.load() }
            reject(.storage) { _ = try store.edit(.rename(id: dream, name: "New"), retained: retained) }
        }
    }

    static func acknowledgements() throws {
        var disk: Data?
        var writes = 0
        func open() -> LocalUserTagStore {
            LocalUserTagStore(readEncoded: { disk }, commitEncoded: { writes += 1; disk = $0; return true })
        }
        let request = LocalTagEdit.create(id: dream, name: "雨声")
        let added = try open().edit(request, retained: retained)
        let second = open()
        let replay = try second.edit(request, retained: retained)
        precondition(added.changed && !replay.changed && added.snapshot == replay.snapshot && writes == 1)
        reject(.trackNotRetained) {
            _ = try second.edit(.setMembership(id: dream, trackIDs: [b, parked], present: true), retained: retained)
        }
        let unchanged = try second.load()
        precondition(unchanged == added.snapshot && writes == 1)

        let old = try LocalUserTagCodec.encode(base)
        for mode in 0..<3 {
            var calls = 0
            let store = LocalUserTagStore(readEncoded: { old }, commitEncoded: { _ in
                calls += 1
                if mode == 0 { throw LocalTagIssue.storage }
                return mode == 2 // A false acknowledgement OR a missing read-back must fail closed.
            })
            let loaded = try store.load()
            precondition(loaded == base)
            for _ in 0...1 {
                reject(.storage) { _ = try store.edit(.rename(id: dream, name: "Quiet"), retained: retained) }
            }
            reject(.storage) { _ = try store.load() }
            precondition(calls == 1)
        }
    }

    static func files() throws {
        let fm = FileManager.default
        let directory = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try fm.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: directory) }
        let catalog = directory.appendingPathComponent("catalog.json")
        let audio = directory.appendingPathComponent("audio-fixture")
        let url = LocalUserTagStore.location(for: catalog)
        let original = Data([0, 1, 2, 3])
        try original.write(to: catalog)
        try original.write(to: audio)
        let store = LocalUserTagStore(catalogURL: catalog)
        let empty = try store.load()
        precondition(empty == LocalTagSnapshot() && !fm.fileExists(atPath: url.path))
        _ = try store.edit(.create(id: dream, name: "夜航"), retained: retained)
        _ = try store.edit(.setMembership(id: dream, trackIDs: [a], present: true), retained: retained)
        let updated = try store.edit(.rename(id: dream, name: "深海"), retained: retained)
        let reopened = try LocalUserTagStore(catalogURL: catalog).load()
        precondition(reopened == updated.snapshot && reopened.tracks[a]?.tagIDs == [dream] && reopened.tracks[b] == nil)
        let future = Data(#"{"version":2,"tags":[],"tracks":[]}"#.utf8)
        try future.write(to: url, options: .atomic)
        // Do not overwrite a newer file using an older in-memory result.
        reject(.storage) { _ = try store.edit(.rename(id: dream, name: "New"), retained: retained) }
        let actual = try Data(contentsOf: url)
        precondition(actual == future)
        for data in [future, Data(), Data([0xff]), Data(repeating: 0, count: LocalUserTagCodec.maxBytes + 1)] {
            try data.write(to: url, options: .atomic)
            let unsafe = LocalUserTagStore(catalogURL: catalog)
            reject(.storage) { _ = try unsafe.edit(.create(id: extra, name: "New"), retained: retained) }
            let after = try Data(contentsOf: url)
            precondition(after == data)
        }
        try fm.removeItem(at: url)
        try fm.createSymbolicLink(at: url, withDestinationURL: audio)
        reject(.storage) { _ = try LocalUserTagStore(catalogURL: catalog).load() }
        let savedCatalog = try Data(contentsOf: catalog), savedAudio = try Data(contentsOf: audio)
        precondition(savedCatalog == original && savedAudio == original)
    }

    static func libraryFilter() throws {
        let selected = LocalTagEdit.setMembership(id: dream, trackIDs: [a, b], present: true)
        let members = try apply(selected).snapshot
        let replacement = UUID()
        let visible = [replacement, b, a]
        precondition(visible.filter { members.matchesLibraryFilter(dream, trackID: $0) } == [b, a])
        precondition(visible.filter { members.matchesLibraryFilter(nil, trackID: $0) } == visible)
        precondition(!members.matchesLibraryFilter(dream, trackID: nil))
        precondition(!members.matchesLibraryFilter(extra, trackID: b))
        // Upstream scope and downstream text matching are independent intersections.
        let favorites: Set<UUID> = [a, replacement]
        let textHits: Set<UUID> = [a, replacement]
        let scoped = visible.filter { favorites.contains($0) }
        precondition(scoped.filter { members.matchesLibraryFilter(dream, trackID: $0) && textHits.contains($0) } == [a])
        let renamed = try apply(.rename(id: dream, name: "夜航"), to: members).snapshot
        precondition(renamed.matchesLibraryFilter(dream, trackID: a))
        let removed = try apply(.setMembership(id: dream, trackIDs: [a], present: false), to: renamed).snapshot
        precondition(!removed.matchesLibraryFilter(dream, trackID: a) && removed.matchesLibraryFilter(dream, trackID: b))

        var disk = try LocalUserTagCodec.encode(members)
        let tags = LocalUserTagStore(readEncoded: { disk }, commitEncoded: { _ in
            preconditionFailure("A read-only filter must not write")
        })
        let confirmed = try tags.loadVerified()
        precondition(confirmed == members)
        let original = disk
        disk = Data(#"{"version":2,"tags":[],"tracks":[]}"#.utf8)
        reject(.storage) { _ = try tags.loadVerified() }
        precondition(confirmed.matchesLibraryFilter(dream, trackID: a))
        disk = original
        reject(.storage) { _ = try tags.loadVerified() }
    }

    static func main() throws {
        try names()
        try libraryFilter()
        try membersAndBounds()
        try wire()
        try acknowledgements()
        try files()
        print("Local user tags: stable identity, bounded edits, strict v1, write acknowledgement and private reopen passed")
    }
}
