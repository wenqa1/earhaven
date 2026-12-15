import SwiftUI

@MainActor struct LocalPlaylistsView: View {
    @EnvironmentObject private var playback: Playback
    @Binding var selection: UUID?
    let play: (URL, [URL]) -> Void
    @State private var naming: PlaylistNameRequest?
    @State private var choosingTracks = false
    @State private var issue: PlaylistProblem?
    @State private var reorderingPlaylist: UUID?
    @State private var pendingDelete: LocalPlaylist?

    init(selection: Binding<UUID?>, play: @escaping (URL, [URL]) -> Void) {
        _selection = selection
        self.play = play
    }

    private var canEdit: Bool { !playback.editingPlaylists && !playback.playlistLoadFailed }

    private var newPlaylistButton: some View {
        Button { naming = PlaylistNameRequest(list: nil) } label: {
            Label("playlists.new", systemImage: "plus")
        }
        .buttonStyle(HomeGlassButtonStyle(.primary))
        .accessibilityIdentifier("playlists.new")
        .disabled(!canEdit)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if playback.playlistLoadFailed {
                VStack(alignment: .leading, spacing: 8) {
                    Text(playback.playlistSnapshot == nil
                         ? LocalizedStringKey("playlists.cannot_open") : LocalizedStringKey("playlists.read_only"))
                    Button("playlists.retry") { Task { await playback.loadPlaylists() } }
                }
                .surface()
            }
            if let snapshot = playback.playlistSnapshot {
                if let selected = snapshot.playlists.first(where: { $0.id == selection }) {
                    detail(selected)
                } else {
                    if snapshot.playlists.isEmpty {
                        EditorialLibraryBlank("music.note.list", "playlists.empty", detail: "playlists.empty_hint") {
                            newPlaylistButton
                        }
                    } else {
                        newPlaylistButton
                    }
                    ForEach(snapshot.playlists) { list in
                        Button { selection = list.id } label: {
                            HStack(spacing: 12) {
                                EditorialLibrarySleeve(symbol: "music.note.list")
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(verbatim: list.name)
                                        .font(.body.weight(.medium)).foregroundStyle(EditorialHomeColors.cream)
                                    Text("playlists.count \(list.members.count)")
                                        .font(.subheadline).foregroundStyle(EditorialHomeColors.soft)
                                }
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.forward")
                                    .font(.footnote.bold()).foregroundStyle(EditorialHomeColors.soft)
                                    .accessibilityHidden(true)
                            }
                            .frame(minHeight: 64).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .editorialLibraryRule()
                    }
                }
            } else if !playback.playlistLoadFailed {
                ProgressView().surface()
            }
        }
        .task { await playback.loadPlaylists() }
        .sheet(item: $naming) { request in PlaylistNameForm(request: request) }
        .sheet(isPresented: $choosingTracks) {
            if let selection { PlaylistTrackPicker(playlistID: selection) }
        }
        .onChange(of: selection) { _ in reorderingPlaylist = nil }
        .confirmationDialog("playlists.delete_title", isPresented: Binding(
            get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } }
        ), titleVisibility: .visible, presenting: pendingDelete) { target in
            Button("playlists.delete", role: .destructive) {
                Task {
                    let result = await playback.changePlaylists(.delete(target.id, confirmedName: target.name))
                    issue = result
                    if result == nil, selection == target.id { selection = nil }
                }
            }
            .accessibilityIdentifier("playlists.confirmDelete")
            Button("action.cancel", role: .cancel) {}
        } message: { target in Text("playlists.delete_message \(target.name)") }
        .alert("error.title", isPresented: Binding(
            get: { issue != nil }, set: { if !$0 { issue = nil } }
        ), presenting: issue) { _ in
            Button("action.ok", role: .cancel) {}
        } message: { issue in Text(issue.message) }
    }

    @ViewBuilder private func detail(_ list: LocalPlaylist) -> some View {
        let tracks = playback.playlistTracks(list)
        let byID = Dictionary(tracks.compactMap { file -> (UUID, URL)? in
            playback.playlistTrackID(file).map { ($0, file) }
        }, uniquingKeysWith: { first, _ in first })
        let missing = list.members.count - byID.count
        let sorting = reorderingPlaylist == list.id
        Button { selection = nil } label: {
            Label("playlists.back", systemImage: "chevron.backward").frame(minHeight: 44)
        }
        Text(verbatim: list.name).font(.title.weight(.semibold)).foregroundStyle(EditorialHomeColors.cream)
            .fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
        if sorting {
            Button("action.done") { reorderingPlaylist = nil }.buttonStyle(HomeGlassButtonStyle(.primary))
            Text("playlists.reorder_hint").foregroundStyle(.secondary)
        } else {
            ViewThatFits(in: .horizontal) {
                HStack { actions(list, tracks: tracks) }
                VStack(alignment: .leading) { actions(list, tracks: tracks) }
            }
        }
        if list.members.isEmpty {
            Text("playlists.empty_detail").font(.body).foregroundStyle(EditorialHomeColors.soft)
                .frame(maxWidth: .infinity, minHeight: 64)
        }
        if missing > 0 { Text("playlists.unavailable_count \(missing)").font(.subheadline).foregroundStyle(.secondary) }
        ForEach(list.members, id: \.self) { member in
            let file = byID[member]
            if sorting {
                HStack(spacing: 4) {
                    trackName(file).frame(maxWidth: .infinity, alignment: .leading)
                    moveButton(member, from: list, direction: .up, file: file)
                    moveButton(member, from: list, direction: .down, file: file)
                }
                .frame(minHeight: 64)
                .editorialLibraryRule(inset: 0)
            } else {
                HStack(spacing: 4) {
                    if let file {
                        Button { play(file, tracks) } label: {
                            HStack(spacing: 12) {
                                EditorialLibrarySleeve(symbol: AudioLibrary.isMovieCandidate(file) ? "film" : "play.fill",
                                                       active: playback.current == file)
                                PlaylistTrackLabel(file: file)
                                    .multilineTextAlignment(.leading)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            .frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain).accessibilityHint("action.play")
                    } else {
                        trackName(nil).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
                    }
                    Button { Task { issue = await playback.changePlaylists(.remove(list.id, member)) } } label: {
                        Image(systemName: "minus.circle").frame(width: 44, height: 44)
                    }
                    .buttonStyle(.plain).disabled(!canEdit)
                    .accessibilityLabel(Text("playlists.remove") + Text(verbatim: ", ") + trackName(file))
                }
                .frame(minHeight: 64)
                .editorialLibraryRule(inset: file == nil ? 0 : 60)
            }
        }
    }

    private func trackName(_ file: URL?) -> Text {
        if let file { return Text(verbatim: playback.libraryTags(for: file).displayTitle(for: file)) }
        return Text("playlists.unavailable_track")
    }

    private func moveButton(_ member: UUID, from list: LocalPlaylist, direction: PlaylistMoveDirection, file: URL?) -> some View {
        let expected = list.neighbor(of: member, direction: direction)
        let up = direction == .up
        return Button {
            guard let expected else { return }
            Task { issue = await playback.changePlaylists(.move(list.id, member: member, expectedNeighbor: expected, direction: direction)) }
        } label: {
            Image(systemName: up ? "arrow.up" : "arrow.down").frame(width: 44, height: 44)
        }
        .buttonStyle(.plain).disabled(!canEdit || expected == nil)
        .accessibilityLabel((up ? Text("playlists.move_up") : Text("playlists.move_down")) + Text(verbatim: ", ") + trackName(file))
        .accessibilityIdentifier(up ? "playlists.moveUp" : "playlists.moveDown")
    }

    @ViewBuilder private func actions(_ list: LocalPlaylist, tracks: [URL]) -> some View {
        if let first = tracks.first {
            Button { play(first, tracks) } label: { Label("action.play", systemImage: "play.fill") }
                .buttonStyle(HomeGlassButtonStyle(.primary))
        }
        Button("playlists.add", action: { choosingTracks = true })
            .buttonStyle(HomeGlassButtonStyle()).disabled(!canEdit || !playback.canEditLibrary)
            .accessibilityIdentifier("playlists.add")
        HStack(spacing: 8) {
            Button { reorderingPlaylist = list.id } label: {
                Image(systemName: "arrow.up.arrow.down").frame(width: 44, height: 44)
            }
            .buttonStyle(HomeGlassButtonStyle(.icon)).disabled(!canEdit || list.members.count < 2)
            .accessibilityLabel("playlists.reorder")
            .accessibilityIdentifier("playlists.reorder")
            Menu {
                Button("playlists.rename") { naming = PlaylistNameRequest(list: list) }
                Button("playlists.delete", role: .destructive) { pendingDelete = list }
                    .accessibilityIdentifier("playlists.delete")
            } label: {
                Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(HomeGlassButtonStyle(.icon)).disabled(!canEdit)
            .accessibilityLabel("playlists.more")
        }
    }
}

private struct PlaylistNameRequest: Identifiable {
    let id = UUID()
    let list: LocalPlaylist?
}

@MainActor private struct PlaylistNameForm: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focused: Bool
    let request: PlaylistNameRequest
    @State private var name: String
    @State private var issue: PlaylistProblem?
    @State private var saving = false

    init(request: PlaylistNameRequest) {
        self.request = request
        _name = State(initialValue: request.list?.name ?? "")
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("playlists.name", text: $name)
                    .focused($focused).submitLabel(.done).onSubmit(save)
                    .accessibilityIdentifier("playlists.name")
                if let issue { Text(issue.message).foregroundStyle(.secondary) }
            }
            .navigationTitle(request.list == nil ? LocalizedStringKey("playlists.new") : LocalizedStringKey("playlists.rename"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("action.cancel") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(action: save) {
                        Text(request.list == nil ? LocalizedStringKey("playlists.create") : LocalizedStringKey("playlists.save"))
                    }
                    .disabled(saving).accessibilityIdentifier("playlists.save")
                }
            }
            .onAppear { focused = true }
        }
        .interactiveDismissDisabled(saving)
    }

    private func save() {
        guard !saving else { return }
        let edit = request.list.map { PlaylistEdit.rename($0.id, name) } ?? .create(name)
        saving = true
        Task {
            issue = await playback.changePlaylists(edit)
            saving = false
            if issue == nil { dismiss() }
        }
    }
}

