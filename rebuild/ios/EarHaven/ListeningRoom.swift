import AVFoundation
import Foundation
import ImageIO
import SwiftUI
import UIKit
import UniformTypeIdentifiers

@MainActor
struct ListeningRoom: View {
    private enum Page {
        case listen, library, playing

        var title: LocalizedStringKey {
            switch self {
            case .listen: return "tab.listen"
            case .library: return "tab.library"
            case .playing: return "tab.playing"
            }
        }
    }

    @EnvironmentObject private var playback: Playback
    @Environment(\.colorScheme) private var scheme
    @Environment(\.locale) private var locale
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.horizontalSizeClass) private var widthClass
    @Environment(\.verticalSizeClass) private var heightClass
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    private enum LibraryScope: Hashable { case all, favorites, playlists }
    @State private var libraryScope: LibraryScope = .all
    @State private var selectedPlaylist: UUID?
    @State private var selectedUserTag: LocalUserTagID?
    private var canLoadUserTagFilter: Bool {
        page == .library && libraryScope != .playlists && playback.canEditLibrary
    }
    private var favoritesOnly: Bool { libraryScope == .favorites }
    @State private var returnPage: Page = .listen
    #if DEBUG
    @Environment(\.scenePhase) private var scenePhase
    @State private var page: Page = ListeningRoom.previewPlayer ? .playing : .listen
    #else
    @State private var page: Page = .listen
    #endif
    @State private var choosingFile = false
    @State private var showingQueue = false
    #if DEBUG && targetEnvironment(simulator)
    @State private var showingSourcesFixture = SourcesFixtureSheet.screenshot
    #endif
    @State private var showingSleepTimer = false
    @State private var showingPlaybackMode = false
    @State private var showingLyrics = false
    @State private var editingUserTags: LocalUserTagTarget?
    #if DEBUG
    @State private var showingAppearance = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-settings")
    #else
    @State private var showingAppearance = false
    #endif
    @State private var removal: URL?
    @State private var query = ""

    #if DEBUG
    @State private var openedFavoritePreview = false
    @State private var openedImportPreview = false
    @State private var openedTagPreview = false
    @State private var openedPlaylistPreview = false
    @State private var openedSleepPreview = false
    @State private var openedResumePreview = false
    @State private var openedLyricsPreview = false
    @State private var openedIPadLibraryPreview = false
    private static let iPadLibraryPreview = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-ipad-library")
    private static let iPadFixtureNames = ["01-夜航来信.wav", "02-夜航回响.wav"]
    private static let seedLyrics = ProcessInfo.processInfo.arguments.contains("--earhaven-seed-lyrics")
    private static let previewLyrics = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-lyrics")
    private static func noteLyricPreview(_ phase: String) {
        // Fixed stage codes only; never user titles, paths, lyrics or error descriptions.
        let marker = FileManager.default.temporaryDirectory.appendingPathComponent("earhaven-lyric-proof-stage")
        try? Data((phase + "\n").utf8).write(to: marker, options: .atomic)
    }
    private static let seedResume = ProcessInfo.processInfo.arguments.contains("--earhaven-seed-resume")
    private static let previewResume = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-resume")
    private static let previewSleep = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-sleep")
    private static let probeSleep = ProcessInfo.processInfo.arguments.contains("--earhaven-test-sleep-track")
    private static let previewPlaylistSeed = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-playlists")
    private static let previewPlaylistReopen = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-playlists-reopen")
    private static let previewTags = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-tags")
    private static let previewImport = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-import")
    private static let previewEditor = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-queue-editor")
    private static let previewModes = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-mode")
    private static let previewQueue = previewEditor || ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-queue")
    private static let previewPlayer = previewModes || previewQueue || ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-playing")
    private static let previewSeed = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-favorites")
    private static let previewReopen = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-favorites-reopen")
    #endif

    @AppStorage(PlayerLayout.preferenceKey) private var savedLayout = PlayerLayout.immersive.rawValue
    @State private var layoutPreview = PlayerLayoutPreview()
    @State private var playerLyricsRevision = 0

    private var appliedLayout: PlayerLayout { PlayerLayout.saved(savedLayout) }
    private var playerVisible: Bool { page == .playing && playback.current != nil }

    private func applyLayout(_ layout: PlayerLayout) {
        layoutPreview.discard()
        savedLayout = layout.rawValue
    }

    private func previewLayout(_ layout: PlayerLayout) {
        guard playerVisible else { return }
        layoutPreview.show(layout, applied: appliedLayout)
        showingAppearance = false
    }

    private func showAll() {
        libraryScope = .all
        query = ""
        selectedUserTag = nil
        page = .library
    }

    var body: some View {
        presentedContent
    }

    private var isNativeiPad: Bool {
        #if os(iOS) && !targetEnvironment(macCatalyst)
        UIDevice.current.userInterfaceIdiom == .pad && !ProcessInfo.processInfo.isiOSAppOnMac
        #else
        false
        #endif
    }

    private var usesSystemFloatingLibraryTab: Bool {
        if #available(iOS 18.0, *), isNativeiPad, widthClass == .regular { return true }
        return false
    }

    private var emptyPlayerInk: Color { palette.accent(in: scheme, smallLabel: true) }

    private var nativeTabSelectionColor: Color {
        // Regular iPad uses the OS floating capsule. SwiftUI's bottom tab
        // toolbar colors do not reliably style it; keep the system backing
        // and choose ink that reads on its actual light selection capsule.
        if (page == .listen || page == .library), usesSystemFloatingLibraryTab, scheme == .light {
            return EditorialHomeColors.lightFloatingTabInk
        }
        return page == .listen || page == .library ? EditorialHomeColors.gold : emptyPlayerInk
    }

    // Opaque View results bound the type-checking of each presentation layer.
    // Keep all presenters outside the track-keyed renderers.
    private var playbackRoutes: some View {
        ZStack {
            if page == .playing, let current = playback.current, playback.movieSize != .zero {
                moviePlayer(for: current)
                    .id(current)
            } else if page == .playing, let current = playback.current {
                // Keep a single route to the controls; don't stack a tab bar under them.
                audioPlayer(for: current)
                .id(current)
            } else {
                TabView(selection: $page) {
                    screen(.listen) { _ in listen }
                        .tabItem { Label("tab.listen", systemImage: "headphones") }.tag(Page.listen)
                    screen(.library) { wide in library(keepsLibraryOpen: wide) }
                        .environment(\.colorScheme, .dark)
                        .tabItem { Label("tab.library", systemImage: "music.note.list") }.tag(Page.library)
                    screen(.playing) { _ in emptyPlayer }
                        .tabItem { Label("tab.playing", systemImage: "waveform") }.tag(Page.playing)
                }
                // Read the window's actual appearance, including simulator or system changes.
                .tint(nativeTabSelectionColor)
            }
        }
    }

    private func moviePlayer(for track: URL) -> some View {
        LocalMoviePane(track: track, backTitle: returnPage.title,
                       close: { page = returnPage }, settings: { showingAppearance = true },
                       openQueue: { showingQueue = true }, openSleepTimer: { showingSleepTimer = true },
                       openMode: { showingPlaybackMode = true }, openLyrics: { showingLyrics = true })
    }

    private func audioPlayer(for track: URL) -> some View {
        ImmersivePlayer(
            track: track,
            isFavorite: playback.isFavorite(track),
            toggleFavorite: { Task { await playback.toggleFavorite(track) } },
            backTitle: returnPage.title,
            close: { page = returnPage },
            settings: { showingAppearance = true },
            openQueue: { showingQueue = true },
            openSleepTimer: { showingSleepTimer = true },
            openMode: { showingPlaybackMode = true },
            openLyrics: { showingLyrics = true }
        )
    }

    private var playbackPresentation: some View {
        playbackRoutes
            .environment(\.playerLayout, layoutPreview.effective(applied: appliedLayout))
            .environment(\.playerLyricsRevision, playerLyricsRevision)
            .safeAreaInset(edge: .top, spacing: 0) { previewBanner }
            .background { moviePrivacyBackground }
    }

    @ViewBuilder private var previewBanner: some View {
        if playerVisible, let candidate = layoutPreview.candidate {
            PlayerLayoutPreviewBanner(layout: candidate,
                                      apply: { applyLayout(candidate) },
                                      cancel: { layoutPreview.discard() })
        }
    }

    private var moviePrivacyBackground: some View {
        MovieSnapshotGuard(hasMovie: playback.current.map { AudioLibrary.isMovieCandidate($0) } ?? false)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private var observedPlaybackPresentation: some View {
        playbackPresentation
        .onChange(of: playback.canEditLibrary) { allowed in
            if !allowed && favoritesOnly { libraryScope = .all }
        }
        .onChange(of: page) { selected in
            if selected != .playing {
                layoutPreview.discard()
                returnPage = selected
            }
        }
        .task(id: page == .library) {
            if page == .library { playback.startLibraryTags() }
        }
        .task(id: canLoadUserTagFilter) {
            if canLoadUserTagFilter { await playback.loadUserTagFilter() }
        }
    }

    private var preparedPlaybackPresentation: some View {
        #if DEBUG
        observedPlaybackPresentation
            .task(id: !playback.loading && scenePhase == .active) { await runDebugFixtures() }
        #else
        observedPlaybackPresentation
        #endif
    }

    private var settingsAndImporter: some View {
        preparedPlaybackPresentation
            .fileImporter(isPresented: $choosingFile, allowedContentTypes: [.audio, .mpeg4Movie],
                          allowsMultipleSelection: true) { result in finishImport(result) }
            .sheet(isPresented: $showingAppearance) { appearanceSettings }
    }

    private func finishImport(_ result: Result<[URL], Error>) {
        switch result {
        case .success(let urls):
            playback.beginImport(urls)
        case .failure(let error):
            if (error as? CocoaError)?.code != .userCancelled { playback.problem = .access }
        }
    }

    private var appearanceSettings: some View {
        let previewAction: ((PlayerLayout) -> Void)? = playerVisible ? { layout in previewLayout(layout) } : nil
        return AppearanceSheet(playerLayout: appliedLayout, applyPlayerLayout: applyLayout,
                               previewPlayerLayout: previewAction)
    }

    private var sourcePresentation: some View {
        #if DEBUG && targetEnvironment(simulator)
        settingsAndImporter
        .sheet(isPresented: $showingSourcesFixture) { SourcesFixtureSheet() }
        #else
        settingsAndImporter
        #endif
    }

    private var playerToolSheets: some View {
        sourcePresentation
        .sheet(isPresented: $showingQueue) {
            QueueEditor()
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showingSleepTimer) {
            SleepTimerSheet()
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showingPlaybackMode) {
            PlaybackModeSheet()
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
    }

    private var editingSheets: some View {
        playerToolSheets
        .sheet(isPresented: $showingLyrics) {
            LocalLyricsSheet()
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .onChange(of: showingLyrics) { showing in
            if !showing { playerLyricsRevision &+= 1 }
        }
        .sheet(item: $editingUserTags) { target in
            LocalUserTagsView(target: target)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .onChange(of: playback.current) { track in
            if track == nil {
                layoutPreview.discard()
                showingQueue = false
                showingSleepTimer = false
                showingPlaybackMode = false
                showingLyrics = false
            }
        }
    }

    private var errorPresentation: some View {
        editingSheets
        .alert("error.title", isPresented: Binding(
            get: { playback.problem != nil },
            set: { if !$0 { playback.problem = nil } }
        ), presenting: playback.problem) { _ in
            Button("action.ok", role: .cancel) { }
        } message: { problem in
            Text(problem.message)
        }
    }

    private var presentedContent: some View {
        errorPresentation
        .confirmationDialog("library.removing", isPresented: Binding(
            get: { removal != nil },
            set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { url in
            Button("action.remove", role: .destructive) {
                Task { await playback.remove(url) }
            }
            Button("action.cancel", role: .cancel) { }
        } message: { url in
            Text(verbatim: url.lastPathComponent) + Text(verbatim: "\n") + Text("library.removeHint")
        }
    }

    #if DEBUG
    private func runDebugFixtures() async {
        guard !playback.loading, scenePhase == .active else { return }
        if Self.iPadLibraryPreview {
            guard !openedIPadLibraryPreview, playback.tracks.map(\.lastPathComponent) == Self.iPadFixtureNames,
                  let track = playback.tracks.first, FileManager.default.fileExists(atPath:
                    FileManager.default.temporaryDirectory.appendingPathComponent("earhaven-ipad-proof-enabled").path
                  ) else { return }
            openedIPadLibraryPreview = true
            showAll()
            query = "夜航"
            playback.play(track, in: playback.tracks)
            playback.pause()
        } else if Self.seedLyrics || Self.previewLyrics {
            guard !openedLyricsPreview else { return }
            guard playback.tracks.count == 1, let file = playback.tracks.first,
                  let trackID = playback.playlistTrackID(file) else {
                Self.noteLyricPreview("fixture-not-ready")
                return
            }
            openedLyricsPreview = true
            Self.noteLyricPreview(Self.seedLyrics ? "seed-enter" : "reopen-enter")
            let temporary = FileManager.default.temporaryDirectory
            if Self.seedLyrics {
                do {
                    let source = temporary.appendingPathComponent("earhaven-lyric-preview.lrc")
                    let token = playback.beginLyricsSelection()
                    try await playback.attachLyrics(source, trackID: trackID, selection: token)
                    Self.noteLyricPreview("seed-attached")
                    guard let document = try await playback.readLyrics(for: trackID),
                          document.cues.map(\.id) == [0, 3_000, 8_000] else {
                        Self.noteLyricPreview("seed-cues-mismatch")
                        return
                    }
                    try Task.checkCancellation()
                    try Data("passed\n".utf8).write(to: temporary.appendingPathComponent("earhaven-lyric-seed-verified"), options: .atomic)
                    Self.noteLyricPreview("seed-verified")
                } catch {
                    Self.noteLyricPreview(Task.isCancelled || error is CancellationError ? "seed-cancelled" : "seed-failed")
                    return
                }
            } else {
                do {
                    guard let document = try await playback.readLyrics(for: trackID),
                          document.cues.map(\.id) == [0, 3_000, 8_000] else {
                        Self.noteLyricPreview("reopen-cues-mismatch")
                        return
                    }
                    Self.noteLyricPreview("reopen-private-cues")
                    let tracks = playback.tracks
                    playback.play(file, in: tracks)
                    page = .playing
                    playback.pause()
                    for _ in 0..<60 {
                        if playback.duration > 8 { break }
                        try await Task.sleep(for: .milliseconds(100))
                    }
                    guard playback.current == file, playback.duration > 8, !playback.playing else {
                        Self.noteLyricPreview("reopen-item-not-ready")
                        return
                    }
                    Self.noteLyricPreview("reopen-seeking")
                    playback.seek(to: 5)
                    for _ in 0..<65 {
                        if playback.hasPausedLyricPosition(5) { break }
                        try await Task.sleep(for: .milliseconds(100))
                    }
                    guard playback.current == file, playback.hasPausedLyricPosition(5),
                          document.activeCue(seconds: playback.lyricPosition) == 3_000,
                          !playback.playing else {
                        Self.noteLyricPreview("reopen-seek-unconfirmed")
                        return
                    }
                    Self.noteLyricPreview("reopen-sheet-requested")
                    showingLyrics = true
                } catch {
                    Self.noteLyricPreview(Task.isCancelled || error is CancellationError ? "reopen-cancelled" : "reopen-failed")
                    return
                }
            }
        } else if Self.seedResume || Self.previewResume {
            guard !openedResumePreview, playback.tracks.count == 2 else { return }
            openedResumePreview = true
            if Self.seedResume, let first = playback.tracks.first {
                playback.play(first, in: playback.tracks)
                for _ in 0..<50 {
                    if playback.duration > 13 { break }
                    try? await Task.sleep(for: .milliseconds(100))
                    if Task.isCancelled { return }
                }
                guard playback.duration > 13 else { return }
                playback.seek(to: 12)
                for _ in 0..<50 {
                    if playback.elapsed >= 12, (playback.savedCheckpoint?.positionMilliseconds ?? 0) >= 11_500 { break }
                    try? await Task.sleep(for: .milliseconds(100))
                    if Task.isCancelled { return }
                }
                playback.pause()
            } else {
                guard !playback.hasPlaybackForCheckpointPreview, playback.savedCheckpoint != nil else { return }
                playback.stageSavedCheckpoint()
                guard playback.stagedCheckpoint != nil, !playback.hasPlaybackForCheckpointPreview else { return }
                let marker = FileManager.default.temporaryDirectory.appendingPathComponent("earhaven-quiet-checkpoint-verified")
                try? Data("passed\n".utf8).write(to: marker, options: .atomic)
            }
        } else if Self.previewSleep || Self.probeSleep {
            guard !openedSleepPreview, playback.tracks.count == 2 else { return }
            openedSleepPreview = true
            let tracks = playback.tracks
            playback.play(tracks[0], in: tracks)
            page = .playing
            if Self.previewSleep {
                playback.pause()
                playback.startSleepTimer(minutes: 10)
                showingSleepTimer = true
            } else {
                playback.sleepAfterCurrentTrack()
                // Wait for the real AVPlayer EOF, not an injected reducer event.
                for _ in 0..<100 {
                    try? await Task.sleep(for: .milliseconds(100))
                    if Task.isCancelled { return }
                    if playback.sleepEnded {
                        if playback.current == tracks[0], playback.upNext == tracks[1],
                           !playback.playing, !playback.remoteEnabled, playback.sleepTimer.plan == .off {
                            let marker = FileManager.default.temporaryDirectory.appendingPathComponent("earhaven-sleep-track-verified")
                            try? Data("passed\n".utf8).write(to: marker, options: .atomic)
                        }
                        break
                    }
                }
            }
        } else if Self.previewPlaylistSeed || Self.previewPlaylistReopen {
            guard !openedPlaylistPreview else { return }
            openedPlaylistPreview = true
            await playback.loadPlaylists()
            if Self.previewPlaylistSeed, playback.playlistSnapshot?.playlists.isEmpty == true,
               playback.tracks.count == 3,
               await playback.changePlaylists(.create("夜听")) == nil,
               await playback.changePlaylists(.create("通勤")) == nil,
               let first = playback.playlistSnapshot?.playlists.first,
               let second = playback.playlistSnapshot?.playlists.last,
               let a = playback.playlistTrackID(playback.tracks[0]),
               let b = playback.playlistTrackID(playback.tracks[1]) {
                _ = await playback.changePlaylists(.add(first.id, b))
                _ = await playback.changePlaylists(.add(first.id, a))
                _ = await playback.changePlaylists(.add(second.id, a))
                _ = await playback.changePlaylists(.rename(first.id, "夜航歌单"))
            }
            selectedPlaylist = playback.playlistSnapshot?.playlists.first?.id
            libraryScope = .playlists
            page = .library
        } else if Self.previewTags {
            guard !openedTagPreview else { return }
            openedTagPreview = true
            page = .library
            query = "LÍN 深海"
        } else if Self.previewImport {
            guard !openedImportPreview else { return }
            openedImportPreview = true
            let inputs = FileManager.default.temporaryDirectory.appendingPathComponent("EarHavenImportPreview", isDirectory: true)
            let names = ["a/窗边.wav", "b/雨后.wav", "b/窗边.wav", "broken.wav"]
            let urls = names.map { name in
                name.split(separator: "/").reduce(inputs) { $0.appendingPathComponent(String($1)) }
            }
            showAll()
            playback.beginImport(urls)
        } else if Self.previewSeed || Self.previewReopen {
            guard !openedFavoritePreview else { return }
            openedFavoritePreview = true
            if !Self.previewReopen, let sample = playback.tracks.first, !playback.isFavorite(sample) {
                await playback.toggleFavorite(sample)
            }
            libraryScope = .favorites
            page = .library
        } else if Self.previewPlayer, playback.current == nil,
                  !Self.previewQueue || playback.tracks.count >= 2, let sample = playback.tracks.first {
            playback.play(sample, in: playback.tracks)
            playback.pause()
            if Self.previewEditor, playback.upcoming.count >= 2 { showingQueue = true }
            if Self.previewModes, playback.upcoming.count >= 2 {
                let source = Set(playback.upcoming)
                playback.choosePlaybackOrderMode(.shuffle)
                if playback.current == sample, !playback.playing, playback.playbackOrderMode == .shuffle,
                   Set(playback.upcoming) == source {
                    let marker = FileManager.default.temporaryDirectory.appendingPathComponent("earhaven-mode-preview-verified")
                    try? Data("passed\n".utf8).write(to: marker, options: .atomic)
                }
            }
        }
    }
    #endif

    private var wantsSingleColumnForText: Bool {
        switch textSize {
        case .xSmall, .small, .medium, .large, .xLarge: return false
        default: return true
        }
    }

    // Reserve space below the wordmark, not over the title. On short screens
    // or while a recovery/import needs attention, keep the next action in reach.
    private func homeSceneDepth(in size: CGSize) -> CGFloat {
        let resume = playback.savedCheckpoint != nil && (playback.current == nil || playback.restoringCheckpoint)
        if playback.loading || playback.importStatus != nil || !playback.canEditLibrary || resume { return 52 }
        if wantsSingleColumnForText || size.height < 440 { return 112 }
        if playback.tracks.isEmpty { return min(460, size.width, size.height * 0.49) }
        return min(396, size.width * 0.82, size.height * 0.395)
    }

    private func screen<Content: View>(_ target: Page, @ViewBuilder content: @escaping (Bool) -> Content) -> some View {
        GeometryReader { bounds in
            let wide = target == .library && LibraryWorkspaceLayout.select(
                width: Double(bounds.size.width), height: Double(bounds.size.height),
                regularWidth: widthClass == .regular, prefersSingleColumnForText: wantsSingleColumnForText
            ) == .withPlaybackContext
            HStack(alignment: .top, spacing: wide ? 4 : 0) {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: target == .library ? 12 : 20) {
                        if target == .library {
                            libraryHeader
                        } else {
                            HStack {
                                if target == .listen {
                                    EditorialHomeWordmark()
                                } else {
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text("brand").font(.caption.bold()).foregroundStyle(emptyPlayerInk)
                                        Text(target.title).font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
                                    }
                                }
                                Spacer(minLength: 10)
                                Button { showingAppearance = true } label: {
                                    Image(systemName: "slider.horizontal.3").frame(width: 44, height: 44)
                                }
                                .buttonStyle(HomeGlassButtonStyle(.icon))
                                .accessibilityLabel("settings.title")
                            }
                            .padding(.horizontal, target == .listen ? 24 : 0)
                            .modifier(EditorialHomeMasthead(
                                depth: target == .listen ? homeSceneDepth(in: bounds.size) : 0,
                                track: target == .listen && !playback.loading ? (playback.current ?? playback.tracks.first) : nil
                            ))
                        }
                        if playback.loading {
                            homepageStatus(target) { ProgressView("library.loading").surface() }
                        } else {
                            if let status = playback.importStatus {
                                homepageStatus(target) { importPanel(status) }
                            }
                            if !playback.canEditLibrary {
                                homepageStatus(target) { Text(AudioProblem.library.message).surface() }
                            }
                            if target == .library || playback.canEditLibrary || !playback.tracks.isEmpty { content(wide) }
                        }
                    }
                    .frame(maxWidth: wide || target == .listen ? .infinity : 680)
                    .padding(.horizontal, target == .listen ? 0 : 20)
                    .padding(.top, target == .listen ? 0 : 20)
                    .padding(.bottom, target == .listen ? 12 : 20)
                    .frame(maxWidth: .infinity)
                }
                .scrollDismissesKeyboard(.interactively)
                if wide {
                    ScrollView {
                        libraryPlaybackContext
                            .padding(.vertical, 20)
                            .padding(.trailing, 20)
                    }
                    .frame(width: 320)
                }
            }
            .frame(maxWidth: wide ? 1080 : .infinity)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .background {
            if target == .listen || target == .library {
                EditorialHomeCanvas()
            } else {
                ThemeBackdrop()
            }
        }
        .modifier(HomeGlassTabSurface())
        .environment(\.editorialHome, target == .listen || target == .library)
        .environment(\.activeHomeTab, target == page)
        .environment(\.systemFloatingLibraryTab, (target == .listen || target == .library) && usesSystemFloatingLibraryTab)
    }

    @ViewBuilder private func homepageStatus<Content: View>(_ target: Page, @ViewBuilder content: () -> Content) -> some View {
        if target == .listen {
            // These pre-existing status views must remain readable over the film
            // canvas even when the rest of the app is in system Light mode.
            content().environment(\.colorScheme, .dark).padding(.horizontal, 24)
                .frame(maxWidth: 680).frame(maxWidth: .infinity)
        } else {
            content()
        }
    }

    private func importPanel(_ status: AudioImportBatch) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if status.ending == nil {
                ProgressView(value: Double(status.processed), total: Double(status.total)) {
                    Text(playback.stoppingImport ? LocalizedStringKey("import.batch.stopping") : LocalizedStringKey("library.importing"))
                } currentValueLabel: {
                    Text(verbatim: "\(importNumber(status.processed)) / \(importNumber(status.total))")
                }
                .accessibilityIdentifier("import.batch.progress")
                Button("import.batch.stop") { playback.cancelImport() }
                    .disabled(playback.stoppingImport)
            } else {
                Text("import.batch.results").font(.headline)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("import.batch.results")
                LabeledContent("import.batch.added", value: importNumber(status.imported))
                LabeledContent("import.batch.conflicts", value: importNumber(status.conflicts))
                LabeledContent("import.batch.failed", value: importNumber(status.failed))
                if status.unprocessed > 0 {
                    LabeledContent("import.batch.unprocessed", value: importNumber(status.unprocessed))
                }
                if status.ending == .cancelled { Text("import.batch.cancelled").foregroundStyle(.secondary) }
                if status.ending == .libraryUnavailable { Text(AudioProblem.library.message).foregroundStyle(.secondary) }
                if status.ending == .storageExhausted {
                    Text("import.storage.stopped").foregroundStyle(.secondary)
                    Button("import.storage.retry") {
                        playback.dismissImportResult()
                        choosingFile = true
                    }
                    .disabled(!playback.canEditLibrary)
                }
                ForEach(status.issues) { issue in
                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: issue.fileName).lineLimit(2)
                        Text(issue.problem.message).foregroundStyle(.secondary)
                    }
                    .font(.footnote)
                }
                Button("action.done") { playback.dismissImportResult() }
            }
        }
        .surface()
    }

    private func importNumber(_ count: Int) -> String { count.formatted(.number.locale(locale)) }

    private var listen: some View {
        VStack(alignment: .leading, spacing: 20) { homeContent }
            .frame(maxWidth: 680)
            .frame(maxWidth: .infinity)
    }

    @ViewBuilder private var homeContent: some View {
        if let saved = playback.savedCheckpoint, playback.current == nil || playback.restoringCheckpoint {
            ResumeCheckpointCard(saved: saved) { page = .playing }
                .environment(\.colorScheme, .dark)
                .padding(.horizontal, 24)
        }

        if playback.tracks.isEmpty {
            EditorialHomeLead(eyebrow: Text("tab.listen"), title: Text("home.quietTitle"),
                              detail: Text("home.offlineHint")) {
                Button { choosingFile = true } label: {
                    Label("action.import", systemImage: "arrow.down.to.line")
                }
                .buttonStyle(HomeGlassButtonStyle(.primary))
                .disabled(playback.importing || !playback.canEditLibrary)
                .accessibilityIdentifier("home.primaryAction")
            }
        } else {
            let visible = Array(playback.tracks.prefix(3))
            if let track = playback.current ?? visible.first {
                let tags = playback.libraryTags(for: track)
                let detail = tags.subtitle(for: track)
                EditorialHomeLead(
                    eyebrow: detail.isEmpty
                        ? Text(AudioLibrary.isMovieCandidate(track) ? LocalizedStringKey("home.localVideo") : "home.localAudio")
                        : Text(verbatim: detail),
                    title: Text(verbatim: tags.displayTitle(for: track))
                ) {
                    if playback.current != nil {
                        Button { page = .playing } label: {
                            Label("tab.playing", systemImage: "waveform")
                        }
                        .buttonStyle(HomeGlassButtonStyle(.primary))
                        .disabled(playback.restoringCheckpoint)
                        .accessibilityIdentifier("home.primaryAction")
                        .accessibilityValue(Text(verbatim: tags.displayTitle(for: track)))
                    } else {
                        Button { start(track, in: visible) } label: {
                            Label("action.play", systemImage: "play.fill")
                        }
                        .buttonStyle(HomeGlassButtonStyle(.primary))
                        .accessibilityIdentifier("home.primaryAction")
                        .accessibilityValue(Text(verbatim: tags.displayTitle(for: track)))
                    }
                    if playback.playlistTrackID(track) != nil {
                        homeFavorite(track, title: tags.displayTitle(for: track))
                    }
                }
            }
            editorialHomeLibrary(visible)
        }
    }

    private func homeFavorite(_ track: URL, title: String) -> some View {
        let favorite = playback.isFavorite(track)
        return Button { Task { await playback.toggleFavorite(track) } } label: {
            Image(systemName: favorite ? "heart.fill" : "heart")
                .foregroundStyle(favorite ? EditorialHomeColors.gold : EditorialHomeColors.cream)
                .frame(width: 44, height: 44)
        }
        .buttonStyle(HomeGlassButtonStyle(.icon))
        .disabled(!playback.canEditLibrary || playback.importing || playback.restoringCheckpoint)
        .accessibilityLabel(favorite ? Text("favorites.remove") : Text("favorites.add"))
        .accessibilityValue(Text(verbatim: title))
        .accessibilityAddTraits(favorite ? .isSelected : [])
        .accessibilityIdentifier("home.favorite")
    }

    private func editorialHomeLibrary(_ visible: [URL]) -> some View {
        let heading = wantsSingleColumnForText
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 8))
        return VStack(alignment: .leading, spacing: 12) {
            heading {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text("library.title")
                        .font(.system(.title2, design: .serif, weight: .semibold))
                        .foregroundStyle(EditorialHomeColors.cream)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(verbatim: importNumber(playback.tracks.count))
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(EditorialHomeColors.soft)
                        .fixedSize()
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)
                Button("action.showAll") { showAll() }
                    .buttonStyle(HomeGlassButtonStyle())
                    .accessibilityIdentifier("home.showLibrary")
            }
            ForEach(Array(visible.enumerated()), id: \.element) { index, track in
                // Before playback, the first row and the lead start the very
                // same queue. Once playing, keep the row as a separate restart.
                if index != 0 || playback.current != nil {
                    editorialHomeRow(track, order: index + 1, queue: visible)
                }
            }
            Button { choosingFile = true } label: {
                Label("action.import", systemImage: "plus")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(HomeGlassButtonStyle())
            .disabled(playback.importing || !playback.canEditLibrary)
            .accessibilityIdentifier("home.importMore")
        }
        .padding(.horizontal, 24)
    }

    private func editorialHomeRow(_ track: URL, order: Int, queue: [URL]) -> some View {
        let tags = playback.libraryTags(for: track)
        let detail = tags.subtitle(for: track)
        let current = playback.current == track
        let symbol = AudioLibrary.isMovieCandidate(track) ? "film" : "music.note"
        return Button { start(track, in: queue) } label: {
            HStack(spacing: 13) {
                EditorialLibrarySleeve(symbol: symbol, active: current)
                VStack(alignment: .leading, spacing: 4) {
                    Text(verbatim: tags.displayTitle(for: track))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(EditorialHomeColors.cream)
                        .lineLimit(textSize.isAccessibilitySize ? nil : 2)
                    if !detail.isEmpty {
                        Text(verbatim: detail)
                            .font(.caption)
                            .foregroundStyle(EditorialHomeColors.soft)
                            .lineLimit(textSize.isAccessibilitySize ? nil : 2)
                    }
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 8)
                Image(systemName: current && playback.playing ? "waveform" : "play.fill")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(current ? EditorialHomeColors.gold : EditorialHomeColors.cream)
                    .frame(width: 32, height: 32)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 55, alignment: .leading)
            .padding(.vertical, 4)
            .contentShape(Rectangle())
            .overlay(alignment: .bottom) {
                Rectangle().fill(EditorialHomeColors.rule)
                    .frame(height: 1)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
        }
        .buttonStyle(.plain)
        .accessibilityHint("action.play")
        .accessibilityIdentifier("home.track.\(order)")
    }

    private var libraryHeader: some View {
        let layout = wantsSingleColumnForText
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 10))
        return layout {
            VStack(alignment: .leading, spacing: 3) {
                Text("brand").font(.caption.bold()).tracking(1.8).textCase(.uppercase)
                    .foregroundStyle(EditorialHomeColors.gold)
                Text("tab.library").font(.system(.largeTitle, design: .serif, weight: .semibold))
                    .foregroundStyle(EditorialHomeColors.cream)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            HStack(spacing: 10) {
                Button { choosingFile = true } label: {
                    Image(systemName: "plus")
                        .font(.system(size: 21, weight: .medium))
                        .foregroundStyle(EditorialHomeColors.ink)
                        .frame(width: 44, height: 44)
                        .background(EditorialHomeColors.gold, in: Circle())
                        .contentShape(Circle())
                }
                .buttonStyle(.plain).accessibilityLabel("action.import")
                .disabled(playback.loading || playback.importing || !playback.canEditLibrary)
                .opacity(playback.loading || playback.importing || !playback.canEditLibrary ? 0.55 : 1)
                Button { showingAppearance = true } label: {
                    Image(systemName: "slider.horizontal.3").frame(width: 44, height: 44)
                }
                .buttonStyle(HomeGlassButtonStyle(.icon))
                .accessibilityLabel("settings.title")
            }
        }
    }

    private func libraryTab(_ scope: LibraryScope, title: LocalizedStringKey, stacked: Bool) -> some View {
        let active = libraryScope == scope
        return Button { libraryScope = scope } label: {
            Text(title)
                .font(.subheadline.weight(active ? .bold : .medium))
                .foregroundStyle(active ? EditorialHomeColors.gold : EditorialHomeColors.soft)
                .fixedSize(horizontal: !stacked, vertical: true)
                .padding(.horizontal, stacked ? 14 : 6)
                .padding(.vertical, 6)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: stacked ? .leading : .center)
                .contentShape(Rectangle())
                .overlay(alignment: stacked ? .leading : .bottom) {
                    if active {
                        Capsule().fill(EditorialHomeColors.gold)
                            .frame(width: stacked ? 3 : 36, height: stacked ? 26 : 3)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    }
                }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    @ViewBuilder private func libraryTabs(stacked: Bool) -> some View {
        libraryTab(.all, title: "library.all", stacked: stacked)
        libraryTab(.favorites, title: "library.favorites", stacked: stacked)
        libraryTab(.playlists, title: "playlists.heading", stacked: stacked)
    }

    private var libraryScopeBar: some View {
        Group {
            if wantsSingleColumnForText {
                VStack(alignment: .leading, spacing: 0) { libraryTabs(stacked: true) }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 0) { libraryTabs(stacked: false) }
                        .background(alignment: .bottom) {
                            Rectangle().fill(EditorialHomeColors.rule).frame(height: 1)
                                .accessibilityHidden(true)
                        }
                    VStack(alignment: .leading, spacing: 0) { libraryTabs(stacked: true) }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("library.filter")
        .onChange(of: libraryScope) { scope in
            query = ""
            if scope != .playlists { selectedPlaylist = nil }
        }
    }

    private var librarySearch: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass")
                .foregroundStyle(EditorialHomeColors.soft).accessibilityHidden(true)
            TextField("library.search", text: $query, prompt: Text("library.search").foregroundColor(EditorialHomeColors.soft))
                .textFieldStyle(.plain)
                .font(.body)
                .foregroundStyle(EditorialHomeColors.cream)
                .autocorrectionDisabled().textInputAutocapitalization(.never).submitLabel(.search)
                .frame(minHeight: 44)
                .accessibilityIdentifier("library.searchField")
            if !query.isEmpty {
                Button { query = "" } label: {
                    Image(systemName: "xmark.circle.fill").frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .foregroundStyle(EditorialHomeColors.soft)
                .accessibilityLabel("action.clear")
            }
        }
        .padding(.leading, 14).padding(.trailing, query.isEmpty ? 14 : 2)
        .padding(.vertical, 3)
        .background(EditorialHomeColors.chrome, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(EditorialHomeColors.rule, lineWidth: 1).allowsHitTesting(false)
        }
    }

    @ViewBuilder private func library(keepsLibraryOpen: Bool) -> some View {
        #if DEBUG && targetEnvironment(simulator)
        if SourcesFixtureSheet.enabled {
            Button { showingSourcesFixture = true } label: {
                Label("sourcesFixture.title", systemImage: "folder").frame(minHeight: 44)
            }
            .buttonStyle(.bordered)
        }
        #endif
        libraryScopeBar
        if libraryScope == .playlists {
            LocalPlaylistsView(selection: $selectedPlaylist) { file, files in
                start(file, in: files, openPlayer: !keepsLibraryOpen)
            }
        } else if playback.tracks.isEmpty && !favoritesOnly {
            if playback.canEditLibrary { empty }
        } else {
            let tracks = favoritesOnly ? playback.tracks.filter { playback.isFavorite($0) } : playback.tracks
            let search = query.trimmingCharacters(in: .whitespacesAndNewlines)
            let visible = libraryTagMatches(in: tracks)
            let results = search.isEmpty ? visible : visible.filter { file in
                playback.libraryTags(for: file).matches(search, filename: file.lastPathComponent, locale: locale)
            }
            if favoritesOnly && tracks.isEmpty {
                EditorialLibraryBlank("heart", "favorites.empty", detail: "favorites.hint") {
                    Button("action.showAll") { showAll() }.buttonStyle(HomeGlassButtonStyle())
                }
            } else {
                librarySearch
                libraryTagFilter
                if visible.isEmpty && selectedUserTag != nil {
                    // A failed read keeps its last confirmed filter. Only report an
                    // empty result once a snapshot exists; the warning above owns errors.
                    if !playback.userTagFilterFailed {
                        if playback.userTagFilterSnapshot == nil {
                            ProgressView("library.readingTags")
                        } else {
                            EditorialLibraryBlank("tag", "library.tagFilterNoResults") {
                                Button("library.tagFilterClear") { selectedUserTag = nil }
                                    .buttonStyle(HomeGlassButtonStyle())
                            }
                        }
                    }
                } else if !search.isEmpty && playback.libraryTagsPending {
                    ProgressView("library.readingTags")
                } else if results.isEmpty {
                    EditorialLibraryBlank("magnifyingglass", "library.noResults") {
                        Button("action.clear") { query = "" }.buttonStyle(HomeGlassButtonStyle())
                    }
                }
                ForEach(results, id: \.self) { track in
                    libraryTrackRow(track, source: results, openPlayer: !keepsLibraryOpen)
                }
            }
        }
    }

    private func libraryTagMatches(in tracks: [URL]) -> [URL] {
        guard let selectedUserTag else { return tracks }
        guard let snapshot = playback.userTagFilterSnapshot else { return [] }
        return tracks.filter { file in
            snapshot.matchesLibraryFilter(selectedUserTag, trackID: playback.playlistTrackID(file))
        }
    }

    @ViewBuilder private var libraryTagFilter: some View {
        let snapshot = playback.userTagFilterSnapshot
        let tag = snapshot?.tags.first { $0.id == selectedUserTag }
        if playback.userTagFilterFailed {
            VStack(alignment: .leading, spacing: 8) {
                Label(selectedUserTag == nil ? LocalizedStringKey("library.tagFilterUnavailable")
                      : LocalizedStringKey("library.tagFilterPrevious"),
                      systemImage: "exclamationmark.triangle")
                if let tag { Text(verbatim: tag.name).font(.headline) }
                if selectedUserTag != nil {
                    Button("library.tagFilterClear") { selectedUserTag = nil }
                        .frame(minHeight: 44).buttonStyle(.bordered)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else if let snapshot, !snapshot.tags.isEmpty || selectedUserTag != nil {
            Menu {
                Picker("library.tagFilter", selection: $selectedUserTag) {
                    Text("library.tagFilterClear").tag(nil as LocalUserTagID?)
                    ForEach(snapshot.tags) { option in
                        Text(verbatim: option.name).tag(Optional(option.id))
                    }
                }
            } label: {
                Label {
                    if let tag { Text("library.tagFilterSelected \(tag.name)").lineLimit(2) }
                    else { Text("library.tagFilter") }
                } icon: {
                    Image(systemName: selectedUserTag == nil ? "tag" : "tag.fill")
                }
                .frame(minHeight: 44)
            }
            .buttonStyle(.plain)
            .foregroundStyle(selectedUserTag == nil ? EditorialHomeColors.soft : EditorialHomeColors.gold)
            .accessibilityLabel("library.tagFilter")
            .accessibilityValue(tag.map { Text(verbatim: $0.name) } ?? Text("library.tagFilterAll"))
            .accessibilityIdentifier("library.tagFilter")
        }
    }

    private var libraryPlaybackContext: some View {
        VStack(alignment: .leading, spacing: 12) {
            Rectangle().fill(EditorialHomeColors.rule).frame(height: 1).accessibilityHidden(true)
            Text("library.playbackPreview").font(.headline)
                .foregroundStyle(EditorialHomeColors.gold)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("library.playbackPreview")
            if playback.restoringCheckpoint {
                ProgressView("resume.preparing")
            } else if let track = playback.current {
                PlayerCover(track: track).id(track)
                    .environment(\.editorialPlayerArtwork, isNativeiPad)
                    .frame(maxWidth: 220).frame(maxWidth: .infinity)
                Text(verbatim: playback.libraryTags(for: track).displayTitle(for: track))
                    .font(.title3.weight(.semibold)).lineLimit(3)
                Text(playback.playing ? LocalizedStringKey("player.active") : LocalizedStringKey("player.paused"))
                    .font(.subheadline).foregroundStyle(.secondary)
                if let next = playback.upNext {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("player.upNext").font(.caption).foregroundStyle(.secondary)
                        Text(verbatim: playback.libraryTags(for: next).displayTitle(for: next))
                            .font(.subheadline).lineLimit(2)
                    }.accessibilityElement(children: .combine)
                    #if DEBUG
                    .task(id: next) {
                        guard Self.iPadLibraryPreview, page == .library,
                              playback.current == track, !playback.playing, query == "夜航",
                              track.lastPathComponent == Self.iPadFixtureNames[0],
                              next.lastPathComponent == Self.iPadFixtureNames[1] else { return }
                        // The actual next-track view is mounted only in the wide library pane.
                        let marker = FileManager.default.temporaryDirectory.appendingPathComponent("earhaven-ipad-library-pane-verified")
                        try? Data("passed\n".utf8).write(to: marker, options: .atomic)
                    }
                    #endif
                }
                Button { page = .playing } label: {
                    Label("library.openPlayer", systemImage: "arrow.up.right")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                .buttonStyle(HomeGlassButtonStyle(.primary))
                .accessibilityIdentifier("library.openPlayer")
                Button { showingQueue = true } label: {
                    Label("queue.title", systemImage: "list.bullet")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                .buttonStyle(HomeGlassButtonStyle())
                .accessibilityIdentifier("library.previewQueue")
            } else {
                Text("player.empty").font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.leading, 16)
    }

    private var emptyPlayer: some View {
        let needsImport = playback.tracks.isEmpty
        let card = RoundedRectangle(cornerRadius: 24, style: .continuous)
        return VStack(spacing: 0) {
            if !wantsSingleColumnForText && heightClass != .compact {
                EditorialHomeArtwork(track: nil)
                    .frame(height: 164)
                    .overlay(alignment: .bottom) {
                        LinearGradient(colors: [.clear, EditorialHomeColors.ink],
                                       startPoint: .top, endPoint: .bottom)
                            .frame(height: 52)
                    }
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 12) {
                Text(needsImport ? LocalizedStringKey("library.empty") : "player.empty")
                    .font(.system(.title2, design: .serif, weight: .semibold))
                    .foregroundStyle(EditorialHomeColors.cream)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                if needsImport {
                    Text("library.hint")
                        .font(.subheadline)
                        .foregroundStyle(EditorialHomeColors.soft)
                        .fixedSize(horizontal: false, vertical: true)
                    importButton
                } else {
                    Button { page = .library } label: {
                        Label("tab.library", systemImage: "music.note.list").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(HomeGlassButtonStyle(.primary))
                }
            }
            .padding(20)
        }
        .frame(maxWidth: 420)
        .background(EditorialHomeColors.ink)
        .clipShape(card)
        .overlay {
            card.strokeBorder(EditorialHomeColors.rule, lineWidth: 1)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
        .environment(\.editorialHome, true)
        .frame(maxWidth: .infinity)
    }

    private var empty: some View {
        EditorialLibraryBlank("waveform", "library.empty", detail: "library.hint") {
            importButton.frame(maxWidth: 300)
        }
    }

    private var importButton: some View {
        Button { choosingFile = true } label: {
            Label("action.import", systemImage: "plus.circle.fill").frame(maxWidth: .infinity)
        }
        .buttonStyle(HomeGlassButtonStyle(.primary))
        .disabled(playback.importing || !playback.canEditLibrary)
    }

    private func start(_ track: URL, in source: [URL], openPlayer: Bool = true) {
        playback.play(track, in: source)
        if openPlayer || AudioLibrary.isMovieCandidate(track) { page = .playing }
    }

    private func libraryTrackRow(_ track: URL, source: [URL], openPlayer: Bool) -> some View {
        let current = playback.current == track
        let tags = playback.libraryTags(for: track)
        let title = tags.displayTitle(for: track)
        let subtitle = tags.subtitle(for: track)
        let symbol = AudioLibrary.isMovieCandidate(track) ? "film" : "play.fill"
        let layout = wantsSingleColumnForText
            ? AnyLayout(VStackLayout(alignment: .trailing, spacing: 0))
            : AnyLayout(HStackLayout(spacing: 4))
        return layout {
            Button { start(track, in: source, openPlayer: openPlayer) } label: {
                HStack(spacing: 12) {
                    EditorialLibrarySleeve(symbol: current && playback.playing ? "waveform" : symbol,
                                           active: current)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: title)
                            .font(.body.weight(current ? .semibold : .medium))
                            .foregroundStyle(current ? EditorialHomeColors.gold : EditorialHomeColors.cream)
                            .lineLimit(textSize.isAccessibilitySize ? nil : 2)
                        if !subtitle.isEmpty {
                            Text(verbatim: subtitle)
                                .font(.subheadline).foregroundStyle(EditorialHomeColors.soft)
                                .lineLimit(textSize.isAccessibilitySize ? nil : 2)
                        }
                    }
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("action.play")
            .accessibilityAddTraits(current ? .isSelected : [])
            libraryTrackActions(track, title: title)
        }
        .editorialLibraryRule()
    }

    private func libraryTrackActions(_ track: URL, title: String) -> some View {
        let favorite = playback.isFavorite(track)
        return HStack(spacing: 0) {
            Button { Task { await playback.toggleFavorite(track) } } label: {
                Image(systemName: favorite ? "heart.fill" : "heart")
                    .foregroundStyle(favorite ? EditorialHomeColors.gold : EditorialHomeColors.soft)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(favorite ? Text("favorites.remove") : Text("favorites.add"))
            .accessibilityValue(Text(verbatim: title))
            .accessibilityAddTraits(favorite ? .isSelected : [])
            Menu {
                if let id = playback.playlistTrackID(track) {
                    Button { editingUserTags = LocalUserTagTarget(id: id, title: title) } label: {
                        Label("localUserTags.title", systemImage: "tag")
                    }
                }
                if favoritesOnly {
                    Button { Task { await playback.toggleFavorite(track) } } label: {
                        Label("favorites.remove", systemImage: "heart.slash")
                    }
                } else {
                    Button(role: .destructive) { removal = track } label: {
                        Label("action.remove", systemImage: "trash")
                    }
                }
            } label: {
                Image(systemName: "ellipsis").font(.headline)
                    .foregroundStyle(EditorialHomeColors.soft)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel("localUserTags.track_actions")
            .accessibilityValue(Text(verbatim: title))
        }
        .disabled(!playback.canEditLibrary)
    }
}


/// The new listening canvas is presentation-only. It does not own playback, files or a queue.
private struct EditorialHomeWordmark: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "waveform")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(scheme == .light ? EditorialHomeColors.lightFloatingTabInk : EditorialHomeColors.gold)
                .accessibilityHidden(true)
            Text("brand")
                .font(.system(.title2, design: .serif, weight: .semibold))
                .foregroundStyle(scheme == .light ? EditorialHomeColors.ink : EditorialHomeColors.cream)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
        }
    }
}

private struct EditorialHomeCanvas: View {
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist

    var body: some View {
        ZStack {
            EditorialHomeColors.ink
            if style != .minimal {
                RadialGradient(colors: [palette.accent(in: .dark).opacity(style == .recordRoom ? 0.14 : 0.08),
                                        .clear], center: .topTrailing, startRadius: 16, endRadius: 460)
            }
        }
        // The OS keeps ownership of its status area. In light system mode it
        // stays on the native safe-area backing rather than dimming the text.
        .ignoresSafeArea(.container, edges: [.horizontal, .bottom])
        .accessibilityHidden(true)
    }
}

/// A single continuous photograph from the system-colored mist down to the
/// listening canvas. The masthead measures its own height, even at AX sizes.
private struct EditorialHomeMasthead: ViewModifier {
    let depth: CGFloat
    let track: URL?
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist

    @ViewBuilder func body(content: Content) -> some View {
        if depth > 0 {
            let sky = Color(uiColor: .systemBackground)
            let veil: Double = reduceTransparency || contrast == .increased ? 1 : 0.88
            content
                .frame(maxWidth: 680)
                .frame(maxWidth: .infinity)
                .padding(.top, 12)
                .background {
                    LinearGradient(colors: [sky, sky.opacity(veil)], startPoint: .top, endPoint: .bottom)
                }
                .padding(.bottom, depth)
                .background {
                    EditorialHomeArtwork(track: track)
                        .opacity(style == .minimal ? 0.86 : 1)
                        .overlay(alignment: .bottom) {
                            LinearGradient(stops: [
                                .init(color: sky.opacity(veil), location: 0),
                                .init(color: .clear, location: 0.28),
                                .init(color: .clear, location: 0.60),
                                .init(color: EditorialHomeColors.ink, location: 1)
                            ], startPoint: .top, endPoint: .bottom)
                            .frame(height: depth)
                        }
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
        } else {
            content
        }
    }
}

private struct EditorialHomeLead<Actions: View>: View {
    let eyebrow: Text
    let title: Text
    let detail: Text?
    let actions: Actions
    @Environment(\.dynamicTypeSize) private var typeSize

    init(eyebrow: Text, title: Text, detail: Text? = nil, @ViewBuilder actions: () -> Actions) {
        self.eyebrow = eyebrow
        self.title = title
        self.detail = detail
        self.actions = actions()
    }

    var body: some View {
        let controls = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 10))
            : AnyLayout(HStackLayout(spacing: 12))
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Capsule().fill(EditorialHomeColors.gold)
                    .frame(width: 24, height: 2)
                    .accessibilityHidden(true)
                eyebrow
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(EditorialHomeColors.gold)
                    .tracking(0.6)
                    .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                    .fixedSize(horizontal: false, vertical: true)
            }
            title
                .font(.system(.largeTitle, design: .serif, weight: .semibold))
                .foregroundStyle(EditorialHomeColors.cream)
                .padding(.horizontal, 2) // Give serif overhangs visible room inside the title's frame.
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("home.featuredTitle")
                .fixedSize(horizontal: false, vertical: true)
            if let detail {
                detail
                    .font(.subheadline)
                    .foregroundStyle(EditorialHomeColors.soft)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: 490, alignment: .leading)
            }
            controls { actions }.padding(.top, 8)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 24)
        .padding(.bottom, 6)
    }
}

private struct EditorialHomeArtwork: View {
    let track: URL?
    private struct Cover {
        let track: URL
        let image: CGImage
    }
    @State private var cover: Cover?

    var body: some View {
        GeometryReader { geometry in
            ZStack {
                LinearGradient(colors: [EditorialHomeColors.sky, EditorialHomeColors.ink],
                               startPoint: .topTrailing, endPoint: .bottomLeading)
                if let cover, cover.track == track {
                    Image(decorative: cover.image, scale: 1, orientation: .up)
                        .resizable()
                        .scaledToFill()
                } else {
                    Image("EditorialDusk")
                        .resizable()
                        .scaledToFill()
                }
            }
            .frame(width: geometry.size.width, height: geometry.size.height)
            .clipped()
        }
        .task(id: track) {
            cover = nil
            guard let track else { return }
            let info = await TrackInfo.read(track, maxPixels: 1080)
            guard !Task.isCancelled, let art = info.artwork else { return }
            cover = Cover(track: track, image: art)
        }
        .accessibilityHidden(true)
    }
}

/// Artwork is optional. A broken tag must never interrupt the audio player.
private struct TrackInfo {
    var title: String?
    var artist: String?
    var artwork: CGImage?

    // Kept outside SwiftUI's main-actor view code. ImageIO decodes only a
    // display-sized thumbnail, not a full-resolution album scan.
    static func read(_ url: URL, maxPixels: Int) async -> TrackInfo {
        let asset = AudioLibrary.localAsset(url)
        guard let tags = try? await asset.load(.commonMetadata) else { return TrackInfo() }

        func value(_ id: AVMetadataIdentifier) async -> String? {
            guard !Task.isCancelled,
                  let tag = AVMetadataItem.metadataItems(from: tags, filteredByIdentifier: id).first,
                  let raw = try? await tag.load(.stringValue) else { return nil }
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : String(trimmed.prefix(512))
        }

        var info = TrackInfo()
        info.title = await value(.commonIdentifierTitle)
        info.artist = await value(.commonIdentifierArtist)
        let pictures = AVMetadataItem.metadataItems(from: tags, filteredByIdentifier: .commonIdentifierArtwork)
        for tag in pictures.prefix(3) {
            guard !Task.isCancelled else { return info }
            guard let data = try? await tag.load(.dataValue), !Task.isCancelled,
                  data.count <= 16 * 1024 * 1024,
                  let source = CGImageSourceCreateWithData(data as CFData, nil) else { continue }
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceShouldCacheImmediately: true,
                kCGImageSourceThumbnailMaxPixelSize: maxPixels
            ]
            info.artwork = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
            if info.artwork != nil { break }
        }
        return info
    }
}

