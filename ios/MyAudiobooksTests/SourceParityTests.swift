import XCTest
import SwiftData
@testable import MyAudiobooks

private struct ParitySourceTransport: SourceTransport {
    var data = Data()
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data { _ = try SourceURLPolicy.validate(url, hosts: hosts); return data }
}
@MainActor final class SourceParityTests: XCTestCase {
    private func book(audio: String? = nil, kind: String? = nil) -> SourceBook {
        SourceBook(sourceID: "org.test.books", bookID: "one", title: "Book", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 100, price: nil, availability: nil, tags: [], audioURL: audio, audioKind: kind)
    }
    func testTorBoxExposesSupportedCompressedAudioWithoutCoverFiles() {
        for ext in ["opus", "ogg", "oga", "mp3", "flac"] {
            XCTAssertTrue(TorBoxFileReference(id: 1, sourcePath: "Book/audio." + ext, expectedBytes: 100).isAudio)
        }
        XCTAssertFalse(TorBoxFileReference(id: 2, sourcePath: "Book/cover.jpg", expectedBytes: 100).isAudio)
    }
    func testSavedSeriesUsesPortableOrdinalButUnknownAndAmbiguousRemainUnknown() {
        let book = LibraryBook(title: "Book", author: "Author"); book.series = "Saga"
        XCTAssertNil(book.seriesOrdinal)
        var fields = book.portableFields; fields["seriesPosition"] = .real(2); book.portableFields = fields
        XCTAssertEqual(book.catalogSeries, "Saga #2"); XCTAssertEqual(book.seriesOrdinal, 2)
        book.series = "Saga #3"; XCTAssertEqual(book.seriesOrdinal, 3)
        book.series = "Saga"; fields["seriesPosition"] = .string("unknown"); book.portableFields = fields
        XCTAssertNil(book.seriesOrdinal)
    }
    func testAudiobookDBSeriesPositionAndTagsRemainMetadataOnly() throws {
        let data = Data(#"[{"id":"book1","title":"Book","authors":[{"name":"Author"}],"series":{"series":{"title":"Saga"},"position":{"label":"2.5"}},"genres":[{"title":"Fantasy"}],"tags":[{"title":"Dragons"}]}]"#.utf8)
        let found = try XCTUnwrap(AudiobookDBClient.products(data).first)
        XCTAssertEqual(found.series, "Saga #2.5"); XCTAssertEqual(Set(found.tags), ["Fantasy", "Dragons"])
        XCTAssertNil(found.audioURL); XCTAssertTrue(try AudibleCatalogClient.audiobookDBPackage().metadataOnly)
    }
    func testTorrentTrackerTiersAreReadWithoutChangingInfoHash() throws {
        let info = "d4:name4:Book6:lengthi1ee"
        let plain = try TorrentReferenceMetadata.parse(Data(("d4:info" + info + "e").utf8))
        let url = "https://tracker.example/announce"
        let tiers = "d13:announce-listll\(url.utf8.count):\(url)ee4:info" + info + "e"
        let withTiers = try TorrentReferenceMetadata.parse(Data(tiers.utf8))
        XCTAssertEqual(withTiers.hash, plain.hash); XCTAssertEqual(withTiers.trackers, [url])
    }
    func testNativeSourceAvailabilityPreservesExplicitChoicesAfterDefaultsNotification() async throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        defaults.set(["previous.source"], forKey: "sources.enabled.v1")
        let catalog = SourceCatalog(packages: [], defaults: defaults, includesNative: true)
        XCTAssertEqual(catalog.enabledIDs, ["previous.source"])
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
        await Task.yield(); await Task.yield()
        XCTAssertEqual(catalog.enabledIDs, Set(defaults.stringArray(forKey: "sources.enabled.v1")!))
        XCTAssertFalse(catalog.enabledIDs.contains("audible"))
        XCTAssertFalse(catalog.enabledIDs.contains("audiobookdb"))
        XCTAssertNotNil(catalog.package("audible"))
        XCTAssertTrue(catalog.package("audiobookdb")!.metadataOnly)
    }
    func testLegacyAudibleAliasMigratesWithoutReenablingDisabledProviders() async throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        defaults.set(true, forKey: "sources.audible-catalog.seeded")
        defaults.set(["previous.source", "audible.catalog"], forKey: "sources.enabled.v1")
        let catalog = SourceCatalog(packages: [], defaults: defaults, includesNative: true)
        XCTAssertEqual(catalog.enabledIDs, ["previous.source", "audible"])
        XCTAssertEqual(catalog.package("audible.catalog")?.id, "audible")
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
        await Task.yield(); await Task.yield()
        XCTAssertEqual(catalog.enabledIDs, ["previous.source", "audible"])
        let disabledDefaults = UserDefaults(suiteName: UUID().uuidString)!
        disabledDefaults.set(true, forKey: "sources.audible-catalog.seeded")
        disabledDefaults.set(["previous.source"], forKey: "sources.enabled.v1")
        let disabled = SourceCatalog(packages: [], defaults: disabledDefaults, includesNative: true)
        XCTAssertEqual(disabled.enabledIDs, ["previous.source"])
    }
    func testAcquisitionTargetKeepsSameASINMarketsAndUnknownLegacySeparate() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        func offer(_ market: String?) -> SourceBook {
            var book = SourceBook(sourceID: "audible", bookID: "B012345678", title: "A book", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 90, sizeBytes: 0, price: nil, availability: nil, tags: [], sourceURL: market.map { "https://www.audible." + ($0 == "uk" ? "co.uk" : "com") + "/pd/B012345678" }, language: "english", seeders: 0)
            book.sourceMarketplace = market
            return book
        }
        let us = try store.acquisitionTarget(for: offer("us")); us.positionSeconds = 42
        let uk = try store.acquisitionTarget(for: offer("uk"))
        XCTAssertNotEqual(us.id, uk.id); XCTAssertEqual(us.sourceMarketplace, "us"); XCTAssertEqual(us.positionSeconds, 42)
        XCTAssertEqual(try store.acquisitionTarget(for: offer("uk")).id, uk.id)
        let unknown = try store.acquisitionTarget(for: offer(nil))
        XCTAssertNotEqual(unknown.id, us.id); XCTAssertNotEqual(unknown.id, uk.id); XCTAssertNil(unknown.sourceMarketplace)
        XCTAssertEqual(try store.acquisitionTarget(for: offer(nil)).id, unknown.id)
        XCTAssertEqual(uk.portableFields["sourceUrl"]?.string, "https://www.audible.co.uk/pd/B012345678")
        XCTAssertEqual(uk.portableFields["seeders"]?.int64, 0)
    }
    func testAudibleCatalogKeepsRecordingFactsAndPublicOwnershipSeparate() throws {
        let data = Data(#"{"products":[{"asin":"B012345678","title":"A book","authors":[{"name":"Author"}],"narrators":[{"name":"Reader"}],"runtime_length_min":90,"language":"english","release_date":"2026-01-02","rating":{"overall_distribution":{"average_rating":4.5,"num_ratings":12}}},{"asin":"bad","title":"invalid"}]}"#.utf8)
        let books = try AudibleCatalogClient.products(data, domain: "co.uk")
        XCTAssertEqual(books.count, 1)
        let found = try XCTUnwrap(books.first)
        XCTAssertEqual(found.sourceID, "audible"); XCTAssertEqual(found.durationSeconds, 5400)
        XCTAssertEqual(found.narrator, "Reader"); XCTAssertEqual(found.audibleRating, 4.5)
        XCTAssertEqual(found.sourceURL, "https://www.audible.co.uk/pd/B012345678")
        XCTAssertNil(found.audioURL)
        XCTAssertFalse(try AudibleCatalogClient.package(market: AudibleMarket.all[0]).canDownload)
        let owned = LibraryBook(title: found.title, author: found.author)
        owned.sourceID = "audible.owned"; owned.sourceBookID = found.bookID; owned.sourceMarketplace = "us"
        XCTAssertFalse(AudibleCatalogOwnership.matches(found, owned: owned, market: AudibleMarket.all[1]))
        owned.sourceMarketplace = "uk"
        XCTAssertTrue(AudibleCatalogOwnership.matches(found, owned: owned, market: AudibleMarket.all[1]))
        owned.sourceBookID = "B099999999"
        XCTAssertFalse(AudibleCatalogOwnership.matches(found, owned: owned, market: AudibleMarket.all[1]))
    }
    func testMappedSingleAndStreamReferencesRespectHosts() async throws {
        let hosts: Set<String> = ["audio.example.com"]
        guard case .files(let files) = try await SourceReferenceAcquisition.resolve(book(audio: "https://audio.example.com/a.mp3"), hosts: hosts, transport: ParitySourceTransport()) else { return XCTFail("Expected original file") }
        XCTAssertEqual(files.count, 1); XCTAssertEqual(files[0].expectedBytes, 100)
        guard case .stream(let stream) = try await SourceReferenceAcquisition.resolve(book(audio: "https://audio.example.com/a.m3u8"), hosts: hosts, transport: ParitySourceTransport()) else { return XCTFail("Expected stream") }
        XCTAssertEqual(stream.kind, .hls)
        do { _ = try await SourceReferenceAcquisition.resolve(book(audio: "https://evil.example/a.mp3"), hosts: hosts, transport: ParitySourceTransport()); XCTFail("Unsafe host") } catch { }
    }
    func testTorrentReferenceHashesOriginalInfoAndRejectsTruncationAndDuplicateInfo() throws {
        let info = "d4:name4:Book6:lengthi1ee"
        let valid = Data(("d4:info" + info + "e").utf8)
        let parsed = try TorrentReferenceMetadata.parse(valid)
        XCTAssertEqual(parsed.hash.count, 40)
        XCTAssertThrowsError(try TorrentReferenceMetadata.parse(Data(("d4:info" + info + "4:info" + info + "e").utf8)))
        XCTAssertThrowsError(try TorrentReferenceMetadata.parse(Data(valid.dropLast())))
    }
    func testJSONSourceMetadataPreservesZeroSeedersAndExactURL() throws {
        let raw = Data(#"{"protocolVersion":1,"execution":"declarative-json","id":"org.test.books","name":"Books","version":"1","domains":["books.example.com"],"baseUrl":"https://books.example.com","capabilities":["catalog.search"],"search":{"url":"https://books.example.com/search?q={query}","fields":{"id":"id","title":"title","sourceUrl":"url","language":"language","uploadDate":"date","seeders":"seeders"}}}"#.utf8)
        let package = try SourcePackage(data: raw)
        let record = try JSONDecoder().decode(SourceJSON.self, from: Data(#"{"id":"1","title":"Book","url":"https://books.example.com/book/1","language":"English","date":"2026-10-23","seeders":0}"#.utf8))
        let mapped = try XCTUnwrap(package.map(record, block: package.raw["search"]))
        XCTAssertEqual(mapped.seeders, 0); XCTAssertEqual(mapped.sourceURL, "https://books.example.com/book/1")
        XCTAssertEqual(mapped.shared.seeders?.intValue, 0)
    }
}
