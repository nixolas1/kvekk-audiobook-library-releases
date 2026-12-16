import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class DownloadProgressPresentationTests: XCTestCase {
    private func job() -> DownloadJob {
        let book = LibraryBook(title: "A long recording")
        return DownloadJob(id: UUID().uuidString, bookID: book.id, libraryRecordID: book.persistentModelID,
            sourceID: "librofm", sourceBookID: "9781234567890", title: book.title, createdAt: .now,
            generation: UUID().uuidString, state: .downloading,
            descriptors: [DownloadDescriptor(filename: "recording.m4b", title: "Recording", expectedBytes: 20_000)],
            currentFile: 0, receivedBytes: 0, expectedBytes: 20_000, errorMessage: nil)
    }

    func testNoDeterminateStartupAndNoInventedSizeOrTime() {
        var row = job()
        XCTAssertTrue(row.stageLabel.contains("Starting"))
        XCTAssertNil(row.progress)
        XCTAssertNil(row.progressSummary(bytesPerSecond: 100, remainingSeconds: 10))
        row.receivedBytes = 1
        XCTAssertTrue(row.progressSummary()?.contains("<1%") == true)
        row.receivedBytes = 5_000
        XCTAssertEqual(row.progress, 0.25)
        XCTAssertTrue(row.progressSummary(bytesPerSecond: 500, remainingSeconds: 30)?.contains("25%") == true)
        row.expectedBytes = nil
        XCTAssertNil(row.progress)
        let detail = row.progressSummary(bytesPerSecond: 500, remainingSeconds: 30)
        XCTAssertTrue(detail?.contains("/s") == true)
        XCTAssertFalse(detail?.contains("%") == true)
        XCTAssertFalse(detail?.contains("left") == true)
        row.expectedBytes = 3_000
        XCTAssertNil(row.progress, "A server underestimate does not mean the file is done.")
    }

    func testOnlyMeasuredWorkIsDeterminateAndPhasesDoNotInheritDownloadedBytes() {
        var row = job()
        row.receivedBytes = 20_000
        XCTAssertEqual(row.progress, 1)
        row.state = .preparing
        XCTAssertNil(row.progress)
        row.preparationProgress = .nan
        XCTAssertNil(row.progress)
        row.preparationProgress = 0.45
        XCTAssertEqual(row.progress, 0.45)
        XCTAssertEqual(row.progressSummary(bytesPerSecond: 200, remainingSeconds: 1), "45%")
        for state: DownloadState in [.resolving, .queued, .checking, .saving, .paused, .failed, .cancelled, .ready] {
            row.state = state
            XCTAssertNil(row.progress)
            XCTAssertNil(row.progressSummary(bytesPerSecond: 200, remainingSeconds: 1))
        }
        XCTAssertNil(BookTransferPresentation.nativeProgress(state: .downloading, byteProgress: 0))
        XCTAssertNil(BookTransferPresentation.nativeProgress(state: .checking, byteProgress: 1))
        XCTAssertNil(BookTransferPresentation.nativeProgress(state: .downloading, byteProgress: .nan))
    }

    func testMultiFileTotalsAndTimeRemainScopedToTheCurrentFile() {
        var row = job()
        row.descriptors[0].stagedName = "0000.m4b"
        row.descriptors[0].completedBytes = 20_000
        row.descriptors.append(DownloadDescriptor(filename: "next.m4b", title: "Part two", expectedBytes: 2_000))
        row.currentFile = 1
        row.expectedBytes = 2_000
        XCTAssertTrue(row.stageLabel.contains("2 of 2"))
        XCTAssertNil(row.progress)
        row.receivedBytes = 1_000
        XCTAssertEqual(row.downloadedBytes, 21_000)
        XCTAssertEqual(row.progress, 0.5)
        XCTAssertTrue(row.progressSummary(bytesPerSecond: 100, remainingSeconds: 10)?.contains("this file") == true)
        row.state = .paused
        XCTAssertTrue(row.progressSummary()?.contains("1 of 2") == true)
    }

    func testRateTracksRecentBytesWithUnknownSizeAndExpiresAfterStalls() {
        var now: TimeInterval = 0
        var samples = DownloadRemainingTimeEstimator(clock: { now })
        XCTAssertNil(samples.update(done: 0, total: 0))
        now = 1
        XCTAssertNil(samples.update(done: 500, total: 0))
        XCTAssertNil(samples.bytesPerSecond)
        now = 2
        XCTAssertNil(samples.update(done: 1_000, total: 0))
        XCTAssertEqual(samples.bytesPerSecond, 500)
        now = 17
        XCTAssertNil(samples.bytesPerSecond)
        XCTAssertNil(samples.update(done: 4_000, total: 6_000))
        XCTAssertNil(samples.bytesPerSecond)
        now = 19
        XCTAssertEqual(samples.update(done: 4_500, total: 6_000), 6)
        XCTAssertEqual(samples.bytesPerSecond, 250)
        now = 20
        XCTAssertNil(samples.update(done: 100, total: 6_000))
        XCTAssertNil(samples.bytesPerSecond)
    }

    func testFrequentCallbacksDoNotKeepAnUnboundedOldRate() {
        var now = 0.0
        var samples = DownloadRemainingTimeEstimator(clock: { now })
        for tenth in 0...300 {
            now = Double(tenth) / 10
            let bytes = min(tenth, 100) * 100 + max(0, tenth - 100) * 10
            samples.update(done: Int64(bytes), total: 0)
        }
        XCTAssertEqual(samples.bytesPerSecond, 100)
        XCTAssertNil(samples.remainingSeconds)
        samples.reset()
        XCTAssertNil(samples.bytesPerSecond)
    }
}
