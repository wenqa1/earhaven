import Foundation
import SwiftUI

enum Palette: String, CaseIterable {
    case pine, tide, amber, iris, graphite, coral

    var title: LocalizedStringKey {
        switch self {
        case .pine: return "palette.pine"
        case .tide: return "palette.tide"
        case .amber: return "palette.amber"
        case .iris: return "palette.iris"
        case .graphite: return "palette.graphite"
        case .coral: return "palette.coral"
        }
    }

    func accent(in scheme: ColorScheme, smallLabel: Bool = false) -> Color {
        let rgb: Int
        switch self {
        case .pine: rgb = 0x54765F
        case .tide: rgb = 0x356D8C
        case .amber: rgb = 0xA56B3D
        case .iris: rgb = 0x795F9D
        case .graphite: rgb = 0x59616B
        case .coral: rgb = 0xAA514B
        }

        func channel(_ value: Int) -> Double {
            let intensity = Double(value & 0xFF) / 255
            // Small labels need stronger ink on tinted backgrounds and the system tab material.
            if smallLabel { return scheme == .dark ? 0.70 + 0.30 * intensity : 0.60 * intensity }
            return scheme == .dark ? 0.44 + 0.56 * intensity : intensity
        }
        return Color(red: channel(rgb >> 16), green: channel(rgb >> 8), blue: channel(rgb))
    }
}

enum ThemeStyle: String, CaseIterable {
    case mist, recordRoom, minimal

    var title: LocalizedStringKey {
        switch self {
        case .mist: return "style.mist"
        case .recordRoom: return "style.recordRoom"
        case .minimal: return "style.minimal"
        }
    }

    var radius: CGFloat {
        switch self {
        case .mist: return 24
        case .recordRoom: return 18
        case .minimal: return 10
        }
    }
}

/// Only the three glass controls belong to the reset action. System accessibility
/// overrides presentation without rewriting the user's preferences.
struct GlassOptions: DynamicProperty {
    @AppStorage("appearance.glass") var enabled = true
    @AppStorage("appearance.frost") var frost = 0.60
    @AppStorage("appearance.edge") var edge = 0.45
    @Environment(\.accessibilityReduceTransparency) var reduced

    var active: Bool { enabled && !reduced }

    func reset() {
        enabled = true
        frost = 0.60
        edge = 0.45
    }

    // SwiftUI exposes material densities rather than an arbitrary blur radius.
    var material: Material {
        switch frost {
        case ..<0.25: return .ultraThin
        case ..<0.45: return .thin
        case ..<0.70: return .regular
        case ..<0.90: return .thick
        default: return .ultraThick
        }
    }
}

private struct EditorialAppearanceKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    var editorialAppearance: Bool {
        get { self[EditorialAppearanceKey.self] }
        set { self[EditorialAppearanceKey.self] = newValue }
    }
}

private enum AppearancePaper {
    static func canvas(in scheme: ColorScheme) -> Color {
        scheme == .dark ? EditorialHomeColors.ink : Color(red: 0.96, green: 0.94, blue: 0.91)
    }

    static func panel(in scheme: ColorScheme) -> Color {
        scheme == .dark ? EditorialHomeColors.chrome : Color(red: 0.99, green: 0.97, blue: 0.94)
    }
}

struct AppearanceSheet: View {
    let playerLayout: PlayerLayout
    let applyPlayerLayout: (PlayerLayout) -> Void
    let previewPlayerLayout: ((PlayerLayout) -> Void)?

