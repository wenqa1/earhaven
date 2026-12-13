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
    case pine, tide, amber, iris

    var title: LocalizedStringKey {
        switch self {
        case .pine: return "palette.pine"
        case .tide: return "palette.tide"
        case .amber: return "palette.amber"
        case .iris: return "palette.iris"
        }
    }

    func accent(in scheme: ColorScheme) -> Color {
        let rgb: Int
        switch self {
        case .pine: rgb = 0x54765F
        case .tide: rgb = 0x356D8C
        case .amber: rgb = 0xA56B3D
        case .iris: rgb = 0x795F9D
        }

        func channel(_ value: Int) -> Double {
            let intensity = Double(value & 0xFF) / 255
            return scheme == .dark ? 0.44 + 0.56 * intensity : intensity
        }
        return Color(red: channel(rgb >> 16), green: channel(rgb >> 8), blue: channel(rgb))
    }
}

struct AppearanceSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @AppStorage("appearance.language") private var language: InterfaceLanguage = .system
    @AppStorage("appearance.glass") private var glass = true

    var body: some View {
        NavigationStack {
            Form {
                Section("settings.language") {
                    Picker("settings.language", selection: $language) {
                        Text("settings.system").tag(InterfaceLanguage.system)
                        Text("settings.zh").tag(InterfaceLanguage.simplifiedChinese)
                        Text("settings.en").tag(InterfaceLanguage.english)
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
                Section("settings.palette") {
                    Picker("settings.palette", selection: $palette) {
                        ForEach(Palette.allCases, id: \.self) { option in
                            HStack {
                                Circle().fill(option.accent(in: .light)).frame(width: 18, height: 18)
                                Text(option.title)
                            }
                            .tag(option)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
                Section {
                    Toggle("settings.glass", isOn: $glass).disabled(reduceTransparency)
                    if reduceTransparency {
                        Text("settings.accessibility").font(.footnote).foregroundColor(.secondary)
                    }
                }
            }
            .navigationTitle("settings.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("action.done") { dismiss() }
                }
            }
        }
    }
}

struct MistBackground: View {
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let accent = palette.accent(in: scheme)
        ZStack {
            Color(uiColor: .systemGroupedBackground)
            LinearGradient(colors: [accent.opacity(0.26), accent.opacity(0.02), accent.opacity(0.12)],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
            RadialGradient(colors: [accent.opacity(0.22), .clear], center: .trailing,
                           startRadius: 0, endRadius: 260)
        }
        .ignoresSafeArea()
    }
}

private struct Surface: ViewModifier {
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @AppStorage("appearance.glass") private var glass = true

    func body(content: Content) -> some View {
        let tile = RoundedRectangle(cornerRadius: 24, style: .continuous)
        content.padding(18).frame(maxWidth: .infinity)
            .background {
                if glass && !reduceTransparency { tile.fill(.regularMaterial) }
                else { tile.fill(Color(uiColor: .secondarySystemGroupedBackground)) }
            }
            .overlay(tile.stroke(.white.opacity(0.34), lineWidth: 0.7))
            .shadow(color: .black.opacity(0.05), radius: 14, y: 8)
    }
}

extension View {
    func surface() -> some View { modifier(Surface()) }
}

/// Abstract record illustration; no sample artist, cover, or synthetic library entry.
struct RecordArt: View {
    @AppStorage("appearance.palette") private var palette: Palette = .pine
    var body: some View {
        let color = palette.accent(in: .light)
        ZStack {
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .fill(LinearGradient(colors: [color, color.opacity(0.75), color],
                                     startPoint: .topLeading, endPoint: .bottomTrailing))
            Circle().fill(.black.opacity(0.14)).scaleEffect(0.86)
            ForEach(0..<7, id: \.self) { ring in
                Circle().stroke(.white.opacity(0.18), lineWidth: 1)
                    .scaleEffect(0.42 + CGFloat(ring) * 0.065)
            }
            Circle().fill(.white.opacity(0.9)).scaleEffect(0.32)
            Image(systemName: "waveform").font(.title2.bold()).foregroundColor(color)
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }
}
