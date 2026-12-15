// Compiled only into a disposable Debug simulator copy, never the app target.
#if DEBUG && targetEnvironment(simulator)
import Synchronization

// Single-use observer. No PCM escapes the callback. Atomics publish two
// immutable scalar summaries to the main actor, not buffers or engine state.
@available(iOS 18.0, *)
final class EQPlayerMeter: @unchecked Sendable {
    static let shared = EQPlayerMeter()
    static let count = 128
    let armed = Atomic(false)
    let entered = Atomic(false)
    let prepared = Atomic(false)
    let formatOK = Atomic(false)
    let sourceError = Atomic(false)
    // 0 waits for L; 1 waits for R; 2 is published; 3/4 reserve a writer.
    private let phase = Atomic(0)
    private let expected: [Float]
    private var left = Result(), right = Result()

    struct Result {
        var source: Float = 0, output: Float = 0, error: Float = 0, leak: Float = 0, tail: Float = 0
    }
    struct Hit { let side: Int, index: Int, value: Float }

    init() {
        var reference = [Float](repeating: 0, count: Self.count)
        reference[0] = 1
        var eq = LocalPCMEqualizer(presetID: LocalPCMEqualizer.Preset.nearEar.rawValue,
                                   sampleRateHz: 48_000, channels: 1)
        _ = reference.withUnsafeMutableBufferPointer { eq.processInterleaved($0, frames: Self.count) }
        expected = reference
    }

    var done: Bool { phase.load(ordering: .acquiring) == 2 }
    var failure: String {
        if sourceError.load(ordering: .acquiring) { return "source-audio" }
        if !prepared.load(ordering: .acquiring) { return "no-prepare" }
        if !formatOK.load(ordering: .acquiring) { return "unsupported-format" }
        if !entered.load(ordering: .acquiring) { return "no-render" }
        return phase.load(ordering: .acquiring) == 1 ? "no-right-marker" : "no-left-marker"
    }

    // Both planar and interleaved buffers have been checked by the candidate.
    struct Block {
        let l: UnsafeMutableBufferPointer<Float>
        let r: UnsafeMutableBufferPointer<Float>?
        let frames: Int
        subscript(_ i: Int, _ ch: Int) -> Float {
            if let r { return ch == 0 ? l[i] : r[i] }
            return l[i * 2 + ch]
        }
    }

    func before(_ block: Block) -> Hit? {
        guard armed.load(ordering: .acquiring) else { return nil }
        entered.store(true, ordering: .releasing)
        let ch = phase.load(ordering: .acquiring)
        guard ch == 0 || ch == 1, block.frames >= Self.count else { return nil }
        let amplitude: Float = ch == 0 ? 0.125 : -0.0625
        for i in 0...(block.frames - Self.count) {
            let sample = block[i, ch]
            guard abs(sample - amplitude) < 0.00001 else { continue }
            // Only isolated impulses, not noise or real recordings.
            for j in 0..<Self.count {
                guard abs(block[i+j, 1-ch]) < 0.000001,
                      j == 0 || abs(block[i+j, ch]) < 0.000001 else { return nil }
            }
            guard phase.compareExchange(expected: ch, desired: ch+3, ordering: .acquiringAndReleasing).exchanged
            else { return nil }
            return Hit(side: ch, index: i, value: sample)
        }
        return nil
    }

    func after(_ hit: Hit?, _ block: Block) {
        guard let hit else { return }
        let ch = hit.side
        var value = Result(source: hit.value, output: block[hit.index, ch])
        for j in 0..<Self.count {
            let output = block[hit.index+j, ch], other = block[hit.index+j, 1-ch]
            guard output.isFinite, other.isFinite else {
                sourceError.store(true, ordering: .releasing)
                return
            }
            value.error = max(value.error, abs(output - expected[j] * hit.value))
            value.leak = max(value.leak, abs(other))
            if j > 0 { value.tail = max(value.tail, abs(output)) }
        }
        if ch == 0 { left = value } else { right = value }
        phase.store(ch + 1, ordering: .releasing)
    }

