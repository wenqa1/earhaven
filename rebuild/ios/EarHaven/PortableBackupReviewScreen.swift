import Foundation
import SwiftUI
import UniformTypeIdentifiers

/// A temporary, counts-only review. It does not have access to playback or library mutations.
@MainActor
struct PortableBackupReviewScreen: View {
    private enum Phase: Equatable {
        case idle, reading, result(PortableBackupReview)
    }

    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @AccessibilityFocusState private var focusResult: Bool
    @State private var phase: Phase = .idle
    @State private var choosing = false
    @State private var visible = false
    @State private var generation: UUID?
    @State private var readTask: Task<Void, Never>?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("backupPreview.privacy")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                Button(action: choose) {
                    Label("backupPreview.choose", systemImage: "folder")
                        .frame(minHeight: 44)
                }
                .buttonStyle(.bordered)
                .tint(.primary)
                .accessibilityIdentifier("backupPreview.choose")

                status
            }
            .frame(maxWidth: 580, alignment: .leading)
            .padding(.horizontal, 22)
            .padding(.vertical, 16)
            .frame(maxWidth: .infinity)
        }
        .background(ThemeBackdrop())
        .navigationTitle("backupPreview.title")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("action.done") {
                    leave()
                    dismiss()
                }
                .foregroundStyle(Color.primary)
                .accessibilityIdentifier("backupPreview.done")
            }
        }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.json], allowsMultipleSelection: false,
                      onCompletion: didChoose)
        .onAppear { visible = true }
        .onDisappear(perform: leave)
        .onChange(of: phase) { next in
            if case .result = next { focusResult = true }
        }
    }

    @ViewBuilder private var status: some View {
        switch phase {
        case .idle:
            EmptyView()
        case .reading:
            ProgressView("backupPreview.reading")
                .frame(maxWidth: .infinity, alignment: .leading)
                .surface()
                .accessibilityIdentifier("backupPreview.reading")
        case .result(.summary(let summary)):
            summaryCard(summary)
        case .result(let problem):
            Text(problemKey(problem))
                .font(.callout)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .surface()
                .accessibilityFocused($focusResult)
                .accessibilityIdentifier("backupPreview.problem")
        }
    }

    private func summaryCard(_ summary: PortableBackupSummary) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("backupPreview.summaryHeading")
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
                .accessibilityFocused($focusResult)
                .accessibilityIdentifier("backupPreview.summary")
            Text(formatKey(summary.format))
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Divider().accessibilityHidden(true)
            count("backupPreview.customPlaylists", summary.customPlaylists)
            if summary.skippedPlaylists > 0 { count("backupPreview.skippedPlaylists", summary.skippedPlaylists) }
            if let playlists = summary.offlinePlaylists { count("backupPreview.offlinePlaylists", playlists) }
            if let favorites = summary.offlineFavorites { count("backupPreview.favorites", favorites) }
            if !summary.offlineSectionSupplied {
                Text("backupPreview.offlineNotSupplied")
                    .font(.footnote).foregroundStyle(.secondary)
            } else if summary.offlinePlaylists == nil && summary.offlineFavorites == nil {
                Text("backupPreview.offlineCountsNotSupplied")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .surface()
    }

    private func count(_ label: LocalizedStringKey, _ value: Int) -> some View {
        let vertical = dynamicTypeSize >= .xxLarge
        let layout = vertical ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            Text(label).fixedSize(horizontal: false, vertical: true)
            if !vertical { Spacer(minLength: 8) }
            Text(value, format: .number).monospacedDigit()
        }
        .font(.subheadline)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(label))
        .accessibilityValue(Text(value, format: .number))
    }

    private func formatKey(_ format: PortableBackupReviewFormat) -> LocalizedStringKey {
        switch format {
        case .fullV10: return "backupPreview.fullV10"
        case .fullV11: return "backupPreview.fullV11"
        case .playlistMirrorV4: return "backupPreview.playlistMirror"
        }
    }

    private func problemKey(_ problem: PortableBackupReview) -> LocalizedStringKey {
        switch problem {
        case .unsupported: return "backupPreview.problem.unsupported"
        case .invalid: return "backupPreview.problem.invalid"
        case .limit: return "backupPreview.problem.limit"
        case .unreadable, .summary: return "backupPreview.problem.unreadable"
        }
    }

    private func choose() {
        readTask?.cancel()
        readTask = nil
        focusResult = false
        phase = .idle
        generation = UUID()
        choosing = true
    }

    private func didChoose(_ result: Result<[URL], Error>) {
        guard visible, let generation, phase == .idle else { return }
        switch result {
        case .failure(let error):
            if (error as? CocoaError)?.code != .userCancelled && !(error is CancellationError) {
                phase = .result(.unreadable)
            }
        case .success(let urls):
            guard urls.count == 1, let url = urls.first else { return }
            phase = .reading
            readTask = Task { @MainActor in
                do {
                    let review = try await readPortableBackupReview(url)
                    guard !Task.isCancelled, visible, self.generation == generation else { return }
                    phase = .result(review)
                    readTask = nil
                } catch {
                    guard !Task.isCancelled, visible, self.generation == generation else { return }
                    phase = error is CancellationError ? .idle : .result(.unreadable)
                    readTask = nil
                }
            }
        }
    }

    private func leave() {
        visible = false
        generation = nil
        readTask?.cancel()
        readTask = nil
        phase = .idle
        choosing = false
        focusResult = false
    }
}