/// The small Listen preview and full player share the same art direction.
private struct PlayerCover: View {
    let track: URL
    @State private var artwork: CGImage?

    var body: some View {
        let tile = RoundedRectangle(cornerRadius: 22, style: .continuous)
        CoverBackdrop(artwork: artwork)
            .aspectRatio(1, contentMode: .fit)
            .clipShape(tile)
            .overlay(tile.strokeBorder(Color.white.opacity(0.20), lineWidth: 1))
            .task(id: track) {
                artwork = nil
                let info = await TrackInfo.read(track, maxPixels: 540)
                if !Task.isCancelled { artwork = info.artwork }
            }
    }
}

private struct EditorialPlayerArtworkKey: EnvironmentKey {
    static let defaultValue = false
}

private extension EnvironmentValues {
    var editorialPlayerArtwork: Bool {
        get { self[EditorialPlayerArtworkKey.self] }
        set { self[EditorialPlayerArtworkKey.self] = newValue }
    }
}

private struct CoverBackdrop: View {
    let artwork: CGImage?
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @Environment(\.editorialPlayerArtwork) private var editorial

    var body: some View {
        GeometryReader { bounds in
            let width = bounds.size.width
            let height = bounds.size.height
            if let artwork {
                Image(decorative: artwork, scale: 1, orientation: .up)
                    .resizable().scaledToFill()
                    .frame(width: width, height: height)
                    .clipped()
                    .background(Color.black)
            } else if editorial, let fallback = UIImage(named: "EditorialDusk") {
                Image(uiImage: fallback)
                    .resizable()
                    .scaledToFill()
                    .frame(width: width, height: height, alignment: .center)
                    .clipped()
            } else {
                dusk(width: width, height: height)
            }
        }
        .accessibilityHidden(true)
    }

