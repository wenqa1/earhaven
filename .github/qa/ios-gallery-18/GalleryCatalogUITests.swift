import Foundation
import XCTest

/// Ordinary Settings navigation on the fresh app. No launch hook, media, injected preference or app source change.
final class GalleryCatalogUITests: XCTestCase {
    @MainActor
    func testSettingsGalleryPreviewApplyAndReset() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en-US)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        let settings = app.buttons["Appearance & language"]
        let appearanceMarker = app.buttons["appearance.style.mist"]
        try await confirm("listen") { ready(settings, in: app) && !appearanceMarker.exists }
        settings.tap()
        try await confirm("appearance") { ready(appearanceMarker, in: app) }

        let entry = app.buttons["extensionGallery.open"]
        let appearanceScroll = app.scrollViews.containing(.button, identifier: "appearance.style.mist").firstMatch
        for _ in 0..<5 where !ready(entry, in: app) {
            try await confirm("settings-scroll") { appearanceScroll.exists && appearanceScroll.isHittable }
            appearanceScroll.swipeUp(velocity: .slow)
        }
        try await confirm("entry") { ready(entry, in: app) }
        entry.tap()

        let compact = app.buttons["extensionGallery.layout.compact"]
        let close = app.buttons["extensionGallery.close"]
        let apply = app.buttons["extensionGallery.apply"]
        let reset = app.buttons["extensionGallery.reset"]
        try await confirm("default-catalog") { catalog(app, selected: "immersive") && !reset.exists }
        try await Task.sleep(for: .milliseconds(350))
        try await confirm("default-capture") { catalog(app, selected: "immersive") && !reset.exists }
        capture("Gallery-Default")

        compact.tap()
        try await confirm("compact-preview") { ready(apply, in: app) && !compact.isHittable }
        try await back(app, close: close)
        try await confirm("preview-cancel") { catalog(app, selected: "immersive") && !reset.exists }

        compact.tap()
        try await confirm("apply-ready") { ready(apply, in: app) && !compact.isHittable }
        apply.tap()
        try await confirm("applied-detail") { apply.exists && !apply.isEnabled &&
            app.buttons["extensionGallery.disable"].exists }
        try await back(app, close: close)
        try await confirm("applied-catalog") { catalog(app, selected: "compact") && reset.exists }
        try await Task.sleep(for: .milliseconds(350))
        try await confirm("applied-capture") { catalog(app, selected: "compact") && reset.exists }
        capture("Gallery-Applied")

        // Keep both original screenshot states. Then test the secondary actions
        // through the actual route, without seeding or writing preferences here.
        let disable = app.buttons["extensionGallery.disable"]
        let cancel = app.buttons["extensionGallery.cancelDefault"]
        let restore = app.buttons["extensionGallery.confirmDefault"]
        compact.tap()
        try await confirm("disable-ready") {
            ready(disable, in: app) && apply.exists && !apply.isEnabled
        }
        disable.tap()
        try await confirm("disable-choice") {
            ready(restore, in: app) && ready(cancel, in: app) && !disable.isHittable
        }
        cancel.tap()
        try await confirm("disable-cancelled") {
            ready(disable, in: app) && apply.exists && !apply.isEnabled && !restore.exists
        }
        try await back(app, close: close)
        try await confirm("reset-ready") {
            catalog(app, selected: "compact") && ready(reset, in: app)
        }
        reset.tap()
        try await confirm("reset-choice") {
            ready(restore, in: app) && ready(cancel, in: app) && !reset.isHittable
        }
        restore.tap()
        try await confirm("reset-confirmed") {
            catalog(app, selected: "immersive") && !reset.exists && !restore.exists
        }

        close.tap()
        try await confirm("settings-return") { ready(entry, in: app) && !close.exists && !compact.exists }
    }

    @MainActor
    private func ready(_ control: XCUIElement, in app: XCUIApplication) -> Bool {
        guard control.exists && control.isEnabled && control.isHittable else { return false }
        let f = control.frame
        return min(f.width, f.height) >= 44 && app.frame.insetBy(dx: -1, dy: -1).contains(f)
    }

    @MainActor
    private func catalog(_ app: XCUIApplication, selected: String) -> Bool {
        let close = app.buttons["extensionGallery.close"]
        let rows = [("immersive", "Immersive cover"), ("compact", "Compact controls"), ("lyrics-first", "Lyrics first")]
        guard app.state == .runningForeground, ready(close, in: app),
              !app.buttons["extensionGallery.apply"].exists else { return false }
        let scroll = app.scrollViews.containing(.button, identifier: "extensionGallery.layout.immersive").firstMatch
        guard scroll.exists && scroll.isHittable else { return false }
        var bottom = scroll.frame.minY
        for (key, title) in rows {
            let query = app.buttons.matching(identifier: "extensionGallery.layout." + key)
            guard query.count == 1 else { return false }
            let row = query.firstMatch
            let status = key == selected ? "Currently applied" : "Not applied"
            let opposite = key == selected ? "Not applied" : "Currently applied"
            let text = row.label + " " + (row.value as? String ?? "")
            let frame = row.frame
            guard ready(row, in: app), scroll.frame.insetBy(dx: -1, dy: -1).contains(frame),
                  frame.minY >= bottom, text.contains(title), text.contains("Built in"),
                  text.contains(status), !text.contains(opposite) else { return false }
            bottom = frame.maxY
        }
        return true
    }

    @MainActor
    private func back(_ app: XCUIApplication, close: XCUIElement) async throws {
        // Select the only other reachable button on the gallery's own navigation bar.
        // Never tap inferred coordinates or the underlying Settings sheet's Done.
        let bar = app.navigationBars.containing(.button, identifier: "extensionGallery.close").firstMatch
        let candidates = bar.buttons.matching(NSPredicate(format: "identifier != %@ AND label != %@",
                                                          "extensionGallery.close", "Close extensions"))
        try await confirm("gallery-back") {
            ready(close, in: app) && bar.exists && candidates.count == 1 &&
                candidates.firstMatch.exists && candidates.firstMatch.isEnabled && candidates.firstMatch.isHittable
        }
        candidates.firstMatch.tap()
    }

    @MainActor
    private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor
    private func confirm(_ point: String, _ check: () -> Bool) async throws {
        let clock = ContinuousClock()
        let end = clock.now.advanced(by: .seconds(16))
        repeat {
            if check() { return }
            try await clock.sleep(for: .milliseconds(200))
        } while clock.now < end
        XCTFail("[gallery-tap:" + point + "]")
        throw Failure.unconfirmed
    }

    private enum Failure: Error { case unconfirmed }
}
