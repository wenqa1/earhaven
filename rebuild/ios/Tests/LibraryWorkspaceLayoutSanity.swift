@main enum LibraryWorkspaceLayoutSanity {
    static func main() {
        let cases: [(Double, Double, Bool, Bool, LibraryWorkspaceLayout)] = [
            (1024, 700, true, false, .withPlaybackContext),
            (960, 520, true, false, .withPlaybackContext),
            (1000, 320, true, false, .withPlaybackContext), // keyboard is visible
            (959.99, 750, true, false, .singleColumn),
            (1000, 0, true, false, .singleColumn),
            (1100, 700, false, false, .singleColumn),
            (1100, 700, true, true, .singleColumn),
            (834, 1120, true, false, .singleColumn),
            (.infinity, 650, true, false, .singleColumn),
            (1100, .nan, true, false, .singleColumn),
            (-1, 700, true, false, .singleColumn),
        ]
        for (width, height, regular, largeText, expected) in cases {
            precondition(LibraryWorkspaceLayout.select(width: width, height: height, regularWidth: regular,
                                                      prefersSingleColumnForText: largeText) == expected)
        }
        print("iPad library workspace: \(cases.count) threshold checks passed")
    }
}