    private func dusk(width: CGFloat, height: CGFloat) -> some View {
        let moon = min(width, height) * 0.28
        return ZStack {
            LinearGradient(colors: [
                Color(red: 0.26, green: 0.33, blue: 0.52),
                Color(red: 0.51, green: 0.61, blue: 0.79),
                Color(red: 0.08, green: 0.11, blue: 0.22)
            ], startPoint: .top, endPoint: .bottom)
            palette.accent(in: .dark).opacity(0.12)
            Circle()
                .fill(Color(red: 0.96, green: 0.92, blue: 1))
                .frame(width: moon, height: moon)
                .position(x: width * 0.70, y: max(moon * 0.62, height * 0.205))
            ForEach(0..<5, id: \.self) { ridge in
                let level = height * (0.34 + CGFloat(ridge) * 0.047)
                let tilt = height * (ridge.isMultiple(of: 2) ? 0.05 : -0.04)
                Path { path in
                    path.move(to: CGPoint(x: 0, y: level))
                    path.addCurve(to: CGPoint(x: width, y: level - tilt),
                                  control1: CGPoint(x: width * 0.36, y: level + tilt * 0.42),
                                  control2: CGPoint(x: width * 0.55, y: level - tilt * 1.6))
                    path.addLine(to: CGPoint(x: width, y: height))
                    path.addLine(to: CGPoint(x: 0, y: height))
                    path.closeSubpath()
                }
                .fill(Color(red: 0.035, green: 0.055, blue: 0.16).opacity(0.28 + Double(ridge) * 0.075))
            }
        }
    }
}

