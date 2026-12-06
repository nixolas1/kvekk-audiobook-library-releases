import XCTest
@testable import MyAudiobooks

private actor SessionFixture: AudioSessionTransitioning {
    enum Failure: Error { case denied }
    var events: [String] = []
    var pending: CheckedContinuation<Void, Error>?
    func activate() async throws {
        events.append("activate")
        try await withCheckedThrowingContinuation { pending = $0 }
    }
    func deactivate() async { events.append("deactivate") }
    func complete(fail: Bool = false) {
        let continuation = pending; pending = nil
        if fail { continuation?.resume(throwing: Failure.denied) } else { continuation?.resume() }
    }
    var waiting: Bool { pending != nil }
}

@MainActor final class AudioSessionCoordinatorTests: XCTestCase {
    private func wait(_ predicate: @escaping () async -> Bool) async {
        for _ in 0..<200 { if await predicate() { return }; try? await Task.sleep(for: .milliseconds(1)) }
        XCTFail("Expected transition did not occur")
    }
    func testPauseStopAndBookSwapInvalidatePendingPlay() async {
        for _ in 0..<3 {
            let fixture = SessionFixture()
            let session = AudioSessionCoordinator(driver: fixture)
            var played = false
            session.activate { _ in played = true }
            await wait { await fixture.waiting }
            session.invalidate()
            await fixture.complete()
            for _ in 0..<10 { await Task.yield() }
            XCTAssertFalse(played)
        }
    }
    func testDeactivateSerializesBeforeReplacementPlayAndOldCallbackIsSilent() async {
        let fixture = SessionFixture()
        let coordinator = AudioSessionCoordinator(driver: fixture)
        var oldPlayed = false, newPlayed = false
        coordinator.activate { _ in oldPlayed = true }
        await wait { await fixture.waiting }
        coordinator.deactivate()
        coordinator.activate { result in if case .success = result { newPlayed = true } }
        await fixture.complete()
        await wait { let count = await fixture.events.count; let waiting = await fixture.waiting; return count == 3 && waiting }
        let events = await fixture.events
        XCTAssertEqual(events, ["activate", "deactivate", "activate"])
        XCTAssertFalse(oldPlayed)
        await fixture.complete()
        await wait { newPlayed }
    }
    func testCurrentFailureIsReportedAndLaterActivationCanSucceed() async {
        let fixture = SessionFixture()
        let session = AudioSessionCoordinator(driver: fixture)
        var failures = 0, successes = 0
        session.activate { if case .failure = $0 { failures += 1 } }
        await wait { await fixture.waiting }; await fixture.complete(fail: true)
        await wait { failures == 1 }
        session.activate { if case .success = $0 { successes += 1 } }
        await wait { await fixture.waiting }; await fixture.complete()
        await wait { successes == 1 }
        XCTAssertEqual(failures, 1)
    }
}
