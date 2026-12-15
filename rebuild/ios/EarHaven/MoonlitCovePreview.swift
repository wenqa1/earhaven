import SwiftUI

/// Reads only the bundled first-party asset and presents static example colors.
@MainActor
struct MoonlitCovePreview: View {
    private enum Appearance: CaseIterable {
        case light, dark
        var title: LocalizedStringKey { self == .light ? "builtinTheme.light" : "builtinTheme.dark" }
    }

    @Environment(\.colorScheme) private var colorScheme
    @State private var selectedAppearance: Appearance?
    @State private var tokens: MoonlitCoveTheme?
    @State private var loaded = false

    private var appearance: Appearance { selectedAppearance ?? (colorScheme == .dark ? .dark : .light) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("builtinTheme.previewOnly").fixedSize(horizontal: false, vertical: true)
            if let tokens {
                Picker("builtinTheme.previewAppearance", selection: Binding(
                    get: { appearance }, set: { selectedAppearance = $0 }
                )) {
                    ForEach(Appearance.allCases, id: \.self) { option in
                        Text(option.title).tag(option)
                    }
                }
                .pickerStyle(.menu)
                .accessibilityIdentifier("builtinTheme.appearance")
                sample(appearance == .dark ? tokens.dark : tokens.light)
            } else if loaded {
                Text("builtinTheme.unavailable").foregroundStyle(.secondary)
            } else {
                ProgressView().accessibilityLabel("builtinTheme.moonlitCove")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .surface()
        .task {
            guard !loaded else { return }
            tokens = loadPreview()
            loaded = true
        }
    }

    private func loadPreview() -> MoonlitCoveTheme? {
        guard let url = Bundle.main.url(forResource: MoonlitCoveTheme.resource, withExtension: "json"), url.isFileURL,
              let file = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? file.close() }
        guard let data = try? file.read(upToCount: MoonlitCoveTheme.byteLimit + 1) else { return nil }
        return try? MoonlitCoveTheme.decode(data)
    }

    private func sample(_ colors: MoonlitCoveTheme.Colors) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("builtinTheme.moonlitCove")
                .font(.title3.bold())
                .foregroundStyle(nativeColor(colors.foreground))
                .fixedSize(horizontal: false, vertical: true)
            Text("builtinTheme.exampleControl")
                .font(.subheadline.bold())
                .foregroundStyle(nativeColor(colors.onAccent))
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(nativeColor(colors.accent), in: Capsule())
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(nativeColor(colors.background), in: RoundedRectangle(cornerRadius: 14))
        .accessibilityIdentifier("builtinTheme.sample")
    }

    private func nativeColor(_ rgb: MoonlitCoveTheme.RGB) -> Color {
        Color(.sRGB, red: Double(rgb.red) / 255, green: Double(rgb.green) / 255, blue: Double(rgb.blue) / 255)
    }
}
