import XCTest
import NativeTorrent

final class NativeTorrentDiscoveryParityTests: XCTestCase {
    func testSuppliedTrackerTiersSurviveResumeMergeWithoutDuplicatesOrMisalignedArrays() {
        var tiers = [Int32](repeating: -1, count: 4)
        XCTAssertEqual(mb_torrent_tracker_tiers_for_test(&tiers, tiers.count), 4)
        XCTAssertEqual(tiers, [0, 1, 3, 4], "Keep supplied tracker order/tiers, deduplicate and append resume-only trackers after them")
    }
    func testRoutingCacheIsProductionOnlyMemoryBoundedAndContainsOnlyDHTState() {
        XCTAssertEqual(mb_torrent_dht_cache_contract_for_test(), 31,
            "Round-trip routing; reject fixture input/read; reject >2MiB preserving prior cache; omit nonrouting state; accept exact2MiB bound")
    }
}
