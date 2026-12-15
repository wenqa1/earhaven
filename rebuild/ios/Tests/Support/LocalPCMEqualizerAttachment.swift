import AudioToolbox
import AVFoundation
import CoreFoundation
import CoreMedia
import Foundation
import MediaToolbox

/// Test-only candidate. Do not put this file in the EarHaven Xcode target.
@MainActor
final class LocalPCMEqualizerAttachment {
    enum Outcome: Equatable {
        case installed // Attached a tap; not proof that a supported render format was delivered.
        case removed, original, stale, needsPause, mixInUse, unavailable
    }

    private final class Lease {
        weak var item: AVPlayerItem?
        let exactMix: AVAudioMix
        let tap: MTAudioProcessingTap
        init(item: AVPlayerItem, exactMix: AVAudioMix, tap: MTAudioProcessingTap) {
            self.item = item
            self.exactMix = exactMix
            self.tap = tap
        }
    }

    private var request = UUID()
    private var lease: Lease?

    /// The caller supplies a managed-copy URL and checks its access, playback generation and approved route
    /// again in `stillAuthorised`. External playback must already be disabled by host policy.
    func attach(preset: LocalPCMEqualizer.Preset, to player: AVPlayer, item: AVPlayerItem,
                authorisedCopy: URL, stillAuthorised: @MainActor () -> Bool) async -> Outcome {
        let ticket = UUID()
        request = ticket
        guard stillAuthorised(), current(item, on: player) else { return .stale }
        guard isPaused(player) else { return .needsPause }
        if let lease, lease.item !== item { self.lease = nil }
        guard preset != .original else { return detach(from: player, item: item) }
        guard item.audioMix == nil else { return .mixInUse }
        guard let asset = item.asset as? AVURLAsset,
              asset.referenceRestrictions.contains(.forbidAll),
              asset.url.standardizedFileURL == authorisedCopy.standardizedFileURL,
              Self.isVerifiedLocalContainer(authorisedCopy) else { return .original }

        do {
            let protected = try await asset.load(.hasProtectedContent)
            guard stillAuthorised(), request == ticket, !Task.isCancelled, current(item, on: player) else {
                return .stale
            }
            guard !protected else { return .original }
            let tracks = try await asset.loadTracks(withMediaType: .audio)
            guard stillAuthorised(), request == ticket, !Task.isCancelled, current(item, on: player) else {
                return .stale
            }
            guard tracks.count == 1, let track = tracks.first else {
                return .original
            }
            let descriptions = try await track.load(.formatDescriptions)
            guard stillAuthorised(), request == ticket, !Task.isCancelled, current(item, on: player) else {
                return .stale
            }
            guard isPaused(player) else { return .needsPause }
            guard item.audioMix == nil else { return .mixInUse }
            guard descriptions.count == 1, let description = descriptions.first,
                  let format = CMAudioFormatDescriptionGetStreamBasicDescription(description)?.pointee,
                  let seed = LocalPCMTapBridge.seed(preset: preset, format: format) else { return .original }

            // Compare and set on the main actor with no suspension between the last comparison and mutation.
            guard let tap = LocalPCMTapBridge.make(seed) else { return .unavailable }
            let input = AVMutableAudioMixInputParameters(track: track)
            guard input.trackID != kCMPersistentTrackID_Invalid else { return .original }
            input.audioTapProcessor = tap
            let mix = AVMutableAudioMix()
            mix.inputParameters = [input]
            guard stillAuthorised(), request == ticket, !Task.isCancelled, current(item, on: player) else { return .stale }
            guard isPaused(player) else { return .needsPause }
            guard item.audioMix == nil else { return .mixInUse }
            item.audioMix = mix
            guard let observed = item.audioMix, owns(observed, tap: tap) else { return .unavailable }
            lease = Lease(item: item, exactMix: observed, tap: tap)
            return .installed
        } catch {
            guard stillAuthorised(), request == ticket, !Task.isCancelled, current(item, on: player) else {
                return .stale
            }
            return .original
        }
    }

