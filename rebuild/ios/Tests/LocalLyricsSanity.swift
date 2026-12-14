import Foundation

@main enum LocalLyricsSanity {
    static func rejects(_ data: Data) {
        do { _ = try LocalLyrics.parse(data); preconditionFailure("Unsafe lyric input accepted") }
        catch { }
    }

    static func main() throws {
        let lines = "[ti:测试]\r\n[offset:+230]\r\n[00:01.2][00:03.050]夜和星\r\n[00:01.200]Wind\r\n[00:02]\r\n[00:03.050][00:03.050]重复\r\n[00:61.200]ignored\r\n[offset:-100]"
        let parsed = try LocalLyrics.parse(Data([0xEF, 0xBB, 0xBF]) + Data(lines.utf8))
        precondition(parsed.isTimed && parsed.cues.map(\.milliseconds) == [1_100, 1_900, 2_950])
        precondition(parsed.cues[0].lines == ["夜和星", "Wind"] && parsed.cues[1].lines == [""] &&
                     parsed.cues[2].lines == ["夜和星", "重复"])
        precondition(parsed.activeCue(seconds: 1.099) == nil && parsed.activeCue(seconds: 4) == 2_950 &&
                     parsed.activeCue(seconds: 1.1) == 1_100 && parsed.activeCue(seconds: .nan) == nil)
        let limited = try LocalLyrics.parse(Data("[offset:-60000]\n[0:01.12]first\n[99:59.1]second\n[offset:+60001]".utf8))
        precondition(limited.cues.map(\.milliseconds) == [0, 5_939_100])
        let plain = try LocalLyrics.parse(Data("[ar:omit]\n[00:99]bad stamp\n[Intro]\n文字 https://example.invalid".utf8))
        precondition(!plain.isTimed && plain.plainLines == ["[Intro]", "文字 https://example.invalid"])
        let unicode = "[Intro]\r\n窗边👩‍🎤 Café\r\n"
        for (encoding, bom) in [(String.Encoding.utf16LittleEndian, Data([0xFF, 0xFE])),
                                (String.Encoding.utf16BigEndian, Data([0xFE, 0xFF]))] {
            guard let body = unicode.data(using: encoding) else { preconditionFailure() }
            let decoded = try LocalLyrics.parse(bom + body)
            let reloaded = try LocalLyrics.parse(Data(decoded.normalizedText.utf8))
            precondition(decoded == reloaded && decoded.plainLines == ["[Intro]", "窗边👩‍🎤 Café"])
        }
        for data in [Data([0xc0, 0xaf]), Data([0xff, 0xfe, 0x00, 0xd8]), Data([0xfe, 0xff, 0x41]),
                     Data([0x41, 0x00, 0x42, 0x00]), Data("词\u{202e}".utf8),
                     Data("[al:only metadata]\n[00:99]bad\n".utf8),
                     Data(repeating: 0x61, count: maxLocalLyricBytes + 1),
                     Data(String(repeating: "♪", count: LocalLyrics.maxScalars + 1).utf8),
                     Data(String(repeating: "x\n", count: LocalLyrics.maxRows + 1).utf8),
                     Data((String(repeating: "[00:01]", count: LocalLyrics.maxTagsPerLine + 1) + "x").utf8),
                     Data(String(repeating: "[00:01][00:02]x\n", count: LocalLyrics.maxRows / 2 + 1).utf8)] {
            rejects(data)
        }

        let files = FileManager.default
        let root = files.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try files.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: root) }
        let source = root.appendingPathComponent("original.lrc")
        let original = Data(lines.utf8)
        try original.write(to: source)
        let store = LocalLyricsStore(directory: root.appendingPathComponent("PrivateLyrics", isDirectory: true))
        let a = UUID(), b = UUID()
        let empty = try store.read(a)
        precondition(empty == nil)
        let sanitized = Data(parsed.normalizedText.utf8)
        try store.write(sanitized, for: a)
        try store.write(Data("local words".utf8), for: a)
        let actual = try store.read(a), other = try store.read(b)
        precondition(actual == Data("local words".utf8) && other == nil)
        try store.remove(a)
        let removed = try store.read(a), unchanged = try Data(contentsOf: source)
        precondition(removed == nil && unchanged == original)
        print("Local lyric encodings, bounds, stable groups, and private source isolation passed")
    }
}
