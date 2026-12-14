enum LibraryWorkspaceLayout: Equatable {
    case singleColumn, withPlaybackContext

    static func select(width: Double, height: Double, regularWidth: Bool,
                       prefersSingleColumnForText: Bool) -> Self {
        // A keyboard may shrink usable height. Keep presentation and row behavior stable
        // while searching; the independent pane can scroll in a short window.
        guard regularWidth, !prefersSingleColumnForText,
              width.isFinite, height.isFinite, width >= 960, height > 0 else { return .singleColumn }
        return .withPlaybackContext
    }
}
