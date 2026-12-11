import EarHavenDomain
import XCTest

final class PlaybackStateTests: XCTestCase {
    func testCurrentItemUsesQueuePositionAndIgnoresAnOutOfRangeIndex() {
        let item = AudioItem(id: "audio", title: "Audio")
        let queue = [item, item]
        let state = PlaybackState(queue: queue, currentIndex: 1)

        XCTAssertEqual(state.currentIndex, 1)
        XCTAssertEqual(state.current, item)

        for invalidIndex in [-1, queue.count] {
            let invalid = PlaybackState(queue: queue, currentIndex: invalidIndex)
            XCTAssertNil(invalid.currentIndex)
            XCTAssertNil(invalid.current)
        }
    }
}
