import XCTest
@testable import MyAudiobooks

@MainActor private final class PolicyWatcher: DownloadNetworkWatching {
    var snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
    func update(satisfied: Bool = true, expensive: Bool = false, constrained: Bool = false) {
        snapshot = DownloadNetworkSnapshot(satisfied: satisfied, expensive: expensive, constrained: constrained); onChange?(snapshot)
    }
}
@MainActor final class TorrentStorageNetworkTests: XCTestCase {
    func testStorageBudgetIncludesCopyAndReserveAndSeparatesVolumes() throws {
        let same = try NativeTorrentStorageBudget.required(selectedBytes: 100, sameVolume: true)
        XCTAssertEqual(same.staging, NativeTorrentStorageBudget.reserve + 200)
        let split = try NativeTorrentStorageBudget.required(selectedBytes: 100, sameVolume: false)
        XCTAssertEqual(split.staging, NativeTorrentStorageBudget.reserve + 100); XCTAssertEqual(split.audio, split.staging)
        let copyOnly = try NativeTorrentStorageBudget.required(selectedBytes: 100, attachmentOnly: true, sameVolume: true)
        XCTAssertEqual(copyOnly.staging, NativeTorrentStorageBudget.reserve + 100)
        XCTAssertThrowsError(try NativeTorrentStorageBudget.validate(selectedBytes: 100,
            snapshot: .init(stagingAvailable: split.staging, audioAvailable: split.audio - 1, sameVolume: false)))
    }
    func testStorageRejectsOverflowUnknownAndNegativeCapacity() {
        XCTAssertThrowsError(try NativeTorrentStorageBudget.required(selectedBytes: Int64.max, sameVolume: true))
        XCTAssertThrowsError(try NativeTorrentStorageBudget.required(selectedBytes: -1, sameVolume: true))
        for snapshot in [NativeTorrentCapacitySnapshot(stagingAvailable: nil, audioAvailable: Int64.max, sameVolume: true),
                         .init(stagingAvailable: -1, audioAvailable: Int64.max, sameVolume: false),
                         .init(stagingAvailable: Int64.max, audioAvailable: Int64.max, sameVolume: nil)] {
            XCTAssertThrowsError(try NativeTorrentStorageBudget.validate(selectedBytes: 100, snapshot: snapshot))
        }
    }
    func testPolicyUsesExpensiveSatisfiedNotConstrainedAndPersistsBeforePublishing() throws {
        var stored = false, fail = false
        let watcher = PolicyWatcher()
        let policy = DownloadNetworkPolicy(read: { stored }, write: { value in
            if fail { throw NativeTorrentStorageError.unknown }; stored = value
        }, watcher: watcher)
        try policy.setMode(.unmetered)
        watcher.update(constrained: true); XCTAssertNil(policy.blockReason)
        watcher.update(expensive: true); XCTAssertNotNil(policy.blockReason)
        watcher.update(satisfied: false, expensive: true); XCTAssertNotNil(policy.blockReason)
        watcher.snapshot.observed = false; watcher.onChange?(watcher.snapshot); XCTAssertNotNil(policy.blockReason)
        fail = true
        XCTAssertThrowsError(try policy.setMode(.any)); XCTAssertEqual(policy.mode, .unmetered); XCTAssertTrue(stored)
    }
}
