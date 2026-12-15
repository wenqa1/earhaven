import Foundation

/// The host owns all views and controls. Stable built-in identifiers are preferences, not executable plugins.
enum PlayerLayout: String, CaseIterable {
    case immersive, compact
    case lyricsFirst = "lyrics-first"

    static let preferenceKey = "appearance.playerLayout"

    static func saved(_ rawValue: String) -> Self {
        Self(rawValue: rawValue) ?? .immersive
    }
}

struct PlayerLayoutPreview: Equatable {
    private(set) var candidate: PlayerLayout?

    func effective(applied: PlayerLayout) -> PlayerLayout {
        candidate ?? applied
    }

    mutating func show(_ layout: PlayerLayout, applied: PlayerLayout) {
        candidate = layout == applied ? nil : layout
    }

    mutating func discard() { candidate = nil }
}

struct PlayerLayoutMetrics: Equatable {
    let width: CGFloat
    let height: CGFloat
    let sideBySide: Bool
    let controlsFirst: Bool

    init(width: CGFloat, height: CGFloat, accessibilitySize: Bool, leftToRight: Bool = true) {
        let measuredWidth = width.isFinite ? max(0, width) : 0
        let measuredHeight = height.isFinite ? max(0, height) : 0
        self.width = measuredWidth
        self.height = measuredHeight
        sideBySide = measuredWidth >= 720 && measuredWidth > measuredHeight && !accessibilitySize && leftToRight
        controlsFirst = measuredHeight < 560 || accessibilitySize || !leftToRight
    }

    func pictureHeight(for layout: PlayerLayout, aspect: CGFloat) -> CGFloat {
        if sideBySide && layout == .immersive { return max(200, height - 130) }
        let ratio = aspect.isFinite && aspect > 0 ? aspect : 16.0 / 9.0
        let natural = max(0, width - 36) / ratio
        switch layout {
        case .immersive: return max(156, min(natural, height * 0.47))
        case .compact: return max(104, min(natural, height * 0.27, 220))
        case .lyricsFirst: return max(116, min(natural, height * 0.33, 280))
        }
    }
}
