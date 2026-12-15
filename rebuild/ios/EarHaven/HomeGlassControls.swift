import SwiftUI
import UIKit

enum EditorialHomeColors {
    static let ink = Color(.sRGB, red: 11 / 255, green: 17 / 255, blue: 28 / 255)
    static let sky = Color(.sRGB, red: 31 / 255, green: 47 / 255, blue: 68 / 255)
    static let cream = Color(.sRGB, red: 247 / 255, green: 236 / 255, blue: 221 / 255)
    static let gold = Color(.sRGB, red: 255 / 255, green: 212 / 255, blue: 154 / 255)
    static let lightFloatingTabInk = Color(.sRGB, red: 107 / 255, green: 66 / 255, blue: 29 / 255)
    static let soft = Color(.sRGB, red: 187 / 255, green: 184 / 255, blue: 184 / 255)
    static let rule = cream.opacity(0.13)
    static let chrome = Color(.sRGB, red: 24 / 255, green: 34 / 255, blue: 48 / 255)
}

private enum EditorialHomeKey: EnvironmentKey {
    static let defaultValue = false
}

private enum ActiveHomeTabKey: EnvironmentKey {
    static let defaultValue = true
}

private enum SystemFloatingLibraryTabKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    var editorialHome: Bool {
        get { self[EditorialHomeKey.self] }
        set { self[EditorialHomeKey.self] = newValue }
    }

    var activeHomeTab: Bool {
        get { self[ActiveHomeTabKey.self] }
        set { self[ActiveHomeTabKey.self] = newValue }
    }

    var systemFloatingLibraryTab: Bool {
        get { self[SystemFloatingLibraryTabKey.self] }
        set { self[SystemFloatingLibraryTabKey.self] = newValue }
    }
}

/// Readable home controls: an accent tint on the surface, not on the label.
struct HomeGlassButtonStyle: ButtonStyle {
    enum Emphasis { case primary, secondary, icon }

