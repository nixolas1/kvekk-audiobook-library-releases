import XCTest
@testable import MyAudiobooks

final class NativeTorrentOrderingTests: XCTestCase {
    func testLogicalPathNaturalOrderRetainsOriginalIndicesForSelection() {
        let files = [NativeTorrentFile(index: 9, path: "Disc2/Chapter2.wav", bytes: 1), NativeTorrentFile(index: 7, path: "Disc1/Chapter10.wav", bytes: 1),
                     NativeTorrentFile(index: 5, path: "Disc1/Chapter2.wav", bytes: 1), NativeTorrentFile(index: 1, path: "Disc1/Chapter02.wav", bytes: 1),
                     NativeTorrentFile(index: 2, path: "Disc10/Chapter2.wav", bytes: 1)]
        XCTAssertEqual(NativeTorrentOrdering.sorted(files).map(\.index), [1, 5, 7, 9, 2])
        XCTAssertEqual(NativeTorrentOrdering.sorted(Array(files.reversed())).map(\.index), [1, 5, 7, 9, 2])
    }
}