    @Environment(\.colorScheme) private var scheme
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.colorSchemeContrast) private var contrast
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @AppStorage("appearance.language") private var language: InterfaceLanguage = .system
    @Environment(\.horizontalSizeClass) private var sizeClass
    private var glass = GlassOptions()

    init(playerLayout: PlayerLayout, applyPlayerLayout: @escaping (PlayerLayout) -> Void,
         previewPlayerLayout: ((PlayerLayout) -> Void)?) {
        self.playerLayout = playerLayout
        self.applyPlayerLayout = applyPlayerLayout
        self.previewPlayerLayout = previewPlayerLayout
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    overview
                    choices
                    glassControls

                    let stacked = dynamicTypeSize >= .xxLarge
                    let layout = stacked
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
                        : AnyLayout(HStackLayout(spacing: 4))
                    layout {
                        Text("settings.language")
                        if !stacked { Spacer(minLength: 4) }
                        Picker("settings.language", selection: $language) {
                            ForEach(InterfaceLanguage.allCases, id: \.self) { choice in
                                if let name = choice.autonym {
                                    Text(verbatim: name).tag(choice)
                                } else {
                                    Text("settings.system").tag(choice)
                                }
                            }
                        }
                        .labelsHidden()
                        .tint(Color.primary)
                        .pickerStyle(.menu)
                    }
                    .surface()

                    ListeningGainButton().frame(maxWidth: .infinity, alignment: .leading).surface()

                    NavigationLink {
                        PortableBackupReviewScreen()
                    } label: {
                        HStack(spacing: 10) {
                            Image(systemName: "doc.text.magnifyingglass").accessibilityHidden(true)
                            Text("backupPreview.title")
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.forward")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .accessibilityHidden(true)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("backupPreview.open")
                    .surface()

                    BuiltInExtensionsLink(apply: applyPlayerLayout)

                    PlayerLayoutSettingsSection(applied: playerLayout, apply: applyPlayerLayout,
                                                previewOnPlayer: previewPlayerLayout)
                }
                .frame(maxWidth: 580)
                .padding(.horizontal, 22)
                .padding(.vertical, 16)
                .frame(maxWidth: .infinity)
            }
            .background(ThemeBackdrop())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    // Keep title localization live while the sheet remains presented.
                    Text("settings.title")
                        .font(.system(.headline, design: .serif).weight(.semibold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.72)
                        .accessibilityAddTraits(.isHeader)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("action.done") { dismiss() }
                        .foregroundStyle(Color.primary)
                }
            }
        }
        .tint(palette.accent(in: scheme))
        .environment(\.editorialAppearance, true)
        .onAppear {
            #if DEBUG && targetEnvironment(simulator)
            let directory = FileManager.default.temporaryDirectory
            if ProcessInfo.processInfo.arguments.contains("--earhaven-appearance-proof"),
               FileManager.default.fileExists(atPath: directory.appendingPathComponent("eh-appearance-opt-in").path) {
                let code = "\(style.rawValue) \(palette.rawValue) \(scheme == .dark ? "dark" : "light")\n"
                try? code.write(
                    to: directory.appendingPathComponent("eh-appearance-mounted"),
                    atomically: true, encoding: .utf8
                )
            }
            #endif
        }
    }

    private var overview: some View {
        // The caption owns its width. At large sizes, give it the whole cover
        // instead of shrinking the type or letting it overlap the photograph.
        let fade: CGFloat = dynamicTypeSize >= .xxLarge ? 0 : 84
        let backing = EditorialHomeColors.ink.opacity(glass.reduced || contrast == .increased ? 1 : 0.92)
        let shape = RoundedRectangle(cornerRadius: style.radius, style: .continuous)
        return VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 9) {
                if !dynamicTypeSize.isAccessibilitySize {
                    Capsule().fill(EditorialHomeColors.gold).frame(width: 24, height: 2)
                }
                Text(palette.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(EditorialHomeColors.gold)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Text(style.title)
                .font(.system(.title, design: .serif, weight: .semibold))
                .foregroundStyle(EditorialHomeColors.cream)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 16)
        .frame(minHeight: 112, alignment: .leading)
        .padding(.trailing, fade)
        .background {
            HStack(spacing: 0) {
                backing
                LinearGradient(colors: [backing, .clear], startPoint: .leading, endPoint: .trailing)
                    .frame(width: fade)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            EditorialHomeColors.ink
            if fade > 0 {
                ThemeJacket(style: style, accent: palette.accent(in: .dark))
                    .accessibilityHidden(true)
            }
        }
        .clipShape(shape)
        .overlay {
            shape.strokeBorder(EditorialHomeColors.cream.opacity(contrast == .increased ? 0.65 : 0.18), lineWidth: 1)
                .allowsHitTesting(false)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("appearance.selection")
    }

    private var sectionRule: some View {
        Rectangle().fill(Color.primary.opacity(contrast == .increased ? 0.32 : 0.15))
            .frame(height: 1)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private func columns(_ count: Int) -> [GridItem] {
        Array(repeating: GridItem(.flexible(minimum: 0), spacing: 10, alignment: .top), count: count)
    }

    private var choices: some View {
        let stacked = dynamicTypeSize >= .xxLarge
        let paletteCount = stacked ? 1 : (sizeClass == .regular ? 3 : 2)
        return VStack(alignment: .leading, spacing: 12) {
            choiceTitle("settings.style")
            LazyVGrid(columns: columns(stacked ? 1 : 3), spacing: 10) {
                ForEach(ThemeStyle.allCases, id: \.self) { option in
                    styleChoice(option, stacked: stacked)
                }
            }
            choiceTitle("settings.palette").padding(.top, 6)
            LazyVGrid(columns: columns(paletteCount), spacing: 8) {
                ForEach(Palette.allCases, id: \.self) { option in
                    paletteChoice(option)
                }
            }
        }
    }

    private func choiceTitle(_ title: LocalizedStringKey) -> some View {
        Text(title)
            .font(.system(.title3, design: .serif, weight: .semibold))
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
    }

    private func styleChoice(_ option: ThemeStyle, stacked: Bool) -> some View {
        let selected = style == option
        let layout = stacked
            ? AnyLayout(HStackLayout(spacing: 12))
            : AnyLayout(VStackLayout(alignment: .leading, spacing: 7))
        return Button { style = option } label: {
            layout {
                StyleSwatch(style: option, accent: palette.accent(in: scheme), selected: selected)
                    .frame(width: stacked ? 82 : nil)
                Text(option.title)
                    .font(.subheadline.weight(selected ? .bold : .medium))
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(option.title))
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("appearance.style.\(option.rawValue)")
    }

    private func paletteChoice(_ option: Palette) -> some View {
        let selected = palette == option
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        let border = selected ? Color.primary : Color.primary.opacity(contrast == .increased ? 0.54 : 0.14)
        return Button { palette = option } label: {
            HStack(spacing: 9) {
                PaletteSample(option: option, selected: selected)
                Text(option.title)
                    .font(.subheadline.weight(selected ? .semibold : .regular))
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .background {
                shape.fill(AppearancePaper.panel(in: scheme))
                if selected { shape.fill(option.accent(in: scheme).opacity(0.13)) }
            }
            .overlay { shape.strokeBorder(border, lineWidth: selected ? 2 : 1) }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(option.title))
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("appearance.palette.\(option.rawValue)")
    }

    private var glassControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            sectionRule
            Toggle("settings.glass", isOn: glass.$enabled)
                .font(.system(.title3, design: .serif, weight: .semibold))
                .disabled(glass.reduced)
            if glass.reduced {
                Text("settings.accessibility").font(.footnote).foregroundColor(.secondary)
            }
            if dynamicTypeSize < .xxLarge && !glass.reduced && contrast != .increased {
                GlassFinishSample(style: style, accent: palette.accent(in: .dark))
            }
            Group {
                amount("settings.frost", value: glass.$frost)
                amount("settings.edge", value: glass.$edge)
            }
            .disabled(!glass.active)
            Button("settings.reset") { glass.reset() }
                .foregroundStyle(Color.primary)
                .frame(minHeight: 44, alignment: .leading)
        }
    }

    private func amount(_ title: LocalizedStringKey, value: Binding<Double>) -> some View {
        let percentage = Text(value.wrappedValue, format: .percent.precision(.fractionLength(0)))
        let stacked = dynamicTypeSize.isAccessibilitySize
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(spacing: 8))
        return VStack(alignment: .leading, spacing: 4) {
            layout {
                Text(title).fixedSize(horizontal: false, vertical: true)
                if !stacked { Spacer(minLength: 0) }
                percentage.monospacedDigit().fontWeight(.medium)
            }
            .accessibilityHidden(true)
            Slider(value: value, in: 0...1, step: 0.05)
                .frame(minHeight: 44)
                .accessibilityLabel(Text(title))
                .accessibilityValue(percentage)
        }
    }
}

/// Decorative live specimen. It uses Surface's real material and rim and never
/// reads the person's library or adds a control to the settings sheet.
private struct GlassFinishSample: View {
    let style: ThemeStyle
    let accent: Color

    var body: some View {
        GeometryReader { geometry in
            let w = geometry.size.width
            let h = geometry.size.height
            ZStack {
                EditorialHomeColors.ink
                Path { path in
                    path.move(to: CGPoint(x: 0, y: h * 0.82))
                    path.addCurve(to: CGPoint(x: w * 0.48, y: h * 0.42),
                                  control1: CGPoint(x: w * 0.20, y: h * 0.97),
                                  control2: CGPoint(x: w * 0.23, y: h * 0.08))
                    path.addCurve(to: CGPoint(x: w, y: h * 0.16),
                                  control1: CGPoint(x: w * 0.67, y: h * 0.73),
                                  control2: CGPoint(x: w * 0.79, y: h * 0.52))
                    path.addLine(to: CGPoint(x: w, y: h))
                    path.addLine(to: CGPoint(x: 0, y: h))
                    path.closeSubpath()
                }
                .fill(LinearGradient(colors: [accent.opacity(0.42), accent, accent.opacity(0.62)],
                                     startPoint: .topLeading, endPoint: .bottomTrailing))
                Color.clear.frame(height: 10).surface().frame(width: w * 0.68)
            }
        }
        .frame(height: 64)
        .clipShape(RoundedRectangle(cornerRadius: min(style.radius, 16), style: .continuous))
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// A bundled illustration, never the user's last-played artwork. The ink
/// backing follows the measured caption, not a guessed percentage of the art.
private struct ThemeJacket: View {
    let style: ThemeStyle
    let accent: Color

    var body: some View {
        GeometryReader { frame in
            ZStack(alignment: .trailing) {
                Image("EditorialDusk")
                    .resizable()
                    .scaledToFill()
                    .frame(width: frame.size.width, height: frame.size.height)
                    .clipped()
                    .saturation(style == .minimal ? 0 : 1)
                accent.opacity(style == .minimal ? 0.08 : 0.17)
                if style == .recordRoom {
                    VinylMark(accent: accent)
                        .frame(width: 116, height: 116)
                        .offset(x: 9, y: 12)
                }
            }
            .frame(width: frame.size.width, height: frame.size.height)
            .clipped()
        }
    }
}

/// Pair the exact day and night tints rather than showing only the day value.
/// Keep the selected mark independent of accent contrast.
private struct PaletteSample: View {
    let option: Palette
    let selected: Bool

    var body: some View {
        HStack(spacing: 0) {
            option.accent(in: .light)
            option.accent(in: .dark)
        }
        .frame(width: 30, height: 30)
        .clipShape(Circle())
        .rotationEffect(.degrees(32))
        .overlay {
            if selected {
                Image(systemName: "checkmark")
                    .font(.system(size: 10, weight: .bold))
                    .foregroundStyle(Color.black)
                    .frame(width: 18, height: 18)
                    .background(Color.white, in: Circle())
            }
        }
        .accessibilityHidden(true)
    }
}

private struct VinylMark: View {
    let accent: Color

    var body: some View {
        ZStack {
            Circle().fill(Color(white: 0.10))
            ForEach(0..<4, id: \.self) { index in
                Circle().strokeBorder(.white.opacity(0.27), lineWidth: 1)
                    .scaleEffect(0.42 + CGFloat(index) * 0.16)
            }
            Circle().fill(accent).scaleEffect(0.32)
            Circle().fill(EditorialHomeColors.ink).scaleEffect(0.07)
        }
    }
}

/// Small, non-interactive composition showing what each layout actually changes.
private struct StyleSwatch: View {
    let style: ThemeStyle
    let accent: Color
    let selected: Bool
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    private var glass = GlassOptions()

    init(style: ThemeStyle, accent: Color, selected: Bool) {
        self.style = style
        self.accent = accent
        self.selected = selected
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: min(style.radius, 15), style: .continuous)
        let base = Color(uiColor: .secondarySystemGroupedBackground)
        let edge = glass.edge.isFinite ? min(max(glass.edge, 0), 1) : 0
        let border = selected ? Color.primary : Color.secondary.opacity(contrast == .increased ? 0.68 : 0.27)
        return ZStack(alignment: .topTrailing) {
            ZStack {
                shape.fill(base)
                switch style {
                case .mist:
                    LinearGradient(colors: [accent.opacity(0.60), accent.opacity(0.09), accent.opacity(0.36)],
                                   startPoint: .topLeading, endPoint: .bottomTrailing)
                    Group {
                        if glass.active && glass.frost > 0 && contrast != .increased {
                            Capsule().fill(glass.material)
                                .overlay { Capsule().strokeBorder(.white.opacity(edge), lineWidth: 1) }
                        } else {
                            Capsule().fill(base)
                        }
                    }
                    .frame(width: 47, height: 16)
                    .rotationEffect(.degrees(-12))
                    .offset(x: -9, y: 5)
                case .recordRoom:
                    LinearGradient(colors: [accent.opacity(0.68), accent.opacity(0.19)],
                                   startPoint: .bottomTrailing, endPoint: .topLeading)
                    VinylMark(accent: accent)
                        .frame(width: 38, height: 38)
                        .offset(x: -10)
                case .minimal:
                    shape.fill(accent.opacity(0.08))
                    VStack(alignment: .leading, spacing: 5) {
                        Capsule().fill(accent).frame(width: 36, height: 4)
                        Capsule().fill(Color.secondary.opacity(0.48)).frame(width: 22, height: 3)
                    }
                    .offset(x: -9, y: 4)
                }
            }
            .clipShape(shape)

            if selected {
                Image(systemName: "checkmark")
                    .font(.system(size: 10, weight: .bold))
                    .foregroundStyle(scheme == .dark ? Color.black : Color.white)
                    .frame(width: 20, height: 20)
                    .background(scheme == .dark ? Color.white : Color.black, in: Circle())
                    .padding(5)
            }
        }
        .overlay { shape.strokeBorder(border, lineWidth: selected ? 2 : 1) }
        .frame(height: 58)
        .accessibilityHidden(true)
    }
}

struct ThemeBackdrop: View {
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @Environment(\.colorScheme) private var scheme
    @Environment(\.editorialAppearance) private var editorial

    var body: some View {
        let accent = palette.accent(in: scheme)
        Group {
            if editorial {
                ZStack {
                    AppearancePaper.canvas(in: scheme)
                    if style != .minimal {
                        RadialGradient(colors: [accent.opacity(scheme == .dark ? 0.17 : 0.12), .clear],
                                       center: style == .recordRoom ? .topTrailing : .topLeading,
                                       startRadius: 8, endRadius: 390)
                    }
                }
            } else {
                regularBackdrop(accent)
            }
        }
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }

    private func regularBackdrop(_ accent: Color) -> some View {
        ZStack {
            Color(uiColor: .systemGroupedBackground)
            switch style {
            case .mist:
                LinearGradient(colors: [accent.opacity(0.26), accent.opacity(0.02), accent.opacity(0.12)],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
                RadialGradient(colors: [accent.opacity(0.22), .clear], center: .trailing,
                               startRadius: 0, endRadius: 260)
            case .recordRoom:
                LinearGradient(colors: [accent.opacity(0.30), accent.opacity(0.05)],
                               startPoint: .topTrailing, endPoint: .bottomLeading)
                ForEach(0..<5, id: \.self) { ring in
                    Circle().stroke(accent.opacity(0.10), lineWidth: 5)
                        .scaleEffect(0.8 + CGFloat(ring) * 0.2)
                        .offset(x: 140, y: -120)
                }
            case .minimal:
                accent.opacity(0.035)
            }
        }
    }
}

private struct Surface: ViewModifier {
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @Environment(\.editorialAppearance) private var editorial
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    private var glass = GlassOptions()

    func body(content: Content) -> some View {
        let tile = RoundedRectangle(cornerRadius: style.radius, style: .continuous)
        let solid = editorial ? AppearancePaper.panel(in: scheme) : Color(uiColor: .secondarySystemGroupedBackground)
        let highlight = LinearGradient(
            colors: [.white, .white.opacity(0.12), .white.opacity(0.72)],
            startPoint: .topLeading, endPoint: .bottomTrailing
        )
        return content.padding(editorial ? 14 : 18).frame(maxWidth: .infinity)
            .background {
                if glass.active {
                    if glass.frost > 0 {
                        tile.fill(glass.material)
                        tile.fill(solid.opacity(0.35 * glass.frost))
                    } else {
                        tile.fill(solid.opacity(0.64))
                    }
                    tile.strokeBorder(highlight, lineWidth: editorial ? 1 : 1.5)
                        .opacity(glass.edge * (editorial ? 0.62 : 1))
                } else {
                    tile.fill(solid)
                }
                if editorial {
                    tile.strokeBorder(Color.primary.opacity(contrast == .increased ? 0.28 : 0.11), lineWidth: 1)
                }
            }
            .shadow(color: .black.opacity(editorial || style == .minimal ? 0 : 0.06), radius: 14, y: 8)
    }
}

extension View {
    func surface() -> some View { modifier(Surface()) }
}

/// Abstract artwork for a local track without an embedded cover.
struct RecordArt: View {
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist

    var body: some View {
        let color = palette.accent(in: .light)
        ZStack {
            if style == .minimal {
                RoundedRectangle(cornerRadius: style.radius, style: .continuous).fill(color)
                Image(systemName: "waveform").resizable().scaledToFit()
                    .scaleEffect(0.48).foregroundColor(.white)
            } else {
                let vinyl = style == .recordRoom
                RoundedRectangle(cornerRadius: style.radius, style: .continuous)
                    .fill(LinearGradient(colors: [color, color.opacity(0.75), color],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
                Circle().fill(.black.opacity(vinyl ? 0.87 : 0.14)).scaleEffect(vinyl ? 0.94 : 0.86)
                ForEach(0..<7, id: \.self) { ring in
                    Circle().stroke(.white.opacity(0.18), lineWidth: 1)
                        .scaleEffect(0.42 + CGFloat(ring) * 0.065)
                }
                if vinyl {
                    Circle().fill(color).scaleEffect(0.36)
                    Circle().fill(.white).scaleEffect(0.045)
                } else {
                    Circle().fill(.white.opacity(0.9)).scaleEffect(0.32)
                    Image(systemName: "waveform").resizable().scaledToFit()
                        .scaleEffect(0.15).foregroundColor(color)
                }
            }
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }
}
