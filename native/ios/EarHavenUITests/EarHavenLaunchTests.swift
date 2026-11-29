import XCTest

final class EarHavenLaunchTests: XCTestCase {
    func testHomeShowsEarHavenBrand() {
        let app = XCUIApplication()
        app.launch()

        XCTAssertTrue(app.staticTexts["home.brand"].waitForExistence(timeout: 10))
    }
}
