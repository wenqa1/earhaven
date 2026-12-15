import Foundation

/// Offline reference kernel: one processor per verified LPCM stream, not a playback integration.
/// On a render queue own this value exclusively; prepare/reset/replace only at stream boundaries.
struct LocalPCMEqualizer {
    enum Preset: String, CaseIterable {
        case original = "flat"
        case nearEar = "asmr-near-ear-detail"
        case softSibilance = "soft-sibilance"
        case warmBass = "late-night-warm-bass"
        case vocalClarity = "vocal-clarity"

        // Host-owned data, mirrored from the five checked-in rebuild/plugins/audio-eq fixtures.
        // No package, external code, URL or coefficients are accepted here.
        fileprivate var curve: (preamp: Int, bands: [Peak]) {
            switch self {
            case .original: return (0, [])
            case .nearEar: return (-95, [.init(100, -35, 1100), .init(2800, 25, 1200), .init(5500, 36, 800)])
            case .softSibilance: return (-30, [.init(3200, -15, 1000), .init(6800, -55, 2100)])
            case .warmBass: return (-90, [.init(42, -20, 1100), .init(130, 60, 750),
                                         .init(2500, -16, 1200), .init(6300, -20, 1000)])
            case .vocalClarity: return (-90, [.init(200, -45, 1000), .init(2400, 40, 1000), .init(4500, 20, 1150)])
            }
        }
    }

    enum Resolution: Equatable {
        case original, ready, unrecognisedPreset, unsupportedFormat, invalidTuning, unstableCoefficients
    }

    private(set) var resolution: Resolution = .original
    private let channels: Int
    private var tuning = Tuning()
    private var left = Channel()
    private var right = Channel()

    /// Call outside the process callback. `nil` and the explicit flat preset choose original sound.
    init(presetID: String? = nil, sampleRateHz: Double, channels: Int) {
        self.channels = channels
        guard let presetID else { return }
        guard presetID.utf8.prefix(33).count <= 32, let preset = Preset(rawValue: presetID) else {
            resolution = .unrecognisedPreset
            return
        }
        guard preset != .original else { return }
        guard (1...2).contains(channels), sampleRateHz.isFinite,
              let rate = Int(exactly: sampleRateHz), (8_000...192_000).contains(rate) else {
            resolution = .unsupportedFormat
            return
        }
        let curve = preset.curve
        guard (-240...0).contains(curve.preamp), (1...6).contains(curve.bands.count) else {
            resolution = .invalidTuning
            return
        }
        var boost = 0
        var previous = 0
        for band in curve.bands {
            guard (20...16_000).contains(band.hz), (-120...90).contains(band.tenths),
                  (400...5_000).contains(band.qMilli), band.hz > previous, band.tenths != 0 else {
                resolution = .invalidTuning
                return
            }
            guard 100 * band.hz <= 45 * rate else {
                resolution = .unsupportedFormat
                return
            }
            boost += max(band.tenths, 0)
            previous = band.hz
        }
        guard boost <= 120 && curve.preamp <= -(boost + 30) else {
            resolution = .invalidTuning
            return
        }
        let sections = curve.bands.map { Biquad(peak: $0, sampleRate: sampleRateHz) }
        guard sections.allSatisfy(\.isStable) else {
            resolution = .unstableCoefficients
            return
        }
        tuning = Tuning(preamp: pow(10.0, Double(curve.preamp) / 200.0), sections: sections)
        resolution = .ready
    }

    /// Discontinuities such as seek or a new stream must not hear tails from earlier frames.
    mutating func reset() {
        left = Channel()
        right = Channel()
    }

    /// Uses a caller-owned contiguous `Float32` buffer containing exactly mono/stereo frame strides.
    /// Invalid buffer shapes are left untouched. No allocations, locks, ARC-owned DSP storage,
    /// file IO, coefficient calculation, or logging in the two process methods.
    @discardableResult
    mutating func processInterleaved(_ samples: UnsafeMutableBufferPointer<Float>, frames: Int) -> Bool {
        guard (1...2).contains(channels), frames >= 0, frames <= samples.count / channels else { return false }
        if frames == 0 { return true }
        guard let base = samples.baseAddress else { return false }
        switch channels {
        case 1:
            for i in 0..<frames { base[i] = left.process(base[i], tuning: tuning) }
        default:
            for f in 0..<frames {
                let i = f * 2
                base[i] = left.process(base[i], tuning: tuning)
                base[i+1] = right.process(base[i+1], tuning: tuning)
            }
        }
        return true
    }

