import XCTest

/// Simulator UI tests only. Launch the normal app and tap the real tab bar.
final class EmptyPlayerUITests: XCTestCase {
    @MainActor
    func testEmptyLibrary() async throws {
        continueAfterFailure = false
        let app = launch()
        defer { app.terminate() }
        let listen = app.tabBars.buttons["听歌"]
        let primary = app.buttons["home.primaryAction"]
        let player = app.tabBars.buttons["正在播放"]
        try await confirm("empty-home") {
            app.state == .runningForeground && listen.isSelected && player.isHittable &&
            primary.exists && primary.isEnabled && primary.label == "导入音频或 MP4"
        }
        player.tap()

        let playerScroll = app.scrollViews.containing(.staticText, identifier: "从一段声音或视频开始").firstMatch
        let emptyTitle = playerScroll.staticTexts["从一段声音或视频开始"]
        let explanation = playerScroll.staticTexts[
            "从「文件」选择音频或带声音的 MP4 视频。静听会保存副本，离线也能播放。"
        ]
        let importAction = playerScroll.buttons.matching(identifier: "导入音频或 MP4")
        try await confirm("empty-tab") {
            player.isSelected && visible(emptyTitle, in: app) && visible(explanation, in: app) &&
            importAction.count == 1 && actionReady(importAction.firstMatch, in: app) &&
            !playerScroll.staticTexts["从音乐库选一首歌"].exists && !app.buttons["player.playPause"].exists
        }
        capture("EarHaven-Empty-Library")
        listen.tap()
        try await confirm("return-listen") { listen.isSelected && primary.exists && !emptyTitle.exists }
    }

    @MainActor
    func testPopulatedUnselectedLibrary() async throws {
        continueAfterFailure = false
        let app = launch()
        defer { app.terminate() }
        let listen = app.tabBars.buttons["听歌"]
        let player = app.tabBars.buttons["正在播放"]
        let primary = app.buttons["home.primaryAction"]
        let fixture = app.staticTexts["home.featuredTitle"]
        try await confirm("fixture-home") {
            app.state == .runningForeground && listen.isSelected && player.isHittable &&
            primary.exists && primary.isEnabled && primary.label == "播放" &&
            fixture.exists && fixture.label == "QA Empty Player Local Sample"
        }
        player.tap()

        let playerScroll = app.scrollViews.containing(.staticText, identifier: "从音乐库选一首歌").firstMatch
        let prompt = playerScroll.staticTexts["从音乐库选一首歌"]
        // The native tab has the same localised label. Match only the card's scroll content.
        let libraryAction = playerScroll.buttons.matching(identifier: "音乐库")
        try await confirm("fixture-tab") {
            player.isSelected && visible(prompt, in: app) && libraryAction.count == 1 &&
            actionReady(libraryAction.firstMatch, in: app) &&
            !playerScroll.staticTexts["从一段声音或视频开始"].exists &&
            !playerScroll.buttons["导入音频或 MP4"].exists && !app.buttons["player.playPause"].exists
        }
        capture("EarHaven-Unselected-Library")
        libraryAction.firstMatch.tap()
        let library = app.tabBars.buttons["音乐库"]
        let search = app.textFields["library.searchField"]
        try await confirm("open-library") {
            library.isSelected && visible(search, in: app) && !prompt.exists
        }
    }

    @MainActor private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\"zh-Hans\")", "-AppleLocale", "zh_CN"]
        app.launch()
        return app
    }

    @MainActor private func visible(_ element: XCUIElement, in app: XCUIApplication) -> Bool {
        guard element.exists else { return false }
        let frame = element.frame
        return !frame.isEmpty && app.frame.insetBy(dx: -1, dy: -1).contains(frame)
    }

    @MainActor private func actionReady(_ element: XCUIElement, in app: XCUIApplication) -> Bool {
        visible(element, in: app) && element.isEnabled && element.isHittable &&
            min(element.frame.width, element.frame.height) >= 44
    }

    @MainActor private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor private func confirm(_ checkpoint: String, _ check: () -> Bool) async throws {
        let clock = ContinuousClock()
        let end = clock.now.advanced(by: .seconds(15))
        repeat {
            if check() { return }
            try await clock.sleep(for: .milliseconds(200))
        } while clock.now < end
        XCTFail("[empty-player-check:" + checkpoint + "]")
        throw Failure.notConfirmed
    }

    private enum Failure: Error { case notConfirmed }
}