private struct ImmersivePlayer: View {
    let track: URL
    let isFavorite: Bool
    let toggleFavorite: () -> Void
    let backTitle: LocalizedStringKey
    let close: () -> Void
    let settings: () -> Void
    let openQueue: () -> Void
    let openSleepTimer: () -> Void
    let openMode: () -> Void
    let openLyrics: () -> Void

    @EnvironmentObject private var playback: Playback
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.playerLayout) private var playerLayout
    @Environment(\.layoutDirection) private var layoutDirection
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @State private var info = TrackInfo()

    var body: some View {
        GeometryReader { bounds in
            let immersive = playerLayout == .immersive
            let metrics = PlayerLayoutMetrics(width: bounds.size.width, height: bounds.size.height,
                                              accessibilitySize: typeSize.isAccessibilitySize,
                                              leftToRight: layoutDirection == .leftToRight)
            let wide = immersive && metrics.sideBySide
            let arrangement = wide
                ? AnyLayout(HStackLayout(alignment: .bottom, spacing: 32))
                : AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
            let inset: CGFloat = bounds.size.width < 380 ? 18 : 28
            let contentWidth: CGFloat = wide ? 980 : 620
            let stackUtilities = typeSize >= .xxLarge || bounds.size.width < 400 || wide
            ScrollView(showsIndicators: false) {
                VStack(spacing: immersive ? 0 : 20) {
                    header.padding(.horizontal, inset).padding(.top, 8).frame(maxWidth: contentWidth)
                    if immersive {
                        // Leave room to see the art without locking the controls
                        // below the fold on short windows or at larger text sizes.
                        Spacer(minLength: metrics.controlsFirst || wide ? 18 : min(164, bounds.size.height * 0.18))
                    }
                    arrangement {
                        if playerLayout == .compact && !typeSize.isAccessibilitySize {
                            HStack(alignment: .center, spacing: 14) {
                                PlayerCover(track: track).frame(width: 64, height: 64).accessibilityHidden(true)
                                identity
                            }
                        } else {
                            identity
                        }
                        if playerLayout == .lyricsFirst && !metrics.controlsFirst {
                            inlineLyrics
                        }
                        transport(stackUtilities: stackUtilities)
                            .frame(maxWidth: wide ? min(420, bounds.size.width * 0.48) : .infinity)
                    }
                    .padding(.horizontal, inset)
                    .padding(.bottom, immersive && !metrics.controlsFirst ? 24 : 14)
                    .frame(maxWidth: contentWidth)
                    .frame(maxWidth: .infinity)
                    .background { if immersive { controlShade } }
                    if playerLayout == .lyricsFirst && metrics.controlsFirst {
                        inlineLyrics.padding(.horizontal, inset).padding(.bottom, 14)
                    }
                }
                .frame(minHeight: immersive ? bounds.size.height : 0, alignment: .top)
            }
            .background {
                ZStack {
                    PlayerEditorialTone.ink
                    if immersive {
                        CoverBackdrop(artwork: info.artwork)
                            .mask {
                                LinearGradient(stops: [
                                    .init(color: .white, location: 0),
                                    .init(color: .white, location: 0.40),
                                    .init(color: .white.opacity(0.56), location: 0.68),
                                    .init(color: .clear, location: 1)
                                ], startPoint: .top, endPoint: .bottom)
                            }
                            .overlay {
                                LinearGradient(colors: [PlayerEditorialTone.ink.opacity(0.62), .clear, .clear],
                                               startPoint: .top, endPoint: .bottom)
                            }
                    } else {
                        RadialGradient(colors: [palette.accent(in: .dark).opacity(0.12), .clear],
                                       center: .topTrailing, startRadius: 8, endRadius: 480)
                    }
                }
                .ignoresSafeArea()
            }
        }
        .foregroundColor(PlayerEditorialTone.paper)
        .environment(\.colorScheme, .dark)
        .environment(\.editorialPlayerArtwork, true)
        .buttonStyle(.plain)
        .accessibilityAction(.escape) { close() }
        .modifier(PlayerLayoutMotion())
        .task(id: track) {
            info = TrackInfo()
            let loaded = await TrackInfo.read(track, maxPixels: 1600)
            guard !Task.isCancelled, playback.current == track else { return }
            info = loaded
        }
    }

    private func transport(stackUtilities: Bool) -> some View {
        Transport(openQueue: openQueue, openSleepTimer: openSleepTimer, openMode: openMode,
                  editorial: true, stackUtilities: stackUtilities)
    }

    private var inlineLyrics: some View {
        PlayerInlineLyrics(track: track, openLyrics: openLyrics, editorial: true).frame(maxWidth: 620)
    }

    // Anchor the fade to the actual controls, not a percentage of the cover.
    // A wrapped title or larger type moves the fade up along with the text.
    private var controlShade: some View {
        let shade = PlayerEditorialTone.ink.opacity(0.90)
        return VStack(spacing: 0) {
            LinearGradient(colors: [.clear, shade], startPoint: .top, endPoint: .bottom)
                .frame(height: 92)
            LinearGradient(colors: [shade, PlayerEditorialTone.ink], startPoint: .top, endPoint: .bottom)
        }
        .padding(.top, -92)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private var header: some View {
        HStack(spacing: 12) {
            Button(action: close) {
                Image(systemName: "chevron.down")
                    .frame(width: 46, height: 46)
                    .modifier(AudioPlayerControlFinish())
            }
            .accessibilityLabel(Text(backTitle))
            .accessibilityIdentifier("player.exit")
            Spacer(minLength: 0)
            VStack(spacing: 3) {
                Text("brand")
                    .font(.system(.subheadline, design: .serif).weight(.semibold))
                    .tracking(1.0)
                Text(playback.playing ? LocalizedStringKey("player.active") : LocalizedStringKey("player.paused"))
                    .font(.caption)
                    .foregroundColor(PlayerEditorialTone.muted)
            }
            .multilineTextAlignment(.center)
            .shadow(color: .black, radius: 4)
            .accessibilityElement(children: .combine)
            Spacer(minLength: 0)
            Button(action: settings) {
                Image(systemName: "slider.horizontal.3")
                    .frame(width: 46, height: 46)
                    .modifier(AudioPlayerControlFinish())
            }
            .accessibilityLabel("settings.title")
        }
        .font(.system(size: 18, weight: .semibold))
    }

    private var identity: some View {
        let title = info.title ?? track.deletingPathExtension().lastPathComponent
        return VStack(alignment: .leading, spacing: 5) {
            HStack(spacing: 4) {
                if !track.pathExtension.isEmpty {
                    HStack(spacing: 7) {
                        Image(systemName: "waveform").accessibilityHidden(true)
                        Text(verbatim: track.pathExtension.uppercased()).tracking(1.5)
                    }
                    .font(.caption2.monospaced().weight(.semibold))
                    .foregroundColor(palette.accent(in: .dark))
                    .lineLimit(1)
                }
                Spacer(minLength: 0)
                Button(action: toggleFavorite) {
                    Image(systemName: isFavorite ? "heart.fill" : "heart")
                        .foregroundColor(isFavorite ? PlayerEditorialTone.lamp : PlayerEditorialTone.paper)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(isFavorite ? Text("favorites.remove") : Text("favorites.add"))
                .accessibilityAddTraits(isFavorite ? .isSelected : [])
                .disabled(!playback.canEditLibrary)
                if playerLayout != .lyricsFirst {
                    Button(action: openLyrics) {
                        Image(systemName: "quote.bubble")
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("localLyrics.title")
                    .accessibilityIdentifier("localLyrics.open")
                }
            }
            .font(.subheadline.weight(.medium))

            Text(verbatim: title)
                .font(.system(playerLayout == .immersive ? .largeTitle : .title2, design: .serif).weight(.semibold))
                .lineLimit(typeSize.isAccessibilitySize ? nil : 4)
                .lineSpacing(2)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 2) // Keep serif ink inside the visible title frame.
                .accessibilityLabel(Text(verbatim: title))
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("player.immersiveTitle")
            if let artist = info.artist {
                Text(verbatim: artist)
                    .font(.subheadline)
                    .foregroundColor(PlayerEditorialTone.muted)
                    .lineLimit(typeSize.isAccessibilitySize ? 4 : 2)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct AudioPlayerControlFinish: ViewModifier {
    let primary: Bool
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    private var glass = GlassOptions()

    init(primary: Bool = false) { self.primary = primary }

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: style.radius, style: .continuous)
        content
            .foregroundColor(primary ? PlayerEditorialTone.ink : PlayerEditorialTone.paper)
            .background {
                if primary {
                    shape.fill(PlayerEditorialTone.lamp)
                    if glass.active && glass.edge > 0 {
                        shape.fill(LinearGradient(colors: [.white.opacity(0.22 * glass.edge), .clear],
                                                  startPoint: .top, endPoint: .bottom))
                    }
                } else if glass.active {
                    if glass.frost > 0 { shape.fill(glass.material) }
                    shape.fill(PlayerEditorialTone.ink.opacity(0.50 + 0.16 * glass.frost))
                    shape.strokeBorder(PlayerEditorialTone.paper.opacity(0.28 * glass.edge), lineWidth: 1)
                } else {
                    shape.fill(PlayerEditorialTone.ink)
                    shape.strokeBorder(PlayerEditorialTone.paper.opacity(0.16), lineWidth: 1)
                }
            }
            .contentShape(shape)
    }
}

private struct PlayerFinish: ViewModifier {
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    private var glass = GlassOptions()
    let prominent: Bool

    init(prominent: Bool = false) {
        self.prominent = prominent
    }

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: style.radius * 1.25, style: .continuous)
        let accent = palette.accent(in: .dark)
        return content
            .foregroundColor(prominent ? .black : .white)
            .background {
                if glass.active {
                    if glass.frost > 0 { shape.fill(glass.material) }
                    if prominent {
                        shape.fill(accent.opacity(0.90))
                    } else {
                        shape.fill(Color.black.opacity(0.44 + 0.18 * glass.frost))
                    }
                    shape.strokeBorder(Color.white.opacity(glass.edge * 0.72), lineWidth: 1)
                } else {
                    shape.fill(prominent ? accent : Color(white: 0.14))
                }
            }
            .contentShape(shape)
    }
}

@MainActor private struct ResumeCheckpointCard: View {
    @EnvironmentObject private var playback: Playback
    let saved: QueueCheckpoint
    let didPlay: () -> Void
    @State private var confirming = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("resume.heading").font(.headline).accessibilityAddTraits(.isHeader)
            if let title = playback.checkpointTitle(saved) {
                Text(verbatim: title).font(.title3.weight(.semibold)).lineLimit(3)
            }
            let cue = saved.positionMilliseconds / 1_000
            let time = String(format: "%d:%02d", cue / 60, cue % 60)
            Text("resume.position \(time)").font(.caption).foregroundStyle(.secondary)
            Text("resume.count \(saved.ordered.count)").font(.caption).foregroundStyle(.secondary)
            if playback.restoringCheckpoint {
                ProgressView("resume.preparing")
                Button("action.cancel") { playback.cancelCheckpointPlayback() }
                    .buttonStyle(HomeGlassButtonStyle())
            } else if playback.stagedCheckpoint != nil {
                let missing = playback.unavailableCheckpointCount(saved)
                Text("resume.ready")
                if missing > 0 { Text("resume.missing \(missing)").foregroundStyle(.secondary) }
                if playback.checkpointTitle(saved) != nil {
                    if playback.resumeIssue == .changedCue {
                        Button("resume.beginning") { begin(fromBeginning: true) }
                            .buttonStyle(HomeGlassButtonStyle(.primary))
                    } else {
                        Button(missing > 0 ? LocalizedStringKey("resume.available") : LocalizedStringKey("action.play")) {
                            begin()
                        }
                        .buttonStyle(HomeGlassButtonStyle(.primary))
                        .accessibilityIdentifier("resume.play")
                    }
                }
            } else {
                Text("resume.paused")
                Button("resume.restore") { playback.stageSavedCheckpoint() }
                    .buttonStyle(HomeGlassButtonStyle(.primary))
                    .accessibilityIdentifier("resume.restore")
            }
            if let issue = playback.resumeIssue {
                switch issue {
                case .unavailable: Text("resume.unavailable").foregroundStyle(.secondary)
                case .changedCue: Text("resume.changed").foregroundStyle(.secondary)
                case .storage: Text("resume.storage").foregroundStyle(.secondary)
                }
            }
            Button("resume.discard") { confirming = true }
                .buttonStyle(HomeGlassButtonStyle())
                .disabled(playback.restoringCheckpoint)
                .confirmationDialog("resume.discard", isPresented: $confirming, titleVisibility: .visible) {
                    Button("resume.discard", role: .destructive) { playback.discardSavedCheckpoint() }
                    Button("action.cancel", role: .cancel) {}
                } message: { Text("resume.discard_note") }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .surface()
    }

    private func begin(fromBeginning: Bool = false) {
        Task { if await playback.playStagedCheckpoint(fromBeginning: fromBeginning) { didPlay() } }
    }
}