    @discardableResult
    mutating func processPlanar(_ leftBuffer: UnsafeMutableBufferPointer<Float>,
                                right rightBuffer: UnsafeMutableBufferPointer<Float>? = nil,
                                frames: Int) -> Bool {
        guard (1...2).contains(channels), frames >= 0, frames <= leftBuffer.count else { return false }
        if channels == 1 {
            guard rightBuffer == nil else { return false }
            if frames == 0 { return true }
            guard let l = leftBuffer.baseAddress else { return false }
            for i in 0..<frames { l[i] = left.process(l[i], tuning: tuning) }
        } else {
            guard let rightBuffer, frames <= rightBuffer.count else { return false }
            if frames == 0 { return true }
            guard let l = leftBuffer.baseAddress, let r = rightBuffer.baseAddress else { return false }
            let a = UInt(bitPattern: l), b = UInt(bitPattern: r)
            guard (max(a, b) - min(a, b)) / UInt(MemoryLayout<Float>.stride) >= UInt(frames) else { return false }
            for i in 0..<frames {
                l[i] = left.process(l[i], tuning: tuning)
                r[i] = right.process(r[i], tuning: tuning)
            }
        }
        return true
    }

    fileprivate struct Peak {
        let hz: Int, tenths: Int, qMilli: Int
        init(_ hz: Int, _ tenths: Int, _ qMilli: Int) { self.hz = hz; self.tenths = tenths; self.qMilli = qMilli }
    }

    private struct Biquad {
        var b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0

        init() {}

        init(peak: Peak, sampleRate: Double) {
            let w = 2 * Double.pi * Double(peak.hz) / sampleRate
            let A = pow(10.0, Double(peak.tenths) / 400.0)
            let alpha = sin(w) / (2 * (Double(peak.qMilli) / 1000))
            let a0 = 1 + alpha / A
            b0 = (1 + alpha * A) / a0
            b1 = -2 * cos(w) / a0
            b2 = (1 - alpha * A) / a0
            a1 = b1
            a2 = (1 - alpha / A) / a0
        }

        var isStable: Bool {
            b0.isFinite && b1.isFinite && b2.isFinite && a1.isFinite && a2.isFinite
                && a2 > -1 && a2 < 1 && 1 + a1 + a2 > 0 && 1 - a1 + a2 > 0
        }
    }

    private struct Tuning {
        let preamp: Double
        let count: Int
        let b0: Biquad, b1: Biquad, b2: Biquad, b3: Biquad, b4: Biquad, b5: Biquad

        init(preamp: Double = 1, sections: [Biquad] = []) {
            self.preamp = preamp
            count = sections.count
            func section(_ i: Int) -> Biquad { i < sections.count ? sections[i] : Biquad() }
            (b0, b1, b2, b3, b4, b5) = (section(0), section(1), section(2), section(3), section(4), section(5))
        }
    }

    private struct Memory {
        private var z1 = 0.0, z2 = 0.0

        @inline(__always) mutating func tick(_ x: Double, _ c: Biquad) -> Double {
            // Transposed direct form II; suppress inaudibly small tails before subnormals.
            let y = c.b0 * x + z1
            let next1 = c.b1 * x - c.a1 * y + z2
            let next2 = c.b2 * x - c.a2 * y
            z1 = abs(next1) < 1e-30 ? 0 : next1
            z2 = abs(next2) < 1e-30 ? 0 : next2
            return y
        }
    }

    private struct Channel {
        private var m0 = Memory(), m1 = Memory(), m2 = Memory()
        private var m3 = Memory(), m4 = Memory(), m5 = Memory()

        @inline(__always) mutating func process(_ input: Float, tuning: Tuning) -> Float {
            guard input.isFinite else {
                self = Channel() // Do not let a bad sample propagate through either delay line.
                return 0
            }
            guard tuning.count > 0 else { return input } // Preserve every finite Float bit, including -0.
            var x = Double(max(-1, min(1, input))) * tuning.preamp
            x = m0.tick(x, tuning.b0)
            if tuning.count > 1 { x = m1.tick(x, tuning.b1) }
            if tuning.count > 2 { x = m2.tick(x, tuning.b2) }
            if tuning.count > 3 { x = m3.tick(x, tuning.b3) }
            if tuning.count > 4 { x = m4.tick(x, tuning.b4) }
            if tuning.count > 5 { x = m5.tick(x, tuning.b5) }
            guard x.isFinite else {
                self = Channel()
                return 0
            }
            // Defensive sample peak rail, not a limiter or a true-peak guarantee.
            return Float(max(-1, min(1, x)))
        }
    }
}

