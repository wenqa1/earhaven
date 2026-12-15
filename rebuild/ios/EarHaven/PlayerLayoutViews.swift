import SwiftUI

extension PlayerLayout {
    var title: LocalizedStringKey {
        switch self {
        case .immersive: return "playerLayout.immersive"
        case .compact: return "playerLayout.compact"
        case .lyricsFirst: return "playerLayout.lyricsFirst"
        }
    }

    var detail: LocalizedStringKey {
        switch self {
        case .immersive: return "playerLayout.immersiveDetail"
        case .compact: return "playerLayout.compactDetail"
        case .lyricsFirst: return "playerLayout.lyricsDetail"
        }
    }
}

private struct PlayerLayoutKey: EnvironmentKey {
    static let defaultValue = PlayerLayout.immersive
}

private struct PlayerLyricsRevisionKey: EnvironmentKey {
    static let defaultValue = 0
}

extension EnvironmentValues {
    var playerLayout: PlayerLayout {
        get { self[PlayerLayoutKey.self] }
        set { self[PlayerLayoutKey.self] = newValue }
    }

    var playerLyricsRevision: Int {
        get { self[PlayerLyricsRevisionKey.self] }
        set { self[PlayerLyricsRevisionKey.self] = newValue }
    }
}

/// Layout changes do not intentionally animate or introduce motion for reduced-motion users.
struct PlayerLayoutMotion: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content.transaction { transaction in
            if reduceMotion {
                transaction.animation = nil
                transaction.disablesAnimations = true
            }
        }
    }
}

struct PlayerLayoutSettingsSection: View {
    let applied: PlayerLayout
    let apply: (PlayerLayout) -> Void
    let previewOnPlayer: ((PlayerLayout) -> Void)?
    @State private var draft: PlayerLayout?

    init(applied: PlayerLayout, apply: @escaping (PlayerLayout) -> Void,
         previewOnPlayer: ((PlayerLayout) -> Void)?) {
        self.applied = applied
        self.apply = apply
        self.previewOnPlayer = previewOnPlayer
    }

    private var selection: PlayerLayout { draft ?? applied }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("playerLayout.title").font(.headline).accessibilityAddTraits(.isHeader)
            Picker("playerLayout.title", selection: Binding(
                get: { selection }, set: { draft = $0 }
            )) {
                ForEach(PlayerLayout.allCases, id: \.self) { layout in
                    Text(layout.title).tag(layout)
                }
            }
            .pickerStyle(.menu)
            .labelsHidden()
            .accessibilityIdentifier("playerLayout.picker")
            PlayerLayoutDiagram(layout: selection)
                .accessibilityHidden(true)
            Text(selection.detail)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            if let previewOnPlayer {
                layoutButton("playerLayout.preview", id: "playerLayout.preview") { previewOnPlayer(selection) }
                    .disabled(selection == applied)
            }
            layoutButton("playerLayout.apply", id: "playerLayout.apply") { apply(selection); draft = nil }
                .disabled(selection == applied)
            layoutButton("playerLayout.reset", id: "playerLayout.reset") { apply(.immersive); draft = nil }
                .disabled(applied == .immersive && selection == .immersive)
        }
        .surface()
    }

    private func layoutButton(_ title: LocalizedStringKey, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).frame(minHeight: 44, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityIdentifier(id)
    }
}

private struct PlayerLayoutDiagram: View {
    let layout: PlayerLayout

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Capsule().fill(Color.primary.opacity(0.35)).frame(width: 44, height: 4)
            switch layout {
            case .immersive:
                RoundedRectangle(cornerRadius: 8).fill(Color.accentColor.opacity(0.22)).frame(height: 66)
            case .compact:
                HStack(spacing: 8) {
                    RoundedRectangle(cornerRadius: 6).fill(Color.accentColor.opacity(0.22)).frame(width: 28, height: 26)
                    Capsule().fill(Color.primary.opacity(0.28)).frame(width: 68, height: 5)
                }
            case .lyricsFirst:
                VStack(alignment: .leading, spacing: 6) {
                    Capsule().fill(Color.primary.opacity(0.22)).frame(width: 106, height: 4)
                    Capsule().fill(Color.accentColor.opacity(0.75)).frame(width: 136, height: 6)
                    Capsule().fill(Color.primary.opacity(0.22)).frame(width: 91, height: 4)
                }
                .padding(.vertical, 11)
            }
            Capsule().fill(Color.accentColor).frame(height: 3)
            HStack {
                Spacer()
                Circle().fill(Color.accentColor.opacity(0.65)).frame(width: 20, height: 20)
                Spacer()
            }
        }
        .frame(maxWidth: 250, alignment: .leading)
        .padding(12)
        .frame(maxWidth: .infinity)
        .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 16))
    }
}