    /// Never writes to a retired item, removes a foreign mix, changes routes, or pauses/resumes playback.
    /// Lease revocation can clean up an owned mix without re-reading the file after the host pauses.
    func detach(from player: AVPlayer, item: AVPlayerItem) -> Outcome {
        request = UUID() // Invalidate even an attach currently suspended loading metadata.
        guard player.currentItem === item else {
            if lease?.item === item { lease = nil }
            return .stale
        }
        guard let lease, lease.item === item else { return .original }
        guard let observed = item.audioMix, observed === lease.exactMix, owns(observed, tap: lease.tap) else {
            self.lease = nil
            return .mixInUse
        }
        guard isPaused(player) else { return .needsPause } // Do not jump from attenuated to full volume.
        item.audioMix = nil
        self.lease = nil
        return .removed
    }

    private func current(_ item: AVPlayerItem, on player: AVPlayer) -> Bool {
        player.currentItem === item && !player.allowsExternalPlayback && !player.isExternalPlaybackActive
    }

    private func isPaused(_ player: AVPlayer) -> Bool {
        player.rate == 0 && player.timeControlStatus == .paused
    }

    private func owns(_ mix: AVAudioMix, tap: MTAudioProcessingTap) -> Bool {
        let inputs = mix.inputParameters
        return inputs.count == 1 && inputs.first?.audioTapProcessor === tap
    }

    // A local path alone is not authorization, and an extension alone is not a file format.
    // This first probe deliberately covers simple WAVE plus bounded ISO BMFF `ftyp` only.
    private static func isVerifiedLocalContainer(_ url: URL) -> Bool {
        let ext = url.pathExtension.lowercased()
        guard url.isFileURL, url.host == nil || url.host == "" || url.host == "localhost",
              url.query == nil, url.fragment == nil, ["wav", "m4a", "mp4"].contains(ext),
              let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey]),
              values.isRegularFile == true, values.isSymbolicLink == false,
              let handle = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? handle.close() }
        guard let bytes = try? handle.read(upToCount: 12), bytes.count == 12 else { return false }
        if ext == "wav" {
            return bytes.prefix(4).elementsEqual([82, 73, 70, 70])
                && bytes.suffix(4).elementsEqual([87, 65, 86, 69]) // RIFF/WAVE
        }
        // Refuse local HLS text renamed as a supported extension.
        return bytes.dropFirst(4).prefix(4).elementsEqual([102, 116, 121, 112])
    }
}

private enum LocalPCMTapBridge {
    struct Seed {
        let preset: LocalPCMEqualizer.Preset
        let rate: Double
        let channels: Int
    }

    private struct Layout {
        let channels: Int
        let planar: Bool
        let maxFrames: Int

        init?(asbd a: AudioStreamBasicDescription, seed: Seed, maxFrames: Int) {
            let f = a.mFormatFlags
            let required = AudioFormatFlags(kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked)
            let optional = AudioFormatFlags(kAudioFormatFlagIsNonInterleaved | kAudioFormatFlagIsBigEndian)
            guard a.mFormatID == kAudioFormatLinearPCM,
                  f & required == required, f & ~(required | optional) == 0,
                  f & AudioFormatFlags(kAudioFormatFlagIsBigEndian) == AudioFormatFlags(kAudioFormatFlagsNativeEndian),
                  a.mSampleRate == seed.rate, a.mChannelsPerFrame == seed.channels,
                  a.mBitsPerChannel == 32, a.mFramesPerPacket == 1, maxFrames > 0 else { return nil }
            let planar = f & AudioFormatFlags(kAudioFormatFlagIsNonInterleaved) != 0
            let expected = UInt32((planar ? 1 : seed.channels) * MemoryLayout<Float>.stride)
            guard a.mBytesPerFrame == expected, a.mBytesPerPacket == expected else { return nil }
            self.channels = seed.channels
            self.planar = planar
            self.maxFrames = maxFrames
        }
    }

