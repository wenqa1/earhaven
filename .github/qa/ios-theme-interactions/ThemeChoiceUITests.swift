import Foundation
import XCTest

/// XCTest bundle only. No injected defaults or screenshot routes, including on relaunch.
final class ThemeChoiceUITests: XCTestCase {
    @MainActor
    func testThemeChoicesAndGlassPersistence() async throws {
        continueAfterFailure = false
        let page = ThemePage()
        try await page.open()
        try await page.checkChoices("mist", "pine")
        try await page.checkGlass("initial", on: true, frost: "60%", edge: "45%")

        // Traverse a 3 × 6 grid one axis at a time. Every style and every
        // palette is actually tapped from a different state, including Pine.
        let colors = ["pine", "tide", "amber", "iris", "graphite", "coral"]
        var selected = "pine"
        var visited = Set<String>()
        for style in ["recordRoom", "mist", "minimal"] {
            try page.tap(page.app.buttons["appearance.style." + style])
            for color in (selected == "pine" ? colors : Array(colors.reversed())) {
                if color != selected {
                    try page.tap(page.app.buttons["appearance.palette." + color])
                    selected = color
                }
                try await page.checkChoices(style, color)
                XCTAssertTrue(visited.insert(style + ":" + color).inserted)
            }
        }
        XCTAssertEqual(visited.count, 18)
        try await page.checkGlass("after-grid", on: true, frost: "60%", edge: "45%")

        // XCUI slider adjustment is best effort. Only the two read-back
        // percentages and enabled states are evidence, never the requests.
        try page.move(page.frost, to: 0)
        try await page.checkGlass("after-frost", on: true, frost: "0%", edge: "45%")
        try page.move(page.edge, to: 1)
        try await page.checkGlass("after-edge", on: true, frost: "0%", edge: "100%")
        try page.toggle()
        try await page.checkGlass("after-off", on: false, frost: "0%", edge: "100%")

        try await page.relaunch()
        try await page.checkChoices("minimal", "coral")
        try await page.checkGlass("restored-off", on: false, frost: "0%", edge: "100%")
        try page.toggle()
        try await page.checkGlass("after-on", on: true, frost: "0%", edge: "100%")
        try page.toggle()
        try await page.checkGlass("before-reset", on: false, frost: "0%", edge: "100%")
        try page.reset()
        try await page.checkGlass("after-reset", on: true, frost: "60%", edge: "45%")
        try await page.relaunch()
        try await page.checkChoices("minimal", "coral")
        try await page.checkGlass("restored-defaults", on: true, frost: "60%", edge: "45%")
    }
}

@MainActor
private struct ThemePage {
    let app = XCUIApplication()
    private let styles = ["mist": "Mist", "recordRoom": "Record Room", "minimal": "Minimal"]
    private let colors = ["pine": "Pine Mist", "tide": "Deep Tide", "amber": "Amber Room",
                          "iris": "Dusk Iris", "graphite": "Graphite", "coral": "Coral"]
    var frost: XCUIElement { app.sliders["Frost strength"] }
    var edge: XCUIElement { app.sliders["Edge highlight"] }
    private var glass: XCUIElement { app.switches["Frosted glass"] }
    private var settings: XCUIElement { app.buttons["Appearance & language"] }
    private var first: XCUIElement { app.buttons["appearance.style.mist"] }

    func open() async throws {
        app.launchArguments = ["-AppleLanguages", "(en-US)", "-AppleLocale", "en_US"]
        app.launch()
        try await confirm("home", seconds: 18) { settings.exists && settings.isHittable && !first.exists }
        try tap(settings)
        try await confirm("settings") { first.exists && first.isHittable }
    }

    func relaunch() async throws {
        try tap(app.buttons["Done"])
        try await confirm("dismiss") { !first.exists && settings.exists && settings.isHittable }
        app.terminate()
        try await confirm("terminate") { app.state == .notRunning }
        try await open()
    }

    func tap(_ button: XCUIElement) throws {
        try require(button.exists && button.isEnabled && button.isHittable, "tap")
        button.tap()
    }