    var emphasis: Emphasis = .secondary
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.editorialHome) private var editorial
    private var glass = GlassOptions()

    init(_ emphasis: Emphasis = .secondary) { self.emphasis = emphasis }

    private var frost: Double { glass.frost.isFinite ? min(max(glass.frost, 0), 1) : 0 }
    private var edge: Double { glass.edge.isFinite ? min(max(glass.edge, 0), 1) : 0 }
    private var usesGlass: Bool { glass.active && contrast != .increased && frost > 0 }
    private var accent: Color { editorial ? EditorialHomeColors.gold : palette.accent(in: scheme) }
    private var editorialPrimary: Bool { editorial && emphasis == .primary }

    private var ink: Color {
        guard editorial else { return enabled ? Color.primary : Color.secondary }
        if editorialPrimary { return EditorialHomeColors.ink }
        return enabled ? EditorialHomeColors.cream : EditorialHomeColors.soft
    }

    func makeBody(configuration: Configuration) -> some View {
        let icon = emphasis == .icon
        let shape = RoundedRectangle(cornerRadius: icon ? 22 : min(20, style.radius), style: .continuous)
        let label = configuration.label
            .font(.subheadline.weight(emphasis == .primary ? .semibold : .medium))
            .foregroundStyle(ink)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, icon ? 0 : 14)
            .padding(.vertical, icon ? 0 : 8)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(shape)
        return decorate(label, in: shape)
            .opacity(!enabled ? 0.76 : configuration.isPressed ? 0.91 : 1)
    }

    @ViewBuilder
    private func decorate<Label: View>(_ label: Label, in shape: RoundedRectangle) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), usesGlass, !editorialPrimary {
            let tint = editorial
                ? EditorialHomeColors.chrome.opacity(0.78 + 0.14 * frost)
                : accent.opacity(emphasis == .primary ? 0.12 + 0.14 * frost : 0.08 * frost)
            label.glassEffect(
                Glass.regular
                    .tint(tint)
                    .interactive(enabled && !reduceMotion),
                in: shape
            )
            .overlay { rim(in: shape) }
        } else {
            fallback(label, in: shape)
        }
        #else
        fallback(label, in: shape)
        #endif
    }

    private func fallback<Label: View>(_ label: Label, in shape: RoundedRectangle) -> some View {
        label.background {
            let backing = editorial ? EditorialHomeColors.chrome : Color(uiColor: .secondarySystemBackground)
            ZStack {
                if editorialPrimary {
                    shape.fill(EditorialHomeColors.gold)
                    if usesGlass {
                        // Paired amber and dark ink remain solid under the edge light.
                        shape.fill(LinearGradient(colors: [.white.opacity(0.10 + 0.16 * frost), .clear],
                                                  startPoint: .topLeading, endPoint: .bottomTrailing))
                    }
                } else {
                    if usesGlass {
                        shape.fill(glass.material)
                        // Dark home glass stays legible even on a light system appearance.
                        shape.fill(backing.opacity(editorial ? 0.84 + 0.12 * frost : 0.58 + 0.28 * frost))
                    } else {
                        shape.fill(backing)
                    }
                    if contrast != .increased {
                        shape.fill(accent.opacity(emphasis == .primary ? 0.14 : 0.05))
                    }
                }
            }
        }
        .overlay { rim(in: shape) }
    }

    private func rim(in shape: RoundedRectangle) -> some View {
        let outline = contrast == .increased ? ink.opacity(0.62) : nil
        return shape.strokeBorder(
            LinearGradient(
                colors: [
                    outline ?? Color.white.opacity(usesGlass ? 0.14 + 0.46 * edge : 0.14),
                    outline ?? accent.opacity(emphasis == .primary ? 0.45 : 0.24)
                ],
                startPoint: .topLeading, endPoint: .bottomTrailing
            ),
            lineWidth: 1
        )
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// Keep the system TabView, tags, safe area and VoiceOver. Prefer the iOS 26 tab bar,
/// and give older systems a consistent material or opaque bar instead of restyling its items.
struct HomeGlassTabSurface: ViewModifier {
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.editorialHome) private var editorial
    @Environment(\.activeHomeTab) private var active
    @Environment(\.systemFloatingLibraryTab) private var systemFloatingLibraryTab
    private var glass = GlassOptions()

    @ViewBuilder
    func body(content: Content) -> some View {
        let translucent = glass.active && contrast != .increased && glass.frost.isFinite && glass.frost > 0
        if systemFloatingLibraryTab {
            // The regular iPad library uses native floating tab chrome. No
            // appearance override, bridge or custom tab accessibility.
            content
        } else if #available(iOS 26.0, *), translucent && !editorial {
            content
        } else {
            let frost = glass.frost.isFinite ? min(max(glass.frost, 0), 1) : 0
            let backing = editorial
                ? AnyShapeStyle(EditorialHomeColors.ink.opacity(translucent ? 0.88 + 0.08 * frost : 1))
                : (translucent ? AnyShapeStyle(glass.material) : AnyShapeStyle(Color(uiColor: .systemBackground)))
            content
                .toolbarBackground(backing, for: .tabBar)
                .toolbarBackground(.visible, for: .tabBar)
                .toolbarColorScheme(editorial ? .dark : nil, for: .tabBar)
                .background {
                    if #unavailable(iOS 26.0) {
                        LegacyHomeTabContrast(translucent: translucent, editorial: editorial, active: active)
                            .frame(width: 1, height: 1)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    }
                }
        }
    }
}

/// Use the actual legacy home bar, not a global appearance proxy. Explicit item
/// colors survive UIKit's material rendering where the default tint does not.
private struct LegacyHomeTabContrast: UIViewControllerRepresentable {
    // Keep this input to reconcile UIKit whenever the SwiftUI backing changes.
    let translucent: Bool
    let editorial: Bool
    let active: Bool

