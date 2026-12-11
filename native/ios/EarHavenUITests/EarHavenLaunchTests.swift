import Foundation
import XCTest

final class EarHavenLaunchTests: XCTestCase {
    func testHomeShowsEarHavenBrand() {
        let app = XCUIApplication()
        app.activate()

        let brand = app.staticTexts["home.brand"]
        XCTAssertTrue(brand.waitForExistence(timeout: 10))
        XCTAssertEqual(brand.label, "静听")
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
        waitUntil(position, predicate: NSPredicate(format: "exists == YES AND label IN %@", ["0:15", "0:16", "0:17"]), timeout: 45)
        toggle.tap()
        // 模拟器较慢时音频推进与收尾写入会明显延迟，等待上限按同一比例放宽到 45 秒，断言条件不变。
        waitForLabel("播放结束", on: status, timeout: 45)
        waitForLabel("0:00", on: position, timeout: 45)
        waitForLabel("0:00", on: persistedPosition, timeout: 45)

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
        waitForLabel("播放结束", on: status, timeout: 45)
        timer.tap()
        XCTAssertTrue(done.waitForExistence(timeout: 10))
        XCTAssertFalse(activeTimer.exists)
    }

    func testVideoImportSurvivesRelaunchAndRejectsSilentAndDuplicateFiles() {
        continueAfterFailure = false
        let app = XCUIApplication()
        let id = UUID().uuidString
        let aac = "A5-AAC-\(id)"
        let mp3 = "A5-MP3-\(id)"
        let cancel = "A5-cancel-\(id)"
        app.launchEnvironment["EARHAVEN_UI_TEST_VIDEO_ID"] = id
        app.launchEnvironment["EARHAVEN_UI_TEST_HOLD_EXTRACTION"] = aac
        app.launch()

        let extracting = app.descendants(matching: .any)["import.stage.\(aac).extracting"].firstMatch
        XCTAssertTrue(extracting.waitForExistence(timeout: 15))
        XCTAssertTrue(app.descendants(matching: .any)["import.stage.\(cancel).queued"].firstMatch.exists)
        let canceledJob = app.staticTexts["import.job.\(cancel)"]
        let cancelButton = app.buttons["import.cancel.\(cancel)"]
        reveal(cancelButton, in: app)
        cancelButton.tap()
        waitUntil(canceledJob, predicate: NSPredicate(format: "exists == NO"))
        XCTAssertTrue(extracting.exists)
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "EARHAVEN_UI_TEST_VIDEO_ID")
        app.launchEnvironment.removeValue(forKey: "EARHAVEN_UI_TEST_HOLD_EXTRACTION")
        app.launch()

        let title = app.staticTexts["import.review.title"]
        waitForLabel(aac, on: title, timeout: 30)
        app.terminate()
        app.launchEnvironment["EARHAVEN_UI_TEST_HOLD_CONFIRMATION"] = aac
        app.launch()

        let silent = app.staticTexts["import.failure.A5-silent-\(id)"]
        waitForLabel("文件没有音轨。", on: silent, timeout: 15)
        XCTAssertFalse(canceledJob.exists)
        XCTAssertFalse(app.staticTexts["import.job.A5-duplicate-\(id)"].exists)
        XCTAssertFalse(app.buttons["A5-duplicate-\(id)"].exists)

        let aacJob = app.buttons["import.review.\(aac)"]
        reveal(aacJob, in: app)
        aacJob.tap()
        let frames = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "import.review.frame."))
        XCTAssertTrue(frames.firstMatch.waitForExistence(timeout: 10))
        let frame = frames.firstMatch.isSelected ? frames.element(boundBy: 1) : frames.firstMatch
        reveal(frame, in: app)
        let chosen = app.buttons[frame.identifier]
        chosen.tap()
        XCTAssertTrue(chosen.isSelected)
        let save = app.buttons["import.review.save"]
        reveal(save, in: app)
        save.tap()

        let committing = app.descendants(matching: .any)["import.review.committing"].firstMatch
        XCTAssertTrue(committing.waitForExistence(timeout: 10))
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "EARHAVEN_UI_TEST_HOLD_CONFIRMATION")
        app.launch()
        XCTAssertFalse(app.buttons[aac].exists)
        reveal(aacJob, in: app)
        aacJob.tap()
        reveal(chosen, in: app)
        XCTAssertTrue(chosen.isSelected)
        reveal(save, in: app)
        save.tap()
        waitUntil(aacJob, predicate: NSPredicate(format: "exists == NO"))

        let mp3Job = app.buttons["import.review.\(mp3)"]
        reveal(mp3Job, in: app)
        mp3Job.tap()
        reveal(save, in: app)
        save.tap()
        waitUntil(mp3Job, predicate: NSPredicate(format: "exists == NO"))

        let track = app.buttons[aac]
        reveal(track, in: app)
        track.tap()
        waitForLabel(aac, on: app.staticTexts["player.title"])
        waitUntil(app.staticTexts["player.status"], predicate: NSPredicate(
            format: "exists == YES AND label IN %@", ["正在播放", "播放结束"]
        ))
        XCTAssertTrue(app.buttons[mp3].exists)
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 10), file: file, line: line)
        for _ in 0..<4 where !element.isHittable { app.swipeUp() }
        for _ in 0..<4 where !element.isHittable { app.swipeDown() }
        XCTAssertTrue(element.isHittable, file: file, line: line)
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