@MainActor private struct LocalLyricsSheet: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss
    @State private var openingFile = false
    @State private var pickerTrack: UUID?
    @State private var pickerSelection: UUID?
    @State private var revision = 0
    @State private var document: LocalLyrics?
    @State private var loadedTrack: UUID?
    @State private var loading = false
    @State private var failed: LocalizedStringKey?
    @State private var confirmation: Bool?

    private var trackID: UUID? { playback.current.flatMap { playback.playlistTrackID($0) } }
    private var visible: LocalLyrics? { loadedTrack == trackID ? document : nil }
    private var types: [UTType] {
        var result: [UTType] = [.plainText]
        if let lrc = UTType(filenameExtension: "lrc") { result.append(lrc) }
        return result
    }

    var body: some View {
        NavigationStack {
            ScrollViewReader { scroll in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 16) {
                        if let current = playback.current {
                            Text(verbatim: playback.libraryTags(for: current).displayTitle(for: current))
                                .font(.title2.bold()).accessibilityAddTraits(.isHeader)
                        }
                        if let failed { Text(failed).foregroundStyle(.secondary) }
                        if let visible {
                            if visible.isTimed {
                                let currentCue = visible.activeCue(seconds: playback.lyricPosition)
                                Text("localLyrics.synced").font(.caption).foregroundStyle(.secondary)
                                ForEach(visible.cues) { cue in
                                    VStack(alignment: .leading, spacing: 6) {
                                        ForEach(Array(cue.lines.enumerated()), id: \.offset) { _, line in
                                            Text(verbatim: line.isEmpty ? " " : line)
                                                .font(cue.id == currentCue ? .body.bold() : .body)
                                        }
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .foregroundStyle(cue.id == currentCue ? .primary : .secondary)
                                    .accessibilityElement(children: .combine)
                                    .accessibilityValue(cue.id == currentCue ? Text("localLyrics.current") : Text(verbatim: ""))
                                    .id(cue.id)
                                    #if DEBUG
                                    .onAppear {
                                        if ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-lyrics"),
                                           loadedTrack == trackID, failed == nil, cue.id == 3_000,
                                           currentCue == cue.id, cue.lines == ["风把这一句留给夜色"],
                                           playback.hasPausedLyricPosition(5) {
                                            let marker = FileManager.default.temporaryDirectory
                                                .appendingPathComponent("earhaven-lyric-cue-verified")
                                            try? Data("passed\n".utf8).write(to: marker, options: .atomic)
                                        }
                                    }
                                    #endif
                                }
                            } else {
                                Text("localLyrics.plain").font(.caption).foregroundStyle(.secondary)
                                ForEach(Array(visible.plainLines.enumerated()), id: \.offset) { _, line in
                                    Text(verbatim: line.isEmpty ? " " : line)
                                }
                            }
                        } else if loading {
                            ProgressView()
                        } else {
                            Text("localLyrics.empty").font(.headline)
                            Text("localLyrics.hint").foregroundStyle(.secondary)
                        }
                        if let trackID, !loading {
                            Button {
                                if visible == nil { choose(for: trackID) }
                                else { confirmation = true }
                            } label: {
                                Text(visible == nil ? LocalizedStringKey("localLyrics.add") : LocalizedStringKey("localLyrics.replace"))
                                    .frame(minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.bordered)
                            if visible != nil {
                                Button {
                                    confirmation = false
                                } label: {
                                    Text("localLyrics.remove")
                                        .frame(minHeight: 44)
                                        .contentShape(Rectangle())
                                }
                            }
                        } else if trackID == nil {
                            Text("localLyrics.temporary").foregroundStyle(.secondary)
                        }
                    }
                    .frame(maxWidth: 660, alignment: .leading)
                    .padding()
                    .frame(maxWidth: .infinity)
                }
                .safeAreaInset(edge: .top, spacing: 0) {
                    if let visible, visible.isTimed {
                        let cue = visible.activeCue(seconds: playback.lyricPosition)
                        Button("localLyrics.follow") {
                            if let cue { scroll.scrollTo(cue, anchor: .center) }
                        }
                        .disabled(cue == nil)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(.bar)
                    }
                }
            }
            .navigationTitle("localLyrics.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("localLyrics.close") { dismiss() } } }
        }
        // Actions must stay readable even when the palette seed is dark on a sheet.
        .tint(.primary)
        .task(id: LoadKey(id: trackID, revision: revision)) {
            let id = trackID
            document = nil
            loadedTrack = nil
            guard let id else { loading = false; return }
            loading = true
            do {
                let value = try await playback.readLyrics(for: id)
                guard id == trackID, !Task.isCancelled else { return }
                document = value
                loadedTrack = id

            } catch {
                guard id == trackID, !Task.isCancelled else { return }
                failed = "localLyrics.failed"
            }
            loading = false
        }
        .onChange(of: trackID) { _ in
            failed = nil
            confirmation = nil
        }
        .fileImporter(isPresented: $openingFile, allowedContentTypes: types, allowsMultipleSelection: false) { result in
            let target = pickerTrack
            let selection = pickerSelection
            pickerTrack = nil
            pickerSelection = nil
            guard let target, let selection else { return }
            switch result {
            case .success(let urls):
                guard urls.count == 1, let source = urls.first else { return }
                Task {
                    do {
                        try await playback.attachLyrics(source, trackID: target, selection: selection)
                        if trackID == target { failed = nil; revision += 1 }
                    } catch {
                        if trackID == target { failed = "localLyrics.failed" }
                    }
                }
            case .failure(let error):
                if (error as? CocoaError)?.code != .userCancelled && target == trackID { failed = "localLyrics.failed" }
            }
        }
        .confirmationDialog(
            confirmation == true ? LocalizedStringKey("localLyrics.replace") : LocalizedStringKey("localLyrics.remove"),
            isPresented: Binding(get: { confirmation != nil }, set: { if !$0 { confirmation = nil } }),
            titleVisibility: .visible, presenting: confirmation
        ) { replace in
            Button(replace ? LocalizedStringKey("localLyrics.replace") : LocalizedStringKey("localLyrics.remove"),
                   role: replace ? nil : .destructive) {
                guard let trackID else { return }
                if replace { choose(for: trackID) }
                else {
                    Task {
                        do {
                            try await playback.removeLyrics(for: trackID)
                            if self.trackID == trackID { failed = nil; revision += 1 }
                        } catch {
                            if self.trackID == trackID { failed = "localLyrics.storage" }
                        }
                    }
                }
            }
            Button("action.cancel", role: .cancel) {}
        } message: { replace in
            Text(replace ? LocalizedStringKey("localLyrics.confirm_replace") : LocalizedStringKey("localLyrics.remove_note"))
        }
    }

    private struct LoadKey: Hashable { let id: UUID?; let revision: Int }

    private func choose(for id: UUID) {
        pickerTrack = id
        pickerSelection = playback.beginLyricsSelection()
        openingFile = true
    }
}

