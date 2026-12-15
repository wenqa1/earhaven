import SwiftUI
import UIKit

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
    private var glass = GlassOptions()

    init(_ emphasis: Emphasis = .secondary) { self.emphasis = emphasis }

    private var frost: Double { glass.frost.isFinite ? min(max(glass.frost, 0), 1) : 0 }
    private var edge: Double { glass.edge.isFinite ? min(max(glass.edge, 0), 1) : 0 }
    private var usesGlass: Bool { glass.active && contrast != .increased && frost > 0 }
    private var accent: Color { palette.accent(in: scheme) }

    func makeBody(configuration: Configuration) -> some View {
        let icon = emphasis == .icon
        let shape = RoundedRectangle(cornerRadius: icon ? 22 : min(20, style.radius), style: .continuous)
        let label = configuration.label
            .font(.subheadline.weight(emphasis == .primary ? .semibold : .medium))
            .foregroundStyle(enabled ? Color.primary : Color.secondary)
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
        if #available(iOS 26.0, *), usesGlass {
            label.glassEffect(
                Glass.regular
                    .tint(accent.opacity(emphasis == .primary ? 0.12 + 0.14 * frost : 0.08 * frost))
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
            let backing = Color(uiColor: .secondarySystemBackground)
            ZStack {
                if usesGlass {
                    shape.fill(glass.material)
                    // Keep contrast predictable above the scrolling artwork.
                    shape.fill(backing.opacity(0.58 + 0.28 * frost))
                } else {
                    shape.fill(backing)
                }
                if contrast != .increased {
                    shape.fill(accent.opacity(emphasis == .primary ? 0.14 : 0.05))
                }
            }
        }
        .overlay { rim(in: shape) }
    }

    private func rim(in shape: RoundedRectangle) -> some View {
        let outline = contrast == .increased ? Color.primary.opacity(0.62) : nil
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
    private var glass = GlassOptions()

    @ViewBuilder
    func body(content: Content) -> some View {
        let translucent = glass.active && contrast != .increased && glass.frost.isFinite && glass.frost > 0
        if #available(iOS 26.0, *), translucent {
            content
        } else {
            let backing = translucent ? AnyShapeStyle(glass.material) : AnyShapeStyle(Color(uiColor: .systemBackground))
            content
                .toolbarBackground(backing, for: .tabBar)
                .toolbarBackground(.visible, for: .tabBar)
                .background {
                    if #unavailable(iOS 26.0) {
                        LegacyHomeTabContrast()
                            .frame(width: 0, height: 0)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    }
                }
        }
    }
}

/// Adjust only the native tab bar that contains this screen. A global appearance
/// proxy would also affect tab bars EarHaven does not own.
private struct LegacyHomeTabContrast: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> Controller { Controller() }

    func updateUIViewController(_ controller: Controller, context: Context) {
        controller.updateTint()
    }

    final class Controller: UIViewController {
        private static let inactiveTint = UIColor { traits in
            if traits.accessibilityContrast == .high {
                return UIColor.label.resolvedColor(with: traits)
            }
            let gray: CGFloat = traits.userInterfaceStyle == .dark ? 0.82 : 0.30
            return UIColor(red: gray, green: gray, blue: gray, alpha: 1)
        }

        override func loadView() {
            let anchor = UIView(frame: .zero)
            anchor.isUserInteractionEnabled = false
            anchor.accessibilityElementsHidden = true
            view = anchor
        }

        override func didMove(toParent parent: UIViewController?) {
            super.didMove(toParent: parent)
            if parent != nil { updateTint() }
        }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            updateTint()
        }

        func updateTint() {
            guard let bar = tabBarController?.tabBar,
                  bar.unselectedItemTintColor != Self.inactiveTint else { return }
            // Leave selected tint and both standard/scroll-edge backgrounds alone.
            bar.unselectedItemTintColor = Self.inactiveTint
        }
    }
}
