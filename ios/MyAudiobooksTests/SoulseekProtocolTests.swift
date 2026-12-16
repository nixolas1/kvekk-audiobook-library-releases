import Foundation
import XCTest
@testable import MyAudiobooks

final class SoulseekProtocolTests: XCTestCase {
    // Independently encoded little-endian messages, compressed with zlib. The
    // last file is locked and the third file is a cover, not a public track.
    private let search = "eJxjY2BgCEpNTEktqggzEWIG8hiFgYSDQ3FGYlFqjEtpXmqMgaFeboExQ9yFTQxQwASlHUDqgVhBBqs+I7A+jex36PoaoPoE+IC0GLq+5Pyy1CK9rIJ0Rph6JK0MUK1g+sAVRgZmJEFGcXSzcvKTs1NTQO54koRpmAMj1P1AQwCA4ylv"

    func testFixedServerAndLoginFrame() throws {
        let account = SoulseekCredentials(username: "fixture", password: "abc")
        let actual = try SoulseekWire.login(account)
        let expected = try XCTUnwrap(Data(base64Encoded: "QgAAAAEAAAAHAAAAZml4dHVyZQMAAABhYmOxAAAAIAAAADFkNjY4N2RmMzU2OWE5NzE4MWI1YzE0NzFkZjA0YWMyAQAAAA=="))
        XCTAssertEqual(SoulseekWire.host, "server.slsknet.org")
        XCTAssertEqual(SoulseekWire.port, 2242)
        XCTAssertEqual(actual, expected)
        XCTAssertFalse(String(reflecting: account).contains("abc"))
        XCTAssertThrowsError(try SoulseekWire.login(.init(username: " \n", password: "abc")))
        XCTAssertThrowsError(try SoulseekWire.login(.init(username: "fixture", password: "")))
        XCTAssertThrowsError(try SoulseekWire.login(.init(username: String(repeating: "x", count: 31), password: "abc")))

        let success = Data([1,0,0,0, 1, 0,0,0,0, 4,3,2,1])
        XCTAssertEqual(try SoulseekWire.server(success), .signedIn(0x01020304))
        let error = Data([1,0,0,0, 0, 11,0,0,0]) + Data("INVALIDPASS".utf8)
        XCTAssertThrowsError(try SoulseekWire.server(error)) { XCTAssertEqual($0 as? SoulseekError, .invalidPassword) }
    }

    func testPeerIdentityAndCompressedSearchBudget() throws {
        let payload = try XCTUnwrap(Data(base64Encoded: search))
        let result = try XCTUnwrap(SoulseekWire.search(payload, peer: "reader", tokens: [0x12345678]))
        XCTAssertEqual(result.0, 0x12345678)
        XCTAssertEqual(result.1.username, "Reader")
        XCTAssertEqual(result.1.files.map(\.size), [3_000_000_000, 4_000_000_000])
        XCTAssertEqual(result.1.files.map(\.seconds), [7200, 3600])
        XCTAssertEqual(result.1.files.map(\.bitrate), [64, 128])
        XCTAssertTrue(result.1.hasSlot)
        XCTAssertEqual(result.1.speed, 120_000)
        XCTAssertEqual(result.1.queue, 3)
        XCTAssertNil(try SoulseekWire.search(payload, peer: "Reader", tokens: [0x12345677]))
        XCTAssertNil(try SoulseekWire.search(payload, peer: "impostor", tokens: [0x12345678]))
        XCTAssertNil(try SoulseekWire.search(payload, peer: "Reader", tokens: []))
        var budget = SoulseekSearchBudget()
        XCTAssertTrue(budget.admit(result.1))
        XCTAssertTrue(budget.admit(result.1))
        XCTAssertFalse(budget.admit(result.1))
        XCTAssertEqual(budget.responses.count, 2)
    }

    func testMalformedAndOversizedFramesFailClosed() throws {
        let payload = try XCTUnwrap(Data(base64Encoded: search))
        for value in [Data([1, 2, 3]), payload.dropLast(3), payload + Data([0]),
                      try XCTUnwrap(Data(base64Encoded: "eJxjY2BgCEpNTEktqggzEXrJzMAAACZABFo=")), // 1001 files
                      try XCTUnwrap(Data(base64Encoded: "eJxjY2BgCEpNTEktqggzEWIE8hg5gIRLaV6qXq5J0iUWBjhwBGIAzgAHTA=="))] { // 65 attributes
            XCTAssertThrowsError(try SoulseekWire.search(value, peer: "Reader", tokens: [0x12345678]))
        }
        for header in [Data([0,0,0,0]), Data([0,0,0]), Data([1,0,8,0]), Data(repeating: 255, count: 4)] {
            XCTAssertThrowsError(try SoulseekWire.frameLength(header))
        }
        XCTAssertEqual(try SoulseekWire.frameLength(Data([0,0,8,0])), 524_288)
        XCTAssertThrowsError(try SoulseekWire.peer(Data(repeating: 0, count: 16_385)))
        XCTAssertThrowsError(try SoulseekWire.peer(Data([40,0,0,0,1,0,0,0])))
        var bad = SoulseekReader(Data([255,255,255,255,1]))
        XCTAssertThrowsError(try bad.string())
    }

