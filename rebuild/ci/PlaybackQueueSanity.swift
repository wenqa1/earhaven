import Foundation

@main
struct PlaybackQueueSanity {
    static func main() {
        let library = ["雨.m4a", "风.mp3", "夜.wav", "海.mp3"].map {
            URL(fileURLWithPath: "/Audio/" + $0, isDirectory: false)
        }
        let a = library[0], b = library[1], c = library[2], d = library[3]
        let missing = URL(fileURLWithPath: "/Audio/missing.wav", isDirectory: false)
        var visible = [c, missing, a, c, d]
        var queue = PlaybackQueue(source: visible, library: library)
        visible.removeAll()
        precondition(queue.neighbor(of: c, by: -1) == nil)
        precondition(queue.neighbor(of: c, by: 1) == a)
        precondition(queue.neighbor(of: a, by: -1) == c)
        precondition(queue.neighbor(of: a, by: 1) == d)
        precondition(queue.neighbor(of: d, by: 1) == nil)
        precondition(!queue.contains(b) && !queue.contains(missing))
        precondition(queue.neighbor(of: b, by: 1) == nil)
        precondition(queue.neighbor(of: nil, by: 1) == nil)
        precondition(queue.neighbor(of: c, by: Int.max) == nil)
        precondition(queue.neighbor(of: c, by: 0) == nil)
        precondition(queue.neighbor(of: c, by: 1, excluding: [a]) == d)
        precondition(queue.neighbor(of: d, by: -1, excluding: [a, c]) == nil)
        queue.retain([c, d])
        queue.retain(library)
        precondition(queue.neighbor(of: c, by: 1) == d)
        precondition(queue.neighbor(of: d, by: -1) == c)
        precondition(!queue.contains(a))
        let single = PlaybackQueue(source: [d, d], library: library)
        precondition(single.neighbor(of: d, by: 1) == nil)
        precondition(single.neighbor(of: d, by: -1) == nil)
        precondition(PlaybackQueue().neighbor(of: a, by: 1) == nil)

        var edited = PlaybackQueue(source: [a, b, c, d, c], library: library)
        precondition(edited.upcoming(after: nil).isEmpty)
        precondition(edited.upcoming(after: missing).isEmpty)
        precondition(edited.upcoming(after: d).isEmpty)
        precondition(edited.upcoming(after: b) == [c, d])
        // Invalid edits cannot cross the playhead or duplicate/insert anything.
        for track in [a, b, missing] {
            edited.moveUpcoming(track, after: b, direction: 1)
            edited.removeUpcoming(track, after: b)
        }
        edited.moveUpcoming(c, after: b, direction: -1)
        edited.moveUpcoming(d, after: b, direction: 1)
        edited.moveUpcoming(c, after: b, direction: Int.max)
        edited.moveUpcoming(c, after: b, direction: 0)
        edited.removeUpcoming(c, after: nil)
        edited.removeUpcoming(c, after: missing)
        precondition(edited.upcoming(after: a) == [b, c, d])
        precondition(edited.neighbor(of: b, by: -1) == a)
        edited.moveUpcoming(d, after: b, direction: -1)
        precondition(edited.upcoming(after: b) == [d, c])
        precondition(edited.neighbor(of: b, by: 1) == d)
        edited.moveUpcoming(d, after: b, direction: 1)
        precondition(edited.upcoming(after: b) == [c, d])
        // A pending library removal is invisible but must remain recoverable on failure.
        precondition(edited.upcoming(after: a, excluding: [c]) == [b, d])
        edited.removeUpcoming(c, after: a, excluding: [c])
        edited.moveUpcoming(c, after: a, direction: 1, excluding: [c])
        edited.moveUpcoming(d, after: a, direction: -1, excluding: [c])
        precondition(edited.upcoming(after: a) == [d, c, b])
        precondition(edited.neighbor(of: a, by: 1, excluding: [c]) == d)
        // A stale request for a row that has just become current is ignored.
        edited.removeUpcoming(d, after: d)
        edited.moveUpcoming(d, after: d, direction: 1)
        precondition(edited.neighbor(of: d, by: -1) == a)
        edited.removeUpcoming(c, after: d)
        edited.removeUpcoming(c, after: d)
        precondition(edited.neighbor(of: d, by: 1) == b)
        edited.removeUpcoming(b, after: d)
        precondition(edited.upcoming(after: d).isEmpty)
        precondition(edited.neighbor(of: d, by: 1) == nil)
        precondition(edited.neighbor(of: d, by: -1) == a)
        precondition(PlaybackQueue(source: library, library: library).upcoming(after: a) == [b, c, d])
        let letters = ["A", "B", "C", "D", "E", "F"].map { URL(fileURLWithPath: "/test/" + $0) }
        let modes = PlaybackQueue(source: letters, library: letters)
        let first = letters[0], current = letters[1], next = letters[2], last = letters[5]
        precondition(modes.naturalStep(after: current, mode: .repeatOne) == .replay(current))
        precondition(modes.manualNeighbor(of: current, direction: 1, mode: .repeatOne) == next)
        precondition(modes.manualNeighbor(of: first, direction: -1, mode: .repeatOne) == nil)
        precondition(modes.naturalStep(after: last, mode: .repeatQueue) == .advance(first))
        precondition(modes.manualNeighbor(of: last, direction: 1, mode: .repeatQueue) == first)
        precondition(modes.manualNeighbor(of: first, direction: -1, mode: .repeatQueue) == last)
        precondition(modes.manualNeighbor(of: last, direction: 1, mode: .repeatQueue, excluding: [first]) == current)
        precondition(modes.naturalStep(after: last, mode: .inOrder) == .exhausted)
        precondition(modes.naturalStep(after: last, mode: .shuffle) == .exhausted)
        precondition(modes.naturalStep(after: current, mode: .inOrder, excluding: Set(letters.dropFirst(2))) == .blocked)
        precondition(modes.naturalStep(after: missing, mode: .repeatQueue) == .blocked)
        precondition(single.naturalStep(after: d, mode: .repeatQueue) == .replay(d))
        precondition(single.manualNeighbor(of: d, direction: 1, mode: .repeatQueue) == nil)

        var randomized = modes, sameSeed = modes
        randomized.shuffleUpcoming(after: current, seed: 20_261_214)
        sameSeed.shuffleUpcoming(after: current, seed: 20_261_214)
        precondition(randomized.snapshot == sameSeed.snapshot && modes.snapshot == letters)
        precondition(Array(randomized.snapshot.prefix(2)) == [first, current])
        precondition(Set(randomized.upcoming(after: current)) == Set(letters.dropFirst(2)))
        precondition(randomized.naturalStep(after: randomized.snapshot.last, mode: .shuffle) == .exhausted)
        let parked = letters[4]
        var withParked = modes
        withParked.shuffleUpcoming(after: current, seed: 20_261_214, excluding: [parked])
        precondition(withParked.snapshot[4] == parked && Array(withParked.snapshot.prefix(2)) == [first, current])
        let saved = withParked.snapshot
        withParked.shuffleUpcoming(after: missing, seed: 1)
        precondition(withParked.snapshot == saved)
        let available = Set(letters), other = letters[3]
        var placements = PlaybackQueue(source: [first, current, next, parked, other], library: letters)
        let excluded: Set<URL> = [parked]
        precondition(placements.place(other, after: current, at: .next, available: available, excluding: excluded, canAdd: false) == .changed)
        precondition(placements.snapshot == [first, current, other, parked, next])
        precondition(placements.place(other, after: current, at: .next, available: available, excluding: excluded, canAdd: false) == .unchanged)
        precondition(placements.place(last, after: current, at: .end, available: available, excluding: excluded, canAdd: false) == .capacity)
        precondition(placements.place(last, after: current, at: .end, available: available, excluding: excluded, canAdd: true) == .changed)
        precondition(placements.place(next, after: current, at: .end, available: available, excluding: excluded, canAdd: false) == .changed)
        let placed = placements.snapshot
        precondition(placed == [first, current, other, parked, last, next])
        precondition(placements.place(next, after: current, at: .end, available: available, excluding: excluded, canAdd: false) == .unchanged)
        for track in [first, current] {
            precondition(placements.place(track, after: current, at: .next, available: available, canAdd: true) == .currentOrPlayed)
        }
        for track in [parked, missing] {
            precondition(placements.place(track, after: current, at: .end, available: available, excluding: excluded, canAdd: true) == .unavailableTrack)
        }
        precondition(placements.place(last, after: nil, at: .next, available: available, canAdd: true) == .noActiveQueue)
        precondition(placements.place(last, after: current, at: .next, available: available, excluding: [current], canAdd: true) == .noActiveQueue)
        precondition(placements.snapshot == placed)
        precondition(placements.naturalStep(after: current, mode: .repeatOne, excluding: excluded) == .replay(current))
        precondition(placements.manualNeighbor(of: current, direction: 1, mode: .repeatOne, excluding: excluded) == other)
        precondition(placements.naturalStep(after: next, mode: .repeatQueue, excluding: excluded) == .advance(first))
        var empty = PlaybackQueue()
        precondition(empty.place(last, after: current, at: .next, available: available, canAdd: true) == .noActiveQueue && empty.snapshot.isEmpty)
        var explicitShuffle = randomized
        let suffix = explicitShuffle.upcoming(after: current)
        let chosen = suffix.last!
        precondition(explicitShuffle.place(chosen, after: current, at: .next, available: available, canAdd: false) == .changed)
        precondition(explicitShuffle.snapshot == [first, current, chosen] + Array(suffix.dropLast()))
        precondition(explicitShuffle.naturalStep(after: current, mode: .shuffle) == .advance(chosen))
        var onceThrough = PlaybackQueue(source: library, library: library)
        let lineage = onceThrough.lineage
        precondition(PlaybackQueue(source: library, library: library).lineage != lineage)
        onceThrough.moveUpcoming(d, after: a, direction: -1)
        onceThrough.removeUpcoming(b, after: a)
        precondition(onceThrough.snapshot == [a, d, c] && onceThrough.lineage == lineage)
        onceThrough.shuffleUpcoming(after: a, seed: 42)
        onceThrough.retain(library)
        precondition(onceThrough.lineage == lineage)
        let pending = onceThrough.upcoming(after: a)
        for mode in PlaybackOrderMode.allCases {
            let order = mode.effectiveOrder(finishingQueue: true)
            precondition(order == .inOrder && mode.effectiveOrder(finishingQueue: false) == mode)
            precondition(onceThrough.manualNeighbor(of: a, direction: -1, mode: order) == nil)
            precondition(onceThrough.naturalStep(after: a, mode: order) == .advance(pending[0]))
            precondition(onceThrough.naturalStep(after: pending[0], mode: order) == .advance(pending[1]))
            precondition(onceThrough.naturalStep(after: pending[0], mode: order, excluding: [pending[1]]) == .blocked)
            precondition(onceThrough.naturalStep(after: pending[1], mode: order) == .exhausted)
            precondition(onceThrough.manualNeighbor(of: pending[1], direction: 1, mode: order) == nil)
            precondition(single.naturalStep(after: d, mode: order) == .exhausted)
        }
        print("Local queue: boundaries, edits, repeat, shuffle, and pending placement passed.")
    }
}
