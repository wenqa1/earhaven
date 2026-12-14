import Foundation

struct LocalLyrics: Equatable {
    struct Cue: Equatable, Identifiable {
        let milliseconds: Int
        var lines: [String]
        var id: Int { milliseconds }
    }

    static let maxRows = 4_096
    static let maxScalars = 1_024
    static let maxTagsPerLine = 16
    private static let metadata = ["ti", "ar", "al", "au", "by", "length", "offset", "re", "ve", "la"]

    let normalizedText: String
    let plainLines: [String]
    let cues: [Cue]
    var isTimed: Bool { !cues.isEmpty }

    static func parse(_ bytes: Data) throws -> Self {
        guard bytes.count <= maxLocalLyricBytes else { throw LocalLyricsFailure.invalid }
        let text = try decode(bytes)
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        guard text.utf8.count <= maxLocalLyricBytes,
              text.unicodeScalars.allSatisfy({ scalar in
                  let value = scalar.value
                  if value == 0x061C || (0x200E...0x200F).contains(value) ||
                        (0x202A...0x202E).contains(value) || (0x2066...0x2069).contains(value) { return false }
                  return scalar.properties.generalCategory != .control || value == 9 || value == 10
              }) else { throw LocalLyricsFailure.invalid }
        var rawLines = text.split(separator: "\n", omittingEmptySubsequences: false)
        if text.hasSuffix("\n") { rawLines.removeLast() }
        guard rawLines.count <= maxRows, rawLines.allSatisfy({ $0.unicodeScalars.count <= maxScalars }) else {
            throw LocalLyricsFailure.invalid
        }

        var offset = 0
        var plain = [String]()
        var rows: [(time: Int, order: Int, line: String)] = []
        for raw in rawLines {
            let line = raw.trimmingCharacters(in: .whitespaces)
            let folded = line.lowercased()
            if metadata.contains(where: { folded.hasPrefix("[" + $0 + ":") }) {
                if folded.hasPrefix("[offset:"), line.hasSuffix("]") {
                    let value = line.dropFirst(8).dropLast().trimmingCharacters(in: .whitespaces)
                    let digits = value.drop(while: { $0 == "+" || $0 == "-" })
                    if !digits.isEmpty, digits.utf8.count <= 8,
                       digits.utf8.allSatisfy({ (48...57).contains($0) }),
                       let number = Int(value), (-60_000...60_000).contains(number) { offset = number }
                }
                continue
            }
            var remaining = line[...]
            var times = [Int]()
            var seen = Set<Int>()
            var tagCount = 0
            while remaining.first == "[", let close = remaining.firstIndex(of: "]"),
                  let at = timestamp(remaining[remaining.index(after: remaining.startIndex)..<close]) {
                tagCount += 1
                guard tagCount <= maxTagsPerLine else { throw LocalLyricsFailure.invalid }
                if seen.insert(at).inserted { times.append(at) }
                remaining = remaining[remaining.index(after: close)...]
                remaining = remaining.drop(while: { $0 == " " || $0 == "\t" })
            }
            if remaining.utf8.first == 91 {
                let prefix = remaining.utf8.dropFirst().prefix(while: { (48...57).contains($0) })
                if !prefix.isEmpty, remaining.utf8.dropFirst(prefix.count + 1).first == 58 { continue }
            }
            if times.isEmpty {
                plain.append(String(raw))
                continue
            }
            let content = remaining.trimmingCharacters(in: .whitespaces)
            for time in times {
                guard rows.count < maxRows else { throw LocalLyricsFailure.invalid }
                rows.append((time, rows.count, content))
            }
        }

        var cues = [Cue]()
        if rows.contains(where: { !$0.line.isEmpty }) {
            rows = rows.map { row in (time: max(0, row.time + offset), order: row.order, line: row.line) }
            rows.sort { a, b in a.time != b.time ? a.time < b.time : a.order < b.order }
            for row in rows {
                if cues.last?.milliseconds == row.time { cues[cues.count - 1].lines.append(row.line) }
                else { cues.append(Cue(milliseconds: row.time, lines: [row.line])) }
            }
        }
        if cues.isEmpty {
            guard let first = plain.firstIndex(where: { !$0.trimmingCharacters(in: .whitespaces).isEmpty }),
                  let last = plain.lastIndex(where: { !$0.trimmingCharacters(in: .whitespaces).isEmpty })
            else { throw LocalLyricsFailure.invalid }
            plain = Array(plain[first...last])
        }
        return Self(normalizedText: text, plainLines: plain, cues: cues)
    }

    func activeCue(seconds: Double) -> Int? {
        guard seconds.isFinite, seconds >= 0, !cues.isEmpty else { return nil }
        var low = 0, high = cues.count
        while low < high {
            let middle = (low + high) / 2
            if Double(cues[middle].milliseconds) / 1_000 <= seconds { low = middle + 1 }
            else { high = middle }
        }
        return low > 0 ? cues[low - 1].id : nil
    }

    private static func timestamp(_ tag: Substring) -> Int? {
        let parts = tag.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, let minute = digits(parts[0], max: 3) else { return nil }
        let seconds = parts[1].split(separator: ".", omittingEmptySubsequences: false)
        guard (1...2).contains(seconds.count), seconds[0].utf8.count == 2,
              let whole = digits(seconds[0], max: 2), whole < 60 else { return nil }
        let fraction: Int
        if seconds.count == 2 {
            guard let value = digits(seconds[1], max: 3) else { return nil }
            fraction = value * [100, 10, 1][seconds[1].utf8.count - 1]
        } else {
            fraction = 0
        }
        return (minute * 60 + whole) * 1_000 + fraction
    }

    private static func digits(_ value: Substring, max: Int) -> Int? {
        let bytes = value.utf8
        guard (1...max).contains(bytes.count), bytes.allSatisfy({ (48...57).contains($0) }) else { return nil }
        return Int(value)
    }

    private static func decode(_ bytes: Data) throws -> String {
        let little = bytes.starts(with: [0xFF, 0xFE]), big = bytes.starts(with: [0xFE, 0xFF])
        if little || big {
            let body = Array(bytes.dropFirst(2))
            guard body.count.isMultiple(of: 2) else { throw LocalLyricsFailure.invalid }
            var high = false
            for index in stride(from: 0, to: body.count, by: 2) {
                let a = UInt16(body[index]), b = UInt16(body[index + 1])
                let value = little ? a | (b << 8) : (a << 8) | b
                if high {
                    guard (0xDC00...0xDFFF).contains(value) else { throw LocalLyricsFailure.invalid }
                    high = false
                } else if (0xD800...0xDBFF).contains(value) { high = true }
                else if (0xDC00...0xDFFF).contains(value) { throw LocalLyricsFailure.invalid }
            }
            guard !high, let text = String(data: Data(body), encoding: little ? .utf16LittleEndian : .utf16BigEndian)
            else { throw LocalLyricsFailure.invalid }
            return text
        }
        let body = bytes.starts(with: [0xEF, 0xBB, 0xBF]) ? Data(bytes.dropFirst(3)) : bytes
        guard let text = String(data: body, encoding: .utf8) else { throw LocalLyricsFailure.invalid }
        return text
    }
}