private struct SleepTimerStatus: View {
    @EnvironmentObject private var playback: Playback
    let inactiveTitle: LocalizedStringKey
    @State private var displayStart = Date()

    var body: some View {
        switch playback.sleepTimer.plan {
        case .off:
            Text(inactiveTitle)
        case .finishCurrent:
            Text("sleepTimer.end_track")
        case .finishQueue:
            Text("sleepTimer.end_queue")
        case .countdown:
            TimelineView(.periodic(from: displayStart, by: 1)) { _ in
                let remaining = playback.sleepSecondsRemaining() ?? 0
                let formattedTime = String(format: "%d:%02d", remaining / 60, remaining % 60)
                Text("sleepTimer.remaining \(formattedTime)").monospacedDigit()
            }
        }
    }
}

@MainActor private struct SleepTimerSheet: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss

    @State private var customMinutes = ""
    @FocusState private var minutesFocused: Bool

    var body: some View {
        NavigationStack {
            List {
                Section {
                    SleepTimerStatus(inactiveTitle: "sleepTimer.none").font(.headline)
                    if case .countdown = playback.sleepTimer.plan {
                        Text("sleepTimer.countdown_hint").foregroundStyle(.secondary)
                    }
                    if case .finishCurrent = playback.sleepTimer.plan {
                        Text("sleepTimer.end_track_hint").foregroundStyle(.secondary)
                    }
                    if case .finishQueue = playback.sleepTimer.plan {
                        Text("sleepTimer.end_queue_hint").foregroundStyle(.secondary)
                    }
                    if playback.sleepTimer.plan != .off {
                        Button("sleepTimer.cancel", role: .destructive) { playback.cancelSleepTimer() }
                    }
                }
                Section("sleepTimer.minutes") {
                    ForEach(SleepTimer.presetMinutes, id: \.self) { minutes in
                        Button {
                            playback.startSleepTimer(minutes: minutes)
                        } label: { Text("sleepTimer.preset \(minutes)") }
                    }
                }
                Button("sleepTimer.end_track") { playback.sleepAfterCurrentTrack() }
                Button("sleepTimer.end_queue") { playback.sleepAfterQueue() }
                    .disabled(!playback.canSleepAfterQueue)
                    .accessibilityHint("sleepTimer.end_queue_hint")
                    .accessibilityIdentifier("sleepTimer.endQueue")
                customCountdown
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("sleepTimer.title")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("action.done") { dismiss() } }
                ToolbarItemGroup(placement: .keyboard) {
                    if minutesFocused {
                        Spacer()
                        Button("action.done") { minutesFocused = false }
                            .accessibilityIdentifier("sleepTimer.custom.dismissKeyboard")
                    }
                }
            }
        }
    }

    private var customCountdown: some View {
        let minutes = SleepTimer.parseCustomMinutes(customMinutes)
        let invalid = !customMinutes.isEmpty && minutes == nil
        let guidance: LocalizedStringKey = invalid ? "sleepTimer.custom_invalid" : "sleepTimer.custom_hint"
        return Section {
            TextField("sleepTimer.minutes", text: Binding(
                get: { customMinutes },
                set: { customMinutes = String($0.unicodeScalars.prefix(65)) }
            ))
                .keyboardType(.numberPad)
                .focused($minutesFocused)
                .onSubmit { minutesFocused = false }
                .accessibilityHint(Text(guidance))
                .accessibilityIdentifier("sleepTimer.custom.minutes")
            Button("sleepTimer.start") {
                guard let minutes else { return }
                minutesFocused = false
                playback.startSleepTimer(minutes: minutes)
            }
            .disabled(minutes == nil)
            .accessibilityIdentifier("sleepTimer.custom.start")
        } header: {
            Text("sleepTimer.custom")
        } footer: {
            if invalid {
                Label("sleepTimer.custom_invalid", systemImage: "exclamationmark.circle")
                    .accessibilityIdentifier("sleepTimer.custom.invalid")
            } else {
                Text("sleepTimer.custom_hint")
            }
        }
    }
}

