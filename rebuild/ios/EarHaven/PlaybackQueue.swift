import Foundation

/// The order at selection time, independent of later search or favorite changes.
struct PlaybackQueue {
    private var entries: [URL] = []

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
