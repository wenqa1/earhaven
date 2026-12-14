import Foundation

/// Display text from an owned copy, never a source of identity or playback order.
struct LibraryTrackTags: Equatable {
    let title: String?
    let artist: String?
    let album: String?

    init(title: String? = nil, artist: String? = nil, album: String? = nil) {
        self.title = Self.clean(title)
        self.artist = Self.clean(artist)
        self.album = Self.clean(album)
    }

    func displayTitle(for file: URL) -> String { title ?? file.deletingPathExtension().lastPathComponent }

    func subtitle(for file: URL) -> String {
        let fields = [artist, album].compactMap { $0 }
        return fields.isEmpty ? file.pathExtension.uppercased() : fields.joined(separator: " · ")
    }

    func matches(_ query: String, filename: String, locale: Locale) -> Bool {
        let fields = [title, artist, album, filename].compactMap { $0 }
        return query.split(whereSeparator: { $0.isWhitespace }).allSatisfy { token in
            let needle = String(token)
            return fields.contains {
                $0.range(of: needle, options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive],
                         range: nil, locale: locale) != nil
            }
        }
    }

    private static func clean(_ raw: String?) -> String? {
        guard let raw else { return nil }
        var bounded = ""
        for scalar in raw.unicodeScalars.prefix(512) {
            let code = scalar.value
            if CharacterSet.whitespacesAndNewlines.contains(scalar) { bounded.append(" ") }
            else if code == 0x200c || code == 0x200d {
                bounded.unicodeScalars.append(scalar)
            } else if !CharacterSet.controlCharacters.contains(scalar)
                        && code != 0x061c && code != 0x200e && code != 0x200f
                        && !(0x202a...0x202e).contains(code) && !(0x2066...0x206f).contains(code) {
                bounded.unicodeScalars.append(scalar)
            }
        }
        let value = bounded.split(separator: " ").joined(separator: " ")
        let afterFirst = value.utf8.dropFirst()
        guard !value.isEmpty, !value.hasPrefix("/"), !value.hasPrefix("\\"), !value.contains("://"),
              !afterFirst.starts(with: [58, 92]), !afterFirst.starts(with: [58, 47]) else { return nil }
        return String(value.prefix(256))
    }
}
