import AudioToolbox
import AVFoundation
import CoreMedia
import Darwin
import Foundation
import MediaToolbox

/// Reads one synthetic file twice through Apple's offline audio mix reader, never through a real player.
@main enum LocalPCMEqualizerAppleProof {
    private static let frames = 12_000
    private static let leftImpulse = 256
    private static let rightImpulse = 8_192

    private enum Failure: String, Error {
        case unexpectedFixture, unavailableTap, makeReader, outputFormat, outputBuffer, readIncomplete
        case tapDidNotProcess, kernelMismatch, crosstalk
    }

    @MainActor
    static func main() async {
        do { try await run() }
        catch {
            let code = (error as? Failure)?.rawValue ?? "framework-probe-error"
            FileHandle.standardError.write(Data("APPLE_OFFLINE_TAP_FAIL \(code)\n".utf8))
            exit(1)
        }
    }

    @MainActor
    private static func run() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: folder) }
        let url = folder.appendingPathComponent("generated-stereo-impulses.wav")
        try fixture().write(to: url, options: .atomic)

        let asset = AVURLAsset(url: url, options: [
            AVURLAssetReferenceRestrictionsKey: NSNumber(value: AVAssetReferenceRestrictions.forbidAll.rawValue)
        ])
        let tracks = try await asset.loadTracks(withMediaType: .audio)
        guard tracks.count == 1, let track = tracks.first else { throw Failure.unexpectedFixture }
        let formats = try await track.load(.formatDescriptions)
        guard formats.count == 1, let format = formats.first else { throw Failure.unexpectedFixture }

        let baseline = try read(asset: asset, track: track, tap: nil)
        guard baseline.count == frames * 2,
              abs(baseline[leftImpulse * 2] - 0.75) < 0.0001,
              abs(baseline[rightImpulse * 2 + 1] + 0.5) < 0.0001 else { throw Failure.unexpectedFixture }

        let preset = LocalPCMEqualizer.Preset.nearEar
        guard let tap = LocalPCMEqualizerTapProofAccess.tap(preset: preset, description: format) else {
            throw Failure.unavailableTap
        }
        let actual = try read(asset: asset, track: track, tap: tap)
        guard actual.count == baseline.count else { throw Failure.readIncomplete }

        var kernel = LocalPCMEqualizer(presetID: preset.rawValue, sampleRateHz: 48_000, channels: 2)
        var expected = baseline
        guard kernel.resolution == .ready,
              expected.withUnsafeMutableBufferPointer({ kernel.processInterleaved($0, frames: frames) }) else {
            throw Failure.kernelMismatch
        }
        let change = zip(actual, baseline).reduce(Float(0)) { max($0, abs($1.0 - $1.1)) }
        let error = zip(actual, expected).reduce(Float(0)) { max($0, abs($1.0 - $1.1)) }
        // A format refusal, a no-op tap or a host that ignores the tap must never pass.
        guard change > 0.05 else { throw Failure.tapDidNotProcess }
        guard actual.allSatisfy(\.isFinite), error < 0.0002 else { throw Failure.kernelMismatch }

        var rightLeak: Float = 0
        for f in 0..<rightImpulse { rightLeak = max(rightLeak, abs(actual[f * 2 + 1])) }
        guard rightLeak < 0.000001 else { throw Failure.crosstalk }

        print("APPLE_OFFLINE_TAP_PASS frames=\(frames) rate=48000 channels=2 maxChange=\(change) maxError=\(error) rightLeak=\(rightLeak)")
    }

    @MainActor
    private static func read(asset: AVURLAsset, track: AVAssetTrack, tap: MTAudioProcessingTap?) throws -> [Float] {
        let reader = try AVAssetReader(asset: asset)
        let output = AVAssetReaderAudioMixOutput(audioTracks: [track], audioSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM,
            AVSampleRateKey: 48_000,
            AVNumberOfChannelsKey: 2,
            AVLinearPCMBitDepthKey: 32,
            AVLinearPCMIsFloatKey: true,
            AVLinearPCMIsBigEndianKey: false,
            AVLinearPCMIsNonInterleaved: false
        ])
        if let tap {
            let input = AVMutableAudioMixInputParameters(track: track)
            input.audioTapProcessor = tap
            let mix = AVMutableAudioMix()
            mix.inputParameters = [input]
            output.audioMix = mix
        }
        guard reader.canAdd(output) else { throw Failure.makeReader }
        reader.add(output)
        guard reader.startReading() else { throw Failure.makeReader }
        defer { if reader.status == .reading { reader.cancelReading() } }

        var pcm: [Float] = []
        pcm.reserveCapacity(frames * 2)
        while let sample = output.copyNextSampleBuffer() {
            guard let desc = CMSampleBufferGetFormatDescription(sample),
                  let a = CMAudioFormatDescriptionGetStreamBasicDescription(desc)?.pointee,
                  a.mFormatID == kAudioFormatLinearPCM, a.mSampleRate == 48_000,
                  a.mChannelsPerFrame == 2, a.mBitsPerChannel == 32, a.mFramesPerPacket == 1,
                  a.mBytesPerFrame == 8, a.mBytesPerPacket == 8,
                  a.mFormatFlags & kAudioFormatFlagIsFloat != 0,
                  a.mFormatFlags & (kAudioFormatFlagIsNonInterleaved | kAudioFormatFlagIsBigEndian) == 0 else {
                throw Failure.outputFormat
            }
            let count = CMSampleBufferGetNumSamples(sample)
            guard count > 0, count <= (frames * 2 - pcm.count) / 2,
                  let block = CMSampleBufferGetDataBuffer(sample), CMBlockBufferGetDataLength(block) == count * 8 else {
                throw Failure.outputBuffer
            }
            var chunk = [Float](repeating: 0, count: count * 2)
            let copied = chunk.withUnsafeMutableBytes { bytes in
                // AVAssetReader is offline; copying here is not part of the tap render callback.
                CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: bytes.count, destination: bytes.baseAddress!)
            }
            guard copied == noErr, chunk.allSatisfy(\.isFinite) else { throw Failure.outputBuffer }
            pcm.append(contentsOf: chunk)
        }
        guard reader.status == .completed, pcm.count == frames * 2 else { throw Failure.readIncomplete }
        return pcm
    }

    private static func fixture() -> Data {
        var out = Data()
        func text(_ value: String) { out.append(contentsOf: value.utf8) }
        func word(_ value: UInt16) {
            var little = value.littleEndian
            withUnsafeBytes(of: &little) { out.append(contentsOf: $0) }
        }
        func doubleWord(_ value: UInt32) {
            var little = value.littleEndian
            withUnsafeBytes(of: &little) { out.append(contentsOf: $0) }
        }
        text("RIFF"); doubleWord(UInt32(36 + frames * 4)); text("WAVEfmt "); doubleWord(16)
        word(1); word(2); doubleWord(48_000); doubleWord(192_000); word(4); word(16)
        text("data"); doubleWord(UInt32(frames * 4))
        for f in 0..<frames {
            word(f == leftImpulse ? 24_576 : 0)
            word(f == rightImpulse ? UInt16(bitPattern: -16_384) : 0)
        }
        return out
    }
}