    func makeUIViewController(context: Context) -> Controller { Controller() }

    func updateUIViewController(_ controller: Controller, context: Context) {
        controller.editorial = editorial
        controller.active = active
        controller.scheduleTint()
    }

    final class Controller: UIViewController {
        private static let inactiveTint = UIColor { traits in
            if traits.accessibilityContrast == .high {
                return UIColor.label.resolvedColor(with: traits)
            }
            let gray: CGFloat = traits.userInterfaceStyle == .dark ? 0.82 : 0.30
            return UIColor(red: gray, green: gray, blue: gray, alpha: 1)
        }

        private static let editorialTint = UIColor(red: 187 / 255, green: 184 / 255, blue: 184 / 255, alpha: 1)
        var editorial = false
        var active = false
        private var pending = false

        private final class Anchor: UIView {
            weak var owner: Controller?

            override func didMoveToWindow() {
                super.didMoveToWindow()
                if window != nil { owner?.scheduleTint() }
            }
        }

        override func loadView() {
            let anchor = Anchor(frame: .zero)
            anchor.owner = self
            anchor.isUserInteractionEnabled = false
            anchor.accessibilityElementsHidden = true
            view = anchor
        }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            scheduleTint()
        }

        func scheduleTint() {
            // SwiftUI applies toolbarBackground in its view update. Follow that
            // update once, without observing every layout or altering navigation.
            guard !pending else { return }
            pending = true
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.pending = false
                self.updateTint()
            }
        }

        private func owningTabBar() -> UITabBar? {
            guard let anchor = viewIfLoaded, let window = anchor.window else { return nil }
            func eligible(_ bar: UITabBar) -> Bool {
                bar.window === window && bar.items?.count == 3 && !bar.isHidden
            }
            if let bar = tabBarController?.tabBar, eligible(bar) { return bar }

            // SwiftUI can host the embedded controller outside the tab
            // controller chain. Scope fallback to direct siblings along this
            // screen's ancestors, never other windows or unrelated descendants.
            var ancestor = anchor.superview
            while let container = ancestor, container !== window {
                let bars = container.subviews.compactMap { $0 as? UITabBar }.filter(eligible)
                if bars.count > 1 { return nil }
                if let bar = bars.first { return bar }
                ancestor = container.superview
            }
            return nil
        }

        private static func normalStates(_ appearance: UITabBarAppearance) -> [UITabBarItemStateAppearance] {
            [appearance.stackedLayoutAppearance.normal, appearance.inlineLayoutAppearance.normal,
             appearance.compactInlineLayoutAppearance.normal]
        }

        private func adjusting(_ appearance: UITabBarAppearance?) -> UITabBarAppearance? {
            let tint = editorial ? Self.editorialTint : Self.inactiveTint
            guard let appearance,
                  Self.normalStates(appearance).contains(where: {
                      $0.iconColor != tint ||
                          ($0.titleTextAttributes[.foregroundColor] as? UIColor) != tint
                  }),
                  let copy = appearance.copy() as? UITabBarAppearance else { return nil }

            for state in Self.normalStates(copy) {
                state.iconColor = tint
                state.titleTextAttributes[.foregroundColor] = tint
            }
            return copy
        }

        private func updateTint() {
            guard active else { return }
            guard let bar = owningTabBar() else { return }
            // Copy live styles and leave material, shadow, fonts, selection and
            // inherited scroll-edge styles alone.
            if let appearance = adjusting(bar.standardAppearance) { bar.standardAppearance = appearance }
            if let appearance = adjusting(bar.scrollEdgeAppearance) { bar.scrollEdgeAppearance = appearance }

            // An item's optional style can take precedence over the bar's.
            for item in bar.items ?? [] {
                if let appearance = adjusting(item.standardAppearance) { item.standardAppearance = appearance }
                if let appearance = adjusting(item.scrollEdgeAppearance) { item.scrollEdgeAppearance = appearance }
            }
        }
    }
}
