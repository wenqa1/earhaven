import Foundation
import XCTest

/// QA-only. Opens and cancels the actual SwiftUI fileImporter; no document is selected.
final class BackupPickerCancelUITests: XCTestCase {
    @MainActor
    func testCancelSystemBackupPicker() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--earhaven-screenshot-settings", "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        let entry = app.buttons["backupPreview.open"]
        let scroll = app.scrollViews.firstMatch
        let title = app.staticTexts["Appearance & language"].firstMatch
        let settingsReady = try await waitUntil(.seconds(12)) { title.exists || entry.exists }
        XCTAssertTrue(settingsReady && scroll.exists, "app-route: real Settings sheet did not appear")
        openReview(entry, in: scroll)

        let choose = app.buttons["backupPreview.choose"]
        try await requireBlankReview(app, choose: choose)
        choose.tap()

        // Apple documents this bundle ID for Files. Query it only if iOS actually
        // puts it in front; never launch/activate it to manufacture proof.
        let files = XCUIApplication(bundleIdentifier: "com.apple.DocumentsApp")
        let observed = try await waitUntil(.seconds(12)) {
            Self.cancelCandidates(in: app, files: files).count == 1
        }
        guard observed else {
            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.name = "Picker accessibility host diagnostic (not a pass)"
            shot.lifetime = .keepAlways
            add(shot)
            XCTFail("picker-ax-host: could not observe Files Browse/Recents and one hittable English Cancel")
            return
        }
        let cancels = Self.cancelCandidates(in: app, files: files)
        guard cancels.count == 1, let cancel = cancels.first else {
            XCTFail("picker-ax-host: Files Cancel became ambiguous or disappeared before the tap")
            return
        }
        cancel.tap()

        try await requireBlankReview(app, choose: choose)
        let done = app.buttons["backupPreview.done"]
        XCTAssertTrue(done.isHittable, "app-route: Done unavailable after system Cancel")
        done.tap()
        XCTAssertTrue(scroll.waitForExistence(timeout: 8), "app-route: Done did not return to Settings")
        openReview(entry, in: scroll)
        try await requireBlankReview(app, choose: choose)
    }

    @MainActor
    private func openReview(_ entry: XCUIElement, in scroll: XCUIElement) {
        for _ in 0..<4 where !entry.isHittable { scroll.swipeUp() }
        XCTAssertTrue(entry.isHittable, "app-route: Backup Preview entry is not hittable")
        entry.tap()
    }

    @MainActor
    private func requireBlankReview(_ app: XCUIApplication, choose: XCUIElement) async throws {
        let ready = try await waitUntil(.seconds(8)) { choose.exists && choose.isHittable }
        XCTAssertTrue(ready, "app-route: review did not become active")
        for suffix in ["reading", "summary", "problem"] {
            let result = app.descendants(matching: .any).matching(identifier: "backupPreview.\(suffix)").firstMatch
            XCTAssertFalse(result.exists, "app-route: unexpected review state \(suffix)")
        }
    }

    @MainActor
    private func waitUntil(_ timeout: Duration, _ predicate: () -> Bool) async throws -> Bool {
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: timeout)
        while clock.now < deadline {
            if predicate() { return true }
            try await clock.sleep(for: .milliseconds(180))
        }
        return predicate()
    }

    @MainActor
    private static func cancelCandidates(in app: XCUIApplication, files: XCUIApplication) -> [XCUIElement] {
        let roots = files.state == .runningForeground ? [files, app] : [app]
        for root in roots {
            // Never tap an app-level Cancel without independent system Files markers.
            let tabs = root.tabBars.buttons.matching(NSPredicate(format: "label IN %@", argumentArray: [["Browse", "Recents"]]))
            let nav = root.navigationBars.matching(NSPredicate(format: "identifier IN %@", argumentArray: [["Browse", "Recents"]]))
            guard tabs.allElementsBoundByIndex.contains(where: { $0.isHittable }) ||
                  nav.allElementsBoundByIndex.contains(where: { $0.isHittable }) else { continue }
            let cancels = root.buttons.matching(NSPredicate(format: "label == %@", "Cancel"))
                .allElementsBoundByIndex.filter { $0.isHittable }
            if !cancels.isEmpty { return cancels }
        }
        return []
    }
}
