import CoreGraphics
import Foundation
import ImageIO
import Vision

// Inspect native pixels, never accessibility labels or title metadata.
private struct Line: Encodable {
    let text: String
    let confidence: Float
    let pixels: [Int]
}

private struct InvalidInput: Error {}

private func measure(_ arguments: [String]) throws -> [String: [Line]] {
    guard arguments.count == 3,
          let source = CGImageSourceCreateWithURL(URL(fileURLWithPath: arguments[1]) as CFURL, nil),
          let image = CGImageSourceCreateImageAtIndex(source, 0, nil),
          (640...1800).contains(image.width), (1200...4200).contains(image.height)
    else { throw InvalidInput() }
    let input = try Data(contentsOf: URL(fileURLWithPath: arguments[2]))
    guard input.count <= 2048 else { throw InvalidInput() }
    let crops = try JSONDecoder().decode([String: [Int]].self, from: input)
    guard !crops.isEmpty, crops.count <= 2 else { throw InvalidInput() }
    var lines = [String: [Line]]()
    for (key, box) in crops {
        guard box.count == 4, box[0] >= 0, box[1] >= 0, box[2] > 0, box[3] > 0,
              box[2] <= image.width - box[0], box[3] <= image.height - box[1]
        else { throw InvalidInput() }
        let rect = CGRect(x: CGFloat(box[0]), y: CGFloat(box[1]), width: CGFloat(box[2]), height: CGFloat(box[3]))
        guard let crop = image.cropping(to: rect) else { throw InvalidInput() }

        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.recognitionLanguages = ["en-US"]
        request.usesLanguageCorrection = false
        try VNImageRequestHandler(cgImage: crop, orientation: .up, options: [:]).perform([request])
        lines[key] = (request.results ?? []).prefix(12).compactMap { observation in
            guard let match = observation.topCandidates(1).first else { return nil }
            let bounds = observation.boundingBox
            let left = box[0] + Int(floor(bounds.minX * rect.width))
            let top = box[1] + Int(floor((1 - bounds.maxY) * rect.height))
            let right = box[0] + Int(ceil(bounds.maxX * rect.width))
            let bottom = box[1] + Int(ceil((1 - bounds.minY) * rect.height))
            return Line(text: match.string, confidence: match.confidence, pixels: [left, top, right, bottom])
        }
    }
    return lines
}

do {
    let receipt = try JSONEncoder().encode(measure(CommandLine.arguments))
    FileHandle.standardOutput.write(receipt)
} catch {
    FileHandle.standardError.write(Data("Vision could not read the visual proof crops.\n".utf8))
    exit(1)
}
