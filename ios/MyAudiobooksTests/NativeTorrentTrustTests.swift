import Foundation
import XCTest
import NativeTorrent

final class NativeTorrentTrustTests: XCTestCase {
    private func certificate(_ name: String) throws -> Data {
        let bundle = Bundle(for: Self.self)
        let url = bundle.url(forResource: name, withExtension: "der", subdirectory: "NativeTorrentTrust")
            ?? bundle.url(forResource: name, withExtension: "der")
        return try Data(contentsOf: XCTUnwrap(url))
    }
    private func verify(host: String?, trusted: Bool = true) throws -> Int32 {
        let leaf = try certificate("leaf"), root = try certificate("root")
        return leaf.withUnsafeBytes { leafBytes in
            root.withUnsafeBytes { rootBytes in
                var pointer: UnsafePointer<UInt8>? = leafBytes.bindMemory(to: UInt8.self).baseAddress
                var length = leaf.count
                let anchor = trusted ? rootBytes.bindMemory(to: UInt8.self).baseAddress : nil
                return withUnsafePointer(to: &pointer) { chain in
                    withUnsafePointer(to: &length) { sizes in
                        if let host {
                            return host.withCString { mb_torrent_verify_chain_for_test(chain, sizes, 1, $0, anchor, trusted ? root.count : 0) }
                        }
                        return mb_torrent_verify_chain_for_test(chain, sizes, 1, nil, anchor, trusted ? root.count : 0)
                    }
                }
            }
        }
    }
    func testMatchingDNSAndIPSANThroughProductionCallback() throws {
        XCTAssertEqual(try verify(host: "tracker.fixture.invalid"), 1, "SecTrust error: \(mb_torrent_trust_error_for_test())")
        XCTAssertEqual(try verify(host: "127.0.0.1"), 1, "SecTrust error: \(mb_torrent_trust_error_for_test())")
        XCTAssertEqual(try verify(host: "::1"), 1, "SecTrust error: \(mb_torrent_trust_error_for_test())")
    }
    func testHostnameAndIPMismatchFailClosed() throws {
        XCTAssertEqual(try verify(host: "other.fixture.invalid"), 0)
        XCTAssertEqual(try verify(host: "127.0.0.2"), 0)
    }
    func testUnknownRootFailsClosed() throws {
        XCTAssertEqual(try verify(host: "tracker.fixture.invalid", trusted: false), 0)
    }
    func testMissingExpectedHostFailsClosed() throws {
        XCTAssertEqual(try verify(host: nil), 0)
        XCTAssertEqual(try verify(host: ""), 0)
    }
}
