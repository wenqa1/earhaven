import Combine
import EarHavenDomain
import Foundation

@MainActor
final class PlaybackHomeModel: ObservableObject {
    @Published private(set) var state = PlaybackState()
    @Published private(set) var tracks: [PlaybackTrack] = []
    @Published private(set) var importJobs: [ImportJob] = []
    @Published private(set) var isImporting = false
    @Published private(set) var isConfirming = false
    @Published private(set) var importReview: ImportReview?
    @Published private(set) var libraryMessage: String?
    @Published private(set) var failureMessages: [String: String] = [:]
    private let session: any PlaybackSession
    private let library: LocalPlaybackLibrary
    private let lastLocation: @MainActor () -> String?
    private var didStart = false
    private var isForeground = true
    private var importTask: Task<Void, Never>?
    private var progressTask: Task<Void, Never>?
    private var endBackgroundTask: (() -> Void)?
    private var canceledIDs: Set<String> = []
    private var activeJobID: String?

    init(session: any PlaybackSession, library: LocalPlaybackLibrary, lastLocation: @escaping @MainActor () -> String?) {
        self.session = session
        self.library = library
        self.lastLocation = lastLocation
    }

    func observe() async {
        for await snapshot in await session.observeState() { state = snapshot }
    }

    func start() async {
        guard !didStart else { return }
        didStart = true
        await library.cleanUpFinishedImports()
        await refreshTracks()
        if let location = lastLocation(), let index = tracks.firstIndex(where: { $0.location.id == location }) {
            await send(.loadQueue(tracks, startAt: index, play: false))
        }
        #if DEBUG && targetEnvironment(simulator)
        if let rawID = ProcessInfo.processInfo.environment["EARHAVEN_UI_TEST_VIDEO_ID"], let fixtureID = UUID(uuidString: rawID) {
            let queued = await enqueueSimulatorFixtures(id: fixtureID)
            await refreshJobs()
            if isForeground, importTask == nil, !queued.isEmpty {
                beginWork { await self.process(queued) }
                return
            }
        }
        #endif
        await refreshJobs()
        resumeImports()
    }

    func importFiles(_ result: Result<[URL], Error>) async {
        guard !isImporting, !isConfirming else { return }
        switch result {
        case .failure:
            libraryMessage = "无法读取所选文件。"
        case .success(let files):
            guard !files.isEmpty else { return }
            beginWork {
                var queued: [ImportJob] = []
                var failed = 0
                for file in files {
                    if Task.isCancelled { break }
                    do { queued.append(try await self.library.enqueue(file)) }
                    catch { if !Task.isCancelled { failed += 1 } }
                }
                await self.process(queued, selectionFailures: failed)
            }
        }
    }

    func sceneDidChange(isActive: Bool, isBackground: Bool) async {
        if isBackground {
            isForeground = false
            if importTask != nil {
                endBackgroundTask?()
                endBackgroundTask = beginImportCleanup { [weak self] in self?.importTask?.cancel() }
                importTask?.cancel()
            }
        } else if isActive {
            isForeground = true
            if didStart { resumeImports() }
        }
    }

    func retry(_ job: ImportJob) {
        guard !isImporting, !isConfirming else { return }
        beginWork { await self.process([job]) }
    }

    func cancel(_ job: ImportJob) async {
        guard !isConfirming, canceledIDs.insert(job.id).inserted else { return }
        if activeJobID == job.id {
            importTask?.cancel()
            await importTask?.value
        }
        do {
            try await library.cancel(id: job.id)
            if importReview?.job.id == job.id { importReview = nil }
        } catch {
            libraryMessage = "无法取消此任务，请重试。"
        }
        canceledIDs.remove(job.id)
        await refreshJobs()
        if activeJobID == nil { resumeImports() }
    }

    func review(_ job: ImportJob) async {
        guard !isConfirming, importReview == nil, !canceledIDs.contains(job.id) else { return }
        do {
            let review = try await library.review(id: job.id)
            guard importReview == nil, !canceledIDs.contains(job.id),
                  importJobs.contains(where: { $0.id == job.id && $0.stage == .confirming }) else { return }
            importReview = review
        } catch {
            libraryMessage = "无法打开封面选择，请重试。"
        }
    }

