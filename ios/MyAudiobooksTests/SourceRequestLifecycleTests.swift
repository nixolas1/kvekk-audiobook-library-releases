import XCTest
@testable import MyAudiobooks

@MainActor final class SourceRequestLifecycleTests: XCTestCase {
    private final class DelayedSource {
        var continuation: CheckedContinuation<String, Never>?
        func fetch() async -> String {
            await withCheckedContinuation { continuation = $0 }
        }
    }

    func testNewestSubmittedQueryWinsWhenOldTransportIgnoresCancellation() async throws {
        let requests = SourceRequestLifecycle()
        let old = DelayedSource()
        var received: [String] = []
        let oldFinished = expectation(description: "old transport returned")
        requests.start(operation: {
            let value = await old.fetch()
            oldFinished.fulfill()
            return value
        }) { if case .success(let value) = $0 { received.append(value) } }
        for _ in 0..<100 where old.continuation == nil { await Task.yield() }
        XCTAssertNotNil(old.continuation)
        let newest = expectation(description: "new query published")
        requests.start(operation: { "new query results" }) {
            if case .success(let value) = $0 { received.append(value) }
            newest.fulfill()
        }
        await fulfillment(of: [newest], timeout: 2)
        old.continuation?.resume(returning: "old query results")
        await fulfillment(of: [oldFinished], timeout: 2)
        XCTAssertEqual(received, ["new query results"])
        XCTAssertFalse(requests.busy)
    }

    func testImportOrDismissCancellationPreservesCurrentReviewAgainstLateResponse() async throws {
        let requests = SourceRequestLifecycle()
        let remote = DelayedSource()
        var review = "imported package digest"
        let finished = expectation(description: "cancelled transport returned")
        requests.start(operation: {
            let value = await remote.fetch()
            finished.fulfill()
            return value
        }) { if case .success(let value) = $0 { review = value } }
        for _ in 0..<100 where remote.continuation == nil { await Task.yield() }
        XCTAssertNotNil(remote.continuation)
        requests.cancel()
        remote.continuation?.resume(returning: "obsolete network package digest")
        await fulfillment(of: [finished], timeout: 2)
        XCTAssertEqual(review, "imported package digest")
        XCTAssertFalse(requests.busy)
    }
}
