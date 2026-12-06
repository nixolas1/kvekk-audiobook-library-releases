import XCTest
@testable import MyAudiobooks

@MainActor private final class AdmissionLease: ContinuedDownloadBackgroundLease {
    var isActive = true
    var ended = false
    func end() { isActive = false; ended = true }
}
@MainActor private struct AdmissionLeases: ContinuedDownloadBackgroundLeasing {
    let lease: AdmissionLease
    func begin() -> any ContinuedDownloadBackgroundLease { lease }
}
@MainActor private final class AdmissionTask: ContinuedDownloadTask {
    var onExpiration: (() -> Void)?
    var values: [(Int64, Int64)] = []
    var completions: [Bool] = []
    func update(title: String, subtitle: String, completed: Int64, total: Int64) { values.append((completed, total)) }
    func complete(success: Bool) { completions.append(success) }
}
@MainActor private final class AdmissionScheduler: ContinuedDownloadScheduling {
    var failure: Error?
    var cancellations: [String] = []
    var launches: [@MainActor (any ContinuedDownloadTask) -> Void] = []
    var rejections: [@MainActor (Int) -> Void] = []
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void) throws { if let failure { throw failure }; launches.append(launched) }
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void, rejected: @escaping @MainActor (Int) -> Void) throws {
        try submit(identifier: identifier, title: title, launched: launched)
        rejections.append(rejected)
    }
    func cancel(identifier: String) { cancellations.append(identifier) }
}
@MainActor final class DownloadContinuationTests: XCTestCase {
    func testAdmittedSuccessCompletesWithoutCancellingRunningRequestOrLateExpiration() async {
        let scheduler = AdmissionScheduler(), task = AdmissionTask()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let token = continuation.beginWithToken(id: "a", title: "Book")
        scheduler.launches[0](task)
        let expired = task.onExpiration
        var expirationCalls = 0
        continuation.onAsyncExpiration = { _, _ in expirationCalls += 1 }
        continuation.finish(id: "a", success: true, token: token)
        expired?()
        await Task.yield()
        XCTAssertEqual(task.completions, [true])
        XCTAssertTrue(scheduler.cancellations.isEmpty)
        XCTAssertEqual(expirationCalls, 0)
        XCTAssertNil(task.onExpiration)
    }
    func testFinishingPendingRequestCancelsItWithoutInventingACompletedTask() {
        let scheduler = AdmissionScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let token = continuation.beginWithToken(id: "a", title: "Book")
        continuation.finish(id: "a", success: false, token: token)
        XCTAssertEqual(scheduler.cancellations.count, 1)
        let late = AdmissionTask(); scheduler.launches[0](late)
        XCTAssertEqual(late.completions, [false])
    }
    func testDelayedSubmissionFailureReportsCurrentTokenOnlyOnce() {
        let scheduler = AdmissionScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        var failures: [DownloadContinuationToken] = []
        continuation.onSubmissionFailure = { _, token in failures.append(token) }
        let token = continuation.beginWithToken(id: "a", title: "Book")
        XCTAssertEqual(continuation.statuses["a"], .requested)
        scheduler.rejections[0](3)
        scheduler.rejections[0](1)
        XCTAssertEqual(continuation.statuses["a"], .foregroundOnly)
        XCTAssertEqual(continuation.failureCodes["a"], 3)
        XCTAssertEqual(failures, [token])
    }
    func testOldOrAdmittedSubmissionFailureCannotDemoteCurrentTask() {
        let scheduler = AdmissionScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        continuation.begin(id: "a", title: "Old")
        continuation.begin(id: "a", title: "Replacement")
        scheduler.rejections[0](3)
        XCTAssertEqual(continuation.statuses["a"], .requested)
        scheduler.launches[1](AdmissionTask())
        scheduler.rejections[1](1)
        XCTAssertTrue(continuation.isAdmitted(id: "a"))
        XCTAssertNil(continuation.failureCodes["a"])
        continuation.finish(id: "a", success: false)
        scheduler.rejections[1](3)
        XCTAssertNil(continuation.statuses["a"])
    }

