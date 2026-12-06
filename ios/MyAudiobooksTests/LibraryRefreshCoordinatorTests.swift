import XCTest
@testable import MyAudiobooks

@MainActor final class LibraryRefreshCoordinatorTests: XCTestCase {
    func testFailureDoesNotPreventIndependentFolderOrProviderRefresh() async {
        var completed: [String] = []
        let result = await LibraryRefreshCoordinator.refresh([
            .init(name: "Unavailable") { throw SourceError.invalid("Lost access") },
            .init(name: "Folder") { completed.append("Folder") },
            .init(name: "Provider") { completed.append("Provider") }])
        XCTAssertEqual(completed, ["Folder", "Provider"])
        XCTAssertEqual(result.failures.count, 1)
        XCTAssertFalse(result.cancelled)
    }
    func testCancellationStopsPendingWorkAndKeepsCompletedResults() async {
        var completed: [String] = []
        let result = await LibraryRefreshCoordinator.refresh([
            .init(name: "Complete") { completed.append("Complete") },
            .init(name: "Cancelled") { throw CancellationError() },
            .init(name: "Pending") { completed.append("Pending") }])
        XCTAssertEqual(completed, ["Complete"])
        XCTAssertTrue(result.cancelled)
        XCTAssertTrue(result.failures.isEmpty)
    }
}
