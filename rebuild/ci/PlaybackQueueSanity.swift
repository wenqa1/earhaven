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
        print("Local queue: snapshot order, membership, boundaries and removal checks passed.")
    }
}
