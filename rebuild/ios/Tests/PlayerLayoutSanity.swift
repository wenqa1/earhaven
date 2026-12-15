import Foundation

@main
struct PlayerLayoutSanity {
    static func main() {
        precondition(PlayerLayout.allCases.map(\.rawValue) == ["immersive", "compact", "lyrics-first"])
        precondition(PlayerLayout.saved("") == .immersive)
        precondition(PlayerLayout.saved("unavailable-extension") == .immersive)
        for layout in PlayerLayout.allCases {
            precondition(PlayerLayout.saved(layout.rawValue) == layout)
            var preview = PlayerLayoutPreview()
            preview.show(layout, applied: .immersive)
            precondition(preview.effective(applied: .immersive) == layout)
            if layout == .immersive { precondition(preview.candidate == nil) }
            preview.discard()
            precondition(preview.effective(applied: .immersive) == .immersive)
        }
        var preview = PlayerLayoutPreview()
        preview.show(.lyricsFirst, applied: .compact)
        precondition(preview.candidate == .lyricsFirst)
        preview.discard()
        precondition(preview.effective(applied: .compact) == .compact)

        let phone = PlayerLayoutMetrics(width: 400, height: 800, accessibilitySize: false)
        precondition(!phone.sideBySide && !phone.controlsFirst)
        let defaultPicture = phone.pictureHeight(for: .immersive, aspect: 16.0 / 9.0)
        precondition(defaultPicture > 156)
        precondition(phone.pictureHeight(for: .compact, aspect: 16.0 / 9.0) <= defaultPicture)
        precondition(phone.pictureHeight(for: .lyricsFirst, aspect: 16.0 / 9.0) >= 116)

        let wide = PlayerLayoutMetrics(width: 1024, height: 768, accessibilitySize: false)
        precondition(wide.sideBySide && !wide.controlsFirst)
        precondition(wide.pictureHeight(for: .immersive, aspect: 16.0 / 9.0) == 638)
        let accessible = PlayerLayoutMetrics(width: 1024, height: 768, accessibilitySize: true)
        precondition(!accessible.sideBySide && accessible.controlsFirst)
        let rtl = PlayerLayoutMetrics(width: 1024, height: 768, accessibilitySize: false, leftToRight: false)
        precondition(!rtl.sideBySide && rtl.controlsFirst)
        let short = PlayerLayoutMetrics(width: 400, height: 520, accessibilitySize: false)
        precondition(short.controlsFirst)
        let malformed = PlayerLayoutMetrics(width: .infinity, height: .nan, accessibilitySize: false)
        precondition(malformed.controlsFirst && !malformed.sideBySide)
        for layout in PlayerLayout.allCases {
            precondition(malformed.pictureHeight(for: layout, aspect: .nan).isFinite)
        }
        print("Player layout identity, preview-only state and accessible geometry passed.")
    }
}
