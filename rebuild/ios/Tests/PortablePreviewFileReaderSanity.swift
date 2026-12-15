import Foundation
#if os(Linux)
import Glibc
#endif

@main enum PortablePreviewFileReaderSanity {
    private static let secret = "FIXTURE_NEVER_EXPOSE"
    private static let reference = "pending-local:00000000-0000-4000-8000-000000000001"
    private static let legacy = #"{"type":"lastwave-backup","schemaVersion":10,"createdAt":0,"appVersion":"test","prefs":{},"playlists":[]}"#
    private static let mirror = #"{"type":"lastwave-playlists","schemaVersion":4,"updatedAtMillis":0,"installSignature":"\#(secret)","playlists":[]}"#
    private static let full = #"""
        {"type":"earhaven-backup","schemaVersion":11,"createdAt":0,"appVersion":"test","prefs":{"strings":{"opaque":"\#(secret)"}},"playlists":[],
         "localOffline":{"library":{
            "pendingMedia":{"\#(reference)":{"title":"\#(secret)","artist":"fixture","album":null,"durationMs":2000}},
            "likedUrls":["\#(reference)","\#(reference)"],
            "playlists":[{"id":"\#(secret)","name":"\#(secret)","trackUrls":["\#(reference)"]}],
            "categories":{"groups":[{"id":"t","kind":"TAG","name":"\#(secret)"},{"id":"c","kind":"CREATOR","name":"\#(secret)"}],"tracks":{}}
         }}}
        """#

    static func main() throws {
        try projection()
        try boundsAndErrors()
        try cancellation()
        #if os(Linux)
        try localDescriptors()
        print("Portable backup reader: Linux file checks passed")
        #endif
        print("Portable backup reader: count-only data, limits and cancellation passed")
    }

    private static func fromData(_ bytes: Data) throws -> PortableBackupReview {
        var offset = 0
        return try PortablePreviewFileReader.review(readChunk: { amount in
            // Deliberately short; only a zero-length read means EOF.
            let end = min(bytes.count, offset + min(amount, 113))
            defer { offset = end }
            return bytes.subdata(in: offset..<end)
        }, verifyEOF: { precondition($0 == bytes.count) }, checkCancellation: {})
    }

    private static func projection() throws {
        let value = try fromData(Data(full.utf8))
        let expected = PortableBackupSummary(
            format: .fullV11, customPlaylists: 0, skippedPlaylists: 0,
            offlineSectionSupplied: true, offlineTracks: 1, offlinePlaylists: 1,
            offlineFavorites: 1, creators: 1, tags: 1)
        precondition(value == .summary(expected))
        let printable = String(reflecting: value)
        precondition(!printable.contains(secret) && !printable.contains(reference) && !printable.contains("://"))
        guard case let .summary(v10) = try fromData(Data(legacy.utf8)),
              case let .summary(v4) = try fromData(Data(mirror.utf8)) else {
            preconditionFailure("Missing reviewed format")
        }
        precondition(v10.format == .fullV10 && v4.format == .playlistMirrorV4)
        precondition(!v10.offlineSectionSupplied && v10.offlineFavorites == nil)
        precondition(!v4.offlineSectionSupplied && v4.offlinePlaylists == nil)
        let empty = legacy.dropLast() + #","localOffline":{"library":{"likedUrls":[]}}}"#
        guard case let .summary(supplied) = try fromData(Data(empty.utf8)) else {
            preconditionFailure("Empty section lost")
        }
        precondition(supplied.offlineSectionSupplied && supplied.offlineFavorites == 0 &&
                     supplied.offlinePlaylists == nil && supplied.offlineTracks == nil)
    }

    private static func boundsAndErrors() throws {
        let limit = PortablePreviewDecoder.maxBytes
        for excess in [0, 1] {
            var bytes = Data(legacy.utf8)
            bytes.append(Data(repeating: 0x20, count: limit + excess - bytes.count))
            var offset = 0
            var last = 0
            let result = try PortablePreviewFileReader.review(readChunk: { amount in
                precondition(1...16_384 ~= amount)
                last = amount
                let end = min(bytes.count, offset + amount)
                defer { offset = end }
                return bytes.subdata(in: offset..<end)
            }, verifyEOF: { precondition(excess == 0 && $0 == limit) }, checkCancellation: {})
            precondition(last == 1 && offset == limit + excess)
            if excess == 1 { precondition(result == .limit) }
            else if case .summary = result {} else { preconditionFailure("Exact limit not accepted") }
        }
        let bad = try fromData(Data(#"{"schemaVersion":11,"schemaVersion":12}"#.utf8))
        let unsupported = try fromData(Data(legacy.replacingOccurrences(of: "10", with: "12").utf8))
        let untrustedLength = try PortablePreviewFileReader.review(
            readChunk: { Data(repeating: 0, count: $0 + 1) }, checkCancellation: {})
        let failure = try PortablePreviewFileReader.review(readChunk: { _ in
            throw NSError(domain: secret, code: 1)
        }, checkCancellation: {})
        precondition(bad == .invalid && unsupported == .unsupported &&
                     untrustedLength == .unreadable && failure == .unreadable)
    }

    private static func cancellation() throws {
        for cancelAfter in [0, 1] {
            var reads = 0
            do {
                _ = try PortablePreviewFileReader.review(readChunk: { _ in
                    reads += 1
                    return Data([0x7b])
                }, checkCancellation: {
                    if reads == cancelAfter { throw CancellationError() }
                })
                preconditionFailure("Cancellation silently produced a preview")
            } catch is CancellationError {
                precondition(reads == cancelAfter)
            }
        }
    }

    #if os(Linux)
    private static func localDescriptors() throws {
        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at: folder, withIntermediateDirectories: false)
        defer { try? fm.removeItem(at: folder) }
        let input = folder.appendingPathComponent("source.json")
        let original = Data(full.utf8)
        try original.write(to: input)
        let expected = try fromData(original)
        let reviewed = try PortablePreviewFileReader.reviewHostFixture(input)
        precondition(reviewed == expected)
        let after = try Data(contentsOf: input)
        precondition(after == original)

        let link = folder.appendingPathComponent("alias.json")
        try fm.createSymbolicLink(at: link, withDestinationURL: input)
        let pipe = folder.appendingPathComponent("pipe.json")
        let created = pipe.withUnsafeFileSystemRepresentation { path in
            guard let path else { return Int32(-1) }
            return mkfifo(path, 0o600)
        }
        precondition(created == 0)
        for candidate in [link, folder, pipe, folder.appendingPathComponent("missing.json"),
                          URL(string: "https://example.invalid/test.json")!] {
            let rejected = try PortablePreviewFileReader.reviewHostFixture(candidate)
            precondition(rejected == .unreadable)
        }

        let long = folder.appendingPathComponent("too-large.json")
        var padded = Data(legacy.utf8)
        padded.append(Data(repeating: 0x20, count: PortablePreviewDecoder.maxBytes + 1 - padded.count))
        try padded.write(to: long)
        let oversized = try PortablePreviewFileReader.reviewHostFixture(long)
        precondition(oversized == .limit)

        var checks = 0
        let changed = try PortablePreviewFileReader.reviewHostFixture(input, checkCancellation: {
            checks += 1
            if checks == 4 { try Data(legacy.utf8).write(to: input) }
        })
        precondition(changed == .unreadable) // Length/timestamp mismatch cannot yield a partial preview.
    }
    #endif
}
