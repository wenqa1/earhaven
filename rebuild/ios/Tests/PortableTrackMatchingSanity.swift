import Foundation

@main enum PortableTrackMatchingSanity {
    static func main() throws {
        let from = UUID(), sibling = UUID(), to = UUID(), other = UUID()
        let hash = "f8bd8d89a7118e1dd6106af812d39c75d77b38d64ac947687f765e880d7b9a65"
        let a = PortableFingerprint(hash, sizeBytes: 88_244)!
        let b = PortableFingerprint("93502ea7e77e6a5b1396078d8fb7be08636af82c4a3c2436c472624bacce06e1", sizeBytes: 88_244)!
        func row(_ id: UUID, _ mark: PortableFingerprint?) -> PortableFingerprintRow {
            PortableFingerprintRow(id: id, fingerprint: mark)
        }
        func preview(_ src: [PortableFingerprintRow], _ dst: [PortableFingerprintRow]) throws -> PortableTrackMatches {
            try PortableTrackMatching.preview(format: .fullV11, source: src, local: dst)
        }
        let matches = try preview([row(from, a), row(from, a), row(sibling, b)], [row(to, a), row(to, a)])
        precondition(matches[from] == .matched(to) && matches[sibling] == .missing && matches[other] == .unknownReference)
        let firstOrder = try matches.members([sibling, from, from])
        let otherList = try matches.members([from])
        precondition(firstOrder.map { $0.0 } == [sibling, from] && otherList.first?.1 == .matched(to))
        let left = try preview([row(from, a), row(sibling, a)], [row(to, a)])
        let right = try preview([row(from, a)], [row(to, a), row(other, a)])
        precondition(left[from] == .ambiguous && left[sibling] == .ambiguous && right[from] == .ambiguous)
        for family in [PortableMatchFormat.fullV10, .playlistMirrorV4] {
            let legacy = try PortableTrackMatching.preview(format: family, source: [row(from, a)], local: [row(to, a)])
            precondition(legacy[from] == .unverified)
        }
        let digestless = try preview([row(from, nil)], [row(to, a)])
        let differentLength = try preview([row(from, a)], [row(to, PortableFingerprint(hash, sizeBytes: 88_243))])
        let noLength = try preview([row(from, a)], [row(to, PortableFingerprint(hash))])
        precondition(digestless[from] == .unverified && differentLength[from] == .sizeMismatch && noLength[from] == .matched(to))
        do { _ = try preview([row(from, a), row(from, b)], []); preconditionFailure("conflicting refs accepted") }
        catch PortableMatchFailure.conflictingID { }
        do {
            _ = try preview(Array(repeating: row(from, a), count: PortableTrackMatching.maxRows + 1), [])
            preconditionFailure("too many rows")
        } catch PortableMatchFailure.limit { }
        precondition(PortableFingerprint("file:///fixture-only/source.wav") == nil)
        precondition(PortableFingerprint(hash, sizeBytes: 0) == nil)
        print("Portable one-to-one track matching sanity passed")
    }
}