private extension PlaybackOrderMode {
    var title: LocalizedStringKey {
        switch self {
        case .inOrder: return "playbackMode.order"
        case .repeatOne: return "playbackMode.one"
        case .repeatQueue: return "playbackMode.queue"
        case .shuffle: return "playbackMode.shuffle"
        }
    }

    var hint: LocalizedStringKey {
        switch self {
        case .inOrder: return "playbackMode.order_hint"
        case .repeatOne: return "playbackMode.one_hint"
        case .repeatQueue: return "playbackMode.queue_hint"
        case .shuffle: return "playbackMode.shuffle_hint"
        }
    }
}

@MainActor private struct PlaybackModeSheet: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(PlaybackOrderMode.allCases, id: \.self) { choice in
                let selected = choice == playback.playbackOrderMode
                Button {
                    playback.choosePlaybackOrderMode(choice)
                    dismiss()
                } label: {
                    HStack(spacing: 16) {
                        VStack(alignment: .leading, spacing: 5) {
                            Text(choice.title).font(.headline)
                            Text(choice.hint).font(.subheadline).foregroundStyle(.secondary)
                        }
                        Spacer()
                        if selected {
                            Image(systemName: "checkmark.circle.fill").accessibilityHidden(true)
                        }
                    }
                    .frame(minHeight: 48)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
            .navigationTitle("playbackMode.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("action.done") { dismiss() }
                }
            }
        }
    }
}

private struct Transport: View {
    let openQueue: () -> Void
    let openSleepTimer: () -> Void
    let openMode: () -> Void
    let editorial: Bool
    let stackUtilities: Bool

    @EnvironmentObject private var playback: Playback
    private var glass = GlassOptions()

    init(openQueue: @escaping () -> Void, openSleepTimer: @escaping () -> Void, openMode: @escaping () -> Void,
         editorial: Bool = false, stackUtilities: Bool = false) {
        self.openQueue = openQueue
        self.openSleepTimer = openSleepTimer
        self.openMode = openMode
        self.editorial = editorial
        self.stackUtilities = stackUtilities
    }

    private var utilityFill: Color {
        glass.active ? .black.opacity(0.58) : Color(red: 0.14, green: 0.14, blue: 0.14)
    }

    var body: some View {
        VStack(spacing: editorial ? 8 : 6) {
            PlayerSeekControl(editorial: editorial)
            HStack(spacing: editorial ? 18 : 14) {
                skip(-1)
                playControl
                skip(1)
            }
            .padding(.top, editorial ? 4 : 18)
            if editorial {
                editorialUtilities
                queueButton
            } else {
                queueButton
                ListeningGainButton()
                modeAndSleep
            }
            if playback.sleepEnded {
                Button { playback.dismissSleepResult() } label: {
                    Label("sleepTimer.ended", systemImage: "moon.zzz").font(.caption)
                        .frame(minHeight: 44)
                }
            }
        }
    }

    private var playControl: some View {
        Button { playback.toggle() } label: {
            if editorial {
                playLabel
                    .padding(.horizontal, 18)
                    .frame(minWidth: 58, minHeight: 52)
                    .modifier(AudioPlayerControlFinish(primary: true))
            } else {
                playLabel
                    .frame(minWidth: 48, maxWidth: .infinity, minHeight: 56)
                    .modifier(PlayerFinish(prominent: true))
            }
        }
        .accessibilityLabel(playTitle)
        .accessibilityIdentifier("player.playPause")
    }

    private var playLabel: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: editorial ? 8 : 10) {
                playIcon
                playTitle.font(.headline)
            }
            .fixedSize(horizontal: true, vertical: false)
            playIcon
        }
    }

    private var modeAndSleep: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: editorial ? 6 : 12) {
                modeButton.fixedSize(horizontal: true, vertical: false)
                sleepButton.fixedSize(horizontal: true, vertical: false)
            }
            VStack(alignment: editorial ? .leading : .center, spacing: 1) {
                modeButton
                sleepButton
            }
        }
    }

    private var editorialUtilities: some View {
        let arrangement = stackUtilities
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 10))
        return arrangement {
            ListeningGainButton()
            if !stackUtilities { Spacer(minLength: 0) }
            modeAndSleep
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.top, 6)
        .overlay(alignment: .top) {
            Rectangle().fill(PlayerEditorialTone.paper.opacity(0.17))
                .frame(height: 1)
                .accessibilityHidden(true)
                .allowsHitTesting(false)
        }
    }

    private var modeButton: some View {
        Button(action: openMode) {
            Text(playback.playbackOrderMode.title)
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, editorial ? 4 : 10)
                .frame(minHeight: 44)
                .background(editorial ? Color.clear : utilityFill, in: Capsule())
                .contentShape(Rectangle())
        }
        .accessibilityLabel("playbackMode.title")
        .accessibilityValue(Text(playback.playbackOrderMode.title))
        .accessibilityIdentifier("playbackMode.open")
    }

    private var sleepButton: some View {
        Button(action: openSleepTimer) {
            Label { SleepTimerStatus(inactiveTitle: "sleepTimer.title") } icon: {
                Image(systemName: "moon.zzz").accessibilityHidden(true)
            }
            .font(.subheadline.weight(.medium))
            .padding(.horizontal, editorial ? 4 : 10)
            .frame(minHeight: 44)
            .background(editorial ? Color.clear : utilityFill, in: Capsule())
            .contentShape(Rectangle())
        }
        .accessibilityLabel("sleepTimer.title")
        .accessibilityValue(sleepAccessibilityValue)
        .accessibilityIdentifier("sleepTimer.open")
    }

    private var sleepAccessibilityValue: Text {
        switch playback.sleepTimer.plan {
        case .off: return Text("sleepTimer.none")
        case .finishCurrent: return Text("sleepTimer.end_track")
        case .finishQueue: return Text("sleepTimer.end_queue")
        case .countdown:
            let remaining = playback.sleepSecondsRemaining() ?? 0
            let clock = String(format: "%d:%02d", remaining / 60, remaining % 60)
            return Text("sleepTimer.remaining \(clock)")
        }
    }

    private var queueButton: some View {
        let next = playback.upNext.map { playback.libraryTags(for: $0).displayTitle(for: $0) }
        return Button(action: openQueue) {
            HStack(spacing: 8) {
                Image(systemName: "list.bullet").accessibilityHidden(true)
                if let next {
                    Text("player.upNext").foregroundStyle(.secondary).layoutPriority(1)
                    Text(verbatim: next).truncationMode(.middle)
                } else {
                    Text("queue.title")
                }
                if editorial {
                    Spacer(minLength: 4)
                    Image(systemName: "chevron.forward")
                        .font(.caption.weight(.semibold))
                        .foregroundColor(PlayerEditorialTone.muted)
                        .accessibilityHidden(true)
                }
            }
            .font(.subheadline.weight(.medium))
            .lineLimit(1)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: editorial ? .leading : .center)
            .contentShape(Rectangle())
        }
        .accessibilityLabel("queue.title")
        .accessibilityValue(next.map { Text("player.upNext") + Text(verbatim: " " + $0) } ?? Text(verbatim: ""))
    }

    private var playTitle: Text {
        playback.playing ? Text("action.pause") : Text("action.play")
    }

    private var playIcon: some View {
        Image(systemName: playback.playing ? "pause.fill" : "play.fill")
            .font(.system(size: 20, weight: .semibold))
    }

    private func skip(_ direction: Int) -> some View {
        let enabled = playback.canStep(direction)
        return Button { playback.step(direction) } label: {
            let icon = Image(systemName: direction < 0 ? "backward.end.fill" : "forward.end.fill")
                .font(.system(size: 18, weight: .semibold))
            if editorial {
                icon.frame(width: 46, height: 48)
                    .foregroundColor(PlayerEditorialTone.paper)
                    .contentShape(Rectangle())
            } else {
                icon.frame(width: 56, height: 56)
                    .modifier(PlayerFinish())
            }
        }
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.72)
        .accessibilityLabel(direction < 0 ? Text("action.previous") : Text("action.next"))
    }
}