struct PlayerLayoutPreviewBanner: View {
    let layout: PlayerLayout
    let apply: () -> Void
    let cancel: () -> Void
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    init(layout: PlayerLayout, apply: @escaping () -> Void, cancel: @escaping () -> Void) {
        self.layout = layout
        self.apply = apply
        self.cancel = cancel
    }

    var body: some View {
        let arrangement = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
        arrangement {
            VStack(alignment: .leading, spacing: 2) {
                Text("playerLayout.previewTitle").font(.subheadline.bold()).accessibilityAddTraits(.isHeader)
                Text(layout.title).font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { actions }
                VStack(alignment: .leading, spacing: 2) { actions }
            }
        }
        .padding(.horizontal, 14)
        .background {
            if reduceTransparency { Color(white: colorScheme == .dark ? 0.12 : 0.96) }
            else { Rectangle().fill(.regularMaterial) }
        }
        .accessibilityIdentifier("playerLayout.livePreview")
    }

    @ViewBuilder private var actions: some View {
        Button(action: cancel) {
            Text("action.cancel").frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
            .accessibilityIdentifier("playerLayout.cancelPreview")
        Button(action: apply) {
            Text("playerLayout.apply").fontWeight(.semibold).frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .accessibilityIdentifier("playerLayout.applyPreview")
    }
}

enum PlayerEditorialTone {
    static let ink = Color(red: 0.06, green: 0.06, blue: 0.07)
    static let paper = Color(red: 0.97, green: 0.94, blue: 0.88)
    static let muted = Color(red: 0.78, green: 0.74, blue: 0.68)
    static let lamp = Color(red: 0.94, green: 0.81, blue: 0.63)
}

/// Renders the current track's existing local lyrics. No media changes, fetching, or hidden seeks.
@MainActor
struct PlayerInlineLyrics: View {
    let track: URL
    let openLyrics: () -> Void
    let editorial: Bool
    @EnvironmentObject private var playback: Playback
    @Environment(\.playerLyricsRevision) private var revision
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var result: Loaded?

    init(track: URL, openLyrics: @escaping () -> Void, editorial: Bool = false) {
        self.track = track
        self.openLyrics = openLyrics
        self.editorial = editorial
    }

    private struct Request: Equatable {
        let id: UUID?
        let revision: Int
    }
    private struct Loaded {
        let request: Request
        let value: LocalLyrics?
        let failed: Bool
    }
    private var request: Request { Request(id: playback.playlistTrackID(track), revision: revision) }

    var body: some View {
        let key = request
        VStack(alignment: .leading, spacing: 8) {
            if key.id == nil {
                Text("localLyrics.temporary").foregroundStyle(.secondary)
            } else if let result, result.request == key {
                if let text = result.value {
                    lyrics(text)
                } else {
                    Text(result.failed ? LocalizedStringKey("localLyrics.failed") : "localLyrics.empty")
                        .foregroundStyle(.secondary)
                }
            } else {
                ProgressView().accessibilityLabel("localLyrics.title")
            }
            Button(action: openLyrics) {
                Label("localLyrics.title", systemImage: "quote.bubble")
                    .font(.subheadline)
                    .frame(minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("playerLayout.inlineLyricsOpen")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.top, 12)
        .background {
            if editorial {
                Capsule()
                    .fill(PlayerEditorialTone.lamp.opacity(0.70))
                    .frame(width: 2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 10)
                    .accessibilityHidden(true)
            } else {
                RoundedRectangle(cornerRadius: 18).fill(Color.black.opacity(reduceTransparency ? 1 : 0.72))
            }
        }
        .accessibilityIdentifier("playerLayout.inlineLyrics")
        .task(id: key) {
            guard let id = key.id else { return }
            do {
                let text = try await playback.readLyrics(for: id)
                guard !Task.isCancelled, playback.current == track, request == key else { return }
                result = Loaded(request: key, value: text, failed: false)
            } catch {
                guard !Task.isCancelled, playback.current == track, request == key else { return }
                result = Loaded(request: key, value: nil, failed: true)
            }
        }
    }

    @ViewBuilder private func kindLabel(_ title: LocalizedStringKey) -> some View {
        if editorial { Text(title).font(.caption.weight(.semibold)).foregroundStyle(PlayerEditorialTone.lamp) }
        else { Text(title).font(.caption).foregroundStyle(.secondary) }
    }

    @ViewBuilder private func lyrics(_ document: LocalLyrics) -> some View {
        if document.isTimed {
            let active = document.activeCue(seconds: playback.lyricPosition)
            let cue = active.flatMap { id in document.cues.first { $0.id == id } }
            kindLabel("localLyrics.synced")
            if let cue {
                let lines = cue.lines.filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
                if !lines.isEmpty {
                    Text(verbatim: lines.prefix(3).joined(separator: "\n"))
                        .font(editorial ? .system(.title2, design: .serif) : .title3.weight(.semibold))
                        .lineLimit(typeSize.isAccessibilitySize ? 6 : 4)
                        .accessibilityValue(Text("localLyrics.current"))
                } else {
                    Text("playerLayout.waitingLyrics").foregroundStyle(.secondary)
                }
            } else {
                Text("playerLayout.waitingLyrics").foregroundStyle(.secondary)
            }
        } else {
            kindLabel("localLyrics.plain")
            Text(verbatim: document.plainLines.lazy.filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }.prefix(3).joined(separator: "\n"))
                .font(editorial ? .system(.title3, design: .serif) : .body)
                .lineLimit(typeSize.isAccessibilitySize ? 6 : 4)
        }
    }
}

/// Shared by the audio transport, inline video, and expanded video.
@MainActor
struct PlayerSeekControl: View {
    let showsTimes: Bool
    let editorial: Bool
    @EnvironmentObject private var playback: Playback
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @State private var draft: Double?

    init(showsTimes: Bool = true, editorial: Bool = false) {
        self.showsTimes = showsTimes
        self.editorial = editorial
    }

    var body: some View {
        let duration = playback.duration.isFinite ? max(0, playback.duration) : 0
        let limit = max(duration, 0.01)
        let observed = draft ?? playback.elapsed
        let position = min(max(0, observed.isFinite ? observed : 0), limit)
        VStack(spacing: 6) {
            Slider(value: Binding(
                get: { position },
                set: { value in
                    if draft == nil { playback.seek(to: value) }
                    else { draft = value }
                }
            ), in: 0...limit, onEditingChanged: { editing in
                if editing {
                    draft = position
                } else if let value = draft {
                    draft = nil
                    if playback.duration > 0 { playback.seek(to: value) }
                }
            })
            .frame(minHeight: 44)
            .tint(palette.accent(in: .dark))
            .disabled(duration <= 0)
            .accessibilityLabel("player.progress")
            .accessibilityValue(Text(verbatim: time(position)))
            .accessibilityIdentifier("player.seek")
            if showsTimes {
                HStack {
                    Text(verbatim: time(position))
                    Spacer(minLength: 8)
                    Text(verbatim: "−" + time(duration - position))
                }
                .font((editorial ? Font.caption : .subheadline).monospacedDigit())
                .foregroundStyle(editorial ? PlayerEditorialTone.muted : .white.opacity(0.88))
                .lineLimit(1).minimumScaleFactor(0.72)
            }
        }
    }

    private func time(_ seconds: Double) -> String {
        let total = Int(max(0, min(seconds, Double(Int32.max))))
        return String(format: "%d:%02d", total / 60, total % 60)
    }
}
