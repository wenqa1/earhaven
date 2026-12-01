import XCTest

final class EarHavenLaunchTests: XCTestCase {
    func testHomeShowsEarHavenBrand() {
        let app = XCUIApplication()
        app.activate()

        let brand = app.staticTexts["home.brand"]
        XCTAssertTrue(brand.waitForExistence(timeout: 10))
        XCTAssertEqual(brand.label, "静听")
    }
}
