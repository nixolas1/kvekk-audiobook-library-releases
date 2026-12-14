import XCTest
import NativeTorrent

final class NativeTorrentDiscoveryParityTests: XCTestCase {
    func testResolvedDestinationFilterBlocksLocalAndSpecialNetworks() {
        for address in ["0.0.0.0", "10.0.0.1", "100.64.0.1", "127.0.0.1", "169.254.169.254",
                        "172.31.255.255", "192.168.1.1", "198.19.1.2", "224.0.0.1", "::", "::1",
                        "::ffff:192.168.1.1", "fc00::1", "fe80::1", "2001:db8::1", "ff02::1"] {
            XCTAssertEqual(mb_torrent_destination_allowed_for_test(address), 0, address)
        }
        for address in ["1.1.1.1", "8.8.8.8", "2606:4700:4700::1111"] {
            XCTAssertEqual(mb_torrent_destination_allowed_for_test(address), 1, address)
        }
    }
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
