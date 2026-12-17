import Foundation
import XCTest

/// Normal launch only. No screenshot routes or production test controls.
final class QueueOrderUITests: XCTestCase {
    @MainActor
    func testMoveUpcomingFromLibrary() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\"zh-Hans\")", "-AppleLocale", "zh_CN"]
        app.launch()
        defer { app.terminate() }
        let library = app.tabBars.buttons["音乐库"]
        let toggle = app.buttons["player.playPause"]
        try await confirm("home") {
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
        try await confirm("library-tags") {
            library.isSelected && app.textFields["library.searchField"].exists &&
            neon.count == 1 && amber.count == 1 && ready(neon.firstMatch, in: app) &&
            app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "03-untagged")).count == 1
        }
        neon.firstMatch.tap()
        let title = app.staticTexts["player.immersiveTitle"]
        let seek = app.sliders["player.seek"]
        let queue = app.buttons["播放队列"]
        try await confirm("playing") {
            toggle.exists && toggle.label == "暂停" && toggle.isHittable &&
            seek.exists && seek.isEnabled && elapsed(seek) != nil
        }
        toggle.tap()
        try await confirm("paused") {
            toggle.label == "播放" && title.exists && title.label == "Neon Tides" &&
            ready(queue, in: app) && queue.value as? String == "下一首 Amber Avenue" &&
            elapsed(seek) != nil
        }
        // Read after pause settles. A zero clock would not detect a restart at zero.
        try await Task.sleep(for: .milliseconds(550))
        let time = try XCTUnwrap(elapsed(seek))
        try await confirm("stable-pause") {
            toggle.label == "播放" && elapsed(seek) == time && title.label == "Neon Tides"
        }
        queue.tap()

        let done = app.navigationBars.buttons["完成"]
        let up = app.buttons.matching(NSPredicate(format: "label == %@ AND value == %@", "上移", "03-untagged.wav"))
        let other = app.buttons.matching(NSPredicate(format: "label == %@ AND value == %@", "上移", "02-encoded.m4a"))
        try await confirm("queue-tags") {
            done.exists && done.isHittable && app.staticTexts["接下来播放"].exists &&
            row(app, "Neon Tides", "01-encoded.m4a") && row(app, "Amber Avenue", "02-encoded.m4a") &&
            row(app, "03-untagged", "WAV") && up.count == 1 && other.count == 1
        }
        try await confirm("queue-before") {
            ready(up.firstMatch, in: app) && !other.firstMatch.isEnabled &&
            other.firstMatch.frame.maxY <= up.firstMatch.frame.minY
        }
        capture("Queue-Before")
        up.firstMatch.tap()
        try await confirm("queue-after") {
            up.count == 1 && other.count == 1 && !up.firstMatch.isEnabled &&
            ready(other.firstMatch, in: app) && up.firstMatch.frame.maxY <= other.firstMatch.frame.minY &&
            row(app, "Neon Tides", "01-encoded.m4a") && row(app, "Amber Avenue", "02-encoded.m4a") &&
            row(app, "03-untagged", "WAV") && done.isHittable
        }
        // The current row never changes. Capture only once the reorder animation settles.
        try await Task.sleep(for: .milliseconds(350))
        capture("Queue-After")
        done.tap()
        try await confirm("returned") {
            !done.exists && app.state == .runningForeground && title.exists && title.label == "Neon Tides" &&
            toggle.exists && toggle.label == "播放" && toggle.isHittable && queue.exists &&
            queue.value as? String == "下一首 03-untagged" && elapsed(seek) == time
        }
        try await Task.sleep(for: .milliseconds(1200))
        try await confirm("still-paused") {
            toggle.label == "播放" && title.label == "Neon Tides" &&
            queue.value as? String == "下一首 03-untagged" && elapsed(seek) == time
        }
        let returned = try XCTUnwrap(elapsed(seek))

        // Actually follow the new queue. A changed “Up Next” label alone is not playback.
        let next = app.buttons.matching(NSPredicate(format: "label == %@", "下一首"))
        try await confirm("next-ready") {
            next.count == 1 && ready(next.firstMatch, in: app) &&
            toggle.label == "播放" && elapsed(seek) == time
        }
        next.firstMatch.tap()
        try await confirm("next-playing") {
            title.label == "03-untagged" && queue.value as? String == "下一首 Amber Avenue" &&
            toggle.label == "暂停" && ready(toggle, in: app) && seek.isEnabled && elapsed(seek) != nil
        }
        let first = try XCTUnwrap(elapsed(seek))
        try await confirm("next-advancing") {
            title.label == "03-untagged" && toggle.label == "暂停" &&
            queue.value as? String == "下一首 Amber Avenue" && (elapsed(seek) ?? 0) > first
        }
        let advanced = try XCTUnwrap(elapsed(seek))
        toggle.tap()
        try await confirm("next-paused") {
            title.label == "03-untagged" && toggle.label == "播放" && (elapsed(seek) ?? 0) >= advanced
        }
        try await Task.sleep(for: .milliseconds(550))
        let stopped = try XCTUnwrap(elapsed(seek))
        try await Task.sleep(for: .milliseconds(1200))
        try await confirm("next-still-paused") {
            app.state == .runningForeground && title.label == "03-untagged" && toggle.label == "播放" &&
            queue.value as? String == "下一首 Amber Avenue" && elapsed(seek) == stopped
        }
        let settled = try XCTUnwrap(elapsed(seek))
        // No UI hierarchy, media names or simulator paths leave this test.
        let times = ["paused": time, "returned": returned, "nextFirst": first, "nextAdvanced": advanced,
                     "nextPaused": stopped, "nextSettled": settled]
        let data = try JSONSerialization.data(withJSONObject: times)
        let receipt = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        receipt.name = "Queue-Clock"
        receipt.lifetime = .keepAlways
        add(receipt)

        // Preserve the existing queue images and clock receipt. This additional
        // normal-launch path must also pass before the host releases them.
        try await verifyQueueSleepAfterFavorite(app)
    }

    @MainActor private func verifyQueueSleepAfterFavorite(_ app: XCUIApplication) async throws {
        let library = app.tabBars.buttons["音乐库"]
        let exit = app.buttons["player.exit"]
        let title = app.staticTexts["player.immersiveTitle"]
        let seek = app.sliders["player.seek"]
        let toggle = app.buttons["player.playPause"]
        let queue = app.buttons["播放队列"]
        let timer = app.buttons["sleepTimer.open"]
        let addFavorite = app.buttons["加入收藏"]
        let removeFavorite = app.buttons["取消收藏"]
        let favorites = app.buttons["收藏"]
        let neon = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@",
                                                    "Neon Tides", "深海来信"))
        let amber = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@",
                                                     "Amber Avenue", "琥珀夜"))
        try await confirm("sleep-library") { ready(exit, in: app) }
        exit.tap()
        try await confirm("sleep-library") {
            library.isSelected && neon.count == 1 && amber.count == 1 && ready(neon.firstMatch, in: app)
        }
        neon.firstMatch.tap()
        try await confirm("sleep-nonzero") {
            title.exists && title.label == "Neon Tides" && ready(toggle, in: app) &&
            toggle.label == "暂停" && queue.value as? String == "下一首 Amber Avenue" &&
            (6...14).contains(elapsed(seek) ?? 0)
        }
        toggle.tap()
        try await confirm("sleep-paused") {
            toggle.label == "播放" && elapsed(seek) != nil && ready(addFavorite, in: app)
        }
        addFavorite.tap()
        try await confirm("sleep-favorited") {
            removeFavorite.exists && !addFavorite.exists && timer.value as? String == "当前未开启定时"
        }
        try await armQueueSleep(app, stage: "sleep-original")
        let before = try XCTUnwrap(elapsed(seek))
        try await confirm("sleep-original-armed") {
            ready(exit, in: app) && toggle.label == "播放" && elapsed(seek) == before && before >= 6
        }

        exit.tap()
        try await confirm("sleep-favorites") { library.isSelected && ready(favorites, in: app) }
        favorites.tap()
        try await confirm("sleep-favorites") {
            favorites.isSelected && neon.count == 1 && amber.count == 0 && ready(neon.firstMatch, in: app)
        }
        let clock = ContinuousClock()
        let entered = clock.now
        neon.firstMatch.tap()
        try await confirm("sleep-old-canceled") {
            title.exists && title.label == "Neon Tides" && ready(toggle, in: app) &&
            toggle.label == "暂停" && queue.exists && (queue.value as? String ?? "").isEmpty &&
            timer.value as? String == "当前未开启定时" && !app.buttons["定时已结束"].exists
        }
        toggle.tap()
        try await confirm("sleep-retained-position") {
            guard toggle.label == "播放", let after = elapsed(seek) else { return false }
            // A decoder restart at zero cannot advance farther than the real time
            // since the library tap, even if a slow CI host masks a brief reset.
            return after >= before && Int64(after) > entered.duration(to: clock.now).components.seconds
        }
        try await armQueueSleep(app, stage: "sleep-favorite")
    }

    @MainActor private func armQueueSleep(_ app: XCUIApplication, stage: String) async throws {
        let timer = app.buttons["sleepTimer.open"]
        let choice = app.buttons["sleepTimer.endQueue"]
        let done = app.navigationBars.buttons["完成"]
        try await confirm(stage + "-sheet") { ready(timer, in: app) }
        timer.tap()
        try await confirm(stage + "-sheet") { done.exists && done.isHittable }
        // The medium detent may put the action below the fold. Swipe inside its
        // List, not over the underlying player's controls. Don't tap a hidden row.
        for _ in 0..<3 where !choice.isHittable {
            guard let list = [app.collectionViews.firstMatch, app.tables.firstMatch]
                .first(where: { $0.exists && $0.isHittable }) else { break }
            list.swipeUp()
        }
        try await confirm(stage + "-enabled") {
            done.exists && choice.exists && choice.isEnabled && choice.isHittable
        }
        choice.tap()
        try await confirm(stage + "-armed") { done.exists && done.isHittable }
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

    @MainActor private func row(_ app: XCUIApplication, _ title: String, _ detail: String) -> Bool {
        // SwiftUI combines both text lines into one accessibility element.
        let query = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", title, detail))
        return query.count == 1 && app.frame.contains(query.firstMatch.frame)
    }

    @MainActor private func ready(_ element: XCUIElement, in app: XCUIApplication) -> Bool {
        guard element.exists && element.isEnabled && element.isHittable else { return false }
        let frame = element.frame
        return min(frame.width, frame.height) >= 44 && app.frame.insetBy(dx: -1, dy: -1).contains(frame)
    }

    @MainActor private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor private func confirm(_ point: String, _ check: () -> Bool) async throws {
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
