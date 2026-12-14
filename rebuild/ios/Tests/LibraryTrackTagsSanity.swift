import Foundation

@main
enum LibraryTrackTagsSanity {
    static func main() {
        let file = URL(fileURLWithPath: "/fixture/01-probe.mp3")
        let locale = Locale(identifier: "en_US")
        let tags = LibraryTrackTags(title: "  窗边細雨 Café  ", artist: " 林青 Jun Lin\n ", album: "深海 Deep Tide")
        precondition(tags.displayTitle(for: file) == "窗边細雨 Café")
        precondition(tags.subtitle(for: file) == "林青 Jun Lin · 深海 Deep Tide")
        for search in ["", "　 ", "LIN 深海", "cafe 01-probe", "ｌｉｎ", "Tide 窗边"] {
            precondition(tags.matches(search, filename: file.lastPathComponent, locale: locale), search)
        }
        precondition(!tags.matches("Lin nowhere", filename: file.lastPathComponent, locale: locale))
        let fallback = LibraryTrackTags(title: "\u{202e}  ", artist: nil, album: nil)
        precondition(fallback.displayTitle(for: file) == "01-probe")
        precondition(fallback.subtitle(for: file) == "MP3")
        precondition(LibraryTrackTags(title: "/private/file", artist: "C:\\path", album: "file://elsewhere") == .init())
        precondition(LibraryTrackTags(title: "C:/path").title == nil)
        precondition(LibraryTrackTags(artist: "AC/DC").subtitle(for: file) == "AC/DC")
        precondition(LibraryTrackTags(title: "🎵 👨‍👩‍👦").title == "🎵 👨‍👩‍👦")
        precondition(LibraryTrackTags(title: String(repeating: "海", count: 1_000)).title?.count == 256)
        precondition(LibraryTrackTags(title: "A" + String(repeating: "\u{0301}", count: 1_000)).title?.unicodeScalars.count == 512)
        print("Library tag display, normalization, and cross-field search passed")
    }
}
