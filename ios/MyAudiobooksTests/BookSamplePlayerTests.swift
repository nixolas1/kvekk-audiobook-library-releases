import XCTest
@testable import MyAudiobooks

private actor SampleResponse: SourceTransport {
    private var pending: CheckedContinuation<Data, Error>?
    let requested: XCTestExpectation
    private(set) var requests = 0

    init(requested: XCTestExpectation) { self.requested = requested }

    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        guard url.absoluteString == "https://samples.audible.com/one_sample.mp3",
              hosts == ["samples.audible.com"] else { throw URLError(.unsupportedURL) }
        requests += 1
        return try await withCheckedThrowingContinuation { continuation in
            pending = continuation
            requested.fulfill()
        }
    }

    func finish() {
        pending?.resume(throwing: URLError(.notConnectedToInternet))
        pending = nil
    }
}

@MainActor final class BookSamplePlayerTests: XCTestCase {
    private func offer(_ raw: String) -> SourceBook {
        SourceBook(sourceID: "audible", bookID: "B012345678", title: "Dune", author: "Frank Herbert", summary: "",
                   coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 86_400, sizeBytes: 0,
                   price: nil, availability: nil, tags: [], sourceMarketplace: "us", sampleURL: raw)
    }

    func testNonSampleNeverRequestsOrPausesTheBook() async {
        let response = SampleResponse(requested: XCTestExpectation(description: "No request"))
        let sample = BookSamplePlayer(transport: response)
        sample.toggle(offer("https://samples.audible.com/full.mp3")) { XCTFail("An invalid preview cannot pause playback") }
        XCTAssertEqual(sample.state, .failed)
        XCTAssertEqual(sample.state.label, "Retry sample")
        XCTAssertNil(sample.remaining)
        let count = await response.requests
        XCTAssertEqual(count, 0)
    }

    func testCancelDuringFetchIgnoresLateFailureAndKeepsPlayback() async {
        let requested = expectation(description: "Preview requested")
        let response = SampleResponse(requested: requested), sample = BookSamplePlayer(transport: response)
        let recording = offer("https://samples.audible.com/one_sample.mp3")
        sample.toggle(recording) { XCTFail("No decoded sample") }
        XCTAssertEqual(sample.state, .loading)
        XCTAssertEqual(sample.state.label, "Cancel sample")
        await fulfillment(of: [requested], timeout: 2)
        sample.toggle(recording) { XCTFail("Cancellation must not pause the book") }
        await response.finish()
        await Task.yield()
        XCTAssertEqual(sample.state, .stopped)
        XCTAssertNil(sample.remaining)
    }

    func testTransportFailurePresentsRetryWithoutTouchingPlayback() async throws {
        let requested = expectation(description: "Preview requested")
        let response = SampleResponse(requested: requested), sample = BookSamplePlayer(transport: response)
        sample.toggle(offer("https://samples.audible.com/one_sample.mp3")) { XCTFail("No decoded sample") }
        await fulfillment(of: [requested], timeout: 2)
        await response.finish()
        for _ in 0..<100 where sample.state == .loading { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertEqual(sample.state, .failed)
        sample.stop()
        XCTAssertEqual(sample.state, .stopped)
    }
}
