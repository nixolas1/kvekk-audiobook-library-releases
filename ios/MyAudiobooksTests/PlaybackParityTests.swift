import XCTest
@testable import MyAudiobooks

final class PlaybackParityTests: XCTestCase {
    func testCompletionRouteWaitsForForegroundAndPlayerDismissal() {
        var routes = AppPresentationRoutes()
        routes.completed("finished")
        XCTAssertNil(routes.takeCompletion(active: false, playerPresented: false))
        XCTAssertNil(routes.takeCompletion(active: true, playerPresented: true))
        XCTAssertEqual(routes.takeCompletion(active: true, playerPresented: false), "finished")
        XCTAssertNil(routes.takeCompletion(active: true, playerPresented: false))
    }
    func testExplicitNavigationClearsQueuedCompletion() {
        var routes = AppPresentationRoutes()
        routes.completed("finished")
        routes.clearCompletion()
        XCTAssertNil(routes.takeCompletion(active: true, playerPresented: false))
    }
    func testNewSelectionSupersedesQueuedCompletion() {
        var routes = AppPresentationRoutes()
        routes.completed("finished")
        routes.selected("other")
        XCTAssertNil(routes.takeCompletion(active: true, playerPresented: false))
    }
    func testMarketplaceLinkOnlyAcceptsCredentialFreeHTTPS() throws {
        let good = try XCTUnwrap(URL(string: "myaudiobooks://install?url=https%3A%2F%2Fexample.com%2Fcatalog.json"))
        XCTAssertEqual(AppPresentationRoutes.marketplaceURL(good)?.absoluteString, "https://example.com/catalog.json")
        for raw in ["myaudiobooks://install?url=file:///private/test", "myaudiobooks://install?url=http://example.com", "myaudiobooks://install?url=https://user:secret@example.com", "https://example.com/install?url=https://example.com"] {
            XCTAssertNil(AppPresentationRoutes.marketplaceURL(URL(string: raw)!))
        }
    }
    func testRemainingUsesWholeBookPositionAndListeningRate() {
        let durations: [Double] = [100, 200]
        let position = PlaybackTimeline.absolute(track: 1, seconds: 50, durations: durations)
        XCTAssertEqual(PlaybackTimeline.remaining(position: position, duration: 300, rate: 2, adjustForRate: true), 75)
        XCTAssertEqual(PlaybackTimeline.remaining(position: position, duration: 300, rate: 2, adjustForRate: false), 150)
    }
    func testRemainingNeverInventsUnknownTimeOrBecomesNegative() {
        XCTAssertNil(PlaybackTimeline.remaining(position: nil, duration: 300, rate: 1, adjustForRate: true))
        XCTAssertNil(PlaybackTimeline.remaining(position: 0, duration: 0, rate: 1, adjustForRate: true))
        XCTAssertEqual(PlaybackTimeline.remaining(position: 400, duration: 300, rate: 1, adjustForRate: true), 0)
        XCTAssertEqual(PlaybackTimeline.remaining(position: 100, duration: 300, rate: .nan, adjustForRate: true), 200)
    }
    func testEntranceIsOncePerSelectionAndRearmsForAnotherBook() {
        var entrance = PlayerEntranceState()
        XCTAssertTrue(entrance.consume(bookID: "first"))
        XCTAssertFalse(entrance.consume(bookID: "first"))
        XCTAssertTrue(entrance.consume(bookID: "second"))
        XCTAssertTrue(entrance.consume(bookID: "first"))
    }
    func testUnselectedPlayerDoesNotConsumeEntrance() {
        var entrance = PlayerEntranceState()
        XCTAssertFalse(entrance.consume(bookID: nil))
        XCTAssertTrue(entrance.consume(bookID: "first"))
    }
}