@MainActor private struct PlaylistTrackPicker: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss
    let playlistID: UUID
    @State private var issue: PlaylistProblem?

    var body: some View {
        let list = playback.playlistSnapshot?.playlists.first(where: { $0.id == playlistID })
        NavigationStack {
            List {
                if let issue { Text(issue.message).foregroundStyle(.secondary) }
                if playback.tracks.isEmpty { Text("playlists.add_first").foregroundStyle(.secondary) }
                else if let list, playback.tracks.allSatisfy({ file in
                    playback.playlistTrackID(file).map { list.members.contains($0) } ?? true
                }) {
                    Text("playlists.all_added").foregroundStyle(.secondary)
                }
                ForEach(playback.tracks, id: \.self) { file in
                    if let track = playback.playlistTrackID(file), let list {
                        let added = list.members.contains(track)
                        Button {
                            Task { issue = await playback.changePlaylists(.add(playlistID, track)) }
                        } label: {
                            HStack {
                                PlaylistTrackLabel(file: file)
                                Spacer()
                                if added { Text("playlists.added").font(.caption).foregroundStyle(.secondary) }
                            }
                            .frame(minHeight: 44)
                        }
                        .disabled(added || playback.editingPlaylists || playback.playlistLoadFailed)
                    }
                }
            }
            .navigationTitle("playlists.add")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("action.done") { dismiss() } } }
        }
    }
}

