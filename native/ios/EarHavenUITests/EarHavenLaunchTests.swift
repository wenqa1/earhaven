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
        app.launchEnvironment["EARHAVEN_UI_TEST_OBSERVE_CHECKPOINT"] = "1"
        app.launch()

        let track = app.buttons[title]
        XCTAssertTrue(track.waitForExistence(timeout: 15))
        track.tap()
        let status = app.staticTexts["player.status"]
        let position = app.staticTexts["player.position"]
        let persistedPosition = app.staticTexts["test.persisted-position"]
        let toggle = app.buttons["player.toggle"]
        let slider = app.sliders["player.seek"]
        waitForLabel("正在播放", on: status)
        toggle.tap()
        waitForLabel("已暂停", on: status)

        XCTAssertTrue(slider.waitForExistence(timeout: 5))
        XCTAssertTrue(slider.isEnabled)
        slider.adjust(toNormalizedSliderPosition: 0.50)
        waitUntil(position, predicate: NSPredicate(format: "exists == YES AND label IN %@", ["0:09", "0:10", "0:11"]))
        let pausedPosition = position.label
        waitForLabel(pausedPosition, on: persistedPosition)

        app.terminate()
        app.launchEnvironment.removeValue(forKey: "EARHAVEN_UI_TEST_TONE_ID")
        app.launch()
        waitForLabel(title, on: app.staticTexts["player.title"])
        waitForLabel("已暂停", on: status)
        waitForLabel(pausedPosition, on: position)

        XCTAssertTrue(slider.isEnabled)
        slider.adjust(toNormalizedSliderPosition: 0.80)
        waitUntil(position, predicate: NSPredicate(format: "exists == YES AND label IN %@", ["0:15", "0:16", "0:17"]))
        toggle.tap()
        waitForLabel("播放结束", on: status, timeout: 15)
        waitForLabel("0:00", on: position)
        waitForLabel("0:00", on: persistedPosition)

        app.terminate()
        app.launch()
        waitForLabel(title, on: app.staticTexts["player.title"])
        waitForLabel("已暂停", on: status)
        waitForLabel("0:00", on: position)
    }

    func testSleepTimerRestoresCountdownAndStopsAtTrackEnd() {
        let app = XCUIApplication()
        let id = UUID().uuidString
        let title = "A3 audio \(id)"
        app.launchEnvironment["EARHAVEN_UI_TEST_TONE_ID"] = id
        app.launch()

        let track = app.buttons[title]
        XCTAssertTrue(track.waitForExistence(timeout: 15))
        track.tap()
        let status = app.staticTexts["player.status"]
        let timer = app.buttons["player.sleep-timer"]
        let activeTimer = app.staticTexts["sleep-timer.active"]
        let cancel = app.buttons["sleep-timer.cancel"]
        let done = app.buttons["sleep-timer.done"]
        let toggle = app.buttons["player.toggle"]

        waitForLabel("正在播放", on: status)
        toggle.tap()
        waitForLabel("已暂停", on: status)
        timer.tap()
        XCTAssertTrue(done.waitForExistence(timeout: 10))
        app.buttons["sleep-timer.preset.10"].tap()
        let countdownVisible = NSPredicate(format: "exists == YES AND label BEGINSWITH %@", "剩余 ")
        waitUntil(activeTimer, predicate: countdownVisible)

        app.terminate()
        app.launchEnvironment.removeValue(forKey: "EARHAVEN_UI_TEST_TONE_ID")
        app.launch()
        waitForLabel(title, on: app.staticTexts["player.title"])
        waitForLabel("已暂停", on: status)
        timer.tap()
        waitUntil(activeTimer, predicate: countdownVisible)
        cancel.tap()
        waitUntil(activeTimer, predicate: NSPredicate(format: "exists == NO"))

        app.buttons["sleep-timer.queue"].tap()
        waitForLabel("播完列表", on: activeTimer)
        app.buttons["sleep-timer.current"].tap()
        waitForLabel("播完当前", on: activeTimer)
        done.tap()

        let slider = app.sliders["player.seek"]
        waitUntil(slider, predicate: NSPredicate(format: "exists == YES AND enabled == YES"))
        slider.adjust(toNormalizedSliderPosition: 0.80)
        let position = app.staticTexts["player.position"]
        waitUntil(position, predicate: NSPredicate(format: "exists == YES AND label IN %@", ["0:15", "0:16", "0:17"]))
        toggle.tap()
        waitForLabel("播放结束", on: status, timeout: 15)
        timer.tap()
        XCTAssertTrue(done.waitForExistence(timeout: 10))
        XCTAssertFalse(activeTimer.exists)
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
