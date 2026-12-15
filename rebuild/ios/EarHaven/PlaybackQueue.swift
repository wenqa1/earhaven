import Foundation

/// A local playback order, independent of later search or favorite changes.
struct PlaybackQueue {
    // Edits retain this identity; even identical replacement orders are separate sessions.
    let lineage = UUID()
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

enum PlaybackOrderMode: String, CaseIterable {
    case inOrder, repeatOne, repeatQueue, shuffle

    // Shuffle has already been applied to the pending order; never reshuffle or wrap here.
    func effectiveOrder(finishingQueue: Bool) -> Self { finishingQueue ? .inOrder : self }
}

enum NaturalQueueStep: Equatable {
    case advance(URL), replay(URL), exhausted, blocked

    var track: URL? {
        switch self {
        case .advance(let file), .replay(let file): return file
        case .exhausted, .blocked: return nil
        }
    }
}

extension PlaybackQueue {
    /// Only call after confirming natural completion and giving sleep/interruptions priority.
    func naturalStep(after current: URL?, mode: PlaybackOrderMode, excluding unavailable: Set<URL> = []) -> NaturalQueueStep {
        guard let current, let index = entries.firstIndex(of: current) else { return .blocked }
        if mode == .repeatOne && !unavailable.contains(current) { return .replay(current) }
        if let next = neighbor(of: current, by: 1, excluding: unavailable) { return .advance(next) }
        if mode == .repeatQueue, let first = entries.first(where: { !unavailable.contains($0) }) {
            return first == current ? .replay(current) : .advance(first)
        }
        if unavailable.contains(current) || entries.indices.contains(index + 1) { return .blocked }
        return .exhausted
    }

    func manualNeighbor(of current: URL?, direction: Int, mode: PlaybackOrderMode,
                        excluding unavailable: Set<URL> = []) -> URL? {
        guard direction == -1 || direction == 1, let current, entries.contains(current) else { return nil }
        if let adjacent = neighbor(of: current, by: direction, excluding: unavailable) { return adjacent }
        guard mode == .repeatQueue else { return nil }
        let canSelect: (URL) -> Bool = { $0 != current && !unavailable.contains($0) }
        return direction == 1 ? entries.first(where: canSelect) : entries.last(where: canSelect)
    }

    /// Leave the current item, earlier history and unavailable slots unchanged.
    mutating func shuffleUpcoming(after current: URL?, seed: UInt64, excluding unavailable: Set<URL> = []) {
        let slots = future(after: current).filter { !unavailable.contains(entries[$0]) }
        guard slots.count > 1 else { return }
        var shuffled = slots.map { entries[$0] }
        var random = QueueShuffleRandom(state: seed)
        for i in stride(from: shuffled.count - 1, through: 1, by: -1) {
            shuffled.swapAt(i, random.index(below: i + 1))
        }
        for (index, url) in zip(slots, shuffled) { entries[index] = url }
    }
}

private struct QueueShuffleRandom {
    var state: UInt64

    private mutating func next() -> UInt64 {
        state = state &+ 0x9e3779b97f4a7c15
        var z = state
        z = (z ^ (z >> 30)) &* 0xbf58476d1ce4e5b9
        z = (z ^ (z >> 27)) &* 0x94d049bb133111eb
        return z ^ (z >> 31)
    }

    mutating func index(below count: Int) -> Int {
        let bound = UInt64(count)
        let threshold = (UInt64.zero &- bound) % bound
        while true {
            let value = next()
            if value >= threshold { return Int(value % bound) }
        }
    }
}

enum QueuePlacement: Equatable { case next, end }

enum QueuePlacementResult: Equatable {
    case changed, unchanged, noActiveQueue, unavailableTrack, currentOrPlayed, capacity
}

extension PlaybackQueue {
    /// Edits the pending order only. The integration supplies remaining room including any parked IDs.
    mutating func place(_ track: URL, after current: URL?, at position: QueuePlacement,
                        available: Set<URL>, excluding unavailable: Set<URL> = [],
                        canAdd: Bool) -> QueuePlacementResult {
        guard let current, available.contains(current), !unavailable.contains(current),
              let playhead = entries.firstIndex(of: current) else { return .noActiveQueue }
        guard available.contains(track), !unavailable.contains(track) else { return .unavailableTrack }
        let existing = entries.firstIndex(of: track)
        if let existing, existing <= playhead { return .currentOrPlayed }
        let slots = ((playhead + 1)..<entries.endIndex).filter {
            available.contains(entries[$0]) && !unavailable.contains(entries[$0])
        }
        if let existing {
            guard let from = slots.firstIndex(of: existing) else { return .unavailableTrack }
            let to = position == .next ? 0 : slots.count - 1
            guard from != to else { return .unchanged }
            var future = slots.map { entries[$0] }
            let moved = future.remove(at: from)
            future.insert(moved, at: to)
            for (slot, item) in zip(slots, future) { entries[slot] = item }
        } else {
            guard canAdd else { return .capacity }
            let insertion = position == .next ? (slots.first ?? entries.endIndex) : entries.endIndex
            entries.insert(track, at: insertion)
        }
        return .changed
    }
}
