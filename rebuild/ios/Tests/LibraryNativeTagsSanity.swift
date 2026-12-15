import AVFoundation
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
        try await exerciseMovieImport(audio: urls[0])
        let after = try urls.map { try Data(contentsOf: $0) }
        precondition(after == originals, "Tag reading modified source audio")
        print("Actual AVFoundation title/artist/album reads, search and source hashes passed")
    }

    private static func exerciseMovieImport(audio: URL) async throws {
        let files = FileManager.default
        let root = files.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try files.createDirectory(at: root, withIntermediateDirectories: false)
        defer { try? files.removeItem(at: root) }
        let library = AudioLibrary(applicationSupport: root)
        let source = root.appendingPathComponent("夜航.MP4")
        let disguised = root.appendingPathComponent("audio-only.mp4")
        let fixture = referenceMovie
        try fixture.write(to: source)
        try files.copyItem(at: audio, to: disguised)
        precondition(AudioLibrary.isMovieCandidate(source))
        precondition(!AudioLibrary.isMovieCandidate(audio))
        precondition(!AudioLibrary.isMovieCandidate(URL(string: "https://example.invalid/file.mp4")!))

        do {
            _ = try await library.add(disguised)
            preconditionFailure("An M4A renamed to .mp4 is not a playable movie")
        } catch AudioProblem.format { }
        let empty = try await library.view()
        precondition(empty.tracks.isEmpty && empty.catalog?.entries.isEmpty == true)

        let imported = try await library.add(source)
        precondition(imported.tracks.count == 1)
        let copy = imported.tracks[0]
        precondition(copy != source && copy.lastPathComponent == source.lastPathComponent)
        let ownedBytes = try Data(contentsOf: copy)
        let sourceBytes = try Data(contentsOf: source)
        precondition(ownedBytes == fixture && sourceBytes == fixture)
        let id = imported.catalog?.id(for: copy.lastPathComponent)
        let reopened = try await AudioLibrary(applicationSupport: root).view()
        precondition(id != nil && reopened.catalog?.id(for: copy.lastPathComponent) == id)
        let decoder = AVAssetImageGenerator(asset: AudioLibrary.localAsset(copy))
        let (frame, _) = try await decoder.image(at: .zero)
        precondition(frame.width == 64 && frame.height == 36)
        print("MP4: private copy, stable ID, decoded frame, and audio-only rejection passed")
    }

    // One second of solid color + silent AAC; synthetic bytes only, not shipped in the app.
    // ffmpeg -f lavfi -i color=c=0x315b60:s=64x36:r=8:d=1 -f lavfi -i anullsrc=cl=mono:r=44100:d=1
    // -c:v libx264 -threads 1 -preset veryfast -pix_fmt yuv420p -profile:v baseline
    // -bsf:v filter_units=remove_types=6 -c:a aac -movflags +faststart -map_metadata -1
    // -fflags +bitexact -flags:v +bitexact -flags:a +bitexact reference.mp4
    private static let referenceMovie = Data(base64Encoded: """
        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
        """, options: .ignoreUnknownCharacters)!
}
