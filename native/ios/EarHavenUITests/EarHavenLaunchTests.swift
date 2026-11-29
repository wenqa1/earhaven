import Foundation
import XCTest

final class EarHavenLaunchTests: XCTestCase {
    func testHomeShowsEarHavenBrand() {
        let app = XCUIApplication()
        app.activate()

        XCTAssertTrue(app.staticTexts["home.brand"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["home.storage-setup-error"].exists)
        XCTAssertTrue(app.buttons["library.import"].exists)
    }

    #if targetEnvironment(simulator)
    func testLocalAudioPlaysAndRestoresCheckpointBeforeNaturalEnd() {
        let app = XCUIApplication()
        let id = UUID().uuidString
        let title = "A3 audio \(id)"
        app.launchEnvironment["EARHAVEN_UI_TEST_TONE_ID"] = id
        app.launch()

        let track = app.buttons[title]
        XCTAssertTrue(track.waitForExistence(timeout: 15))
        track.tap()
        let status = app.staticTexts["player.status"]
        let position = app.staticTexts["player.position"]
        let toggle = app.buttons["player.toggle"]
        waitForLabel("正在播放", on: status)
        waitUntil(position, predicate: NSPredicate(format: "exists == YES AND label != %@", "0:00"))
        toggle.tap()
        waitForLabel("已暂停", on: status)
        let pausedPosition = position.label
        XCTAssertNotEqual(pausedPosition, "0:00")

        app.terminate()
        app.launchEnvironment.removeValue(forKey: "EARHAVEN_UI_TEST_TONE_ID")
        app.launch()
        waitForLabel(title, on: app.staticTexts["player.title"])
        waitForLabel("已暂停", on: status)
        waitForLabel(pausedPosition, on: position)

        let slider = app.sliders["player.seek"]
        XCTAssertTrue(slider.waitForExistence(timeout: 5))
        XCTAssertTrue(slider.isEnabled)
        slider.adjust(toNormalizedSliderPosition: 0.75)
        waitUntil(position, predicate: NSPredicate(format: "exists == YES AND label != %@", pausedPosition))
        toggle.tap()
        waitForLabel("播放结束", on: status, timeout: 15)
        waitForLabel("0:00", on: position)

        app.terminate()
        app.launch()
        waitForLabel(title, on: app.staticTexts["player.title"])
        waitForLabel("已暂停", on: status)
        waitForLabel("0:00", on: position)
    }

    private func waitForLabel(_ label: String, on element: XCUIElement, timeout: TimeInterval = 10) {
        waitUntil(element, predicate: NSPredicate(format: "exists == YES AND label == %@", label), timeout: timeout)
    }

    private func waitUntil(_ element: XCUIElement, predicate: NSPredicate, timeout: TimeInterval = 10) {
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: element)
        XCTAssertEqual(XCTWaiter.wait(for: [expectation], timeout: timeout), .completed)
    }
    #endif
}
