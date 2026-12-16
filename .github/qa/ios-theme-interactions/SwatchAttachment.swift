@MainActor private func attachSwatch(_ name: String, page: ThemePage, test: XCTestCase) throws {
    try page.revealSwatch()
    let app = page.app.frame
    let slider = page.frost.frame
    let left = Int((slider.minX + 0.21 * slider.width) * 3)
    let top = Int((slider.minY - 77) * 3)
    let width = Int(slider.width * 0.58 * 3)
    guard app.size == CGSize(width: 440, height: 956), slider.minY >= 180, slider.maxY <= 898,
          left >= 90, left + width <= 1230, width >= 420 else {
        throw SwatchUnconfirmed.geometry
    }
    let frame = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    frame.name = name
    frame.lifetime = .keepAlways
    test.add(frame)
    let data = try JSONSerialization.data(withJSONObject: [left, top, width, 54])
    let crop = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
    crop.name = name + "-anchor"
    crop.lifetime = .keepAlways
    test.add(crop)
}

private extension ThemePage {
    func revealSwatch() throws {
        if frost.isEnabled { try reveal(frost) }
        guard frost.exists else { throw SwatchUnconfirmed.geometry }
    }
}

private enum SwatchUnconfirmed: Error { case geometry }