    func testDelayedAdmissionKeepsTransferAndReplaysActualProgress() async {
        let scheduler = AdmissionScheduler(), lease = AdmissionLease(), task = AdmissionTask()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, backgroundLeases: AdmissionLeases(lease: lease), admissionGrace: .seconds(1), isForeground: { foreground })
        let token = continuation.beginWithToken(id: "a", title: "Book")
        continuation.update(id: "a", title: "Book", subtitle: "Downloading", completed: 42, total: 100, token: token)
        foreground = false
        var paused = false
        let waiting = Task { await continuation.settleForBackground(id: "a", token: token, isCurrent: { true }, pauseAndCheckpoint: { paused = true }) }
        await Task.yield()
        scheduler.launches[0](task)
        await waiting.value
        XCTAssertFalse(paused)
        XCTAssertTrue(lease.ended)
        XCTAssertEqual(task.values.last?.0, 42)
        XCTAssertEqual(task.values.last?.1, 100)
    }
    func testAdmissionRemainsValidWhenCleanupLeaseExpiresDuringGrace() async {
        let scheduler = AdmissionScheduler(), lease = AdmissionLease()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, backgroundLeases: AdmissionLeases(lease: lease), admissionGrace: .seconds(1), isForeground: { foreground })
        let token = continuation.beginWithToken(id: "a", title: "Book")
        foreground = false
        var paused = false
        let waiting = Task { await continuation.settleForBackground(id: "a", token: token, isCurrent: { true }, pauseAndCheckpoint: { paused = true }) }
        await Task.yield()
        // UIKit's temporary lease expires, but the independent continued task arrives.
        lease.isActive = false
        scheduler.launches[0](AdmissionTask())
        await waiting.value
        XCTAssertTrue(continuation.isAdmitted(id: "a"))
        XCTAssertFalse(paused)
        XCTAssertTrue(lease.ended)
    }
    func testReturningForegroundDuringAdmissionGraceDoesNotPause() async {
        var foreground = true
        let continuation = DownloadContinuation(scheduler: AdmissionScheduler(), backgroundLeases: AdmissionLeases(lease: AdmissionLease()), admissionGrace: .seconds(1), isForeground: { foreground })
        continuation.begin(id: "a", title: "Book")
        foreground = false
        var paused = false
        let waiting = Task { await continuation.settleForBackground(id: "a", isCurrent: { true }, pauseAndCheckpoint: { paused = true }) }
        await Task.yield()
        foreground = true
        await waiting.value
        XCTAssertFalse(paused)
    }
    func testAdmissionTimeoutHoldsLeaseUntilCheckpointAcknowledges() async {
        let lease = AdmissionLease()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: AdmissionScheduler(), backgroundLeases: AdmissionLeases(lease: lease), admissionGrace: .zero, isForeground: { foreground })
        let token = continuation.beginWithToken(id: "a", title: "Book")
        foreground = false
        var checkpoint = false
        await continuation.settleForBackground(id: "a", token: token, isCurrent: { true }) {
            XCTAssertFalse(lease.ended)
            await Task.yield()
            checkpoint = true
        }
        XCTAssertTrue(checkpoint)
        XCTAssertTrue(lease.ended)
    }
    func testExpiredLeasePausesWithoutWaitingForAdmission() async {
        let lease = AdmissionLease(); lease.isActive = false
        var foreground = true
        let continuation = DownloadContinuation(scheduler: AdmissionScheduler(), backgroundLeases: AdmissionLeases(lease: lease), admissionGrace: .seconds(60), isForeground: { foreground })
        continuation.begin(id: "a", title: "Book")
        foreground = false
        var count = 0
        await continuation.settleForBackground(id: "a", isCurrent: { true }, pauseAndCheckpoint: { count += 1 })
        XCTAssertEqual(count, 1)
    }
    func testReplacementGenerationNeverPausedByOldLockAndDropsOldProgress() async {
        let scheduler = AdmissionScheduler(), lease = AdmissionLease()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, backgroundLeases: AdmissionLeases(lease: lease), admissionGrace: .seconds(1), isForeground: { foreground })
        let old = continuation.beginWithToken(id: "a", title: "Old")
        continuation.update(id: "a", title: "Old", subtitle: "Downloading", completed: 99, total: 100, token: old)
        foreground = false
        var paused = false
        let waiting = Task { await continuation.settleForBackground(id: "a", token: old, isCurrent: { true }, pauseAndCheckpoint: { paused = true }) }
        await Task.yield()
        foreground = true
        continuation.begin(id: "a", title: "New")
        let task = AdmissionTask(); scheduler.launches[1](task)
        await waiting.value
        XCTAssertFalse(paused)
        XCTAssertEqual(task.values.last?.0, 0)
        XCTAssertEqual(task.values.last?.1, -1)
    }
    func testNativeQueuedAdmissionCheckpointsWithoutCancelingPendingClaim() async {
        let scheduler = AdmissionScheduler(), lease = AdmissionLease()
        var foreground = true
        let subject = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true,
            backgroundLeases: AdmissionLeases(lease: lease), admissionGrace: .zero, isForeground: { foreground })
        let token = subject.beginWithToken(id: "native", title: "Book")
        foreground = false
        var waiting = 0, paused = 0
        await subject.settleForBackground(id: "native", token: token, isCurrent: { true }, waitForAdmission: { waiting += 1 }, pauseAndCheckpoint: { paused += 1 })
        XCTAssertEqual(waiting, 1); XCTAssertEqual(paused, 0)
        XCTAssertTrue(subject.isCurrent(id: "native", token: token))
        scheduler.launches[0](AdmissionTask())
        XCTAssertTrue(subject.isAdmitted(id: "native"))
        subject.finish(id: "native", success: false, token: token)
    }
    func testSchedulerFailureReportsOnlyNumericCodeAndDefaultHTTPDoesNotQueue() async {
        let scheduler = AdmissionScheduler(); scheduler.failure = NSError(domain: "Private scheduler details", code: 3)
        var foreground = true
        let subject = DownloadContinuation(scheduler: scheduler, admissionGrace: .zero, isForeground: { foreground })
        subject.begin(id: "http", title: "Book")
        XCTAssertEqual(subject.failureCodes["http"], 3)
        XCTAssertEqual(subject.statuses["http"], .foregroundOnly)
        XCTAssertFalse(subject.allowsQueuedAdmission)
        foreground = false
        var waiting = false, paused = false
        await subject.settleForBackground(id: "http", isCurrent: { true }, waitForAdmission: { waiting = true }, pauseAndCheckpoint: { paused = true })
        XCTAssertFalse(waiting); XCTAssertTrue(paused)
    }

}
