import SwiftUI

/// The gallery only switches host-provided PlayerLayout values. It never loads media or packages.
@MainActor
struct BuiltInExtensionsLink: View {
    private let apply: (PlayerLayout) -> Void
    @State private var showingGallery = false

    init(apply: @escaping (PlayerLayout) -> Void) { self.apply = apply }

    var body: some View {
        Button { showingGallery = true } label: {
            HStack(spacing: 10) {
                Label("extensionGallery.title", systemImage: "square.grid.2x2")
                    .font(.headline)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Image(systemName: "chevron.forward").foregroundStyle(.secondary).accessibilityHidden(true)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .surface()
        .accessibilityIdentifier("extensionGallery.open")
        .sheet(isPresented: $showingGallery) {
            BuiltInExtensionsGallery(apply: apply)
        }
    }
}

@MainActor
private struct BuiltInExtensionsGallery: View {
    private enum Route: Hashable {
        case detail(PlayerLayout)
        case restore(disabling: PlayerLayout?)
        case moonlitCove
    }

    let apply: (PlayerLayout) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    // Observe the same setting as the player; writes still go through its existing host action.
    @AppStorage(PlayerLayout.preferenceKey) private var storedLayout = PlayerLayout.immersive.rawValue
    @State private var path: [Route] = []

    init(apply: @escaping (PlayerLayout) -> Void) { self.apply = apply }

    private var applied: PlayerLayout { PlayerLayout.saved(storedLayout) }

    var body: some View {
        NavigationStack(path: $path) {
            directoryScreen.navigationDestination(for: Route.self) { destination($0) }
        }
    }

    private var directoryScreen: some View {
        GalleryPage(title: "extensionGallery.title", close: { dismiss() }) {
            Text("extensionGallery.intro")
                .font(.subheadline)
                .foregroundStyle(Color.primary.opacity(0.78))
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)

            ForEach(PlayerLayout.allCases, id: \.self) { layout in
                directoryCard(for: layout)
            }

            if applied != .immersive {
                NavigationLink(value: Route.restore(disabling: nil)) {
                    Text("playerLayout.reset").frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(HomeGlassButtonStyle())
                .accessibilityIdentifier("extensionGallery.reset")
            }

            themeEntry
        }
    }

    private var themeEntry: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("builtinTheme.section")
                .font(.system(.title3, design: .serif, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
            NavigationLink(value: Route.moonlitCove) {
                HStack(spacing: 12) {
                    if typeSize < .xxxLarge {
                        Image(systemName: "moon.stars.fill")
                            .font(.system(size: 19))
                            .foregroundStyle(EditorialHomeColors.gold)
                            .frame(width: 40, height: 40)
                            .background(EditorialHomeColors.sky, in: Circle())
                            .accessibilityHidden(true)
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Text("builtinTheme.moonlitCove")
                            .font(.headline)
                            .fixedSize(horizontal: false, vertical: true)
                        Text("builtinTheme.previewLabel").font(.caption)
                            .foregroundStyle(Color.primary.opacity(0.78))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 4)
                    if typeSize < .xxxLarge {
                        Image(systemName: "chevron.forward")
                            .foregroundStyle(Color.primary.opacity(0.78))
                            .accessibilityHidden(true)
                    }
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
                .surface()
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("builtinTheme.open")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func directoryCard(for layout: PlayerLayout) -> some View {
        NavigationLink(value: Route.detail(layout)) {
            GalleryDirectoryCard(layout: layout, active: applied == layout)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("extensionGallery.layout.\(layout.rawValue)")
    }

    @ViewBuilder
    private func destination(_ route: Route) -> some View {
        switch route {
        case .detail(let layout): detailScreen(layout)
        case .restore(let disabling): restoreScreen(disabling: disabling)
        case .moonlitCove:
            GalleryPage(title: "builtinTheme.moonlitCove", close: { dismiss() }) {
                MoonlitCovePreview()
            }
        }
    }

    private func detailScreen(_ layout: PlayerLayout) -> some View {
        GalleryPage(title: layout.title, close: { dismiss() }) {
            GalleryLayoutStatus(layout: layout, applied: applied).surface()
            GalleryExample(layout: layout).surface()
            Button {
                if layout != applied { apply(layout) }
            } label: {
                Text("playerLayout.apply").frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.borderedProminent)
            .disabled(layout == applied)
            .accessibilityIdentifier("extensionGallery.apply")

            if applied == layout && layout != .immersive {
                NavigationLink(value: Route.restore(disabling: layout)) {
                    Text("extensionGallery.disable").frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(HomeGlassButtonStyle())
                .accessibilityIdentifier("extensionGallery.disable")
            }
        }
    }

    private func restoreScreen(disabling: PlayerLayout?) -> some View {
        let action: LocalizedStringKey = disabling == nil ? "playerLayout.reset" : "extensionGallery.disable"
        return GalleryPage(title: action, close: { dismiss() }) {
            Text("extensionGallery.restoreHelp").frame(maxWidth: .infinity, alignment: .leading)
            GalleryExample(layout: .immersive).surface()
            Button {
                guard applied != .immersive, disabling == nil || disabling == applied else { return }
                apply(.immersive)
                path.removeAll()
            } label: {
                Text(action).frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.borderedProminent)
            .disabled(applied == .immersive || (disabling != nil && disabling != applied))
            .accessibilityIdentifier("extensionGallery.confirmDefault")

            Button {
                if !path.isEmpty { path.removeLast() }
            } label: {
                Text("action.cancel").frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(HomeGlassButtonStyle())
            .accessibilityIdentifier("extensionGallery.cancelDefault")
        }
    }
}

private struct GalleryPage<Content: View>: View {
    let title: LocalizedStringKey
    let close: () -> Void
    let content: Content

    init(title: LocalizedStringKey, close: @escaping () -> Void, @ViewBuilder content: () -> Content) {
        self.title = title
        self.close = close
        self.content = content()
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                Text(title)
                    .font(.system(.title, design: .serif, weight: .semibold))
                    .padding(.horizontal, 2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityAddTraits(.isHeader)
                    .fixedSize(horizontal: false, vertical: true)
                content
            }
            .frame(maxWidth: 580)
            .padding(18)
            .frame(maxWidth: .infinity)
        }
        .background { ThemeBackdrop().ignoresSafeArea() }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button(action: close) {
                    Image(systemName: "xmark").frame(minWidth: 44, minHeight: 44)
                }
                .accessibilityLabel("extensionGallery.close")
                .accessibilityIdentifier("extensionGallery.close")
            }
        }
    }
}

/// Only the directory uses a thumbnail. The player, preview routes and preferences stay separate.
private struct GalleryDirectoryCard: View {
    let layout: PlayerLayout
    let active: Bool
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var typeSize

    private var ink: Color { active ? EditorialHomeColors.cream : .primary }
    private var note: Color { ink.opacity(contrast == .increased ? 1 : 0.78) }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: style.radius, style: .continuous)
        let showDetail = typeSize < .xxxLarge
        let label = HStack(spacing: 12) {
            if showDetail {
                GalleryLayoutThumbnail(layout: layout)
            }
            VStack(alignment: .leading, spacing: 5) {
                Text(layout.title).font(.headline).foregroundStyle(ink)
                    .fixedSize(horizontal: false, vertical: true)
                Text(layout.detail).font(.subheadline).foregroundStyle(note)
                    .fixedSize(horizontal: false, vertical: true)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        builtIn
                        status
                    }
                    .fixedSize(horizontal: true, vertical: false)
                    VStack(alignment: .leading, spacing: 4) {
                        builtIn
                        status
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if showDetail {
                Image(systemName: "chevron.forward")
                    .font(.caption.weight(.semibold)).foregroundStyle(note).accessibilityHidden(true)
            }
        }
        .frame(minHeight: 44)
        .accessibilityElement(children: .combine)
        return Group {
            if active {
                // A solid ground keeps the selected layout legible even at minimum frost.
                let end = style == .minimal || contrast == .increased
                    ? EditorialHomeColors.ink : palette.accent(in: .light, smallLabel: true)
                label.padding(14)
                    .background(LinearGradient(colors: [EditorialHomeColors.ink, end],
                                               startPoint: .topLeading, endPoint: .bottomTrailing), in: shape)
            } else if contrast == .increased {
                label.padding(14)
                    .background(Color(uiColor: .secondarySystemGroupedBackground), in: shape)
            } else {
                label.surface()
            }
        }
        .overlay {
            if active {
                shape.strokeBorder(scheme == .dark ? EditorialHomeColors.gold : EditorialHomeColors.ink,
                                   lineWidth: contrast == .increased ? 2 : 1)
                    .accessibilityHidden(true)
                    .allowsHitTesting(false)
            }
        }
        .contentShape(shape)
    }

    private var builtIn: some View {
        Text("extensionGallery.builtIn")
            .font(.caption).foregroundStyle(note)
            .fixedSize(horizontal: false, vertical: true)
    }

    private var status: some View {
        HStack(spacing: 4) {
            if active {
                Image(systemName: "checkmark").accessibilityHidden(true)
            }
            Text(active ? LocalizedStringKey("extensionGallery.applied") : "extensionGallery.inactive")
                .fixedSize(horizontal: false, vertical: true)
        }
        .font(.caption.weight(active ? .semibold : .regular))
        .foregroundStyle(active ? EditorialHomeColors.ink : note)
        .padding(.horizontal, active ? 8 : 0)
        .padding(.vertical, 3)
        .background {
            if active {
                RoundedRectangle(cornerRadius: 9, style: .continuous).fill(EditorialHomeColors.gold)
            }
        }
    }
}

/// A bundled still, never a media request. The overlay cannot enlarge the layout.
private struct GalleryArtwork: View {
    var body: some View {
        EditorialHomeColors.sky
            .overlay(alignment: .trailing) { Image("EditorialDusk").resizable().scaledToFill() }
            .clipped()
            .accessibilityHidden(true)
            .allowsHitTesting(false)
    }
}

/// Decorative player miniatures. No live media or separate controls.
private struct GalleryLayoutThumbnail: View {
    let layout: PlayerLayout

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        VStack(alignment: .leading, spacing: 6) {
            switch layout {
            case .immersive:
                GalleryArtwork().frame(height: 42)
                line(31).padding(.leading, 8)
            case .compact:
                HStack(spacing: 5) {
                    GalleryArtwork().frame(width: 23, height: 23)
                        .clipShape(RoundedRectangle(cornerRadius: 4))
                    VStack(alignment: .leading, spacing: 4) {
                        line(22)
                        line(14)
                    }
                }
                .padding(.leading, 8)
                .padding(.bottom, 4)
            case .lyricsFirst:
                VStack(alignment: .leading, spacing: 5) {
                    line(36)
                    Capsule().fill(EditorialHomeColors.gold).frame(width: 48, height: 4)
                    line(39)
                    line(28)
                }
                .padding(.leading, 8)
                .padding(.bottom, 7)
            }
            VStack(spacing: 5) {
                Capsule().fill(EditorialHomeColors.cream.opacity(0.45)).frame(height: 2)
                    .overlay(alignment: .leading) {
                        Capsule().fill(EditorialHomeColors.gold).frame(width: 18)
                    }
                HStack(spacing: 7) {
                    Image(systemName: "backward.end.fill")
                    Image(systemName: "play.circle.fill")
                        .font(.system(size: 13)).foregroundStyle(EditorialHomeColors.gold)
                    Image(systemName: "forward.end.fill")
                }
                .font(.system(size: 6))
                .foregroundStyle(EditorialHomeColors.cream)
            }
            .padding(.horizontal, 8)
        }
        .frame(width: 68, height: 88, alignment: layout == .immersive ? .top : .center)
        .background(LinearGradient(colors: [EditorialHomeColors.sky, EditorialHomeColors.ink],
                                   startPoint: .top, endPoint: .bottom))
        .clipShape(shape)
        .overlay { shape.strokeBorder(Color.white.opacity(0.24), lineWidth: 1) }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
    }

    private func line(_ width: CGFloat) -> some View {
        Capsule().fill(EditorialHomeColors.cream.opacity(0.78)).frame(width: width, height: 2)
    }
}

private struct GalleryLayoutStatus: View {
    let layout: PlayerLayout
    let applied: PlayerLayout
    private var active: Bool { layout == applied }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(layout.title).font(.headline).fixedSize(horizontal: false, vertical: true)
            Text(layout.detail).font(.subheadline).foregroundStyle(Color.primary.opacity(0.78))
                .fixedSize(horizontal: false, vertical: true)
            Text("extensionGallery.builtIn").font(.caption.weight(.semibold))
            Label(active ? LocalizedStringKey("extensionGallery.applied") : "extensionGallery.inactive",
                  systemImage: active ? "checkmark.circle.fill" : "circle")
                .font(.caption)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

private enum GalleryMedium: String, CaseIterable {
    case audio, video

    var title: LocalizedStringKey {
        self == .audio ? "extensionGallery.audio" : "extensionGallery.video"
    }

    var symbol: String { self == .audio ? "music.note" : "film" }
}

private struct GalleryExample: View {
    let layout: PlayerLayout
    @State private var medium = GalleryMedium.audio

    init(layout: PlayerLayout) { self.layout = layout }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Picker("extensionGallery.example", selection: $medium) {
                ForEach(GalleryMedium.allCases, id: \.self) { value in
                    Text(value.title).tag(value)
                }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("extensionGallery.example")
            GalleryIllustration(layout: layout, medium: medium)
                .accessibilityHidden(true)
            Text("extensionGallery.illustrative")
                .font(.caption)
                .foregroundStyle(Color.primary.opacity(0.78))
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// Diagram, not a miniature player: all transport shapes are decorative.
private struct GalleryIllustration: View {
    let layout: PlayerLayout
    let medium: GalleryMedium

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            switch layout {
            case .immersive:
                art(height: 88)
                heading
                controls
            case .compact:
                HStack(spacing: 10) {
                    art(height: 38).frame(width: medium == .audio ? 38 : 64)
                    heading
                }
                controls
            case .lyricsFirst:
                VStack(alignment: .leading, spacing: 6) {
                    Capsule().fill(Color.primary.opacity(0.24)).frame(width: 100, height: 4)
                    Capsule().fill(Color.accentColor.opacity(0.68)).frame(width: 132, height: 6)
                    Capsule().fill(Color.primary.opacity(0.24)).frame(width: 84, height: 4)
                }
                art(height: 48)
                controls
            }
        }
        .padding(14)
        .frame(maxWidth: 360)
        .frame(maxWidth: .infinity)
        .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 16))
    }

    private var heading: some View {
        VStack(alignment: .leading, spacing: 5) {
            Capsule().fill(Color.primary.opacity(0.45)).frame(maxWidth: 88).frame(height: 5)
            Capsule().fill(Color.primary.opacity(0.21)).frame(maxWidth: 54).frame(height: 4)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func art(height: CGFloat) -> some View {
        GalleryArtwork()
            .frame(height: height)
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay {
                Image(systemName: medium.symbol).font(.system(size: min(20, height * 0.4)))
                    .foregroundStyle(EditorialHomeColors.gold)
                    .padding(6)
                    .background(EditorialHomeColors.ink, in: Circle())
            }
    }

    private var controls: some View {
        VStack(spacing: 8) {
            Capsule().fill(Color.accentColor.opacity(0.62)).frame(height: 3)
            HStack(spacing: 16) {
                Image(systemName: "backward.end.fill")
                Image(systemName: "play.fill").padding(8)
                    .background(Color.accentColor.opacity(0.22), in: Circle())
                Image(systemName: "forward.end.fill")
            }
            .font(.system(size: 10, weight: .semibold))
            .foregroundStyle(.secondary)
        }
    }
}
