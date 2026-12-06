import Foundation
import XCTest
@testable import MyAudiobooks

private actor SeriesCatalogTestTransport: SourceTransport {
    private(set) var calls = 0
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data { calls += 1; return Data("not the pinned snapshot".utf8) }
}
final class SeriesPicksTests: XCTestCase {
    private func work(_ id: String, title: String? = nil, authors: [String] = ["Writer"], tags: Set<String> = ["story:time loop"]) -> RankableSeries {
        RankableSeries(id: id, title: title ?? id, authors: authors, tags: tags, quality: 1)
    }
    private func catalog(_ works: [RankableSeries], lists: [[String: Int]] = []) -> SeriesCatalog {
        SeriesCatalog(builtAt: "2026-10-24", upstreamVersion: LootTableImport.version, works: works, lists: lists)
    }
    func testExactTFIDFScoringReasonsAndListenedRankedExclusion() {
        let engine = SeriesPicksEngine(catalog: catalog([work("seed"), work("target")]))
        XCTAssertEqual(engine.similarity(engine.works["seed"]!, engine.works["target"]!), 1, accuracy: 0.000001)
        let rows = engine.recommend(ranks: ["seed": 0])
        XCTAssertEqual(rows.map(\.id), ["target"])
        XCTAssertEqual(rows[0].score, 3, accuracy: 0.000001)
        XCTAssertTrue(rows[0].reasons.contains("Like seed: time loop"))
        XCTAssertTrue(rows[0].reasons.contains("Writer also wrote one of your S or A picks"))
        XCTAssertTrue(engine.recommend(ranks: ["seed": 0], listened: ["target"]).isEmpty)
        XCTAssertEqual(SeriesPicksEngine.tiers, ["S", "A", "B", "C", "D", "F"])
    }
    func testNeighbourAgreementAndOccupiedTierCompaction() {
        let works = ["a", "b", "c", "target"].map { work($0) }
        let gaps = SeriesPicksEngine(catalog: catalog(works, lists: [["a": 0, "b": 3, "c": 9, "target": 3]]))
        let compact = SeriesPicksEngine(catalog: catalog(works, lists: [["a": 0, "b": 1, "c": 2, "target": 1]]))
        let ranks = ["a": 0, "b": 1, "c": 2]
        XCTAssertEqual(gaps.neighbourWeights(ranks: ranks)[0]!, 3.0 / 13, accuracy: 0.000001)
        XCTAssertEqual(gaps.recommend(ranks: ranks)[0].score, compact.recommend(ranks: ranks)[0].score, accuracy: 0.000001)
        XCTAssertTrue(gaps.recommend(ranks: ranks)[0].reasons.contains("1 community list agrees with your ranking and includes this series"))
    }
    func testUniqueASINOrNormalizedSeriesAndAuthorOnly() {
        var a = work("a", title: "The Alpha Saga", authors: ["Jane Doe"]); a.asins = ["B000000001"]
        let engine = SeriesPicksEngine(catalog: catalog([a]))
        XCTAssertEqual(engine.match(sourceID: "audible.owned", sourceBookID: "B000000001", series: nil, author: "")?.id, "a")
        XCTAssertEqual(engine.match(sourceID: "local", sourceBookID: nil, series: "alpha saga, Book 3", author: "John Roe AND JANE DOE")?.id, "a")
        for series in ["The Alpha Saga #1", "Alpha Saga Volume 2", "Alpha Saga, Book 3", "Alpha Saga vol. 4"] {
            XCTAssertEqual(engine.match(sourceID: "local", sourceBookID: nil, series: series, author: "Jane Doe")?.id, "a", series)
        }
        XCTAssertNil(engine.match(sourceID: "local", sourceBookID: "B000000001", series: nil, author: "Jane Doe"))
        XCTAssertNil(engine.match(sourceID: "local", sourceBookID: nil, series: "Alpha Saga #1", author: "Other Writer"))
        var duplicate = a; duplicate = RankableSeries(id: "duplicate", title: "Alpha Saga", authors: ["Jane Doe"], asins: a.asins)
        XCTAssertNil(SeriesPicksEngine(catalog: catalog([a, duplicate])).match(sourceID: "audible", sourceBookID: "B000000001", series: nil, author: ""))
    }
    func testUpstreamParserMergesEditionsAndCompactsRanksWithoutRecordingFacts() throws {
        let raw = #"{"format":1,"builtAt":"2026-10-17","works":[{"key":"a","ident":"same|Author","title":"Same","authors":["Author"],"firstAsin":"A000000001","core":true,"mentions":2,"narrators":["Never copied"]},{"key":"b","ident":"same|Author","title":"Same","authors":["Author"],"firstAsin":"A000000002","core":true,"mentions":1},{"key":"c","ident":"other|Author","title":"Other","authors":["Author"],"core":false}],"tags":{"a":{"story":["time loop"]}},"books":{"b":[["A000000003","Book two","2",null,null,null]]},"lists":[[["a",0,"S"],["b",2,"B"],["c",5,"F"]]],"quality":{"a":1.2},"status":{"a":["complete","Finished","manual"]}}"#
        let parsed = try LootTableImport.parse(Data(raw.utf8))
        let same = try XCTUnwrap(parsed.works.first { $0.id == "same|Author" })
        XCTAssertEqual(same.asins, ["A000000001", "A000000002", "A000000003"])
        XCTAssertEqual(same.tags, ["story:time loop"]); XCTAssertEqual(same.quality, 1.2); XCTAssertEqual(same.status, "complete")
        XCTAssertEqual(parsed.lists, [["same|Author": 0, "other|Author": 1]])
        XCTAssertThrowsError(try LootTableImport.parse(Data("{}".utf8)))
    }
    @MainActor func testOptInNetworkCacheAndNamespacedRanks() async throws {
        let suite = "series-picks-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString), file = root.appending(path: "catalog.json")
        defer { try? FileManager.default.removeItem(at: root) }
        let transport = SeriesCatalogTestTransport()
        let store = SeriesPicksStore(defaults: defaults, cacheURL: file, transport: transport)
        await store.load(); XCTAssertNil(store.engine)
        let initialCalls = await transport.calls; XCTAssertEqual(initialCalls, 0)
        await store.load(download: true); XCTAssertNil(store.engine); XCTAssertNotNil(store.errorMessage)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try JSONEncoder().encode(catalog([work("a")])).write(to: file, options: .atomic)
        await store.load(); XCTAssertNotNil(store.engine)
        try store.rate(id: "a", tier: 5)
        let reopened = SeriesPicksStore(defaults: defaults, cacheURL: file, transport: transport)
        await reopened.load(); XCTAssertEqual(reopened.ranks, ["a": 5])
        XCTAssertThrowsError(try reopened.rate(id: "a", tier: 6)); XCTAssertThrowsError(try reopened.rate(id: "unknown", tier: 0))
        try reopened.rate(id: "a", tier: nil); XCTAssertTrue(reopened.ranks.isEmpty)
        let calls = await transport.calls; XCTAssertEqual(calls, 1)
    }
}
