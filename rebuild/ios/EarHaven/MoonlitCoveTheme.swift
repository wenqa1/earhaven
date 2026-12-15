import Foundation

/// Fixed first-party v1 preview data. This is not a generic theme importer.
struct MoonlitCoveTheme: Equatable {
    static let resource = "moonlit-cove"
    static let byteLimit = 4_096
    static let identifier = "theme.example.moonlit-cove"

    enum Failure: Error { case length, syntax, duplicateKey, schema, color, polarity, contrast }

    struct RGB: Equatable {
        let red: UInt8
        let green: UInt8
        let blue: UInt8

        init(_ hex: String) throws {
            let bytes = Array(hex.utf8)
            guard bytes.count == 7, bytes.first == 35,
                  bytes.dropFirst().allSatisfy({ (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0) }),
                  let packed = UInt32(hex.dropFirst(), radix: 16) else { throw Failure.color }
            red = UInt8((packed >> 16) & 255)
            green = UInt8((packed >> 8) & 255)
            blue = UInt8(packed & 255)
        }

        var luminance: Double {
            let channels = [red, green, blue].map { Double($0) / 255 }
            let linear = channels.map { $0 <= 0.04045 ? $0 / 12.92 : pow(($0 + 0.055) / 1.055, 2.4) }
            return linear[0] * 0.2126 + linear[1] * 0.7152 + linear[2] * 0.0722
        }

        func contrast(with other: RGB) -> Double {
            let a = luminance, b = other.luminance
            return (max(a, b) + 0.05) / (min(a, b) + 0.05)
        }
    }

    struct Colors: Equatable {
        let background: RGB
        let foreground: RGB
        let accent: RGB
        let onAccent: RGB
    }

    let light: Colors
    let dark: Colors

    private init(light: Colors, dark: Colors) {
        self.light = light
        self.dark = dark
    }

    static func decode(_ bytes: Data) throws -> Self {
        guard !bytes.isEmpty, bytes.count <= byteLimit else { throw Failure.length }
        var reader = FlatJSON(bytes: Array(bytes))
        let object = try reader.object(depth: 0)
        reader.space()
        guard reader.index == reader.bytes.count else { throw Failure.syntax }
        guard Set(object.keys) == ["schemaVersion", "kind", "id", "name", "style", "light", "dark"],
              object["schemaVersion"] == .one,
              object["kind"] == .text("theme"),
              object["id"] == .text(Self.identifier),
              object["style"] == .text("mist"),
              case .object(let names)? = object["name"], Set(names.keys) == ["zh-Hans", "en"],
              names["zh-Hans"] == .text("月光湾"), names["en"] == .text("Moonlit Cove") else { throw Failure.schema }

        func colors(_ label: String, isLight: Bool) throws -> Colors {
            guard case .object(let values)? = object[label],
                  Set(values.keys) == ["background", "foreground", "accent", "onAccent"],
                  case .text(let bg)? = values["background"],
                  case .text(let fg)? = values["foreground"],
                  case .text(let accent)? = values["accent"],
                  case .text(let onAccent)? = values["onAccent"] else { throw Failure.schema }
            let c = try Colors(background: RGB(bg), foreground: RGB(fg), accent: RGB(accent), onAccent: RGB(onAccent))
            guard isLight ? c.background.luminance > c.foreground.luminance :
                            c.background.luminance < c.foreground.luminance else { throw Failure.polarity }
            guard c.foreground.contrast(with: c.background) >= 4.5,
                  c.accent.contrast(with: c.background) >= 4.5,
                  c.onAccent.contrast(with: c.accent) >= 4.5 else { throw Failure.contrast }
            return c
        }
        return try Self(light: colors("light", isLight: true), dark: colors("dark", isLight: false))
    }

    private indirect enum Value: Equatable { case text(String), one, object([String: Value]) }

    /// Scan only the two object levels used by this schema. Check duplicate decoded keys
    /// before they could be collapsed by JSONSerialization or JSONDecoder. Foundation
    /// decodes only a bounded individual quoted UTF-8 token, never an arbitrary object.
    private struct FlatJSON {
        let bytes: [UInt8]
        var index = 0

        private var next: UInt8? { index < bytes.count ? bytes[index] : nil }

        mutating func space() {
            while let b = next, b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D { index += 1 }
        }

        private mutating func take(_ token: UInt8) -> Bool {
            space()
            guard next == token else { return false }
            index += 1
            return true
        }

        mutating func object(depth: Int) throws -> [String: Value] {
            guard depth <= 1, take(123) else { throw Failure.syntax }
            var fields: [String: Value] = [:]
            if take(125) { return fields }
            while true {
                let key = try string()
                guard fields[key] == nil else { throw Failure.duplicateKey }
                guard take(58) else { throw Failure.syntax }
                space()
                switch next {
                case 34: fields[key] = try .text(string())
                case 49: index += 1; fields[key] = .one
                case 123: fields[key] = try .object(object(depth: depth + 1))
                default: throw Failure.syntax
                }
                if take(125) { return fields }
                guard take(44) else { throw Failure.syntax }
            }
        }

        private mutating func string() throws -> String {
            guard take(34) else { throw Failure.syntax }
            let start = index - 1
            var escaped = false
            while let byte = next {
                index += 1
                guard byte >= 0x20 else { throw Failure.syntax }
                if escaped { escaped = false; continue }
                if byte == 92 { escaped = true; continue }
                if byte == 34 {
                    let raw = Data(bytes[start..<index])
                    guard String(data: raw, encoding: .utf8) != nil,
                          let value = (try? JSONSerialization.jsonObject(with: raw, options: .fragmentsAllowed)) as? String
                    else { throw Failure.syntax }
                    return value
                }
            }
            throw Failure.syntax
        }
    }
}
