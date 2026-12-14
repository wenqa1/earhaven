import Foundation

@main enum PortablePreviewDecoderSanity {
    private static let digest = "f8bd8d89a7118e1dd6106af812d39c75d77b38d64ac947687f765e880d7b9a65"
    private static let a = "pending-local:00000000-0000-4000-8000-000000000001"
    private static let b = "pending-local:00000000-0000-4000-8000-000000000002"
    private static let secret = "SYNTHETIC_DROP_ME"
    private static let target = PortableFingerprintRow(id: UUID(), fingerprint: PortableFingerprint(digest, sizeBytes: 88_244))
    private static let media = #"{"title":"短雨","artist":"合成","album":null,"sourceTrackKey":null,"durationMs":2000,"contentSha256":"\#(digest)","contentSizeBytes":88244}"#

    static func main() throws {
        families()
        omission()
        try exactReferences()
        try anonymousPlaylists()
        malformedAndBounds()
        print("Portable preview decoder sanity passed: envelopes, omission, matching, anonymous playlists, strict bounds")
    }

    private static func full(_ field: String = "", type: String = "earhaven-backup", version: String = "11",
                             lists: String = "[]") -> String {
        #"{"type":"\#(type)","schemaVersion":\#(version),"createdAt":0,"appVersion":"fixture","prefs":{"strings":{"ignore":"\#(secret)"},"floats":{"unused":-1.25e-3}},"playlists":\#(lists)\#(field)}"#
    }

    private static func library(_ fields: String) -> String {
        #","localOffline":{"library":{\#(fields)},"creatorCovers":{"ignore":"\#(secret)"}}"#
    }

    private static func mirror(_ lists: String, _ type: String = "earhaven-playlists") -> String {
        #"{"type":"\#(type)","schemaVersion":4,"updatedAtMillis":0,"installSignature":"\#(secret)","playlists":\#(lists)}"#
    }

    private static func playlist(_ payload: String, mode: String = "custom", id: Int = 42) -> String {
        #"{"id":\#(id),"title":"旧歌单","subtitle":"","mode":"\#(mode)","createdAtMillis":0,"customCoverUri":"file:///fixture-only/\#(secret)",\#(payload)}"#
    }

    private static func ready(_ source: String) -> PortableLibraryPreview {
        guard case let .ready(preview) = PortablePreviewDecoder.decode(Data(source.utf8)) else {
            preconditionFailure("Expected a sanitized preview")
        }
        return preview
    }

    private static func rejected(_ source: String, _ reason: PortablePreviewRejection = .malformed) {
        rejected(Data(source.utf8), reason)
    }

    private static func rejected(_ data: Data, _ reason: PortablePreviewRejection = .malformed) {
        guard case let .rejected(actual) = PortablePreviewDecoder.decode(data) else {
            preconditionFailure("Unexpectedly produced a partial or unsupported preview")
        }
        precondition(actual == reason, "Unexpected rejection")
    }

