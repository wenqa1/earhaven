import SwiftUI

struct LocalUserTagTarget: Identifiable {
    let id: UUID
    let title: String
}

@MainActor struct LocalUserTagsView: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    let target: LocalUserTagTarget
    @State private var snapshot: LocalTagSnapshot?
    @State private var draft: NameDraft?
    @State private var issue: LocalTagIssue?
    @State private var saving = false
    @AccessibilityFocusState private var reportsIssue: Bool

    private var canEdit: Bool {
        snapshot != nil && !saving && issue != .storage && issue != .trackNotRetained
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(verbatim: target.title)
                        .font(.headline).accessibilityAddTraits(.isHeader)
                } footer: {
                    Text("localUserTags.private_hint")
                }
                if let issue {
                    Section {
                        Label(issue.message, systemImage: "exclamationmark.triangle")
                            .accessibilityFocused($reportsIssue)
                    }
                }
                if let snapshot {
                    Section("localUserTags.memberships") {
                        if snapshot.tags.isEmpty { Text("localUserTags.empty").foregroundStyle(.secondary) }
                        ForEach(snapshot.tags) { tag in
                            membership(tag, present: snapshot.tracks[target.id]?.tagIDs.contains(tag.id) == true)
                        }
                        Button {
                            draft = NameDraft(newID: LocalUserTagID(value: UUID()), initial: "", renaming: false)
                        } label: {
                            Label("localUserTags.new", systemImage: "plus").frame(minHeight: 44)
                        }
                        .accessibilityIdentifier("localUserTags.new")
                        .disabled(!canEdit || snapshot.tags.count == LocalTagSnapshot.maxTags)
                        if snapshot.tags.count == LocalTagSnapshot.maxTags {
                            Text("localUserTags.capacity").foregroundStyle(.secondary)
                        }
                    }
                } else if issue == nil {
                    ProgressView("localUserTags.loading")
                }
            }
            .navigationTitle("localUserTags.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("action.done") { dismiss() }.disabled(saving)
                }
            }
            .sheet(item: $draft) { value in
                LocalUserTagNameForm(draft: value) { name in
                    let edit: LocalTagEdit = value.renaming ? .rename(id: value.newID, name: name)
                        : .create(id: value.newID, name: name)
                    return await apply(edit)
                }
            }
        }
        .interactiveDismissDisabled(saving)
        .task(id: target.id) {
            do {
                let value = try await playback.readUserTags(for: target.id)
                guard !Task.isCancelled else { return }
                snapshot = value
            } catch {
                guard !Task.isCancelled else { return }
                issue = error as? LocalTagIssue ?? .storage
            }
        }
        .onChange(of: issue) { value in
            if value != nil && draft == nil { reportsIssue = true }
        }
        .onChange(of: draft?.id) { value in
            if value == nil && issue != nil { reportsIssue = true }
        }
    }

    private func apply(_ edit: LocalTagEdit) async -> LocalTagIssue? {
        guard canEdit else { return issue ?? .storage }
        saving = true
        defer { saving = false }
        do {
            let confirmed = try await playback.editUserTags(edit, for: target.id)
            snapshot = confirmed.snapshot
            issue = nil
            return nil
        } catch {
            let failure = error as? LocalTagIssue ?? .storage
            // Invalid input remains recoverable in the name form; never replace the
            // visible confirmed snapshot with tentative state.
            if draft == nil || failure == .storage || failure == .trackNotRetained { issue = failure }
            return failure
        }
    }

    private func membership(_ tag: LocalUserTag, present: Bool) -> some View {
        let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading))
            : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            Button {
                Task { _ = await apply(.setMembership(id: tag.id, trackIDs: [target.id], present: !present)) }
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: present ? "checkmark.circle.fill" : "circle").accessibilityHidden(true)
                    Text(verbatim: tag.name).multilineTextAlignment(.leading)
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityValue(present ? Text("localUserTags.included") : Text("localUserTags.excluded"))
            .accessibilityAddTraits(present ? .isSelected : [])
            .accessibilityHint("localUserTags.membership_hint")
            Button {
                draft = NameDraft(newID: tag.id, initial: tag.name, renaming: true)
            } label: {
                Image(systemName: "pencil").frame(width: 44, height: 44)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("localUserTags.rename_label \(tag.name)"))
        }
        .disabled(!canEdit)
    }
}

private struct NameDraft: Identifiable {
    let newID: LocalUserTagID
    let initial: String
    let renaming: Bool
    var id: LocalUserTagID { newID }
}

@MainActor private struct LocalUserTagNameForm: View {
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var issue: LocalTagIssue?
    @State private var saving = false
    @AccessibilityFocusState private var reportsIssue: Bool
    let draft: NameDraft
    let save: (String) async -> LocalTagIssue?

    init(draft: NameDraft, save: @escaping (String) async -> LocalTagIssue?) {
        self.draft = draft
        self.save = save
        _name = State(initialValue: draft.initial)
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("localUserTags.name", text: $name)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("localUserTags.name")
                    .disabled(saving || issue == .storage || issue == .trackNotRetained)
                    .onChange(of: name) { _ in
                        if issue != .storage && issue != .trackNotRetained { issue = nil }
                    }
                if let issue {
                    Label(issue.message, systemImage: "exclamationmark.triangle")
                        .accessibilityFocused($reportsIssue)
                }
            }
            .navigationTitle(draft.renaming ? LocalizedStringKey("localUserTags.rename") : "localUserTags.new")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("action.cancel") { dismiss() }.disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("localUserTags.save") {
                        let input = name
                        saving = true
                        Task {
                            let failure = await save(input)
                            saving = false
                            if let failure {
                                issue = failure
                                reportsIssue = true
                            } else {
                                dismiss()
                            }
                        }
                    }
                    .accessibilityIdentifier("localUserTags.save")
                    .disabled(saving || name.isEmpty || issue == .storage || issue == .trackNotRetained)
                }
            }
        }
        .interactiveDismissDisabled(saving)
    }
}

private extension LocalTagIssue {
    var message: LocalizedStringKey {
        switch self {
        case .invalidName: return "localUserTags.invalid_name"
        case .duplicateName: return "localUserTags.duplicate_name"
        case .capacity: return "localUserTags.capacity"
        case .trackNotRetained: return "localUserTags.track_missing"
        case .missingTag, .idConflict: return "localUserTags.changed"
        case .storage, .invalidSnapshot, .unsupportedVersion, .emptySelection: return "localUserTags.storage"
        }
    }
}