    func testTransferMessagesAndRawResumeOffset() throws {
        let token: UInt32 = 0x04030201
        XCTAssertEqual(SoulseekWire.pierce(token), Data([5,0,0,0, 0,1,2,3,4]))
        XCTAssertEqual(try SoulseekWire.handshake(Data([0,1,2,3,4])), .indirect(token))
        XCTAssertEqual(try SoulseekWire.handshake(SoulseekWire.direct("Reader").dropFirst(4)), .direct("Reader", "P"))
        XCTAssertEqual(SoulseekWire.offset(0x0102030405060708), Data([8,7,6,5,4,3,2,1]))
        XCTAssertEqual(SoulseekWire.accept(token), Data([9,0,0,0,41,0,0,0,1,2,3,4,1]))
        let path = "Audio\\Book.m4b"
        let upload = SoulseekWire.frame(40) {
            $0.word(1); $0.word(token); $0.string(path); $0.data.append(SoulseekWire.offset(6_000_000_000))
        }
        XCTAssertEqual(try SoulseekWire.peer(upload.dropFirst(4)), .upload(path, token, 6_000_000_000))
        let request = SoulseekWire.frame(40) { $0.word(0); $0.word(token); $0.string(path) }
        XCTAssertEqual(try SoulseekWire.peer(request.dropFirst(4)), .other)
        let queued = SoulseekWire.frame(44) { $0.string(path); $0.word(13) }
        XCTAssertEqual(try SoulseekWire.peer(queued.dropFirst(4)), .queued(path, 13))
        let denied = SoulseekWire.frame(50) { $0.string(path); $0.string("Untrusted text") }
        XCTAssertEqual(try SoulseekWire.peer(denied.dropFirst(4)), .denied(path))
    }

    func testRawStreamMustMatchTheAuthorizedPeerAddressFileSizeAndTokenExactlyOnce() {
        let file = SoulseekFile(path: "Dune\\01.mp3", size: 500)
        var transfer = SoulseekTransferHandshake(peer: "Reader", address: 11, file: file)
        XCTAssertFalse(transfer.takeStream(token: 9, peer: "Reader", address: 11))
        let request = SoulseekWire.Peer.upload("Dune/01.mp3", 9, 500)
        XCTAssertEqual(transfer.receive(request, peer: "Other", address: 11), .ignore)
        XCTAssertEqual(transfer.receive(request, peer: "Reader", address: 12), .ignore)
        XCTAssertEqual(transfer.receive(.upload("Dune/02.mp3", 9, 500), peer: "Reader", address: 11), .ignore)
        XCTAssertEqual(transfer.receive(.upload(file.path, 9, 999), peer: "Reader", address: 11), .fail(.changed))
        XCTAssertEqual(transfer.receive(.denied("Other.mp3"), peer: "Reader", address: 11), .ignore)
        XCTAssertEqual(transfer.receive(.queued(file.path, 4), peer: "Reader", address: 11), .queued(4))
        XCTAssertEqual(transfer.receive(request, peer: "reader", address: 11), .accept(9))
        XCTAssertEqual(transfer.receive(.upload(file.path, 123, 500), peer: "Reader", address: 11), .ignore)
        XCTAssertFalse(transfer.takeStream(token: 8, peer: "Reader", address: 11))
        XCTAssertFalse(transfer.takeStream(token: 9, peer: "Other", address: 11))
        XCTAssertFalse(transfer.takeStream(token: 9, peer: "Reader", address: 12))
        XCTAssertTrue(transfer.takeStream(token: 9, peer: "Reader", address: 11))
        XCTAssertFalse(transfer.takeStream(token: 9, peer: "Reader", address: 11))
    }

    func testAddressPolicyAndServerAssistedHandshake() throws {
        let address = SoulseekEndpoint(address: 0x01020304, port: 4567)
        XCTAssertEqual(address.host, "1.2.3.4")
        XCTAssertTrue(address.isPublic(excluding: []))
        XCTAssertFalse(address.isPublic(excluding: [address.address]))
        let message = SoulseekWire.frame(18) {
            $0.string("User"); $0.string("F"); $0.word(address.address); $0.word(address.port); $0.word(79)
        }
        XCTAssertEqual(try SoulseekWire.server(message.dropFirst(4)), .connect("User", "F", address, 79))
        let blocked: [UInt32] = [
            0, 0x0a010101, 0x7f000001, 0x64400001, 0x647fffff, 0xa9fea9fe, 0xac100001,
            0xac1f0101, 0xc0a80001, 0xc0000001, 0xc0000207, 0xc0586301, 0xc6120001,
            0xc6336401, 0xcb007101, 0xe0000001, 0xffffffff
        ]
        for value in blocked {
            XCTAssertFalse(SoulseekEndpoint(address: value, port: 4567).isPublic(excluding: []))
        }
        XCTAssertFalse(SoulseekEndpoint(address: address.address, port: 0).isPublic(excluding: []))
        XCTAssertFalse(SoulseekEndpoint(address: address.address, port: 65_536).isPublic(excluding: []))
    }
}