    private struct State {
        let seed: Seed
        var layout: Layout?
        var kernel: LocalPCMEqualizer?
    }

    static func seed(preset: LocalPCMEqualizer.Preset, format: AudioStreamBasicDescription) -> Seed? {
        let rate = format.mSampleRate
        let channels = Int(format.mChannelsPerFrame)
        guard LocalPCMEqualizer(presetID: preset.rawValue, sampleRateHz: rate, channels: channels).resolution == .ready else {
            return nil
        }
        return Seed(preset: preset, rate: rate, channels: channels)
    }

    static func make(_ seed: Seed) -> MTAudioProcessingTap? {
        var seed = seed
        // Apple calls init within Create. The seed is borrowed only there, and copied into
        // storage owned until finalize. Neither success nor failure needs a second raw release.
        return withUnsafeMutablePointer(to: &seed) { borrowedSeed in
            var callbacks = MTAudioProcessingTapCallbacks(
                version: Int32(kMTAudioProcessingTapCallbacksVersion_0),
                clientInfo: UnsafeMutableRawPointer(borrowedSeed),
                init: { _, userInfo, storageOut in
                    let seed = userInfo?.assumingMemoryBound(to: Seed.self).pointee
                        ?? Seed(preset: .original, rate: 0, channels: 0)
                    let state = UnsafeMutablePointer<State>.allocate(capacity: 1)
                    state.initialize(to: State(seed: seed))
                    storageOut.pointee = UnsafeMutableRawPointer(state)
                },
                finalize: { tap in
                    let state = MTAudioProcessingTapGetStorage(tap).assumingMemoryBound(to: State.self)
                    state.deinitialize(count: 1)
                    state.deallocate()
                },
                prepare: { tap, maxFrames, asbd in
                    LocalPCMTapBridge.prepare(tap, frames: maxFrames, asbd: asbd.pointee)
                },
                unprepare: { tap in
                    let state = MTAudioProcessingTapGetStorage(tap).assumingMemoryBound(to: State.self)
                    state.pointee.layout = nil
                    state.pointee.kernel = nil
                },
                process: { tap, requested, _, buffers, delivered, flags in
                    LocalPCMTapBridge.render(tap, requested: requested, buffers: buffers,
                                             delivered: delivered, flags: flags)
                }
            )
            return make(using: MTAudioProcessingTapCreate, callbacks: &callbacks)
        }
    }

    // Xcode 26 headers annotate the retained result; older SDKs import it as Unmanaged.
    // Resolve by SDK function signature, not an OS-availability branch or pointer cast.
    private typealias ManagedCreate = (CFAllocator?, UnsafePointer<MTAudioProcessingTapCallbacks>,
        MTAudioProcessingTapCreationFlags, UnsafeMutablePointer<MTAudioProcessingTap?>) -> OSStatus
    private typealias UnmanagedCreate = (CFAllocator?, UnsafePointer<MTAudioProcessingTapCallbacks>,
        MTAudioProcessingTapCreationFlags, UnsafeMutablePointer<Unmanaged<MTAudioProcessingTap>?>) -> OSStatus

    private static func make(using create: ManagedCreate, callbacks: inout MTAudioProcessingTapCallbacks) -> MTAudioProcessingTap? {
        var tap: MTAudioProcessingTap?
        let result = create(nil, &callbacks, MTAudioProcessingTapCreationFlags(kMTAudioProcessingTapCreationFlag_PreEffects), &tap)
        return result == noErr ? tap : nil
    }

    private static func make(using create: UnmanagedCreate, callbacks: inout MTAudioProcessingTapCallbacks) -> MTAudioProcessingTap? {
        var raw: Unmanaged<MTAudioProcessingTap>?
        let result = create(nil, &callbacks, MTAudioProcessingTapCreationFlags(kMTAudioProcessingTapCreationFlag_PreEffects), &raw)
        let tap = raw?.takeRetainedValue() // Transfers the old SDK Create return exactly once.
        return result == noErr ? tap : nil
    }