@MainActor private struct PlaylistTrackLabel: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dynamicTypeSize) private var textSize
    let file: URL

    var body: some View {
        let tags = playback.libraryTags(for: file)
        VStack(alignment: .leading, spacing: 4) {
            Text(verbatim: tags.displayTitle(for: file)).font(.headline).lineLimit(textSize.isAccessibilitySize ? 4 : 2)
            let subtitle = tags.subtitle(for: file)
            if !subtitle.isEmpty {
                Text(verbatim: subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(textSize.isAccessibilitySize ? 3 : 1)
            }
        }
    }
}

private extension PlaylistProblem {
    var message: LocalizedStringKey {
        switch self {
        case .invalidName: return "playlists.invalid_name"
        case .duplicateName: return "playlists.duplicate_name"
        case .listLimit, .memberLimit: return "playlists.limit"
        case .unavailable: return "playlists.unavailable_track"
        case .storage: return "playlists.cannot_save"
        case .busy: return "playlists.busy"
        case .changed: return "playlists.changed"
        }
    }
}

/// Shared between the library and playlist browsers. The linework is decorative;
/// a row never opens a file or decodes a cover just to draw its leading symbol.
struct EditorialLibrarySleeve: View {
    let symbol: String
    var active = false
    var large = false

    var body: some View {
        let edge: CGFloat = large ? 72 : 48
        let ink = active ? EditorialHomeColors.ink : EditorialHomeColors.cream
        ZStack {
            ForEach(0..<4, id: \.self) { index in
                let side = edge * (0.72 + CGFloat(index) * 0.136)
                Circle().stroke(ink.opacity(index == 1 ? 0.20 : 0.10), lineWidth: 1)
                    .frame(width: side, height: side)
                    .offset(x: -edge * 0.04, y: edge * 0.02)
            }
            Image(systemName: symbol)
                .font(.system(size: large ? 26 : 17, weight: .semibold))
                .foregroundStyle(ink)
        }
        .frame(width: edge, height: edge)
        .background(active ? EditorialHomeColors.gold : EditorialHomeColors.sky)
        .clipShape(RoundedRectangle(cornerRadius: large ? 18 : 12, style: .continuous))
        .accessibilityHidden(true)
    }
}

struct EditorialLibraryBlank<Actions: View>: View {
    let symbol: String
    let title: LocalizedStringKey
    let detail: LocalizedStringKey?
    let actions: Actions

    init(_ symbol: String, _ title: LocalizedStringKey, detail: LocalizedStringKey? = nil,
         @ViewBuilder actions: () -> Actions) {
        self.symbol = symbol
        self.title = title
        self.detail = detail
        self.actions = actions()
    }

    var body: some View {
        VStack(spacing: 12) {
            EditorialLibrarySleeve(symbol: symbol, large: true)
            Text(title).font(.title2.weight(.semibold))
                .foregroundStyle(EditorialHomeColors.cream)
                .accessibilityAddTraits(.isHeader)
            if let detail {
                Text(detail).font(.body).foregroundStyle(EditorialHomeColors.soft)
                    .frame(maxWidth: 340)
            }
            actions
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .padding(.top, 24).padding(.bottom, 8)
        .frame(maxWidth: .infinity)
    }
}

extension View {
    func editorialLibraryRule(inset: CGFloat = 60) -> some View {
        overlay(alignment: .bottom) {
            Rectangle().fill(EditorialHomeColors.rule)
                .frame(height: 1).padding(.leading, inset)
                .allowsHitTesting(false).accessibilityHidden(true)
        }
    }
}
