import Foundation
import SwiftUI
import UniformTypeIdentifiers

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
    @State private var page: Page = .listen
    @State private var choosingFile = false
    #if DEBUG
    @State private var showingAppearance = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-settings")
    #else
    @State private var showingAppearance = false
    #endif
    @State private var removal: URL?
    @State private var query = ""

    private var results: [URL] {
        let search = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !search.isEmpty else { return playback.tracks }
        return playback.tracks.filter { $0.lastPathComponent.localizedCaseInsensitiveContains(search) }
    }

    var body: some View {
        TabView(selection: $page) {
            screen(.listen) { listen }
                .tabItem { Label("tab.listen", systemImage: "headphones") }.tag(Page.listen)
            screen(.library) { library }
                .tabItem { Label("tab.library", systemImage: "music.note.list") }.tag(Page.library)
            screen(.playing) { nowPlaying }
                .tabItem { Label("tab.playing", systemImage: "waveform") }.tag(Page.playing)
        }
        .fileImporter(isPresented: $choosingFile, allowedContentTypes: [.audio]) { result in
            switch result {
            case .success(let url):
                Task {
                    if await playback.add(url) {
                        query = ""
                        page = .library
                    }
                }
            case .failure(let error):
                if (error as? CocoaError)?.code != .userCancelled { playback.problem = .access }
            }
        }
        .sheet(isPresented: $showingAppearance) { AppearanceSheet() }
        .alert("error.title", isPresented: Binding(
            get: { playback.problem != nil },
            set: { if !$0 { playback.problem = nil } }
        ), presenting: playback.problem) { _ in
            Button("action.ok", role: .cancel) { }
        } message: { problem in
            Text(problem.message)
        }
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

    private func screen<Content: View>(_ target: Page, @ViewBuilder content: () -> Content) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 20) {
                HStack {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("brand").font(.caption.bold()).foregroundStyle(.tint)
                        Text(target.title).font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
                    }
                    Spacer()
                    Button { showingAppearance = true } label: {
                        Image(systemName: "slider.horizontal.3").frame(width: 44, height: 44)
                            .background(.background, in: Circle())
                    }
                    .accessibilityLabel("settings.title")
                }
                if playback.loading {
                    ProgressView("library.loading").surface()
                } else {
                    if playback.importing { ProgressView("library.importing").surface() }
                    content()
                }
            }
            .frame(maxWidth: 680)
            .padding(20)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(ThemeBackdrop())
    }

    @ViewBuilder private var listen: some View {
        if playback.tracks.isEmpty {
            empty
        } else {
            if let track = playback.current ?? playback.tracks.first {
                VStack(spacing: 16) {
                    RecordArt().frame(maxWidth: 216)
                    Text(verbatim: track.deletingPathExtension().lastPathComponent)
                        .font(.title2.bold()).multilineTextAlignment(.center).lineLimit(3)
                    if playback.current != nil {
                        Button { page = .playing } label: {
                            Label("tab.playing", systemImage: "waveform")
                        }
                        .buttonStyle(.borderedProminent)
                    } else {
                        Button { start(track) } label: {
                            Label("action.play", systemImage: "play.fill")
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }
                .surface()
            }
            HStack {
                Text("library.title").font(.headline)
                Spacer()
                Button("action.showAll") { page = .library }
            }
            ForEach(playback.tracks.prefix(3), id: \.self) { track in
                trackRow(track, removable: false)
            }
        }
    }

    @ViewBuilder private var library: some View {
        if playback.tracks.isEmpty {
            empty
        } else {
            importButton
            HStack {
                Image(systemName: "magnifyingglass").foregroundColor(.secondary)
                TextField("library.search", text: $query)
                    .autocorrectionDisabled().textInputAutocapitalization(.never)
                if !query.isEmpty {
                    Button { query = "" } label: { Image(systemName: "xmark.circle.fill") }
                        .accessibilityLabel("action.clear")
                }
            }
            .surface()
            if results.isEmpty {
                Text("library.noResults").foregroundColor(.secondary).surface()
            }
            ForEach(results, id: \.self) { track in trackRow(track, removable: true) }
        }
    }

    @ViewBuilder private var nowPlaying: some View {
        if let current = playback.current {
            VStack(spacing: 22) {
                RecordArt().frame(maxWidth: 310)
                Text(verbatim: current.deletingPathExtension().lastPathComponent)
                    .font(.title2.bold()).lineLimit(3).multilineTextAlignment(.center)
                Transport().id(current)
            }
            .surface()
        } else if playback.tracks.isEmpty {
            empty
        } else {
            VStack(spacing: 20) {
                RecordArt().frame(maxWidth: 196)
                Text("player.empty").font(.headline)
                Button("tab.library") { page = .library }.buttonStyle(.borderedProminent)
            }
            .surface()
        }
    }

    private var empty: some View {
        VStack(spacing: 18) {
            RecordArt().frame(maxWidth: 200)
            Text("library.empty").font(.title2.bold())
            Text("library.hint").foregroundColor(.secondary)
            importButton
        }
        .multilineTextAlignment(.center)
        .surface()
    }

    private var importButton: some View {
        Button { choosingFile = true } label: {
            Label("action.import", systemImage: "plus.circle.fill").frame(maxWidth: .infinity)
        }
        .buttonStyle(.borderedProminent)
        .controlSize(.large)
        .disabled(playback.importing)
    }

    private func start(_ track: URL) {
        playback.play(track)
        page = .playing
    }

    private func trackRow(_ track: URL, removable: Bool) -> some View {
        let isCurrent = track == playback.current
        return HStack(spacing: 12) {
            Button { start(track) } label: {
                HStack(spacing: 14) {
                    Image(systemName: isCurrent ? "waveform" : "music.note")
                        .foregroundStyle(.tint)
                        .frame(width: 36, height: 36)
                        .background(Color.secondary.opacity(0.1), in: Circle())
                    VStack(alignment: .leading, spacing: 4) {
                        Text(verbatim: track.deletingPathExtension().lastPathComponent)
                            .font(.headline).lineLimit(2).multilineTextAlignment(.leading)
                        Text(verbatim: track.pathExtension.uppercased())
                            .font(.caption).foregroundColor(.secondary)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: isCurrent && playback.playing ? "speaker.wave.2.fill" : "play.fill")
                        .foregroundStyle(.tint)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("action.play")
            if removable {
                Button(role: .destructive) { removal = track } label: {
                    Image(systemName: "trash").frame(width: 44, height: 44)
                }
                .accessibilityLabel("action.remove")
                .accessibilityValue(Text(verbatim: track.lastPathComponent))
            }
        }
        .surface()
    }
}

private struct Transport: View {
    @EnvironmentObject private var playback: Playback
    @State private var draft: Double?

    private func time(_ seconds: Double) -> String {
        let total = Int(max(0, min(seconds, Double(Int32.max))))
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    var body: some View {
        let limit = max(playback.duration, 0.01)
        let position = min(draft ?? playback.elapsed, limit)
        VStack(spacing: 8) {
            Slider(value: Binding(
                get: { position },
                set: { value in
                    if draft == nil { playback.seek(to: value) }
                    else { draft = value }
                }
            ), in: 0...limit, onEditingChanged: { editing in
                if editing {
                    draft = playback.elapsed
                } else if let value = draft {
                    playback.seek(to: value)
                    draft = nil
                }
            })
            .disabled(playback.duration <= 0)
            .accessibilityLabel("player.progress")
            .accessibilityValue(Text(verbatim: time(position)))
            HStack {
                Text(verbatim: time(position))
                Spacer()
                Text(verbatim: time(playback.duration))
            }
            .font(.caption.monospacedDigit()).foregroundColor(.secondary)
            HStack(spacing: 22) {
                Button { playback.step(-1) } label: {
                    Image(systemName: "backward.end.fill").frame(width: 44, height: 44)
                }
                .disabled(playback.tracks.count < 2)
                .accessibilityLabel("action.previous")
                Button { playback.toggle() } label: {
                    Image(systemName: playback.playing ? "pause.circle.fill" : "play.circle.fill")
                        .font(.system(size: 64))
                }
                .accessibilityLabel(playback.playing ? Text("action.pause") : Text("action.play"))
                Button { playback.step(1) } label: {
                    Image(systemName: "forward.end.fill").frame(width: 44, height: 44)
                }
                .disabled(playback.tracks.count < 2)
                .accessibilityLabel("action.next")
            }
            .font(.title2)
        }
    }
}

private extension AudioProblem {
    var message: LocalizedStringKey {
        switch self {
        case .access: return "error.import"
        case .duplicate: return "error.duplicate"
        case .format: return "error.format"
        case .library: return "error.library"
        case .playback: return "error.playback"
        }
    }
}
