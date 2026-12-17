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
        let timerBars = app.navigationBars.containing(.button, identifier: "完成")
        let bar = timerBars.firstMatch
        let sheetDone = bar.buttons["完成"]
        func sheetToolbar() -> Bool {
            timerBars.count == 1 && bar.exists && sheetDone.exists && sheetDone.isHittable &&
                (bar.identifier == "睡眠定时" || bar.label == "睡眠定时" || bar.staticTexts["睡眠定时"].exists)
        }
        try await confirm(stage + "-open") { ready(timer, in: app) }
        timer.tap()
        try await confirm(stage + "-sheet") { sheetToolbar() }

        // Resize via the sheet chrome, never its scrollable content.
        try await confirm(stage + "-expansion-ready") {
            guard sheetToolbar() else { return false }
            return SleepSheetViewport.isExpanded(toolbar: bar.frame, in: app.frame) ||
                SleepSheetViewport.upwardGesture(toolbar: bar.frame, done: sheetDone.frame, in: app.frame) != nil
        }
        let initial = bar.frame
        let stableWindow = app.frame
        if !SleepSheetViewport.isExpanded(toolbar: initial, in: stableWindow) {
            let gesture = try XCTUnwrap(SleepSheetViewport.upwardGesture(toolbar: initial, done: sheetDone.frame,
                                                                         in: stableWindow))
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: gesture.from.x, dy: gesture.from.y))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: gesture.to.x, dy: gesture.to.y))
            trace(stage + "-raise-from-chrome")
            from.press(forDuration: 0.05, thenDragTo: to)
            try await confirm(stage + "-expanded-after-drag") {
                sheetToolbar() && app.frame == stableWindow &&
                    SleepSheetViewport.didExpand(from: initial, to: bar.frame, in: stableWindow)
            }
        }
        let inactive = app.staticTexts["当前未开启定时"]
        try await confirm(stage + "-expanded-top") {
            sheetToolbar() && SleepSheetViewport.isExpanded(toolbar: bar.frame, in: app.frame) &&
                visibleInSheet(inactive, toolbar: bar, in: app)
        }
        try await confirm(stage + "-enabled") {
            sheetToolbar() && SleepSheetViewport.isExpanded(toolbar: bar.frame, in: app.frame) &&
                visibleInSheet(choice, toolbar: bar, in: app) && choice.isEnabled
        }
        trace(stage + "-tap-choice")
        choice.tap()
        // Verify the actual sheet plan independently of the player's AX value.
        let activeHint = app.staticTexts["按当前队列顺序播完剩余曲目后暂停。新队列会取消定时。"]
        let cancelTimer = app.buttons["取消定时"]
        func seesArmedSheet() -> Bool {
            sheetToolbar() && visibleInSheet(activeHint, toolbar: bar, in: app) &&
                visibleInSheet(cancelTimer, toolbar: bar, in: app) && cancelTimer.isEnabled
        }
        var sheetCheck = stage + "-sheet-no-toolbar"
        try await confirm(stage + "-sheet-committed", failurePoint: { sheetCheck }) {
            sheetCheck = stage + "-sheet-no-toolbar"
            trace(sheetCheck)
            guard sheetToolbar() else { return false }
            sheetCheck = stage + "-sheet-viewport-lost"
            trace(sheetCheck)
            guard SleepSheetViewport.isExpanded(toolbar: bar.frame, in: app.frame) else { return false }
            sheetCheck = stage + "-sheet-no-queue-hint"
            trace(sheetCheck)
            guard visibleInSheet(activeHint, toolbar: bar, in: app) else { return false }
            sheetCheck = stage + "-sheet-no-cancel"
            trace(sheetCheck)
            return visibleInSheet(cancelTimer, toolbar: bar, in: app) && cancelTimer.isEnabled
        }
        witness(stage + "-sheet")
        try await confirm(stage + "-dismiss") { sheetToolbar() }
        trace(stage + "-tap-done")
        sheetDone.tap()
        var failedGuard = stage + "-armed"
        try await confirm(stage + "-armed", failurePoint: { failedGuard }, diagnose: { [self] in
            // Reopen read-only on AX mismatch; never turn this diagnosis into a pass.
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

    @MainActor private func visibleInSheet(_ element: XCUIElement, toolbar: XCUIElement,
                                           in app: XCUIApplication) -> Bool {
        guard toolbar.exists && element.exists && element.isHittable else { return false }
        return SleepSheetViewport.visible(element.frame, below: toolbar.frame, in: app.frame)
    }

    // Only allowlisted summaries leave the temporary test log.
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


/// Geometry used only by the simulator test, never shipped with the app.
private enum SleepSheetViewport {
    struct Gesture {
        let from: CGPoint   // application-normalized offsets
        let to: CGPoint
    }

    private static func valid(_ rect: CGRect) -> Bool {
        !rect.isNull && !rect.isInfinite && rect.width > 0 && rect.height > 0 &&
            [rect.minX, rect.minY, rect.maxX, rect.maxY].allSatisfy { $0.isFinite }
    }

    private static func containsToolbar(_ toolbar: CGRect, in window: CGRect) -> Bool {
        valid(window) && valid(toolbar) && window.height >= window.width * 1.6 &&
            window.contains(toolbar) && toolbar.width >= window.width * 0.60 &&
            (28...140).contains(toolbar.height)
    }

    static func isExpanded(toolbar: CGRect, in window: CGRect) -> Bool {
        containsToolbar(toolbar, in: window) && toolbar.minY <= window.minY + window.height * 0.25
    }

    static func didExpand(from before: CGRect, to after: CGRect, in window: CGRect) -> Bool {
        containsToolbar(before, in: window) && !isExpanded(toolbar: before, in: window) &&
            isExpanded(toolbar: after, in: window) && before.minY - after.minY >= window.height * 0.12
    }

    static func upwardGesture(toolbar: CGRect, done: CGRect, in window: CGRect) -> Gesture? {
        guard containsToolbar(toolbar, in: window), !isExpanded(toolbar: toolbar, in: window),
              valid(done), toolbar.insetBy(dx: -2, dy: -2).contains(done) else { return nil }
        // Centered upper header/handle zone, never on Done, a list row, or the app below the sheet.
        let start = CGPoint(x: toolbar.midX, y: toolbar.minY + min(12, toolbar.height * 0.25))
        let end = CGPoint(x: start.x, y: window.minY + window.height * 0.12)
        guard toolbar.contains(start), !done.insetBy(dx: -12, dy: -12).contains(start),
              window.contains(end), start.y - end.y >= window.height * 0.14 else { return nil }
        func normalize(_ point: CGPoint) -> CGPoint {
            CGPoint(x: (point.x - window.minX) / window.width, y: (point.y - window.minY) / window.height)
        }
        return Gesture(from: normalize(start), to: normalize(end))
    }

    static func visible(_ item: CGRect, below toolbar: CGRect, in window: CGRect) -> Bool {
        containsToolbar(toolbar, in: window) && valid(item) && window.contains(item) &&
            item.minY >= toolbar.maxY - 1 && item.midY > toolbar.maxY
    }
}
