import SwiftUI

enum InterfaceLanguage: String {
    case system, english, simplifiedChinese

    func resolved(fallback: Locale) -> Locale {
        switch self {
        case .system: return fallback
        case .english: return Locale(identifier: "en")
        case .simplifiedChinese: return Locale(identifier: "zh-Hans")
        }
    }
}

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

    func accent(in scheme: ColorScheme) -> Color {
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

struct AppearanceSheet: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dismiss) private var dismiss
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @AppStorage("appearance.language") private var language: InterfaceLanguage = .system
    private var glass = GlassOptions()

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) {
                    HStack(spacing: 18) {
                        RecordArt().frame(width: 64, height: 64)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(style.title).font(.title2.bold())
                            Text(palette.title).foregroundColor(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                    .surface()
                    .accessibilityElement(children: .combine)

                    choices
                    glassControls

                    HStack {
                        Text("settings.language")
                        Spacer(minLength: 4)
                        Picker("settings.language", selection: $language) {
                            Text("settings.system").tag(InterfaceLanguage.system)
                            Text("settings.zh").tag(InterfaceLanguage.simplifiedChinese)
                            Text("settings.en").tag(InterfaceLanguage.english)
                        }
                        .labelsHidden()
                        .pickerStyle(.menu)
                    }
                    .surface()
                }
                .frame(maxWidth: 580)
                .padding(18)
                .frame(maxWidth: .infinity)
            }
            .background(ThemeBackdrop())
            .navigationTitle("settings.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("action.done") { dismiss() }
                        .foregroundStyle(Color.primary)
                }
            }
        }
        .tint(palette.accent(in: scheme))
    }

    private var choices: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("settings.style").font(.headline)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 94), spacing: 8)], spacing: 12) {
                ForEach(ThemeStyle.allCases, id: \.self) { option in
                    let selected = style == option
                    Button { style = option } label: {
                        Text(option.title)
                            .font(.subheadline.weight(.medium))
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background {
                                let shape = RoundedRectangle(cornerRadius: option.radius, style: .continuous)
                                shape.fill(Color.secondary.opacity(0.09))
                                if selected { shape.strokeBorder(.tint, lineWidth: 2) }
                            }
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            Text("settings.palette").font(.headline)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 94), spacing: 8)], spacing: 14) {
                ForEach(Palette.allCases, id: \.self) { option in
                    let selected = palette == option
                    Button { palette = option } label: {
                        VStack(spacing: 6) {
                            Circle()
                                .fill(option.accent(in: .light))
                                .frame(width: 36, height: 36)
                                .overlay {
                                    if selected {
                                        Image(systemName: "checkmark").font(.body.bold()).foregroundColor(.white)
                                    }
                                }
                            Text(option.title).font(.subheadline)
                        }
                        .frame(maxWidth: .infinity)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
        }
        .surface()
    }

    private var glassControls: some View {
        VStack(alignment: .leading, spacing: 16) {
            Toggle("settings.glass", isOn: glass.$enabled)
                .font(.headline)
                .disabled(glass.reduced)
            if glass.reduced {
                Text("settings.accessibility").font(.footnote).foregroundColor(.secondary)
            }
            Group {
                amount("settings.frost", value: glass.$frost)
                amount("settings.edge", value: glass.$edge)
            }
            .disabled(!glass.active)
            Button("settings.reset") { glass.reset() }
                .foregroundStyle(Color.primary)
                .frame(maxWidth: .infinity, minHeight: 44)
        }
        .surface()
    }

    private func amount(_ title: LocalizedStringKey, value: Binding<Double>) -> some View {
        let percentage = Text(value.wrappedValue, format: .percent.precision(.fractionLength(0)))
        return VStack(spacing: 4) {
            HStack {
                Text(title)
                Spacer()
                percentage.monospacedDigit().foregroundColor(.secondary)
            }
            .accessibilityHidden(true)
            Slider(value: value, in: 0...1, step: 0.05)
                .accessibilityLabel(Text(title))
                .accessibilityValue(percentage)
        }
    }
}

struct ThemeBackdrop: View {
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let accent = palette.accent(in: scheme)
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
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }
}

private struct Surface: ViewModifier {
    @AppStorage("appearance.style") private var style: ThemeStyle = .mist
    private var glass = GlassOptions()

    func body(content: Content) -> some View {
        let tile = RoundedRectangle(cornerRadius: style.radius, style: .continuous)
        let solid = Color(uiColor: .secondarySystemGroupedBackground)
        let highlight = LinearGradient(
            colors: [.white, .white.opacity(0.12), .white.opacity(0.72)],
            startPoint: .topLeading, endPoint: .bottomTrailing
        )
        return content.padding(18).frame(maxWidth: .infinity)
            .background {
                if glass.active {
                    if glass.frost > 0 {
                        tile.fill(glass.material)
                        tile.fill(solid.opacity(0.35 * glass.frost))
                    } else {
                        tile.fill(solid.opacity(0.64))
                    }
                    tile.strokeBorder(highlight, lineWidth: 1.5).opacity(glass.edge)
                } else {
                    tile.fill(solid)
                }
            }
            .shadow(color: .black.opacity(style == .minimal ? 0 : 0.06), radius: 14, y: 8)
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