    private static func prepare(_ tap: MTAudioProcessingTap, frames: CMItemCount, asbd: AudioStreamBasicDescription) {
        let state = MTAudioProcessingTapGetStorage(tap).assumingMemoryBound(to: State.self)
        let seed = state.pointee.seed
        state.pointee.layout = nil
        state.pointee.kernel = nil
        guard let count = Int(exactly: frames), let layout = Layout(asbd: asbd, seed: seed, maxFrames: count) else {
            return
        }
        let kernel = LocalPCMEqualizer(presetID: seed.preset.rawValue, sampleRateHz: seed.rate, channels: seed.channels)
        guard kernel.resolution == .ready else { return }
        state.pointee.layout = layout
        state.pointee.kernel = kernel
    }

    private static func render(_ tap: MTAudioProcessingTap, requested: CMItemCount,
                               buffers: UnsafeMutablePointer<AudioBufferList>,
                               delivered: UnsafeMutablePointer<CMItemCount>,
                               flags: UnsafeMutablePointer<MTAudioProcessingTapFlags>) {
        delivered.pointee = 0
        flags.pointee = 0
        guard requested > 0 else { return }
        let state = MTAudioProcessingTapGetStorage(tap).assumingMemoryBound(to: State.self)
        let result = MTAudioProcessingTapGetSourceAudio(tap, requested, buffers, flags, nil, delivered)
        guard result == noErr, delivered.pointee >= 0, delivered.pointee <= requested else {
            delivered.pointee = 0
            state.pointee.kernel?.reset()
            return
        }
        if flags.pointee & MTAudioProcessingTapFlags(kMTAudioProcessingTapFlag_StartOfStream) != 0 { state.pointee.kernel?.reset() }
        guard let frames = Int(exactly: delivered.pointee), let layout = state.pointee.layout, frames > 0 else { return }
        guard frames <= layout.maxFrames else { state.pointee.kernel?.reset(); return }
        let list = UnsafeMutableAudioBufferListPointer(buffers)
        if layout.planar && layout.channels == 2, list.count == 2,
           let l = samples(list[0], channels: 1, frames: frames),
           let r = samples(list[1], channels: 1, frames: frames) {
            if state.pointee.kernel?.processPlanar(l, right: r, frames: frames) != true { state.pointee.kernel?.reset() }
        } else if (!layout.planar || layout.channels == 1), list.count == 1,
                  let pcm = samples(list[0], channels: layout.channels, frames: frames) {
            if state.pointee.kernel?.processInterleaved(pcm, frames: frames) != true { state.pointee.kernel?.reset() }
        } else {
            // Unsupported layout: leave source frames and flags intact, discard history across this gap.
            state.pointee.kernel?.reset()
        }
    }

    @inline(__always)
    private static func samples(_ b: AudioBuffer, channels: Int, frames: Int) -> UnsafeMutableBufferPointer<Float>? {
        let width = MemoryLayout<Float>.stride
        let bytes = Int(b.mDataByteSize)
        guard b.mNumberChannels == channels, bytes % width == 0,
              frames <= bytes / width / channels, let raw = b.mData,
              UInt(bitPattern: raw) % UInt(MemoryLayout<Float>.alignment) == 0 else { return nil }
        return UnsafeMutableBufferPointer(start: raw.assumingMemoryBound(to: Float.self), count: frames * channels)
    }
}

#if EARHAVEN_EQ_APPLE_PROOF
/// The offline reader uses exactly the same prepare/process/finalize callbacks as the candidate above.
enum LocalPCMEqualizerTapProofAccess {
    static func tap(preset: LocalPCMEqualizer.Preset, description: CMAudioFormatDescription) -> MTAudioProcessingTap? {
        guard let asbd = CMAudioFormatDescriptionGetStreamBasicDescription(description)?.pointee,
              let seed = LocalPCMTapBridge.seed(preset: preset, format: asbd) else { return nil }
        return LocalPCMTapBridge.make(seed)
    }
}
#endif
