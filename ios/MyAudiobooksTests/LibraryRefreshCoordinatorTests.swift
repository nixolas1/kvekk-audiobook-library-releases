import XCTest
@testable import MyAudiobooks

@MainActor final class LibraryRefreshCoordinatorTests: XCTestCase {
    func testOnDeviceRefreshOnlyScansTheSelectedFolderOrAsksForOne() {
        XCTAssertEqual(LibraryRefreshCoordinator.plan(status: "downloaded", folderIDs: ["current", "older"],
            audibleConnected: true, serverConnected: true), .refresh([.folder("current")]))
        XCTAssertEqual(LibraryRefreshCoordinator.plan(status: "downloaded", folderIDs: [],
            audibleConnected: true, serverConnected: true), .chooseFolder)
    }
    func testOnlyCloudRefreshMayImportOrOpenServerAccount() {
        XCTAssertEqual(LibraryRefreshCoordinator.plan(status: "cloud", folderIDs: ["current"],
            audibleConnected: true, serverConnected: true), .syncServerLibrary)
        XCTAssertEqual(LibraryRefreshCoordinator.plan(status: "cloud", folderIDs: ["current"],
            audibleConnected: true, serverConnected: false), .connectServer)
        XCTAssertEqual(LibraryRefreshCoordinator.plan(status: "all", folderIDs: ["current", "other"],
            audibleConnected: true, serverConnected: true), .refresh([.folder("current"), .folder("other"), .audible, .serverProgress]))
        XCTAssertEqual(LibraryRefreshCoordinator.plan(status: "finished", folderIDs: [],
            audibleConnected: false, serverConnected: true), .refresh([.serverProgress]))
    }
    func testEmptyOrSupersededRefreshCannotReportSuccessOrRunLaterSteps() async {
        let empty = await LibraryRefreshCoordinator.refresh([])
        XCTAssertEqual(empty.message, "No connected libraries or audiobook folder to refresh.")
        var current = true
        let result = await LibraryRefreshCoordinator.refresh([
            .init(name: "Folder") { current = false },
            .init(name: "Provider") { XCTFail("A removed library cannot be repopulated by the next step") }
        ], isCurrent: { current })
        XCTAssertTrue(result.cancelled)
        XCTAssertNil(result.message)
    }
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
