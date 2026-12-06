import XCTest
@testable import MyAudiobooks

private struct AnonymousABBSecrets: AccountSecretStore {
    func read(account: String) throws -> Data? { nil }
    func write(_ data: Data, account: String) throws { XCTFail("Public source evidence must not persist credentials") }
    func remove(account: String) throws { }
}

@MainActor final class ABBPublicLiveEvidenceTests: XCTestCase {
    func testPublicProductionSearchDetailAndResolveWithoutPayload() async throws {
        // Explicit, task-local opt-in; ordinary deterministic runs do not contact a provider.
        guard FileManager.default.fileExists(atPath: "/tmp/myaudiobooks-ios-abb/allow-live-native-check") else {
            throw XCTSkip("Explicit public ABB live check not requested")
        }
        let url = try XCTUnwrap(Bundle.main.url(forResource: "audiobookbay.source", withExtension: "json"))
        let package = try SourcePackage(data: Data(contentsOf: url))
        let service = HTMLSourceAccountService(secrets: AnonymousABBSecrets())
        let client = SourceClient(htmlPages: service)
        let books = try await client.search("pride and prejudice", package: package)
        let book = try XCTUnwrap(books.first)
        let details = try await client.details(book, package: package)
        XCTAssertEqual(details.sourceID, "audiobookbay"); XCTAssertEqual(details.bookID, book.bookID)
        guard case .torrent(let acquisition) = try await client.resolve(details, package: package) else {
            return XCTFail("Live detail did not provide a supported torrent acquisition")
        }
        XCTAssertEqual(try NativeTorrentMagnet.infoHash(acquisition.magnet.absoluteString), acquisition.infoHash)
        XCTAssertFalse(acquisition.trackers.isEmpty)
        let summary = try JSONSerialization.data(withJSONObject: ["source": "audiobookbay", "searchResults": books.count,
            "sameRecordingDetail": true, "resolvedTorrent": true, "trackerCount": acquisition.trackers.count,
            "payloadRequested": false], options: [.sortedKeys])
        let attachment = XCTAttachment(data: summary, uniformTypeIdentifier: "public.json")
        attachment.name = "public-abb-production-summary"; attachment.lifetime = .keepAlways; add(attachment)
        // Deliberately no library/torrent-store call: no live torrent metadata or payload is requested.
    }
}
