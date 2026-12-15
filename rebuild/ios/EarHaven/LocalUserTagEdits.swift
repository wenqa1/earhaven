import Foundation

// Tag and creator UUIDs have separate namespaces. Track UUIDs belong to MediaCatalog.
struct LocalUserTagID: Hashable { let value: UUID }
struct LocalCreatorID: Hashable { let value: UUID }

struct LocalUserTag: Equatable, Identifiable {
    let id: LocalUserTagID
    var name: String
}

struct LocalTrackOrganization: Equatable {
    let creatorID: LocalCreatorID?
    var tagIDs: Set<LocalUserTagID>

    init(creatorID: LocalCreatorID? = nil, tagIDs: Set<LocalUserTagID> = []) {
        self.creatorID = creatorID
        self.tagIDs = tagIDs
    }
}

struct LocalTagSnapshot: Equatable {
    static let schema = 1
    static let maxTags = 128
    static let maxTracks = 256
    static let maxSelection = 128

    var version = LocalTagSnapshot.schema
    var tags: [LocalUserTag] = []
    var tracks: [UUID: LocalTrackOrganization] = [:]

    // A selected tag matches only an exact retained identifier, never a filename.
    func matchesLibraryFilter(_ selection: LocalUserTagID?, trackID: UUID?) -> Bool {
        guard let selection else { return true }
        guard let trackID else { return false }
        return tracks[trackID]?.tagIDs.contains(selection) == true
    }
}

enum LocalTagEdit {
    case create(id: LocalUserTagID, name: String)
    case rename(id: LocalUserTagID, name: String)
    case setMembership(id: LocalUserTagID, trackIDs: [UUID], present: Bool)
}

struct LocalTagChange: Equatable {
    let snapshot: LocalTagSnapshot
    let changed: Bool
}

enum LocalTagIssue: Error, Equatable {
    case unsupportedVersion, invalidSnapshot, invalidName, duplicateName, idConflict
    case missingTag, trackNotRetained, emptySelection, capacity, storage
}

enum LocalUserTagEdits {
    /// Retained means in the durable catalog, not merely visible, mounted or playable.
    static func apply(_ edit: LocalTagEdit, to before: LocalTagSnapshot, retained: Set<UUID>) throws -> LocalTagChange {
        try validate(before)
        var after = before
        switch edit {
        case .create(let id, let raw):
            try define(id, raw, creating: true, in: &after)
        case .rename(let id, let raw):
            try define(id, raw, creating: false, in: &after)
        case .setMembership(let id, let trackIDs, let present):
            guard before.tags.contains(where: { $0.id == id }) else { throw LocalTagIssue.missingTag }
            guard !trackIDs.isEmpty else { throw LocalTagIssue.emptySelection }
            guard trackIDs.count <= LocalTagSnapshot.maxSelection else { throw LocalTagIssue.capacity }
            let selection = Set(trackIDs)
            guard selection.isSubset(of: retained) else { throw LocalTagIssue.trackNotRetained }
            if present {
                let additional = selection.filter { before.tracks[$0] == nil }.count
                guard before.tracks.count + additional <= LocalTagSnapshot.maxTracks else { throw LocalTagIssue.capacity }
            }
            for trackID in selection {
                var row = before.tracks[trackID] ?? LocalTrackOrganization()
                guard row.tagIDs.contains(id) != present else { continue }
                if present { row.tagIDs.insert(id) } else { row.tagIDs.remove(id) }
                after.tracks[trackID] = row.creatorID == nil && row.tagIDs.isEmpty ? nil : row
            }
        }
        return LocalTagChange(snapshot: after, changed: after != before)
    }

    static func validate(_ snapshot: LocalTagSnapshot) throws {
        guard snapshot.version == LocalTagSnapshot.schema else { throw LocalTagIssue.unsupportedVersion }
        guard snapshot.tags.count <= LocalTagSnapshot.maxTags,
              snapshot.tracks.count <= LocalTagSnapshot.maxTracks else { throw LocalTagIssue.invalidSnapshot }
        var ids = Set<LocalUserTagID>(), keys = Set<String>()
        for tag in snapshot.tags {
            // Swift String equality alone treats NFC and NFD as identical. Stored names must be NFC.
            guard let clean = displayName(tag.name), clean.utf8.elementsEqual(tag.name.utf8),
                  ids.insert(tag.id).inserted, keys.insert(nameKey(clean)).inserted else {
                throw LocalTagIssue.invalidSnapshot
            }
        }
        for row in snapshot.tracks.values {
            guard row.creatorID != nil || !row.tagIDs.isEmpty, row.tagIDs.isSubset(of: ids) else {
                throw LocalTagIssue.invalidSnapshot
            }
        }
    }

    private static func define(_ id: LocalUserTagID, _ raw: String, creating: Bool,
                               in state: inout LocalTagSnapshot) throws {
        let index = state.tags.firstIndex { $0.id == id }
        guard creating || index != nil else { throw LocalTagIssue.missingTag }
        guard let name = displayName(raw) else { throw LocalTagIssue.invalidName }
        if let index, state.tags[index].name == name { return }
        if creating && index != nil { throw LocalTagIssue.idConflict }
        let key = nameKey(name)
        guard !state.tags.contains(where: { $0.id != id && nameKey($0.name) == key }) else {
            throw LocalTagIssue.duplicateName
        }
        if let index {
            state.tags[index].name = name
        } else {
            guard state.tags.count < LocalTagSnapshot.maxTags else { throw LocalTagIssue.capacity }
            state.tags.append(LocalUserTag(id: id, name: name))
        }
    }

    private static func displayName(_ raw: String) -> String? {
        guard let clean = try? PlaylistSnapshot.normalizedName(raw) else { return nil }
        return try? PlaylistSnapshot.normalizedName(clean.precomposedStringWithCanonicalMapping)
    }

    private static func nameKey(_ nfc: String) -> String {
        nfc.lowercased().precomposedStringWithCanonicalMapping
    }
}
