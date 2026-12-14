import Foundation

@main
enum LibraryNativeTagsSanity {
    static func main() async throws {
        let paths = CommandLine.arguments.dropFirst()
        precondition(paths.count == 3, "Two tagged M4As and one untagged WAV are required")
        let urls = paths.map { URL(fileURLWithPath: $0) }
        let originals = try urls.map { try Data(contentsOf: $0) }
        let a = await AudioLibrary.readLibraryTags(urls[0])
        let b = await AudioLibrary.readLibraryTags(urls[1])
        let bare = await AudioLibrary.readLibraryTags(urls[2])
        precondition(a == LibraryTrackTags(title: "Neon Tides", artist: "Lín Studio", album: "深海来信"))
        precondition(b == LibraryTrackTags(title: "Amber Avenue", artist: "纸灯", album: "琥珀夜"))
        precondition(bare == LibraryTrackTags())
        let locale = Locale(identifier: "en_US")
        precondition(a.matches("LIN 深海", filename: urls[0].lastPathComponent, locale: locale))
        precondition(!b.matches("LIN 深海", filename: urls[1].lastPathComponent, locale: locale))
        precondition(a.matches("01-encoded", filename: urls[0].lastPathComponent, locale: locale))
        precondition(bare.displayTitle(for: urls[2]) == "03-untagged")
        let after = try urls.map { try Data(contentsOf: $0) }
        precondition(after == originals, "Tag reading modified source audio")
        print("Actual AVFoundation title/artist/album reads, search and source hashes passed")
    }
}
