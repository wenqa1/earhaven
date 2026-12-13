import AVFoundation
import Combine
import Foundation
import UIKit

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

    @Published private var queue = PlaybackQueue()
    @Published private var removing = Set<URL>()

    var upNext: URL? { neighbor(1) }
    var upcoming: [URL] { queue.upcoming(after: current, excluding: removing) }

    func moveUpcoming(_ track: URL, direction: Int) {
        queue.moveUpcoming(track, after: current, direction: direction, excluding: removing)
    }

    func removeUpcoming(_ track: URL) {
        queue.removeUpcoming(track, after: current, excluding: removing)
    }

    private let library = AudioLibrary()
    private let player = AVPlayer()
    private var timeToken: Any?
    private var stateToken: AnyCancellable?
    private var itemTokens = Set<AnyCancellable>()
    private var endToken: AnyCancellable?
    private var interruptionToken: AnyCancellable?
    private var pendingSeek: UUID?
    private var requestedPlayback = false
    private var replayFromStart = false

    init() {
        stateToken = player.publisher(for: \.timeControlStatus)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] state in
                self?.playing = state != .paused
            }
        interruptionToken = NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] note in
                if let type = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                   type == AVAudioSession.InterruptionType.began.rawValue { self?.pause() }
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
        do {
            let loaded = try await library.tracks()
            tracks = loaded
            queue.retain(loaded)
            if let current, !loaded.contains(current) { clearSelection() }
        } catch { problem = .library }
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
        guard tracks.contains(url), removing.insert(url).inserted else { return }
        defer { removing.remove(url) }
        if current == url { clearSelection() }
        do {
            try await library.removeCopy(url)
            tracks.removeAll { $0 == url }
            queue.retain(tracks)
        } catch { problem = .library }
    }

    func play(_ url: URL) {
        play(url, in: tracks)
    }

    func play(_ url: URL, in source: [URL]) {
        guard foreground, !removing.contains(url) else { return }
        let snapshot = PlaybackQueue(source: source, library: tracks)
        guard snapshot.contains(url) else { return }
        queue = snapshot
        start(url)
    }

    private var foreground: Bool { UIApplication.shared.applicationState == .active }

    private func start(_ url: URL) {
        guard foreground, tracks.contains(url), !removing.contains(url) else { return }
        let alreadyEnded = pendingSeek == nil && duration > 0 && player.currentTime().seconds >= duration
        if current != url || replayFromStart || alreadyEnded {
            endToken = nil
            pendingSeek = nil
            replayFromStart = false
            itemTokens.removeAll()
            player.pause()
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
            requestedPlayback = true
            observeNaturalEnd()
            player.play()
        } catch {
            fail()
        }
    }

    func pause() {
        requestedPlayback = false
        endToken = nil
        player.pause()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func toggle() {
        guard let current else { return }
        if playing || requestedPlayback { pause() } else { start(current) }
    }

    private func neighbor(_ direction: Int) -> URL? {
        queue.neighbor(of: current, by: direction, excluding: removing)
    }

    func canStep(_ direction: Int) -> Bool {
        neighbor(direction) != nil
    }

    func step(_ direction: Int) {
        guard let next = neighbor(direction) else { return }
        start(next)
    }

    func seek(to seconds: Double) {
        guard seconds.isFinite, duration > 0, let item = player.currentItem else { return }
        // Seeking to EOF can emit the same notification as actual playback.
        // Disarm before seeking; only the newest completed seek can rearm it.
        endToken = nil
        let ticket = UUID()
        pendingSeek = ticket
        elapsed = min(max(0, seconds), duration)
        replayFromStart = elapsed >= duration
        let target = replayFromStart ? item.duration : CMTime(seconds: elapsed, preferredTimescale: 60_000)
        if replayFromStart { pause() }
        player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak item] finished in
            Task { @MainActor in
                guard let self, let item, self.player.currentItem === item, self.pendingSeek == ticket else { return }
                self.pendingSeek = nil
                self.refreshClock()
                if !finished || self.replayFromStart || self.elapsed >= self.duration {
                    self.replayFromStart = self.replayFromStart || self.elapsed >= self.duration
                    self.pause()
                } else {
                    self.observeNaturalEnd()
                }
            }
        }
    }

    private func observeNaturalEnd() {
        guard requestedPlayback, pendingSeek == nil, foreground,
              let item = player.currentItem else { return }
        endToken = NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item,
                      item.status == .readyToPlay, item.error == nil,
                      self.requestedPlayback, self.pendingSeek == nil, self.foreground else { return }
                if let next = self.upNext {
                    self.start(next)
                } else {
                    self.pause()
                    self.seek(to: 0)
                }
            }
    }

    private func refreshClock() {
        guard pendingSeek == nil, let item = player.currentItem else { return }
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

        NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item else { return }
                self.fail()
            }.store(in: &itemTokens)
    }

    private func clearSelection() {
        itemTokens.removeAll()
        pendingSeek = nil
        replayFromStart = false
        queue = PlaybackQueue()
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
