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
        let originalSheetArmed = try await armQueueSleep(app, stage: "sleep-original")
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
        let favoriteSheetArmed = try await armQueueSleep(app, stage: "sleep-favorite")
        let retained = try XCTUnwrap(times["after"])
        try await confirm("sleep-verified") {
            title.label == "Neon Tides" && toggle.label == "播放" &&
            elapsed(seek) == retained && timer.value as? String == "播完队列"
        }
        var proof: [String: Any] = times
        proof["originalSheetArmed"] = originalSheetArmed
        proof["favoriteSheetArmed"] = favoriteSheetArmed
        let data = try JSONSerialization.data(withJSONObject: proof)
        let receipt = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        receipt.name = "Sleep-Clock"
        receipt.lifetime = .keepAlways
        add(receipt)
        trace("sleep-teardown")
    }

    @MainActor private func armQueueSleep(_ app: XCUIApplication, stage: String) async throws -> Bool {
        let timer = app.buttons["sleepTimer.open"]
        let choice = app.buttons["sleepTimer.endQueue"]
        let done = app.navigationBars.buttons["完成"]
        try await confirm(stage + "-open") { ready(timer, in: app) }
        timer.tap()
        try await confirm(stage + "-sheet") { done.exists && done.isHittable }
        // The medium detent may put the action below the fold. Swipe inside its
        // List, not over the underlying player's controls. Don't tap a hidden row.
        let sheetList = [app.collectionViews.firstMatch, app.tables.firstMatch]
        trace(stage + "-reveal-choice")
        for _ in 0..<3 where !choice.exists || !choice.isHittable {
            guard let list = sheetList.first(where: { $0.exists && $0.isHittable }) else { break }
            list.swipeUp()
        }
        try await confirm(stage + "-enabled") {
            done.exists && choice.exists && choice.isEnabled && choice.isHittable
        }
        trace(stage + "-tap-choice")
        choice.tap()
        // Status 1: independently see the actual queue-specific explanation
        // and Cancel Timer button inside the sheet before closing it. Neither
        // comes from the player's separate accessibilityValue binding.
        let activeHint = app.staticTexts["按当前队列顺序播完剩余曲目后暂停。新队列会取消定时。"]
        let cancelTimer = app.buttons["取消定时"]
        func seesArmedSheet() -> Bool {
            done.exists && done.isHittable &&
                activeHint.exists && activeHint.isHittable &&
                cancelTimer.exists && cancelTimer.isEnabled && cancelTimer.isHittable
        }
        trace(stage + "-reveal-state")
        for _ in 0..<3 where !seesArmedSheet() {
            guard done.exists, done.isHittable,
                  let list = sheetList.first(where: { $0.exists && $0.isHittable }) else { break }
            list.swipeDown()
        }
        var sheetCheck = stage + "-sheet-no-toolbar"
        try await confirm(stage + "-sheet-committed", failurePoint: { sheetCheck }) {
            sheetCheck = stage + "-sheet-no-toolbar"
            trace(sheetCheck)
            guard done.exists && done.isHittable else { return false }
            sheetCheck = stage + "-sheet-no-queue-hint"
            trace(sheetCheck)
            guard activeHint.exists && activeHint.isHittable else { return false }
            sheetCheck = stage + "-sheet-no-cancel"
            trace(sheetCheck)
            return cancelTimer.exists && cancelTimer.isEnabled && cancelTimer.isHittable
        }
        witness(stage + "-sheet")
        try await confirm(stage + "-dismiss") { done.exists && done.isHittable }
        trace(stage + "-tap-done")
        done.tap()
        var failedGuard = stage + "-armed"
        try await confirm(stage + "-armed", failurePoint: { failedGuard }, diagnose: { [self] in
            // If only AX value failed after Done, revisit the same actual sheet
            // once, without touching a timer action. A visible active row here
            // proves the discrepancy persists after dismissal, not just before.
            guard failedGuard.hasPrefix(stage + "-value-"), !done.exists, ready(timer, in: app) else { return }
            trace(stage + "-diagnose-reopen")
            timer.tap()
            let clock = ContinuousClock()
            let end = clock.now.advanced(by: .seconds(3))
            repeat {
                if seesArmedSheet() {
                    witness(stage + "-reopened")
                    break
                }
                try await clock.sleep(for: .milliseconds(200))
            } while clock.now < end
        }) {
            // Keep the exact same polling budget and success conditions. On
            // failure, only these fixed summaries can leave Xcode scratch.
            failedGuard = stage + "-sheet-still-open"
            trace(failedGuard)
            guard !done.exists else { return false }
            failedGuard = stage + "-target-not-ready"
            trace(failedGuard)
            guard ready(timer, in: app) else { return false }
            failedGuard = stage + "-value-missing"
            trace(failedGuard)
            let value = timer.value as? String
            if value == "播完队列" { return true }
            if value == "当前未开启定时" {
                failedGuard = stage + "-value-still-off"
            } else if value != nil {
                failedGuard = stage + "-value-unexpected"
            }
            return false
        }
        return true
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

    private func witness(_ observed: String) {
        FileHandle.standardError.write(Data(("[queue-witness:" + observed + "]\n").utf8))
    }

    @MainActor private func confirm(_ point: String, failurePoint: (() -> String)? = nil,
                                   diagnose: (() async throws -> Void)? = nil, _ check: () -> Bool) async throws {
        trace(point)
        let clock = ContinuousClock()
        let limit = clock.now.advanced(by: .seconds(15))
        repeat {
            if check() { return }
            try await clock.sleep(for: .milliseconds(200))
        } while clock.now < limit
        let failure = "[queue-tap:" + (failurePoint?() ?? point) + "]"
        if let diagnose {
            // Preserve the failed guard even if the read-only diagnostic also fails.
            FileHandle.standardError.write(Data((failure + "\n").utf8))
            try await diagnose()
        }
        XCTFail(failure)
        throw Failure.unconfirmed
    }
    private enum Failure: Error { case unconfirmed }
}
