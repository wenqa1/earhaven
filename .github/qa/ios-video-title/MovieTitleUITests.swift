import Foundation
import UIKit
import XCTest

// Staged only in a disposable UI-test target, never in the production app.
final class MovieTitleUITests: XCTestCase {
    @MainActor func testEnglishAX5() async throws {
        try await exercise("en-US", locale: "en_US", setting: "english", library: "Library", menu: "Track actions",
                           play: "Play", pause: "Pause",
                           title: "A quiet night under the old observatory with rainfall on cedar trees and a long walk beside the far northern bank before the FINAL HARBOR WORDS")
    }

    @MainActor func testTraditionalAX5() async throws {
        try await exercise("zh-Hant", locale: "zh_TW", setting: "traditionalChinese", library: "音樂庫", menu: "曲目操作",
                           play: "播放", pause: "暫停",
                           title: "晚風吹過安靜的湖面和山谷裡的松樹沿著岸邊小路踏著月光聽雨滴落在空屋簷前等雲層慢慢散去直到看見最後一盞歸航燈光")
    }

    @MainActor private func exercise(_ language: String, locale: String, setting: String,
                                     library: String, menu: String, play: String, pause: String,
                                     title name: String) async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\"\(language)\")", "-AppleLocale", locale, "-appearance.language", setting]
        app.launch()
        defer { app.terminate() }
        let tab = app.tabBars.buttons[library]
        XCTAssertTrue(tab.waitForExistence(timeout: 12))
        XCTAssertTrue(tab.isHittable)
        tab.tap()
        let label = #"\A"# + NSRegularExpression.escapedPattern(for: name) + #"(?:[\p{Zs}\t\r\n]+MP4|[\p{Zs}\t\r\n]*[,，、][\p{Zs}\t\r\n]*MP4)?\z"#
        let rows = app.buttons.matching(NSPredicate(format: "label MATCHES %@", label))
        XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 12))
        XCTAssertEqual(rows.count, 1)
        try await step(.libraryRowReach) { try await reach(app, down: true) { rows.firstMatch.isHittable } }
        rows.firstMatch.tap()

        var title: XCUIElement { app.staticTexts.matching(NSPredicate(format: "label == %@", name)).firstMatch }
        var back: XCUIElement { app.buttons[library] }
        var more: XCUIElement { app.buttons[menu] }
        var toggle: XCUIElement { app.buttons["player.playPause"] }
        var seek: XCUIElement { app.sliders["player.seek"] }
        var frame: XCUIElement { app.descendants(matching: .any).matching(identifier: "video.frame").firstMatch }
        XCTAssertTrue(frame.waitForExistence(timeout: 12))
        XCTAssertFalse(app.tabBars.firstMatch.exists)
        try await step(.movieControlsReach) { try await reach(app, down: true) { toggle.isHittable && seek.exists } }
        if toggle.label == play { toggle.tap() }
        try await step(.playbackStart) { try await wait { toggle.label == pause && self.elapsed(seek) } }
        toggle.tap()
        try await step(.playbackPause) { try await wait { toggle.label == play && self.elapsed(seek) } }
        try await Task.sleep(nanoseconds: 650_000_000)
        let time = try XCTUnwrap(seek.value as? String)
        XCTAssertTrue(elapsed(seek))
        try await Task.sleep(nanoseconds: 650_000_000)
        XCTAssertEqual(seek.value as? String, time)

        try await step(.headerReach) {
            try await reach(app, down: false) { self.target(back) && self.target(more) && title.exists }
        }
        XCTAssertTrue(back.frame.maxX <= title.frame.minX && more.frame.minX >= title.frame.maxX)
        XCTAssertEqual(back.frame.minY, more.frame.minY, accuracy: 2)
        XCTAssertGreaterThanOrEqual(title.frame.height, 180)
        try await step(.headerTopFrame) { try attach(language + "-top", title: title, in: app) }
        let bottom = app.frame.maxY - 36
        for index in 1...2 where title.frame.maxY > bottom {
            let oldY = title.frame.minY
            try await step(.headerTailScroll) { try scroll(app, down: true, span: 0.36) }
            try await step(.headerTailMoved) { try await wait { title.exists && title.frame.minY < oldY - 24 } }
            try await step(.headerTailFrame) { try attach(language + "-tail-\(index)", title: title, in: app) }
        }
        XCTAssertLessThanOrEqual(title.frame.maxY, bottom)
        try await step(.controlsReturn) { try await reach(app, down: true) { toggle.isHittable && seek.exists } }
        XCTAssertEqual(toggle.label, play)
        XCTAssertEqual(seek.value as? String, time)
    }

    @MainActor private func target(_ element: XCUIElement) -> Bool {
        element.exists && element.isHittable && element.isEnabled &&
        min(element.frame.width, element.frame.height) >= 44
    }

    @MainActor private func elapsed(_ seek: XCUIElement) -> Bool {
        guard seek.exists, let value = seek.value as? String else { return false }
        return value.range(of: "^0:(0[1-9]|[1-3][0-9]|4[0-7])$", options: .regularExpression) != nil
    }

    @MainActor private func attach(_ name: String, title: XCUIElement, in app: XCUIApplication) throws {
        XCTAssertEqual(app.frame.size, CGSize(width: 440, height: 956))
        let inset = app.frame.inset(by: .init(top: 64, left: 0, bottom: 36, right: 0))
        let box = title.frame.intersection(inset)
        guard !box.isNull, box.width >= 120, box.height >= 24 else { throw Unconfirmed.geometry }
        let left = Int(floor(box.minX * 3)), top = Int(floor(box.minY * 3))
        let right = Int(ceil(box.maxX * 3)), bottom = Int(ceil(box.maxY * 3))
        let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screenshot.name = name
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let data = try JSONSerialization.data(withJSONObject: ["movie.header": [left, top, right-left, bottom-top]])
        let geometry = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        geometry.name = name + "-crop"
        geometry.lifetime = .keepAlways
        add(geometry)
    }

    @MainActor private func scroll(_ app: XCUIApplication, down: Bool, span: CGFloat = 0.50) throws {
        let view = app.scrollViews.firstMatch
        guard view.exists && view.isHittable else { throw Unconfirmed.geometry }
        let start = 0.5 + (down ? span : -span) / 2
        let end = 1 - start
        let a = view.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: start))
        let b = view.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: end))
        a.press(forDuration: 0.05, thenDragTo: b)
    }

    @MainActor private func reach(_ app: XCUIApplication, down: Bool, _ predicate: () -> Bool) async throws {
        for _ in 0..<6 {
            if predicate() { return }
            try scroll(app, down: down)
            try await Task.sleep(nanoseconds: 260_000_000)
        }
        try await wait(predicate)
    }

    @MainActor private func wait(_ predicate: () -> Bool) async throws {
        let clock = ContinuousClock()
        let end = clock.now.advanced(by: .seconds(12))
        repeat {
            if predicate() { return }
            try await Task.sleep(nanoseconds: 180_000_000)
        } while clock.now < end
        throw Unconfirmed.timeout
    }

    private enum Step: String {
        case libraryRowReach = "library-row-reach"
        case movieControlsReach = "movie-controls-reach"
        case playbackStart = "playback-start"
        case playbackPause = "playback-pause"
        case headerReach = "header-reach"
        case headerTopFrame = "header-top-frame"
        case headerTailScroll = "header-tail-scroll"
        case headerTailMoved = "header-tail-moved"
        case headerTailFrame = "header-tail-frame"
        case controlsReturn = "controls-return"
    }

    @MainActor private func step(_ name: Step, _ body: @MainActor () async throws -> Void) async throws {
        do { try await body() }
        catch let reason as Unconfirmed {
            // Never stringify a payload, assertion argument, title or device path.
            let code = reason == .timeout ? "timeout" : "geometry"
            XCTFail("EH-TITLE-STEP:" + name.rawValue + ":" + code)
            throw reason
        }
    }

    private enum Unconfirmed: Error { case geometry, timeout }
}
