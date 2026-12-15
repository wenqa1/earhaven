import Foundation

@main enum LocalPCMEqualizerSanity {
    typealias EQ = LocalPCMEqualizer

    static func main() {
        originalAndInvalid()
        partitionIsolationAndReset()
        referenceResponseAndBounds()
        print("Local PCM EQ: verified preset responses, finite rail, exact bypass, stereo isolation and reset passed")
    }

    private static func originalAndInvalid() {
        let source: [Float] = [-.greatestFiniteMagnitude, -1.25, -1, -0.3,
                               Float(bitPattern: 0x80000000), 0, .leastNonzeroMagnitude, 0.23, 1, 1.5]
        let cases: [(String?, Double, EQ.Resolution)] = [
            (nil, 48000, .original), ("flat", .nan, .original),
            ("audioeq.samples.flat", 48000, .unrecognisedPreset),
            (String(repeating: "x", count: 128), 48000, .unrecognisedPreset),
            ("vocal-clarity", .nan, .unsupportedFormat),
            ("vocal-clarity", .infinity, .unsupportedFormat),
            ("vocal-clarity", 7999, .unsupportedFormat),
            ("vocal-clarity", 192001, .unsupportedFormat),
            ("vocal-clarity", 48000.5, .unsupportedFormat),
            ("asmr-near-ear-detail", 12222, .unsupportedFormat),
        ]
        for (preset, rate, result) in cases {
            var eq = EQ(presetID: preset, sampleRateHz: rate, channels: 1)
            precondition(eq.resolution == result)
            var samples = source + [.infinity, -.infinity, .nan]
            precondition(samples.withUnsafeMutableBufferPointer { eq.processInterleaved($0, frames: source.count + 3) })
            precondition(samples.prefix(source.count).map(\.bitPattern) == source.map(\.bitPattern))
            precondition(samples.suffix(3).map(\.bitPattern) == [0, 0, 0])
        }

        var unsupportedChannels = EQ(presetID: "late-night-warm-bass", sampleRateHz: 48000, channels: 3)
        precondition(unsupportedChannels.resolution == .unsupportedFormat)
        var unchanged = source
        precondition(!unchanged.withUnsafeMutableBufferPointer { unsupportedChannels.processInterleaved($0, frames: 1) })
        precondition(unchanged == source)
        precondition(EQ(presetID: "asmr-near-ear-detail", sampleRateHz: 12223, channels: 2).resolution == .ready)
    }

    private static func partitionIsolationAndReset() {
        let n = 1400
        let pulse = (0..<n).map { $0 == 0 ? Float(0.75) : ($0 == 43 ? -0.5 : 0) }
        let quiet = [Float](repeating: 0, count: n)
        let radio = "late-night-warm-bass"
        var combined = zip(pulse, quiet).flatMap { [$0.0, $0.1] }
        var interleaved = EQ(presetID: radio, sampleRateHz: 48000, channels: 2)
        precondition(combined.withUnsafeMutableBufferPointer { b in interleaved.processInterleaved(b, frames: n) })
        precondition(stride(from: 1, to: n * 2, by: 2).allSatisfy { combined[$0] == 0 })
        var l = pulse, r = quiet
        var planar = EQ(presetID: radio, sampleRateHz: 48000, channels: 2)
        for start in stride(from: 0, to: n, by: 127) {
            let count = min(127, n - start)
            let ok = l.withUnsafeMutableBufferPointer { a in
                r.withUnsafeMutableBufferPointer { b in
                    let viewA = UnsafeMutableBufferPointer(start: a.baseAddress!.advanced(by: start), count: count)
                    let viewB = UnsafeMutableBufferPointer(start: b.baseAddress!.advanced(by: start), count: count)
                    return planar.processPlanar(viewA, right: viewB, frames: count)
                }
            }
            precondition(ok)
        }
        precondition(zip(l, r).flatMap { [$0.0, $0.1] } == combined)
        let post = Array(l.prefix(64))
        precondition(l.withUnsafeMutableBufferPointer { a in !planar.processPlanar(a, right: a, frames: 64) })
        precondition(l.withUnsafeMutableBufferPointer { a in !planar.processInterleaved(a, frames: Int.max) })
        precondition(l.withUnsafeMutableBufferPointer { a in !planar.processInterleaved(a, frames: -1) })
        precondition(post == Array(l.prefix(64)))

        planar.reset()
        var reverse = zip(quiet, pulse).flatMap { [$0.0, $0.1] }
        precondition(reverse.withUnsafeMutableBufferPointer { b in planar.processInterleaved(b, frames: n) })
        for i in stride(from: 0, to: n * 2, by: 2) {
            precondition(combined[i].bitPattern == reverse[i+1].bitPattern)
            precondition(reverse[i] == 0)
        }
        // A nonfinite value in one channel resets only that channel's filter tail.
        var bad = [Float.nan, 0]
        var clean = [Float(0), 0]
        precondition(planar.processibleStereo(&bad))
        var rightOnly = EQ(presetID: radio, sampleRateHz: 48000, channels: 2)
        var copy = zip(quiet, pulse).flatMap { [$0.0, $0.1] }
        precondition(copy.withUnsafeMutableBufferPointer { b in rightOnly.processInterleaved(b, frames: n) })
        precondition(rightOnly.processibleStereo(&clean))
        precondition(bad[0] == 0 && bad[1].bitPattern == clean[1].bitPattern)

        var afterReset = [Float](repeating: 0, count: 128)
        planar.reset()
        precondition(afterReset.withUnsafeMutableBufferPointer { planar.processInterleaved($0, frames: 64) })
        precondition(afterReset.allSatisfy { $0 == 0 })
    }

