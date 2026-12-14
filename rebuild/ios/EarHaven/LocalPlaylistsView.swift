import SwiftUI

@MainActor struct LocalPlaylistsView: View {
    @EnvironmentObject private var playback: Playback
    @Binding var selection: UUID?
    let play: (URL, [URL]) -> Void
    @State private var naming: PlaylistNameRequest?
    @State private var choosingTracks = false
    @State private var issue: PlaylistProblem?

    init(selection: Binding<UUID?>, play: @escaping (URL, [URL]) -> Void) {
        _selection = selection
        self.play = play
    }

    private var canEdit: Bool { !playback.editingPlaylists && !playback.playlistLoadFailed }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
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
                    Button { naming = PlaylistNameRequest(list: nil) } label: {
                        Label("playlists.new", systemImage: "plus.circle.fill")
                    }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("playlists.new")
                    .disabled(!canEdit)
                    if snapshot.playlists.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("playlists.empty").font(.headline)
                            Text("playlists.empty_hint").foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading).surface()
                    }
                    ForEach(snapshot.playlists) { list in
                        Button { selection = list.id } label: {
                            HStack {
                                Image(systemName: "music.note.list").foregroundStyle(.tint).accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(verbatim: list.name).font(.headline)
                                    Text("playlists.count \(list.members.count)").font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 8)
                                Image(systemName: "chevron.forward").accessibilityHidden(true)
                            }
                            .frame(minHeight: 44).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain).surface()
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
        .alert("error.title", isPresented: Binding(
            get: { issue != nil }, set: { if !$0 { issue = nil } }
        ), presenting: issue) { _ in
            Button("action.ok", role: .cancel) {}
        } message: { issue in Text(issue.message) }
    }

    @ViewBuilder private func detail(_ list: LocalPlaylist) -> some View {
        let tracks = playback.playlistTracks(list)
        let availableIDs = Set(tracks.compactMap { playback.playlistTrackID($0) })
        let unavailable = list.members.filter { !availableIDs.contains($0) }
        Button { selection = nil } label: { Label("playlists.back", systemImage: "chevron.backward") }
        Text(verbatim: list.name).font(.title.bold()).accessibilityAddTraits(.isHeader)
        ViewThatFits(in: .horizontal) {
            HStack { actions(list, tracks: tracks) }
            VStack(alignment: .leading) { actions(list, tracks: tracks) }
        }
        if list.members.isEmpty {
            Text("playlists.empty_detail").foregroundStyle(.secondary).surface()
        }
        ForEach(tracks, id: \.self) { file in
            HStack {
                Button { play(file, tracks) } label: {
                    PlaylistTrackLabel(file: file).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain).accessibilityHint("action.play")
                if let member = playback.playlistTrackID(file) {
                    let name = playback.libraryTags(for: file).displayTitle(for: file)
                    removeButton(member, from: list)
                        .accessibilityLabel(Text("playlists.remove_track \(name) \(list.name)"))
                }
            }
            .surface()
        }
        if !unavailable.isEmpty {
            Text("playlists.unavailable_count \(unavailable.count)").font(.subheadline).foregroundStyle(.secondary)
            ForEach(unavailable, id: \.self) { member in
                HStack {
                    Text("playlists.unavailable_track").foregroundStyle(.secondary)
                    Spacer()
                    removeButton(member, from: list).accessibilityLabel("playlists.remove")
                }
                .surface()
            }
        }
    }

    private func removeButton(_ member: UUID, from list: LocalPlaylist) -> some View {
        Button {
            Task { issue = await playback.changePlaylists(.remove(list.id, member)) }
        } label: { Image(systemName: "minus.circle").frame(width: 44, height: 44) }
        .buttonStyle(.plain).disabled(!canEdit)
    }

    @ViewBuilder private func actions(_ list: LocalPlaylist, tracks: [URL]) -> some View {
        if let first = tracks.first {
            Button { play(first, tracks) } label: { Label("action.play", systemImage: "play.fill") }
                .buttonStyle(.borderedProminent)
        }
        Button("playlists.add", action: { choosingTracks = true })
            .buttonStyle(.bordered).disabled(!canEdit || !playback.canEditLibrary)
            .accessibilityIdentifier("playlists.add")
        Button("playlists.rename", action: { naming = PlaylistNameRequest(list: list) })
            .buttonStyle(.bordered).disabled(!canEdit)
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
        }
    }
}