    private static func families() {
        precondition(ready(full(type: "lastwave-backup", version: "10")).format == .fullV10)
        for type in ["earhaven-backup", "lastwave-backup"] {
            precondition(ready(full(type: type)).format == .fullV11)
        }
        for type in ["earhaven-playlists", "lastwave-playlists"] {
            precondition(ready(mirror("[]", type)).format == .playlistMirrorV4)
        }
        for input in [full(type: "other"), full(version: "10"), full(version: "-1"), full(version: "12"),
                      mirror("[]").replacingOccurrences(of: ":4,", with: ":3,"),
                      mirror("[]").replacingOccurrences(of: ":4,", with: ":5,")] {
            rejected(input, .unsupported)
        }
        rejected(full().replacingOccurrences(of: #""type":"earhaven-backup","#, with: ""))
        rejected(full().replacingOccurrences(of: #""schemaVersion":11,"#, with: ""))
        rejected(full(version: #""11""#))
        rejected(full(version: "11.0"))
        rejected(full(#","updatedAtMillis":0"#))
        rejected(full(#","unknownSection":{}"#))
        rejected(mirror("[]").replacingOccurrences(of: #""playlists":[]"#, with: #""playlists":[],"localOffline":{}"#))
    }

    private static func omission() {
        for field in ["", #","localOffline":null"#, #","localOffline":{}"#, #","localOffline":{"library":null}"#] {
            precondition(ready(full(field)).offline == nil)
        }
        precondition(ready(mirror("[]")).offline == nil)
        let omitted = ready(full(library(""))).offline!
        precondition(omitted.catalog == nil && omitted.favorites == nil && omitted.playlists == nil && omitted.categories == nil)
        let empty = ready(full(library(#""pendingMedia":{},"likedUrls":[],"playlists":[],"categories":{"groups":[],"tracks":{}}"#))).offline!
        precondition(empty.catalog == [] && empty.favorites == [] && empty.playlists == [])
        precondition(empty.categories?.groups == [] && empty.categories?.assignments?.isEmpty == true)
        rejected(full(#","localOffline":{"library":false}"#))
    }

    private static func exactReferences() throws {
        let preview = ready(full(library(#"""
            "pendingMedia":{"\#(a)":\#(media)},
            "likedUrls":["\#(a)","\#(a)"],
            "playlists":[{"id":"one","name":"夜航","trackUrls":["\#(b)","\#(a)","\#(b)"]},
                         {"id":"two","name":"海","trackUrls":["\#(a)"]}],
            "categories":{"groups":[{"id":"g","kind":"TAG","name":"雨声"},{"id":"c","kind":"CREATOR","name":"作者"}],
                          "tracks":{"\#(a)":{"creatorId":"c","tagIds":["g","g","absent"]}}}
            """#)))
        let offline = preview.offline!
        let id = offline.catalog![0]
        precondition(offline.favorites == [id])
        precondition(offline.playlists?[0]?.count == 2 && offline.playlists?[0]?.last == id && offline.playlists?[1] == [id])
        let assignment = offline.categories!.assignments![0]
        precondition(assignment.track == id && assignment.creatorIndex == 1 && assignment.tagIndices == [0] && assignment.unknownGroups == 1)
        let matched = try preview.matches(local: [target])
        precondition(matched[id] == .matched(target.id))
        precondition(matched[offline.playlists![0]![0]] == .unknownReference)

        let records = library(#""pendingMedia":{"\#(a)":\#(media)}"#)
        let original = #"{"title":"短雨","artist":"合成","album":null,"durationMs":2000,"ambiguousInBackup":false}"#
        for input in [full(records.replacingOccurrences(of: media, with: original), type: "lastwave-backup", version: "10"),
                      full(records, type: "lastwave-backup", version: "10"),
                      full(records.replacingOccurrences(of: media, with: original))] {
            let legacy = ready(input)
            let legacyMatches = try legacy.matches(local: [target])
            precondition(legacyMatches[legacy.offline!.catalog![0]] == .unverified)
        }
        let duplicate = ready(full(library(#""pendingMedia":{"\#(a)":\#(media),"\#(b)":\#(media)}"#)))
        let collisions = try duplicate.matches(local: [target])
        precondition(duplicate.offline!.catalog!.allSatisfy { collisions[$0] == .ambiguous })
        rejected(full(records.replacingOccurrences(of: digest, with: digest.uppercased())))
        rejected(full(records.replacingOccurrences(of: "88244", with: "0")))
        rejected(full(records.replacingOccurrences(of: a, with: "content://fixtures.invalid/doc")))
        precondition(ready(full(records)).offline!.catalog![0] != id)

        // Preserve distinct Unicode sequences even when Swift's String equality equates them.
        let unicode = ready(full(library(#""pendingMedia":{"é":\#(original),"e\u0301":\#(original)},"likedUrls":["e\u0301","\u00e9"]"#)))
        let exact = unicode.offline!.catalog!
        precondition(exact.count == 2 && exact[0] != exact[1] && unicode.offline!.favorites == [exact[1], exact[0]])
    }

    private static func anonymousPlaylists() throws {
        let first = #"{"name":"同名","url":"content://fixtures.invalid/\#(secret)","image":"https://fixtures.invalid/\#(secret)","contentSha256":"\#(digest)"}"#
        let second = first.replacingOccurrences(of: "invalid/", with: "invalid/other/")
        let custom = playlist(#""tracks":[\#(first),\#(second),\#(first),{"url":null},{}]"#)
        let builtIn = playlist(#""tracks":[]"#, mode: "local", id: 43)
        let mirrorPreview = ready(mirror("[\(custom),\(builtIn)]", "lastwave-playlists"))
        let order = mirrorPreview.customPlaylists[0]
        precondition(mirrorPreview.skippedPlaylists == 1 && order.count == 4 && Set(order).count == 4)
        let unverified = try mirrorPreview.matches(local: [target])
        precondition(order.allSatisfy { unverified[$0] == .unverified })
        let field = library(#""pendingMedia":{"\#(a)":\#(media)}"#)
        let nested = playlist(#""tracksJson":"[{\"url\":\"\#(a)\"}]""#)
        let fullPreview = ready(full(field, lists: "[\(nested)]"))
        let cross = try fullPreview.matches(local: [target])
        precondition(cross[fullPreview.customPlaylists[0][0]] == .unverified)
        precondition(cross[fullPreview.offline!.catalog![0]] == .matched(target.id))
        let printable = "\(String(reflecting: fullPreview)) \(mirrorPreview) \(order) \(cross)"
        for item in [secret, "://", digest, "同名", "旧歌单"] { precondition(!printable.contains(item)) }
        rejected(full(lists: "[\(nested),\(nested)]"))
        let duplicate = playlist(#""tracksJson":"[{\"url\":null,\"url\":\"a\"}]""#)
        rejected(full(lists: "[\(duplicate)]"))
        let badGrammar = playlist(#""tracksJson":"[}""#)
        rejected(full(lists: "[\(badGrammar)]"))
        rejected(mirror("[\(nested)]"))
        let badBuiltIn = playlist(#""tracks":[null]"#, mode: "local")
        rejected(mirror("[\(badBuiltIn)]"))
    }

    private static func malformedAndBounds() {
        let source = full(library(#""likedUrls":["\#(a)"]"#))
        let bytes = Data(source.utf8)
        for length in 0..<bytes.count { rejected(Data(bytes.prefix(length))) }
        rejected(source + "{}")
        rejected(full(#","pre\u0066s":{}"#))
        rejected(full(library(#""likedUrls":null,"likedUrls":[]"#)))
        rejected(full(library(#""playlists":[{"id":"a","name":"n"},{"id":"a","name":"m"}]"#)))
        rejected(full(library(#""categories":{"groups":[{"id":"g","kind":"TAG","name":"x"}],"tracks":{"\#(a)":{"creatorId":"g"}}}"#)))
        for invalid in ["01", "1e", "[1,]", "{x:2}", "/*comment*/0", #""\ud800""#, #""\uDC00""#, #""\x01""#] {
            rejected(full().replacingOccurrences(of: "-1.25e-3", with: invalid))
        }
        rejected(Data([0xC0, 0x80]))
        rejected(Data([0xEF, 0xBB, 0xBF]) + bytes)
        _ = ready(full().replacingOccurrences(of: secret, with: #"笑\ud83d\ude0a"#))
        rejected(Data(repeating: 0, count: PortablePreviewDecoder.maxBytes + 1), .limit)
        let deep = String(repeating: "[", count: 17) + String(repeating: "]", count: 17)
        rejected(full().replacingOccurrences(of: "-1.25e-3", with: deep), .limit)
        let nested = playlist(#""tracksJson":"\#(deep)""#)
        rejected(full(lists: "[\(nested)]"), .limit)
        rejected(full().replacingOccurrences(of: secret, with: String(repeating: "a", count: 256 * 1024 + 1)), .limit)
        rejected(full(lists: "[" + Array(repeating: "{}", count: 257).joined(separator: ",") + "]"), .limit)
        let overRows = String(repeating: "0,", count: 8192)
        rejected(full(library(#""likedUrls":[\#(overRows)0]"#)), .limit)
        let many = "[" + String(repeating: "{},", count: 7999) + "{}]"
        let nestedRows = (1...13).map { playlist(#""tracksJson":"\#(many)""#, mode: "local", id: $0) }
        rejected(full(lists: "[" + nestedRows.joined(separator: ",") + "]"), .limit)
    }
}