    func checkChoices(_ style: String, _ color: String) async throws {
        try await confirm("choice") {
            // A single native hierarchy snapshot: no mixed frames during a redraw.
            var nodes: [any XCUIElementSnapshot] = [try app.snapshot()]
            var fields = [String: [any XCUIElementSnapshot]]()
            while let node = nodes.popLast() {
                if node.identifier.hasPrefix("appearance.") {
                    fields[node.identifier, default: []].append(node)
                }
                nodes.append(contentsOf: node.children)
            }
            for (axis, items, expected) in [("style", styles, style), ("palette", colors, color)] {
                for (key, name) in items {
                    guard let hits = fields["appearance." + axis + "." + key], hits.count == 1,
                          let item = hits.first, item.elementType == .button, item.isEnabled,
                          item.label == name, item.isSelected == (key == expected),
                          min(item.frame.height, item.frame.width) >= 44 else { return false }
                }
            }
            guard let summary = fields["appearance.selection"], summary.count == 1,
                  let label = summary.first?.label, let paletteName = colors[color],
                  let styleName = styles[style], label.contains(paletteName) else { return false }
            return label.replacingOccurrences(of: paletteName, with: "").contains(styleName)
        }
    }

    func checkGlass(_ phase: String, on: Bool, frost expectedFrost: String, edge expectedEdge: String) async throws {
        // Keep the original short-circuit order and one shared deadline. Report
        // only the first unmet predicate in the final poll, never UI content.
        var unmet = ""
        func check(_ ok: Bool, _ name: String) -> Bool {
            if !ok { unmet = name }
            return ok
        }
        try await confirm("glass-\(phase)-\(unmet)") {
            check(glass.exists, "switch-presence") &&
            check(frost.exists, "frost-presence") &&
            check(edge.exists, "edge-presence") &&
            check(glass.isEnabled, "switch-enabled") &&
            check((glass.value as? String) == (on ? "1" : "0"), "switch-value") &&
            check(frost.isEnabled == on, "frost-enabled") &&
            check(edge.isEnabled == on, "edge-enabled") &&
            check((frost.value as? String) == expectedFrost, "frost-value") &&
            check((edge.value as? String) == expectedEdge, "edge-value")
        }
    }

    private func reveal(_ element: XCUIElement) throws {
        let scroll = app.scrollViews.containing(.button, identifier: "Reset glass settings").firstMatch
        for _ in 0..<2 where !element.isHittable {
            try require(scroll.exists && scroll.isHittable && element.exists, "scroll")
            if element.frame.midY > app.frame.midY { scroll.swipeUp(velocity: .slow) }
            else { scroll.swipeDown(velocity: .slow) }
        }
        try require(element.isEnabled && element.isHittable, "control")
    }

    func move(_ slider: XCUIElement, to endpoint: CGFloat) throws {
        try reveal(slider)
        slider.adjust(toNormalizedSliderPosition: endpoint)
    }

    func toggle() throws {
        try reveal(glass)
        // SwiftUI may expose the UIKit switch as a child of a labelled row.
        let children = glass.switches.allElementsBoundByIndex
        try require(children.count <= 1, "switch")
        try tap(children.first ?? glass)
    }

    func reset() throws {
        let reset = app.buttons["Reset glass settings"]
        try reveal(reset)
        try tap(reset)
    }

    private func confirm(_ point: @autoclosure () -> String, seconds: Int = 8,
                         _ check: () throws -> Bool) async throws {
        let clock = ContinuousClock()
        let end = clock.now.advanced(by: .seconds(seconds))
        repeat {
            if try check() { return }
            try await clock.sleep(for: .milliseconds(180))
        } while clock.now < end
        try require(false, point())
    }

    private func require(_ ok: Bool, _ point: String) throws {
        if !ok {
            XCTFail("[theme-check:" + point + "]")
            throw Failure.unconfirmed
        }
    }

    private enum Failure: Error { case unconfirmed }
}