/// Editing is scoped to the live queue tail. The current item is intentionally read-only.
private struct QueueEditor: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let pending = playback.upcoming
        NavigationStack {
            GeometryReader { bounds in
                let stackControls = bounds.size.width < 375 || typeSize >= .xxLarge
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 12) {
                        if let current = playback.current {
                            currentRow(current)
                        }
                        Text("queue.upcoming")
                            .font(.system(.headline, design: .serif, weight: .semibold))
                            .accessibilityAddTraits(.isHeader)
                            .padding(.top, 8)
                        if pending.isEmpty {
                            Text("queue.empty").foregroundStyle(.secondary)
                        } else {
                            ForEach(pending, id: \.self) { track in
                                VStack(spacing: 12) {
                                    row(track, first: track == pending.first, last: track == pending.last,
                                        stackControls: stackControls)
                                    Divider()
                                }
                            }
                            Text("queue.scope").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    .padding(20)
                    .frame(maxWidth: 680)
                    .frame(maxWidth: .infinity)
                }
                .background(ThemeBackdrop())
            }
            .navigationTitle("queue.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("action.done") { dismiss() }.foregroundStyle(Color.primary)
                }
            }
        }
        .environment(\.editorialAppearance, true)
    }

    private func currentRow(_ track: URL) -> some View {
        HStack(spacing: 14) {
            if !typeSize.isAccessibilitySize {
                PlayerCover(track: track).id(track)
                    .environment(\.editorialPlayerArtwork, true)
                    .frame(width: 52, height: 52)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text("queue.current")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(scheme == .dark ? EditorialHomeColors.gold : EditorialHomeColors.lightFloatingTabInk)
                trackLabel(track, current: true)
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
        .surface()
    }

    // Reuse only cached display metadata. Keep the local filename visible when
    // two different recordings share a title, without changing queue identity.
    private func trackLabel(_ track: URL, current: Bool) -> some View {
        let title = playback.libraryTags(for: track).displayTitle(for: track)
        let original = track.lastPathComponent
        let detail: String
        if title == track.deletingPathExtension().lastPathComponent {
            detail = current ? "" : track.pathExtension.uppercased()
        } else {
            detail = title == original ? "" : original
        }
        return VStack(alignment: .leading, spacing: 3) {
            Text(verbatim: title)
                .font(current ? Font.system(.title3, design: .serif, weight: .semibold) : Font.body.weight(.medium))
                .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                .truncationMode(.middle)
            if !detail.isEmpty {
                Text(verbatim: detail)
                    .font(.caption)
                    .foregroundStyle(Color.primary.opacity(contrast == .increased ? 1 : 0.80))
                    .lineLimit(typeSize.isAccessibilitySize ? nil : 1)
                    .truncationMode(.middle)
            }
        }
    }

    private func row(_ track: URL, first: Bool, last: Bool, stackControls: Bool) -> some View {
        let layout = stackControls
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(spacing: 8))
        return layout {
            trackLabel(track, current: false)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
            HStack(spacing: 6) {
                control("arrow.up", "queue.moveUp", track: track, disabled: first) {
                    playback.moveUpcoming(track, direction: -1)
                }
                control("arrow.down", "queue.moveDown", track: track, disabled: last) {
                    playback.moveUpcoming(track, direction: 1)
                }
                control("minus.circle", "queue.remove", track: track) {
                    playback.removeUpcoming(track)
                }
            }
            .fixedSize(horizontal: true, vertical: false)
        }
    }

    private func control(_ icon: String, _ label: LocalizedStringKey, track: URL,
                         disabled: Bool = false, action: @escaping () -> Void) -> some View {
        Button {
            withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.18)) { action() }
        } label: {
            Image(systemName: icon)
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(Color.primary)
                .frame(width: 44, height: 44)
                .background(Color.secondary.opacity(0.12), in: Circle())
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .opacity(disabled ? 0.4 : 1)
        .accessibilityLabel(Text(label))
        .accessibilityValue(Text(verbatim: track.lastPathComponent))
    }
}

private extension AudioProblem {
    var message: LocalizedStringKey {
        switch self {
        case .storageFull: return "import.storage.item"
        case .access: return "error.import"
        case .duplicate: return "error.duplicate"
        case .format: return "error.format"
        case .library: return "error.library"
        case .playback: return "error.playback"
        case .busy: return "import.batch.busy"
        }
    }
}

/// UIKit captures the switcher image shortly after the scene enters the background.
/// Cover this scene's window (including its sheets) synchronously, not on a later
/// SwiftUI render. A new queue item must not lift the cover before activation.
@MainActor
private struct MovieSnapshotGuard: UIViewRepresentable {
    let hasMovie: Bool

    func makeUIView(context: Context) -> MoviePrivacyAnchor { MoviePrivacyAnchor() }

    func updateUIView(_ view: MoviePrivacyAnchor, context: Context) {
        view.hasMovie = hasMovie
    }

    static func dismantleUIView(_ view: MoviePrivacyAnchor, coordinator: ()) {
        view.disconnect()
    }
}

@MainActor
private final class MoviePrivacyAnchor: UIView {
    private let cover = UIView()
    var hasMovie = false {
        didSet {
            if hasMovie, window?.windowScene?.activationState != .foregroundActive { coverIfNeeded() }
        }
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        disconnect()
        guard let scene = window?.windowScene else { return }
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(conceal(_:)), name: UIScene.willDeactivateNotification, object: scene)
        center.addObserver(self, selector: #selector(conceal(_:)), name: UIScene.didEnterBackgroundNotification, object: scene)
        center.addObserver(self, selector: #selector(reveal(_:)), name: UIScene.didActivateNotification, object: scene)
        if scene.activationState != .foregroundActive { coverIfNeeded() }
    }

    func disconnect() {
        let center = NotificationCenter.default
        for name in [UIScene.willDeactivateNotification, UIScene.didEnterBackgroundNotification, UIScene.didActivateNotification] {
            center.removeObserver(self, name: name, object: nil)
        }
        cover.removeFromSuperview()
    }

    @objc private func conceal(_ notification: Notification) { coverIfNeeded() }
    @objc private func reveal(_ notification: Notification) { cover.removeFromSuperview() }

    private func coverIfNeeded() {
        guard let window, hasMovie || cover.superview != nil else { return }
        UIView.performWithoutAnimation {
            cover.frame = window.bounds
            cover.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            cover.backgroundColor = .black
            cover.isOpaque = true
            cover.isUserInteractionEnabled = false
            cover.accessibilityElementsHidden = true
            window.addSubview(cover)
        }
    }
}

/// A rendering target only: all actions still go through Playback's single AVPlayer.
private final class MovieDisplayView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var output: AVPlayerLayer { layer as! AVPlayerLayer }
}

@MainActor
private struct LocalMovieDisplay: UIViewRepresentable {
    let playback: Playback
    let track: URL
    @Environment(\.scenePhase) private var phase

    func makeUIView(context: Context) -> MovieDisplayView {
        let view = MovieDisplayView()
        view.output.videoGravity = .resizeAspect
        view.backgroundColor = .black
        return view
    }

    func updateUIView(_ view: MovieDisplayView, context: Context) {
        playback.showMovie(on: view.output, for: track, active: phase == .active)
    }

    static func dismantleUIView(_ view: MovieDisplayView, coordinator: ()) {
        view.output.player = nil
    }
}

@MainActor
private struct LocalMoviePane: View {
    let track: URL
    let backTitle: LocalizedStringKey
    let close: () -> Void
    let settings: () -> Void
    let openQueue: () -> Void
    let openSleepTimer: () -> Void
    let openMode: () -> Void
    let openLyrics: () -> Void

    @EnvironmentObject private var playback: Playback
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.playerLayout) private var playerLayout
    @Environment(\.layoutDirection) private var layoutDirection
    @State private var expanded = false
    @State private var audioOnly = false

    var body: some View {
        GeometryReader { bounds in
            if expanded {
                picture
                    .frame(width: bounds.size.width, height: bounds.size.height)
                    .overlay(alignment: .top) {
                        HStack(spacing: 8) {
                            exitButton
                            Spacer()
                            Button { playback.toggle() } label: {
                                Image(systemName: playback.playing ? "pause.fill" : "play.fill")
                                    .frame(width: 46, height: 46)
                                    .background(Color.black.opacity(0.72), in: Circle())
                            }
                            .accessibilityLabel(playback.playing ? Text("action.pause") : Text("action.play"))
                            ListeningGainButton(iconOnly: true).modifier(PlayerFinish())
                            resizeButton
                        }
                        .padding(8)
                    }
                    .overlay(alignment: .bottom) {
                        PlayerSeekControl(showsTimes: false)
                            .padding(.horizontal, 14)
                            .frame(maxWidth: 600)
                            .background(Color.black.opacity(0.72), in: Capsule())
                            .padding(8)
                    }
            } else {
                let metrics = PlayerLayoutMetrics(width: bounds.size.width, height: bounds.size.height,
                                                  accessibilitySize: textSize.isAccessibilitySize,
                                                  leftToRight: layoutDirection == .leftToRight)
                let sideBySide = metrics.sideBySide && playerLayout != .lyricsFirst
                let arrangement = sideBySide
                    ? AnyLayout(HStackLayout(alignment: .top, spacing: 20))
                    : AnyLayout(VStackLayout(alignment: .center, spacing: 18))
                let size = playback.movieSize
                let aspect = size.width / max(1, size.height)
                ScrollView {
                    VStack(spacing: 18) {
                        header
                        if playerLayout == .lyricsFirst && !metrics.controlsFirst {
                            PlayerInlineLyrics(track: track, openLyrics: openLyrics)
                        }
                        // Keep the same media surface while changing its arrangement or height.
                        arrangement {
                            viewport(height: metrics.pictureHeight(for: playerLayout, aspect: aspect))
                            controls.frame(maxWidth: sideBySide ? min(380, bounds.size.width * 0.44) : .infinity)
                        }
                        if playerLayout == .lyricsFirst && metrics.controlsFirst {
                            PlayerInlineLyrics(track: track, openLyrics: openLyrics)
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 12)
                    .frame(maxWidth: sideBySide ? 1160 : 700)
                    .frame(maxWidth: .infinity)
                }
            }
        }
        .background(Color.black.ignoresSafeArea())
        .foregroundColor(.white)
        .environment(\.colorScheme, .dark)
        .buttonStyle(.plain)
        .accessibilityAction(.escape) {
            if expanded { expanded = false } else { close() }
        }
        .modifier(PlayerLayoutMotion())
    }

    private var exitButton: some View {
        Button(action: close) {
            Image(systemName: "chevron.down").frame(width: 46, height: 46).modifier(PlayerFinish())
        }
        .accessibilityLabel(Text(backTitle))
    }

    private var header: some View {
        HStack(spacing: 12) {
            exitButton
            Text(verbatim: playback.libraryTags(for: track).displayTitle(for: track))
                .font(.headline).multilineTextAlignment(.center)
                .lineLimit(textSize.isAccessibilitySize ? 4 : 2)
                .frame(maxWidth: .infinity)
                .accessibilityAddTraits(.isHeader)
            Menu {
                Button { Task { await playback.toggleFavorite(track) } } label: {
                    if playback.isFavorite(track) { Label("favorites.remove", systemImage: "heart.slash") }
                    else { Label("favorites.add", systemImage: "heart") }
                }
                .disabled(!playback.canEditLibrary)
                Button(action: openLyrics) { Label("localLyrics.title", systemImage: "quote.bubble") }
                Button(action: settings) { Label("settings.title", systemImage: "slider.horizontal.3") }
            } label: {
                Image(systemName: "ellipsis").frame(width: 46, height: 46).modifier(PlayerFinish())
            }
            .accessibilityLabel("localUserTags.track_actions")
        }
    }

    private var picture: some View {
        LocalMovieDisplay(playback: playback, track: track)
            .id(playback.movieSurfaceID)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("video.frame")
            .accessibilityIdentifier("video.frame")
    }

    private var resizeButton: some View {
        Button { expanded.toggle() } label: {
            Image(systemName: expanded ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                .frame(width: 46, height: 46)
                .background(Color.black.opacity(0.72), in: Circle())
        }
        .accessibilityLabel(expanded ? Text("video.collapse") : Text("video.expand"))
    }

    @ViewBuilder private func viewport(height: CGFloat) -> some View {
        if audioOnly {
            PlayerCover(track: track)
                .id(track)
                .frame(width: min(height, 184), height: min(height, 184))
                .frame(maxWidth: .infinity)
        } else {
            picture
                .frame(maxWidth: .infinity)
                .frame(height: height)
                .overlay(alignment: .bottomTrailing) { resizeButton.padding(6) }
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
    }

    private var controls: some View {
        VStack(spacing: 10) {
            Button { audioOnly.toggle() } label: {
                Group {
                    if audioOnly { Label("video.show", systemImage: "video") }
                    else { Label("video.listen", systemImage: "headphones") }
                }
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, 14).frame(minHeight: 46)
                .modifier(PlayerFinish())
            }
            .accessibilityIdentifier("video.pictureToggle")
            Transport(openQueue: openQueue, openSleepTimer: openSleepTimer, openMode: openMode)
        }
    }
}
