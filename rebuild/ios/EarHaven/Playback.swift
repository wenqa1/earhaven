import AVFoundation
import Combine
import Foundation

@MainActor
final class Playback: ObservableObject {
    @Published private(set) var tracks: [URL] = []
    @Published private(set) var current: URL?
    @Published private(set) var playing = false
    @Published private(set) var elapsed: Double = 0
    @Published private(set) var duration: Double = 0
    @Published private(set) var loading = true
    @Published private(set) var importing = false
    @Published var problem: AudioProblem?

    private let library = AudioLibrary()
    private let player = AVPlayer()
    private var timeToken: Any?
    private var stateToken: AnyCancellable?
    private var itemTokens = Set<AnyCancellable>()

    init() {
        stateToken = player.publisher(for: \.timeControlStatus)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] state in
                self?.playing = state != .paused
            }
        timeToken = player.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.refreshClock() }
        }
    }

    deinit {
        if let timeToken { player.removeTimeObserver(timeToken) }
    }

    func openLibrary() async {
        guard loading else { return }
        defer { loading = false }
        await reload()
    }

    private func reload() async {
        do { tracks = try await library.tracks() }
        catch { problem = .library }
    }

    func add(_ url: URL) async -> Bool {
        guard !importing, !loading else { return false }
        importing = true
        defer { importing = false }
        do {
            try await library.add(url)
            await reload()
            return true
        } catch is CancellationError {
            return false
        } catch {
            problem = (error as? AudioProblem) ?? .access
            return false
        }
    }

    func remove(_ url: URL) async {
        guard tracks.contains(url) else { return }
        if current == url { clearSelection() }
        do {
            try await library.removeCopy(url)
            await reload()
        } catch { problem = .library }
    }

    func play(_ url: URL) {
        guard tracks.contains(url) else { return }
        if current != url {
            itemTokens.removeAll()
            let item = AVPlayerItem(asset: AudioLibrary.localAsset(url))
            current = url
            elapsed = 0
            duration = 0
            player.replaceCurrentItem(with: item)
            observe(item)
        }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default)
            try session.setActive(true)
            player.play()
        } catch {
            fail()
        }
    }

    func pause() {
        player.pause()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func toggle() {
        guard let current else { return }
        if playing { pause() } else { play(current) }
    }

    func step(_ direction: Int) {
        guard tracks.count > 1, let current, let index = tracks.firstIndex(of: current) else { return }
        let next = (index + direction + tracks.count) % tracks.count
        play(tracks[next])
    }

    func seek(to seconds: Double) {
        guard seconds.isFinite, duration > 0 else { return }
        elapsed = min(max(0, seconds), duration)
        player.seek(to: CMTime(seconds: elapsed, preferredTimescale: 600))
    }

    private func refreshClock() {
        guard let item = player.currentItem else { return }
        let length = item.duration.seconds
        let position = item.currentTime().seconds
        if length.isFinite && length > 0 { duration = length }
        if position.isFinite { elapsed = max(0, position) }
    }

    private func observe(_ item: AVPlayerItem) {
        item.publisher(for: \.status)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] status in
                guard let self, let item, self.player.currentItem === item else { return }
                if status == .failed { self.fail() }
                if status == .readyToPlay { self.refreshClock() }
            }.store(in: &itemTokens)

        NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item else { return }
                self.pause()
                self.seek(to: 0)
            }.store(in: &itemTokens)

        NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item else { return }
                self.fail()
            }.store(in: &itemTokens)
    }

    private func clearSelection() {
        itemTokens.removeAll()
        pause()
        player.replaceCurrentItem(with: nil)
        current = nil
        elapsed = 0
        duration = 0
    }

    private func fail() {
        clearSelection()
        problem = .playback
    }
}
