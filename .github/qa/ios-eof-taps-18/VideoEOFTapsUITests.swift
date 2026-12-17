import Foundation
import XCTest

/// Normal app launch, two real taps. No test mode, seek, skip, or synthesized EOF.
final class VideoEOFTapsUITests: XCTestCase {
    private let filmName = "01 雨过杉林"
    private let wavName = "02 暮色回声"

    @MainActor
    func testVideoNaturallyContinuesToWAV() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\"zh-Hans\")", "-AppleLocale", "zh_CN"]
        app.launch()
        defer { app.terminate() }

        let home = app.buttons["home.primaryAction"]
        let play = app.buttons["player.playPause"]
        let seek = app.sliders["player.seek"]
        let title = app.staticTexts["player.immersiveTitle"]
        let movie = app.descendants(matching: .any)["video.frame"]
        let queue = app.buttons["播放队列"]

        func film() -> Bool {
            app.state == .runningForeground && movie.exists && movie.frame.height >= 100 &&
                app.staticTexts[filmName].exists && !title.exists
        }
        func wave() -> Bool {
            app.state == .runningForeground && title.exists && title.label == wavName &&
                app.staticTexts["WAV"].exists && !movie.exists && !app.staticTexts[filmName].exists
        }

        try await until("home", by: now + 15) {
            app.state == .runningForeground && app.tabBars.buttons["听歌"].isSelected &&
                home.exists && home.isEnabled && home.isHittable && home.label == "播放" &&
                home.value as? String == filmName && !play.exists && !movie.exists
        }
        let started = now
        home.tap()
        try await until("film-route", by: started + 15) {
            film() && play.label == "暂停" && queue.exists && queue.value as? String == "下一首 " + wavName
        }
        let first = try await sample("film-clock", seek, since: started, by: started + 17, in: 1...12)
        let mid = try await sample("film-mid", seek, since: started, by: started + 42, in: 21...32)
        try assert("film-before-capture", film() && play.label == "暂停")
        let filmFrame = XCUIScreen.main.screenshot()
        try assert("film-after-capture", film() && play.label == "暂停")

        // From the first tap to WAV playback there is no intervening control action.
        let tail = try await sample("film-tail", seek, since: started, by: started + 67, in: 42...47)
        try assert("film-tail-route", film() && queue.value as? String == "下一首 " + wavName)
        try await until("auto-wave-route", by: started + 74) {
            wave() && play.label == "暂停" && queue.exists && (queue.value as? String ?? "").isEmpty
        }
        let changeAt = now - started
        try assert("wave-not-early", changeAt >= 47.5)
        let wav = try await sample("wave-clock", seek, since: started, by: started + 77, in: 1...9)
        let advance = try await sample("wave-advance", seek, since: started, by: started + wav.wall + 6,
                                       in: (wav.position + 1)...15)
        try await until("pause-hittable", by: started + advance.wall + 4) {
            wave() && play.exists && play.label == "暂停" && play.isEnabled && play.isHittable
        }
        let tappedAt = now - started
        play.tap()
        try await until("pause-settled", by: started + tappedAt + 5) { wave() && play.label == "播放" }
        try await Task.sleep(for: .milliseconds(550))
        let stopped = try XCTUnwrap(elapsed(seek))
        let stoppedAt = now - started
        try assert("pause-nonzero", stopped >= advance.position && stopped < 21)
        try await Task.sleep(for: .milliseconds(2100))
        try assert("pause-held", wave() && play.label == "播放" && elapsed(seek) == stopped)
        let heldAt = now - started
        let wavFrame = XCUIScreen.main.screenshot()
        try assert("wav-after-capture", wave() && play.label == "播放" && elapsed(seek) == stopped)

        // Export nothing from a failed flow; the host separately gates the exact case.
        for (name, frame) in [("EOF-Film", filmFrame), ("EOF-WAV", wavFrame)] {
            let attachment = XCTAttachment(screenshot: frame)
            attachment.name = name
            attachment.lifetime = .keepAlways
            add(attachment)
        }
        let receipt = Clock(filmFirst: first, filmMid: mid, filmTail: tail, wavFirst: wav, wavAdvance: advance,
                            waveUIWall: changeAt, tappedWall: tappedAt, paused: Sample(position: stopped, wall: stoppedAt),
                            held: Sample(position: stopped, wall: heldAt))
        let data = try JSONEncoder().encode(receipt)
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = "EOF-Taps-Clock"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private struct Sample: Encodable { let position: Int; let wall: Double }
    private struct Clock: Encodable {
        let filmFirst, filmMid, filmTail, wavFirst, wavAdvance: Sample
        let waveUIWall, tappedWall: Double
        let paused, held: Sample
    }
    private enum Failure: Error { case unconfirmed }

    private var now: Double { ProcessInfo.processInfo.systemUptime }

    @MainActor private func elapsed(_ slider: XCUIElement) -> Int? {
        guard slider.exists, slider.isEnabled, let text = slider.value as? String,
              text.count == 4, text.hasPrefix("0:"), let value = Int(text.suffix(2)), (0...59).contains(value)
        else { return nil }
        return value
    }

    @MainActor private func sample(_ step: String, _ seek: XCUIElement, since start: Double, by deadline: Double,
                                   in band: ClosedRange<Int>) async throws -> Sample {
        var found: Sample?
        try await until(step, by: deadline) {
            guard let value = elapsed(seek), band.contains(value) else { return false }
            found = Sample(position: value, wall: now - start)
            return true
        }
        return try XCTUnwrap(found)
    }

    @MainActor private func until(_ step: String, by deadline: Double, _ test: () -> Bool) async throws {
        while now < deadline {
            if test(), now < deadline { return }
            try await Task.sleep(for: .milliseconds(240))
        }
        try assert(step, false)
    }

    private func assert(_ step: String, _ ok: Bool) throws {
        guard !ok else { return }
        XCTFail("[eof-tap:" + step + "]")
        throw Failure.unconfirmed
    }
}