    func confirm(_ review: ImportReview, selection: ImportFrameCandidate?, photo: Data?, trash: Bool) async {
        guard !isConfirming, importReview?.job.id == review.job.id else { return }
        isConfirming = true
        defer { isConfirming = false }
        let finish = beginImportCleanup(onExpiration: {})
        defer { finish() }
        do {
            let result = try await library.confirm(id: review.job.id, selection: selection, photo: photo, trash: trash)
            switch result {
            case .sourceRetained: libraryMessage = "已导入音频。文件提供方未能把源视频移到最近删除，原文件已保留。"
            case .duplicate: libraryMessage = "已跳过重复文件。"
            default: libraryMessage = "已导入音频。"
            }
            importReview = nil
            await refreshTracks()
            await refreshJobs()
        } catch {
            libraryMessage = "无法保存音频或封面，请重试。"
            importReview = nil
        }
    }

    func closeReview() { importReview = nil }

    func play(_ track: PlaybackTrack) async {
        guard let index = tracks.firstIndex(of: track) else { return }
        await send(.loadQueue(tracks, startAt: index, play: true))
    }

    func send(_ command: PlaybackCommand) async { await session.send(command) }

    private func beginWork(_ work: @escaping @MainActor () async -> Void) {
        guard isForeground, importTask == nil else { return }
        isImporting = true
        libraryMessage = nil
        progressTask = Task { [weak self] in
            while !Task.isCancelled {
                await self?.refreshJobs()
                try? await Task.sleep(nanoseconds: 350_000_000)
            }
        }
        importTask = Task { [weak self] in
            await work()
            guard let self else { return }
            self.activeJobID = nil
            self.progressTask?.cancel()
            self.progressTask = nil
            self.endBackgroundTask?()
            self.endBackgroundTask = nil
            self.importTask = nil
            self.isImporting = false
            if self.isForeground, Task.isCancelled, self.canceledIDs.isEmpty { self.resumeImports() }
        }
    }

    private func resumeImports() {
        guard isForeground, importTask == nil else { return }
        let eligible = importJobs.filter { !canceledIDs.contains($0.id) }
        let interrupted = eligible.filter { [.probing, .extracting, .covering].contains($0.stage) }
        let pending = interrupted + eligible.filter { $0.stage == .queued }
        if !pending.isEmpty { beginWork { await self.process(pending) } }
    }

    private func process(_ jobs: [ImportJob], selectionFailures: Int = 0) async {
        var imported = 0
        var duplicate = 0
        var failed = selectionFailures
        var reviewableIDs: [String] = []
        for job in jobs {
            if Task.isCancelled { break }
            guard !canceledIDs.contains(job.id) else { continue }
            activeJobID = job.id
            defer { activeJobID = nil }
            do {
                switch try await library.process(id: job.id) {
                case .imported, .sourceRetained: imported += 1
                case .duplicate: duplicate += 1
                case .checkingCover: reviewableIDs.append(job.id)
                case .skipped: break
                }
            } catch {
                if !Task.isCancelled { failed += 1 }
            }
        }
        await refreshTracks()
        await refreshJobs()
        if !Task.isCancelled {
            if imported + duplicate + failed > 0 {
                libraryMessage = "已导入 \(imported) 项，跳过重复 \(duplicate) 项，失败 \(failed) 项。"
            }
            if isForeground,
               let id = reviewableIDs.first(where: { id in importJobs.contains { $0.id == id && $0.stage == .confirming } }),
               let job = importJobs.first(where: { $0.id == id }) {
                await review(job)
            }
        }
    }

    private func refreshTracks() async {
        do { tracks = try await library.availableTracks() }
        catch { libraryMessage = "无法读取资料库。" }
    }

    private func refreshJobs() async {
        guard let jobs = try? await library.importJobs() else { return }
        var messages: [String: String] = [:]
        for job in jobs where job.stage == .failed { messages[job.id] = await library.failureMessage(for: job.id) }
        importJobs = jobs
        failureMessages = messages
    }

    #if DEBUG && targetEnvironment(simulator)
    private func enqueueSimulatorFixtures(id: UUID) async -> [ImportJob] {
        guard let fixtures = try? ImportMedia.makeSimulatorFixtures(id: id) else { return [] }
        var queued: [ImportJob] = []
        for file in fixtures {
            if let job = try? await library.enqueue(file, keepOriginalReference: false) { queued.append(job) }
            try? FileManager.default.removeItem(at: file)
        }
        return queued
    }
    #endif
}
