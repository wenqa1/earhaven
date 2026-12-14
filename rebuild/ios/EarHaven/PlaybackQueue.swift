import Foundation

/// A local playback order, independent of later search or favorite changes.
struct PlaybackQueue {
    private var entries: [URL] = []
    var snapshot: [URL] { entries }

    init() {}

    init(source: [URL], library: [URL]) {
        // Removing each eligible URL as it is encountered also drops duplicates.
        var eligible = Set(library)
        entries = source.filter { eligible.remove($0) != nil }
    }

    func contains(_ url: URL) -> Bool {
        entries.contains(url)
    }

    mutating func retain(_ library: [URL]) {
        let available = Set(library)
        entries.removeAll { !available.contains($0) }
    }

    // Recompute from the live playhead, never trust a row index from an old sheet.
    private func future(after current: URL?) -> Range<Int> {
        guard let current, let index = entries.firstIndex(of: current) else { return 0..<0 }
        return (index + 1)..<entries.count
    }

    func upcoming(after current: URL?, excluding unavailable: Set<URL> = []) -> [URL] {
        entries[future(after: current)].compactMap { unavailable.contains($0) ? nil : $0 }
    }

    mutating func moveUpcoming(_ track: URL, after current: URL?, direction: Int, excluding unavailable: Set<URL> = []) {
        let editable = future(after: current)
        guard !unavailable.contains(track), let from = entries[editable].firstIndex(of: track),
              let adjacent = neighbor(of: track, by: direction, excluding: unavailable),
              let to = entries[editable].firstIndex(of: adjacent) else { return }
        entries.swapAt(from, to)
    }

    mutating func removeUpcoming(_ track: URL, after current: URL?, excluding unavailable: Set<URL> = []) {
        guard !unavailable.contains(track),
              let index = entries[future(after: current)].firstIndex(of: track) else { return }
        entries.remove(at: index)
    }

    func neighbor(of current: URL?, by direction: Int, excluding unavailable: Set<URL> = []) -> URL? {
        guard direction == -1 || direction == 1,
              let current, let index = entries.firstIndex(of: current) else { return nil }
        var candidate = index + direction
        while entries.indices.contains(candidate) {
            let url = entries[candidate]
            if !unavailable.contains(url) { return url }
            candidate += direction
        }
        return nil
    }
}
