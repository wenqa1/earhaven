import XCTest

final class EarHavenLaunchTests: XCTestCase {
    func testHomeShowsEarHavenBrand() {
        let app = XCUIApplication()
        app.activate()

        XCTAssertTrue(app.staticTexts["home.brand"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["home.storage-setup-error"].exists)
    }
}