/// Test-support admission contract for a possible first-party near-ear EQ.
/// No AVPlayer, audio session, file, persistence or UI changes. Facts must be
/// resampled by a trusted main-actor host; this does not prove a safe output.
enum LocalPCMEqualizerAdmission {
    typealias Preset = LocalPCMEqualizer.Preset

    enum Rate: Int { case hz44100 = 44100, hz48000 = 48000 }

    struct ManagedWave: Equatable {
        // Only the exact, unprotected, private catalog copy after validating
        // ordinary RIFF/WAVE 16-bit stereo PCM; never a merely file:// provider URL.
        let trackID: UUID
        let itemGeneration: UUID
        let sourceRate: Rate
    }

    enum Output: Equatable { case wiredHeadphones, usbAudio, other }

    struct Route: Equatable {
        // A fresh opaque value on every route notification, even when
        // reconnecting the same kind of output. No persistent port identifier.
        let generation: UUID
        let output: Output
        let outputCount: Int
    }

    struct NearEarQualification: Equatable {
        // Represents independently verified receiver-side evidence for this
        // specific route and source rate. An installed tap is not evidence.
        let route: Route
        let sourceRate: Rate
    }

    struct Snapshot: Equatable {
        // Invalidate on any loss of authorisation/foreground/pause or new
        // explicit selection, even if the later visible state looks the same.
        var intentGeneration: UUID
        var media: ManagedWave? = nil
        var route: Route? = nil
        var nearEarQualification: NearEarQualification? = nil
        var foreground = false
        var pausedWithoutPendingIntent = false
        var allowsExternalPlayback = true
        var externalPlaybackActive = false
        var audioMixIsEmpty = false
    }

    enum Intent {
        case none
        case explicitConfirmation(preset: Preset, snapshot: Snapshot)
    }

    enum Refusal: Equatable {
        case disabled, noConfirmation, original, unqualifiedPreset, stale
        case notParked, externalPlayback, occupiedMix, unverifiedMedia, unqualifiedRoute
    }

    struct Candidate: Equatable {
        // The existing adapter owns cancellation and final item/mix
        // comparison. This value only bounds the facts it may act on.
        fileprivate let snapshot: Snapshot
    }

    enum Decision: Equatable {
        case original(Refusal)
        case candidate(Candidate)
    }

    static func evaluate(_ intent: Intent, observed: Snapshot, developerOptIn: Bool = false) -> Decision {
        guard developerOptIn else { return .original(.disabled) }
        guard case let .explicitConfirmation(preset, confirmed) = intent else {
            return .original(.noConfirmation)
        }
        // Bind the actual gesture to all facts, not a persisted preset or a generation alone.
        guard confirmed == observed else { return .original(.stale) }
        guard preset != .original else { return .original(.original) }
        // The current receiver proof has a reference only for near-ear.
        guard preset == .nearEar else { return .original(.unqualifiedPreset) }
        guard observed.foreground, observed.pausedWithoutPendingIntent else { return .original(.notParked) }
        guard !observed.allowsExternalPlayback, !observed.externalPlaybackActive else {
            return .original(.externalPlayback)
        }
        guard observed.audioMixIsEmpty else { return .original(.occupiedMix) }
        guard let media = observed.media else { return .original(.unverifiedMedia) }
        guard let route = observed.route, route.outputCount == 1,
              route.output == .wiredHeadphones || route.output == .usbAudio,
              let qualification = observed.nearEarQualification,
              qualification.route == route, qualification.sourceRate == media.sourceRate else {
            return .original(.unqualifiedRoute)
        }
        return .candidate(Candidate(snapshot: observed))
    }

    /// Check after every suspension and immediately before attachment.
    /// Losing admission isn't proof of an instant dry transition or permission
    /// to detach a live mix, change the route, or resume playback.
    static func stillEligible(_ candidate: Candidate, live: Snapshot, developerOptIn: Bool = false) -> Bool {
        developerOptIn && live == candidate.snapshot
    }
}
