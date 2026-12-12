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
        waitForRestoredPlayer(in: app, title: title, status: status, position: position, expectedPosition: pausedPosition)

        XCTAssertTrue(slider.isEnabled)
        let finalSeekFraction: CGFloat = 0.80
        slider.adjust(toNormalizedSliderPosition: finalSeekFraction)
        // 播放进度按媒体时间推进，慢速模拟器可能比媒体时长慢数倍。等待上限按“剩余播放时长 ×
        // 允许的减速倍数 + 余量”计算，并以 45 秒作为兜底上限，不再使用固定值。
        let remainingPlayback = Self.simulatorToneDuration * (1 - Double(finalSeekFraction))
        let endTimeout = playbackWaitTimeout(remaining: remainingPlayback)
        waitUntil(position, predicate: NSPredicate(format: "exists == YES AND label IN %@", ["0:15", "0:16", "0:17"]), timeout: endTimeout)
        toggle.tap()
        // 结束状态、播放位置与断点写入在同一轮询窗口内等待，避免三次串行等待叠加超时。
        let finished = waitForAll([
            (status, NSPredicate(format: "exists == YES AND label == %@", "播放结束")),
            (position, NSPredicate(format: "exists == YES AND label == %@", "0:00")),
            (persistedPosition, NSPredicate(format: "exists == YES AND label == %@", "0:00")),
        ], timeout: endTimeout)
        XCTAssertTrue(finished, "播放未在按播放时长计算的 \(endTimeout) 秒内结束")
        // 严格断言保持不变：必须出现“播放结束”，位置与断点都必须归零。
        XCTAssertEqual(status.label, "播放结束")
        XCTAssertEqual(position.label, "0:00")
        XCTAssertEqual(persistedPosition.label, "0:00")

        app.terminate()
        app.launch()
        waitForRestoredPlayer(in: app, title: title, status: status, position: position, expectedPosition: "0:00")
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

    // 模拟器测试音由 LocalPlaybackLibrary.makeSimulatorFixture 生成，固定为 20 秒。
    // 这里只用于把等待上限与真实播放时长关联，断言仍读取界面上的实际标签。
    private static let simulatorToneDuration: TimeInterval = 20
    // CI 抢占模拟器时，播放可能比媒体时长慢数倍；8 倍减速加 10 秒余量覆盖已观测到的约 5.5 倍。
    private static let playbackSlowdownAllowance: Double = 8
    private static let playbackWaitMargin: TimeInterval = 10
    // 保留 45 秒作为兜底上限：真正卡死时仍会失败，不会无限等待。
    private static let backstopTimeout: TimeInterval = 45

    private func playbackWaitTimeout(remaining: TimeInterval) -> TimeInterval {
        min(remaining * Self.playbackSlowdownAllowance + Self.playbackWaitMargin, Self.backstopTimeout)
    }

    /// 同时轮询多个界面条件，共用一个截止时间，避免串行等待把最坏耗时叠加。
    @discardableResult
    private func waitForAll(_ conditions: [(XCUIElement, NSPredicate)], timeout: TimeInterval) -> Bool {
        let expectations = conditions.map { XCTNSPredicateExpectation(predicate: $0.1, object: $0.0) }
        return XCTWaiter.wait(for: expectations, timeout: timeout) == .completed
    }

    /// 冷启动恢复比旧的 10 秒预算慢得多（CI 日志中出现过超过 10 秒才恢复的情况），
    /// 因此把恢复条件合并轮询，仍以 45 秒为兜底上限，并在完成后保留严格断言。
    private func waitForRestoredPlayer(
        in app: XCUIApplication, title: String, status: XCUIElement,
        position: XCUIElement, expectedPosition: String,
        file: StaticString = #filePath, line: UInt = #line
    ) {
        let titleElement = app.staticTexts["player.title"]
        let restored = waitForAll([
            (titleElement, NSPredicate(format: "exists == YES AND label == %@", title)),
            (status, NSPredicate(format: "exists == YES AND label == %@", "已暂停")),
            (position, NSPredicate(format: "exists == YES AND label == %@", expectedPosition)),
        ], timeout: Self.backstopTimeout)
        XCTAssertTrue(restored, "恢复后的播放器未在 \(Self.backstopTimeout) 秒内出现", file: file, line: line)
        XCTAssertEqual(titleElement.label, title, file: file, line: line)
        XCTAssertEqual(status.label, "已暂停", file: file, line: line)
        XCTAssertEqual(position.label, expectedPosition, file: file, line: line)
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