    func summary() -> String? {
        guard done, !sourceError.load(ordering: .acquiring) else { return nil }
        var numbers = [String]()
        for value in [left, right] {
            guard value.output * value.source > 0,
                  abs(value.output - value.source) > abs(value.source) * 0.2,
                  value.error < 0.0002, value.leak < 0.000001, value.tail > 0.0003 else { return nil }
            for v in [value.source, value.output, value.tail, value.error, value.leak] {
                numbers.append(String(Int((Double(v) * 1_000_000_000).rounded())))
            }
        }
        return numbers.joined(separator: ",")
    }
}

@available(iOS 18.0, *)
extension Playback {
    private struct EQFailure: Error { let reason: String }
    private static var didProbeEQ = false

    // Eligibility for this isolated simulator lane only. Preserve normal audio
    // external playback capability. The video external-playback flag alone
    // cannot tell whether the audio session is using AirPlay.
    static func qaEQSpeaker() -> String? {
        let routes = AVAudioSession.sharedInstance().currentRoute.outputs
        guard routes.count == 1, let port = routes.first, port.portType == .builtInSpeaker
        else { return nil }
        return port.uid
    }

    func qaProbeEQ() async {
        let prefix = "--qa-ios-eq-ticket="
        let args = ProcessInfo.processInfo.arguments.filter { $0.hasPrefix(prefix) }
        guard !Self.didProbeEQ, args.count == 1 else { return }
        let ticket = String(args[0].dropFirst(prefix.count))
        guard ticket.utf8.count == 32,
              ticket.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else { return }
        Self.didProbeEQ = true
        let scratch = FileManager.default.temporaryDirectory
        func receipt(_ text: String) throws {
            try Data((ticket + ":" + text).utf8).write(to: scratch.appendingPathComponent("qa-eq-state"),
                                                        options: .atomic)
        }
        func require(_ ok: Bool, _ reason: String) throws {
            guard ok else { throw EQFailure(reason: reason) }
        }
        func wait(_ failure: String, attempts: Int = 250, until ready: () -> Bool) async throws {
            for _ in 0..<attempts {
                if ready() { return }
                try await Task.sleep(nanoseconds: 100_000_000)
            }
            throw EQFailure(reason: failure)
        }

        do {
            try receipt("started")
            try await wait("startup") { !loading && canEditLibrary && foreground }
            try require(tracks.isEmpty && current == nil && player.currentItem == nil &&
                        !requestedPlayback && player.rate == 0, "dirty")
            let name = "QA-EQ-Stereo.wav"
            beginImport([scratch.appendingPathComponent(name)])
            try await wait("import") { !importing }
            guard importStatus?.imported == 1, tracks.count == 1, let track = tracks.first,
                  track.lastPathComponent == name, let trackID = playlistTrackID(track),
                  current == nil, !requestedPlayback, player.currentItem == nil else {
                throw EQFailure(reason: "import")
            }
            dismissImportResult()
            replaceQueue(with: PlaybackQueue(source: [track], library: tracks))
            select(track)
            try await wait("park") { player.currentItem?.status == .readyToPlay }
            guard let item = player.currentItem, let generation = sleepItem else { throw EQFailure(reason: "park") }
            let session = AVAudioSession.sharedInstance()
            guard let speaker = Self.qaEQSpeaker() else { throw EQFailure(reason: "not-local") }
            let initialSystem = session.outputVolume
            let lineage = queue.lineage, timer = sleepTimer
            let meter = EQPlayerMeter.shared
            let attachment = LocalPCMEqualizerAttachment()
            // Watch for changes, but never request or force any route. The
            // normal Play action may set .playback; accept that reason only
            // when the observed speaker stays identical.
            var routeChanged = false
            let watch = NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification,
                                                               object: session)
                .receive(on: DispatchQueue.main)
                .sink { note in
                    let reason = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
                    if reason != AVAudioSession.RouteChangeReason.categoryChange.rawValue ||
                        Self.qaEQSpeaker() != speaker { routeChanged = true }
                }
            defer {
                watch.cancel()
                if requestedPlayback { endSession(saveCheckpoint: false) }
                if player.currentItem === item { _ = attachment.detach(from: player, item: item) }
            }
            func valid() -> Bool {
                foreground && !Task.isCancelled && !routeChanged && Self.qaEQSpeaker() == speaker &&
                player.allowsExternalPlayback && !player.isExternalPlaybackActive &&
                player.currentItem === item && item.status == .readyToPlay && item.error == nil &&
                playlistTrackID(track) == trackID && current == track && sleepItem == generation &&
                queue.snapshot == [track] && queue.lineage == lineage && sleepTimer == timer &&
                !removing.contains(track) && pendingSeek == nil &&
                !restoringCheckpoint && player.volume == 1 && !player.isMuted &&
                (0...1).contains(initialSystem) && abs(session.outputVolume - initialSystem) < 0.0001
            }
            func parked() -> Bool {
                valid() && !requestedPlayback && !playing && player.rate == 0 &&
                    player.timeControlStatus == .paused && abs(item.currentTime().seconds) < 0.02
            }
            try require(parked() && item.audioMix == nil && abs(item.duration.seconds - 10) < 0.01, "baseline")
            let neutral = await attachment.attach(preset: .original, to: player, item: item,
                                                   authorisedCopy: track, stillAuthorised: parked)
            try require(neutral == .original && item.audioMix == nil && parked(), "neutral")
            let attached = await attachment.attach(preset: .nearEar, to: player, item: item,
                                                    authorisedCopy: track, stillAuthorised: parked)
            guard attached == .installed, parked(), let mix = item.audioMix,
                  mix.inputParameters.count == 1, mix.inputParameters.first?.audioTapProcessor != nil else {
                throw EQFailure(reason: "attach")
            }
            // A separate host request is mandatory after a park receipt and
            // byte-for-byte verification of the synthetic source and copy.
            try receipt("parked")
            let go = scratch.appendingPathComponent("qa-eq-play")
            try await wait("no-play-command", attempts: 1100) { (try? Data(contentsOf: go)) == Data(ticket.utf8) }
            try require(parked() && item.audioMix === mix, "pre-play")
            toggle()
            try require(requestedPlayback && valid(), "play")
            var began: Double?
            var advanced = false
            for _ in 0..<300 {
                try require(valid() && requestedPlayback && item.audioMix === mix, "changed")
                if meter.sourceError.load(ordering: .acquiring) { throw EQFailure(reason: "source-audio") }
                let seconds = item.currentTime().seconds
                if playing && player.timeControlStatus == .playing && player.rate > 0 && seconds.isFinite {
                    if let began {
                        advanced = seconds >= began + 1.0
                    } else {
                        // Ignore preroll, paused callbacks and early decode activity.
                        began = seconds
                        meter.armed.store(true, ordering: .releasing)
                    }
                }
                if (advanced && meter.done) || item.currentTime().seconds >= 8 { break }
                try await Task.sleep(nanoseconds: 50_000_000)
            }
            let observedWhilePlaying = playing && player.timeControlStatus == .playing &&
                player.rate > 0 && meter.done
            meter.armed.store(false, ordering: .releasing)
            endSession(saveCheckpoint: false)
            try require(advanced, "clock")
            try require(observedWhilePlaying, meter.failure)
            guard let metrics = meter.summary() else { throw EQFailure(reason: "response") }
            try await wait("pause") { !playing && player.rate == 0 && player.timeControlStatus == .paused }
            try require(valid() && item.audioMix === mix && !requestedPlayback, "pause")
            let position = item.currentTime().seconds
            try require(attachment.detach(from: player, item: item) == .removed &&
                        item.audioMix == nil && valid() && abs(item.currentTime().seconds - position) < 0.02,
                        "detach")
            try receipt("pass:" + metrics)
        } catch {
            try? receipt("fail:" + ((error as? EQFailure)?.reason ?? "operation"))
        }
    }
}
#endif
