import Foundation
import XCTest

/// Normal launch only. No screenshot routes or production test controls.
final class QueueSleepUITests: XCTestCase {
    @MainActor
    func testQueueEndAcrossFavorites() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\"zh-Hans\")", "-AppleLocale", "zh_CN"]
        trace("sleep-launch")
        app.launch()
        defer { app.terminate() }
        let library = app.tabBars.buttons["音乐库"]
        let toggle = app.buttons["player.playPause"]
        let exit = app.buttons["player.exit"]
        let title = app.staticTexts["player.immersiveTitle"]
        let seek = app.sliders["player.seek"]
        let queue = app.buttons["播放队列"]
        let timer = app.buttons["sleepTimer.open"]
        let addFavorite = app.buttons["加入收藏"]
        let removeFavorite = app.buttons["取消收藏"]
        let favorites = app.buttons["收藏"]
        try await confirm("sleep-home") {
            app.state == .runningForeground && app.tabBars.buttons["听歌"].isSelected &&
            library.isHittable && !toggle.exists && app.buttons["home.primaryAction"].exists &&
            app.buttons["home.primaryAction"].label == "播放"
        }
        library.tap()

        // A favorite/menu button has the title as its value, not its label.
        let neon = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@",
                                                    "Neon Tides", "深海来信"))
        let amber = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@",
                                                     "Amber Avenue", "琥珀夜"))
        try await confirm("sleep-library") {
            library.isSelected && app.textFields["library.searchField"].exists &&
            neon.count == 1 && amber.count == 1 && ready(neon.firstMatch, in: app) &&
            app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "03-untagged")).count == 1
        }
        neon.firstMatch.tap()
        try await confirm("sleep-nonzero") {
            title.exists && title.label == "Neon Tides" && ready(toggle, in: app) &&
            seek.exists && seek.isEnabled && queue.exists &&
            toggle.label == "暂停" && queue.value as? String == "下一首 Amber Avenue" &&
            (6...14).contains(elapsed(seek) ?? 0)
        }
        toggle.tap()
        try await confirm("sleep-paused") {
            toggle.label == "播放" && elapsed(seek) != nil && ready(addFavorite, in: app)
        }
        addFavorite.tap()
        try await confirm("sleep-favorited") {
            removeFavorite.exists && !addFavorite.exists && timer.exists && timer.value as? String == "当前未开启定时"
        }
        try await armQueueSleep(app, stage: "sleep-original")
        let before = try XCTUnwrap(elapsed(seek))
        try await confirm("sleep-original-paused") {
            ready(exit, in: app) && toggle.label == "播放" && elapsed(seek) == before && before >= 6
        }

        exit.tap()
        try await confirm("sleep-return-library") { library.isSelected && ready(favorites, in: app) }
        favorites.tap()
        try await confirm("sleep-favorites") {
            favorites.isSelected && neon.count == 1 && amber.count == 0 &&
            app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "03-untagged")).count == 0 &&
            ready(neon.firstMatch, in: app)
        }
        let clock = ContinuousClock()
        let entered = clock.now
        neon.firstMatch.tap()
        try await confirm("sleep-old-canceled") {
            title.exists && title.label == "Neon Tides" && ready(toggle, in: app) &&
            toggle.label == "暂停" && queue.exists && (queue.value as? String ?? "").isEmpty &&
            timer.exists && timer.value as? String == "当前未开启定时" && !app.buttons["定时已结束"].exists
        }
        toggle.tap()
        try await Task.sleep(for: .milliseconds(550))
        var times = [String: Int]()
        try await confirm("sleep-retained-position") {
            guard toggle.label == "播放", let after = elapsed(seek) else { return false }
            // A decoder restart at zero cannot advance farther than the real time
            // since the library tap. At 1x, its upper limit is the former position
            // plus wall time and a single second of clock quantization.
            let wall = Int(entered.duration(to: clock.now).components.seconds)
            guard after >= before && after > wall && after <= before + wall + 1 else { return false }
            times = ["before": before, "after": after, "wallSeconds": wall]
            return true
        }
        try await armQueueSleep(app, stage: "sleep-favorite")
        let retained = try XCTUnwrap(times["after"])
        try await confirm("sleep-verified") {
            title.label == "Neon Tides" && toggle.label == "播放" &&
            elapsed(seek) == retained && timer.value as? String == "播完队列"
        }
        let data = try JSONSerialization.data(withJSONObject: times)
        let receipt = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        receipt.name = "Sleep-Clock"
        receipt.lifetime = .keepAlways
        add(receipt)
        trace("sleep-teardown")
    }

    @MainActor private func armQueueSleep(_ app: XCUIApplication, stage: String) async throws {
        let timer = app.buttons["sleepTimer.open"]
        let choice = app.buttons["sleepTimer.endQueue"]
        let done = app.navigationBars.buttons["完成"]
        try await confirm(stage + "-open") { ready(timer, in: app) }
        timer.tap()
        try await confirm(stage + "-sheet") { done.exists && done.isHittable }
        // The medium detent may put the action below the fold. Swipe inside its
        // List, not over the underlying player's controls. Don't tap a hidden row.
        for _ in 0..<3 where !choice.exists || !choice.isHittable {
            guard let list = [app.collectionViews.firstMatch, app.tables.firstMatch]
                .first(where: { $0.exists && $0.isHittable }) else { break }
            list.swipeUp()
        }
        try await confirm(stage + "-enabled") {
            done.exists && choice.exists && choice.isEnabled && choice.isHittable
        }
        choice.tap()
        try await confirm(stage + "-dismiss") { done.exists && done.isHittable }
        done.tap()
        try await confirm(stage + "-armed") {
            !done.exists && ready(timer, in: app) && timer.value as? String == "播完队列"
        }
    }

    @MainActor private func elapsed(_ control: XCUIElement) -> Int? {
        guard control.exists, let text = control.value as? String,
              text.range(of: "^0:(0[1-9]|1[0-9])$", options: .regularExpression) != nil else { return nil }
        return Int(text.suffix(2))
    }

    @MainActor private func ready(_ element: XCUIElement, in app: XCUIApplication) -> Bool {
        guard element.exists && element.isEnabled && element.isHittable else { return false }
        let frame = element.frame
        return min(frame.width, frame.height) >= 44 && app.frame.insetBy(dx: -1, dy: -1).contains(frame)
    }

    // Xcode output remains in temporary storage. The host may copy only a
    // recognized checkpoint, never XCTest messages or the view hierarchy.
    private func trace(_ point: String) {
        FileHandle.standardError.write(Data(("[queue-progress:" + point + "]\n").utf8))
    }

    @MainActor private func confirm(_ point: String, _ check: () -> Bool) async throws {
        trace(point)
        let clock = ContinuousClock()
        let limit = clock.now.advanced(by: .seconds(15))
        repeat {
            if check() { return }
            try await clock.sleep(for: .milliseconds(200))
        } while clock.now < limit
        XCTFail("[queue-tap:" + point + "]")
        throw Failure.unconfirmed
    }
    private enum Failure: Error { case unconfirmed }
}
