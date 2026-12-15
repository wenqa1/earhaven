import CoreGraphics
import Foundation
import ImageIO

private enum ReadFailure: Error {
    case badPNG, badSize, bitmap, orientation
}

private let signature: [UInt8] = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]

private func source(_ data: Data) throws -> CGImageSource {
    guard data.starts(with: signature),
          let input = CGImageSourceCreateWithData(data as CFData, nil),
          CGImageSourceGetCount(input) == 1,
          CGImageSourceGetStatus(input) == .statusComplete else { throw ReadFailure.badPNG }
    return input
}

private func rgba(_ image: CGImage, width: Int, height: Int) throws -> [UInt8] {
    let stride = width * 4
    var bytes = [UInt8](repeating: 0, count: stride * height)
    let ok = bytes.withUnsafeMutableBytes { target -> Bool in
        guard let rgb = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(data: target.baseAddress, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: stride, space: rgb,
                                      bitmapInfo: CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.noneSkipLast.rawValue)
        else { return false }
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height)))
        return true
    }
    guard ok else { throw ReadFailure.bitmap }
    return bytes
}

// Known PNG rows: solid red above solid blue. Establish the bitmap's fixed row order
// independently of the captured screenshot, and verify its channel order as well.
private func rowsTopFirst() throws -> Bool {
    guard let fixture = Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEUlEQVR4nGP4z8AARAxg8j8AG/ID/fPnS7EAAAAASUVORK5CYII="),
          let image = CGImageSourceCreateImageAtIndex(try source(fixture), 0, nil)
    else { throw ReadFailure.orientation }
    let samples = try rgba(image, width: 2, height: 2)
    let red: (Int) -> Bool = { samples[$0] > 240 && samples[$0 + 1] < 15 && samples[$0 + 2] < 15 }
    let blue: (Int) -> Bool = { samples[$0] < 15 && samples[$0 + 1] < 15 && samples[$0 + 2] > 240 }
    if red(0) && blue(8) { return true }
    if blue(0) && red(8) { return false }
    throw ReadFailure.orientation
}

private func readRGB24(_ path: String, topFirst: Bool) throws -> Data {
    let url = URL(fileURLWithPath: path)
    let meta = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
    guard meta.isRegularFile == true, meta.isSymbolicLink != true, let size = meta.fileSize,
          (1...16_777_216).contains(size) else { throw ReadFailure.badPNG }
    let input = try source(Data(contentsOf: url, options: .mappedIfSafe))
    guard let props = CGImageSourceCopyPropertiesAtIndex(input, 0, nil) as? [String: Any],
          let w = props[kCGImagePropertyPixelWidth as String] as? Int,
          let h = props[kCGImagePropertyPixelHeight as String] as? Int,
          (800...1800).contains(w), (1500...4000).contains(h) else { throw ReadFailure.badSize }
    let width = 160
    let height = 2 * ((h * width + w) / (2 * w))
    guard (280...400).contains(height),
          let image = CGImageSourceCreateImageAtIndex(input, 0, nil),
          image.width == w, image.height == h else { throw ReadFailure.badSize }
    let pixels = try rgba(image, width: width, height: height)
    var result = Data(capacity: width * height * 3)
    for y in 0..<height {
        let row = topFirst ? y : height - 1 - y
        for x in 0..<width {
            let offset = (row * width + x) * 4
            result.append(contentsOf: pixels[offset..<(offset + 3)])
        }
    }
    return result
}

do {
    guard CommandLine.arguments.count == 2 else { throw ReadFailure.badPNG }
    let topFirst = try rowsTopFirst()
    if CommandLine.arguments[1] != "--self-test" {
        FileHandle.standardOutput.write(try readRGB24(CommandLine.arguments[1], topFirst: topFirst))
    }
} catch {
    FileHandle.standardError.write(Data("Native RGB24 reader rejected its PNG or calibration: \(error)\n".utf8))
    exit(1)
}
