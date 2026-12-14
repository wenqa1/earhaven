import Foundation

enum PortableMatchFormat: Equatable { case fullV10, fullV11, playlistMirrorV4 }

struct PortableFingerprint: Equatable {
    let sha256: String
    let sizeBytes: Int64?

    init?(_ sha256: String, sizeBytes: Int64? = nil) {
        guard sha256.utf8.prefix(65).count == 64,
              sha256.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }),
              sizeBytes.map({ $0 > 0 }) ?? true else { return nil }
        self.sha256 = sha256
        self.sizeBytes = sizeBytes
    }
}

struct PortableFingerprintRow: Equatable {
    let id: UUID
    let fingerprint: PortableFingerprint?
}

enum PortableTrackMatch: Equatable {
    case matched(UUID), unverified, missing, ambiguous, sizeMismatch, unknownReference
}

enum PortableMatchFailure: Error { case limit, conflictingID }

struct PortableTrackMatches {
    fileprivate let matches: [UUID: PortableTrackMatch]

    subscript(_ id: UUID) -> PortableTrackMatch { matches[id] ?? .unknownReference }

    func members(_ order: [UUID]) throws -> [(UUID, PortableTrackMatch)] {
        guard order.count <= PortableTrackMatching.maxRows else { throw PortableMatchFailure.limit }
        var seen = Set<UUID>()
        return order.compactMap { seen.insert($0).inserted ? ($0, self[$0]) : nil }
    }
}

enum PortableTrackMatching {
    static let maxRows = 8_192

    /// Same rules as the Android preview helper; no URI, filename, preferences or write API.
    static func preview(format: PortableMatchFormat, source: [PortableFingerprintRow], local: [PortableFingerprintRow]) throws -> PortableTrackMatches {
        let refs = try uniqueRows(source)
        guard local.count <= maxRows else { throw PortableMatchFailure.limit }
        guard format == .fullV11 else { return PortableTrackMatches(matches: refs.mapValues { _ in .unverified }) }
        let targets = try uniqueRows(local).values
        var candidates: [String: [PortableFingerprintRow]] = [:]
        for row in targets {
            if let hash = row.fingerprint?.sha256 { candidates[hash, default: []].append(row) }
        }
        var sourceCounts: [String: Int] = [:]
        for row in refs.values {
            if let hash = row.fingerprint?.sha256 { sourceCounts[hash, default: 0] += 1 }
        }
        return PortableTrackMatches(matches: refs.mapValues { row in
            guard let mark = row.fingerprint else { return .unverified }
            let alternatives = candidates[mark.sha256, default: []]
            guard sourceCounts[mark.sha256] == 1, alternatives.count <= 1 else { return .ambiguous }
            guard let candidate = alternatives.first else { return .missing }
            if let size = candidate.fingerprint?.sizeBytes, let expected = mark.sizeBytes, size != expected {
                return .sizeMismatch
            }
            return .matched(candidate.id)
        })
    }

    private static func uniqueRows(_ rows: [PortableFingerprintRow]) throws -> [UUID: PortableFingerprintRow] {
        guard rows.count <= maxRows else { throw PortableMatchFailure.limit }
        var result: [UUID: PortableFingerprintRow] = [:]
        for row in rows {
            if let previous = result[row.id], previous != row { throw PortableMatchFailure.conflictingID }
            result[row.id] = row
        }
        return result
    }
}
