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
        print("Local queue: snapshot order, membership, boundaries and removal checks passed.")
    }
}
