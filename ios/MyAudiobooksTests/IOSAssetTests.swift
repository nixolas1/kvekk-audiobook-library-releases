import UIKit
import XCTest
@testable import MyAudiobooks

final class IOSAssetTests: XCTestCase {
    @MainActor func testWelcomeFontAndBrandMarkResolveFromActualBundle() throws {
        XCTAssertNotNil(UIFont(name: "Fraunces-9ptBlack", size: 30), "A missing bundled font silently falls back in SwiftUI")
        let mark = try XCTUnwrap(UIImage(named: "KvekkMark"))
        XCTAssertGreaterThan(mark.size.width, 0)
    }
}
