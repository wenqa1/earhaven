import Foundation

@main
struct MoonlitCoveThemeSanity {
    static func main() throws {
        precondition(CommandLine.arguments.count == 2)
        let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
        let theme = try MoonlitCoveTheme.decode(data)
        let light = try [
            MoonlitCoveTheme.RGB("#F1F7F7"), .init("#102D37"), .init("#176570"), .init("#FFFFFF")
        ]
        let dark = try [
            MoonlitCoveTheme.RGB("#0C202A"), .init("#EBF7F7"), .init("#80D5D4"), .init("#082B32")
        ]
        precondition([theme.light.background, theme.light.foreground, theme.light.accent, theme.light.onAccent] == light)
        precondition([theme.dark.background, theme.dark.foreground, theme.dark.accent, theme.dark.onAccent] == dark)
        for c in [theme.light, theme.dark] {
            precondition(c.foreground.contrast(with: c.background) >= 4.5)
            precondition(c.accent.contrast(with: c.background) >= 4.5)
            precondition(c.onAccent.contrast(with: c.accent) >= 4.5)
        }
        let sample = String(decoding: data, as: UTF8.self)
        for (old, new) in [
            ("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
            ("\"schemaVersion\": 1", "\"schemaVersion\": 1.0"),
            ("\"schemaVersion\": 1", "\"schemaVersion\": true"),
            ("theme.example.moonlit-cove", "theme.other.script"),
            ("\"style\": \"mist\"", "\"style\": \"minimal\""),
            ("\"style\": \"mist\"", "\"style\": \"mist\", \"url\": \"https://example.invalid\""),
            ("\"style\": \"mist\"", "\"style\": \"mist\", \"style\": \"mist\""),
            ("\"style\": \"mist\"", "\"style\": \"mist\", \"styl\\u0065\": \"mist\""),
            ("\"background\": \"#0C202A\"", "\"background\": \"#0C202A\", \"background\": \"#0C202A\""),
            ("\"background\": \"#0C202A\"", "\"background\": {\"value\": \"#0C202A\"}"),
            ("\"background\": \"#F1F7F7\"", "\"background\": \"#102D37\""),
            ("#EBF7F7", "#000000"),
            ("#F1F7F7", "#F1F7F7FF"),
            ("#80D5D4", "#111111"),
            ("#082B32", "#80D5D4"),
            ("\"accent\": \"#176570\",", ""),
            ("Moonlit Cove", "Remote Theme")
        ] {
            precondition(sample.contains(old))
            reject(Data(sample.replacingOccurrences(of: old, with: new).utf8))
        }
        reject(Data())
        reject(Data(repeating: 0x20, count: 4097))
        reject(Data([0xEF, 0xBB, 0xBF]) + data)
        reject(data + Data("{}".utf8))
        reject(Data(sample.replacingOccurrences(of: "Moonlit Cove", with: "Moonlit \nCove").utf8))
        reject(Data(sample.replacingOccurrences(of: "\n}", with: ",\n}").utf8))
        print("Moonlit Cove: exact shared colors, polarity, opaque sRGB, contrast and bounded schema passed.")
    }

    private static func reject(_ data: Data) {
        do {
            _ = try MoonlitCoveTheme.decode(data)
            preconditionFailure("accepted an invalid theme preview")
        } catch is MoonlitCoveTheme.Failure {
        } catch {
            preconditionFailure("unexpected error")
        }
    }
}