    private static func referenceResponseAndBounds() {
        // Independently calculated from the Python reference and its checked-in JSON coefficients.
        let curves: [(EQ.Preset, Double, Double)] = [
            (.nearEar, 100, -12.996051), (.nearEar, 5500, -5.330398),
            (.warmBass, 130, -3.199180), (.warmBass, 2400, -10.848907),
            (.softSibilance, 100, -3.001682), (.softSibilance, 6800, -8.854975),
            (.vocalClarity, 200, -13.468679), (.vocalClarity, 2400, -4.470026),
        ]
        for (preset, frequency, expected) in curves {
            var eq = EQ(presetID: preset.rawValue, sampleRateHz: 48000, channels: 1)
            precondition(eq.resolution == .ready)
            var pcm = (0..<48000).map { Float(0.75 * sin(2 * .pi * frequency * Double($0) / 48000)) }
            let inputRMS = meanSquare(pcm.suffix(24000))
            precondition(pcm.withUnsafeMutableBufferPointer { eq.processInterleaved($0, frames: 48000) })
            precondition(pcm.allSatisfy(\.isFinite) && pcm.contains(where: { $0 < 0 }))
            let measured = 10 * log10(meanSquare(pcm.suffix(24000)) / inputRMS)
            precondition(abs(measured - expected) < 0.002, "\(preset) \(frequency): \(measured)")
        }
        for rate in [16_000, 22_050, 44_100, 48_000, 96_000, 192_000] {
            for preset in EQ.Preset.allCases where preset != .original {
                var eq = EQ(presetID: preset.rawValue, sampleRateHz: Double(rate), channels: 2)
                precondition(eq.resolution == .ready)
                var impulseAndStep = (0..<16_384).map {
                    $0 == 413 ? Float.infinity : ($0 & 0x81 == 0 ? Float(3) : Float(-3.5))
                }
                precondition(impulseAndStep.withUnsafeMutableBufferPointer { eq.processInterleaved($0, frames: 8192) })
                precondition(impulseAndStep[413] == 0 && impulseAndStep.allSatisfy { $0.isFinite && abs($0) <= 1 })
            }
        }
    }

    private static func meanSquare(_ part: ArraySlice<Float>) -> Double {
        part.reduce(0) { $0 + Double($1) * Double($1) } / Double(part.count)
    }
}

private extension LocalPCMEqualizer {
    mutating func processibleStereo(_ samples: inout [Float]) -> Bool {
        samples.withUnsafeMutableBufferPointer { processInterleaved($0, frames: 1) }
    }
}
