import XCTest
@testable import MyAudiobooks

final class DiscoverySeriesPicksTests: XCTestCase {
    func testPinnedFormatMergesEditionsAndCompactsTiers() throws {
        let json = #"{"format":1,"builtAt":"fixture","works":[{"key":"a","ident":"same","title":"Main","authors":["Author"],"firstAsin":"A","core":true,"mentions":9},{"key":"b","ident":"same","title":"Edition","authors":["Author"],"firstAsin":"B","core":true,"mentions":1},{"key":"c","ident":"other","title":"Other","authors":["Other"],"core":true}],"tags":{"a":{"mood":["adventure"]}},"books":{},"lists":[[["a",2],["b",4],["c",7]]],"quality":{"a":0.9},"status":{"a":["complete"]}}"#
        let catalog = try LootTableImport.parse(Data(json.utf8))
        XCTAssertEqual(catalog.works.count, 2)
        XCTAssertEqual(catalog.works.first { $0.id == "same" }?.asins, Set(["A", "B"]))
        XCTAssertEqual(catalog.lists[0], ["same": 0, "other": 1])
        XCTAssertEqual(catalog.works.first { $0.id == "same" }?.title, "Main")
    }
    func testOfflineScoringExcludesRankedAndStartedAndLearnsTags() {
        func work(_ id: String, tags: Set<String>) -> RankableSeries { RankableSeries(id: id, title: id, authors: [id], asins: [], tags: tags, core: true, quality: 0.5, status: "complete") }
        let catalog = SeriesCatalog(builtAt: "fixture", upstreamVersion: "test", works: [work("seed", tags: ["mood:adventure"]), work("match", tags: ["mood:adventure"]), work("other", tags: ["mood:romance"])], lists: [["seed": 0, "match": 1, "other": 2]])
        let index = SeriesPicksEngine(catalog: catalog)
        let picks = index.recommend(ranks: ["seed": 0], listened: [])
        XCTAssertEqual(picks.first?.id, "match")
        // Android SeriesPicks.recommendExcluding: .5*.5 quality +2*1 tag affinity +1.5 popularity =3.75.
        XCTAssertEqual(picks.first?.score ?? 0, 3.75, accuracy: 0.000001)
        XCTAssertEqual(picks.first { $0.id == "other" }?.score ?? 0, 1.75, accuracy: 0.000001)
        XCTAssertFalse(picks.contains { $0.id == "seed" })
        XCTAssertFalse(index.recommend(ranks: ["seed": 0], listened: ["match"]).contains { $0.id == "match" })
    }
    func testCategoryAliasesPreferGenreOverRomanceCrossover() throws {
        let data = Data(#"{"categories":[{"id":"romance","name":"Romance","children":[{"id":"cross","name":"Fantasy"}]},{"id":"sf","name":"Science Fiction & Fantasy","children":[{"id":"home","name":"Fantasy"},{"id":"science","name":"Science Fiction"}]}]}"#.utf8)
        let nodes = try DiscoveryCategory.parse(data)
        XCTAssertEqual(DiscoveryCategory.match("fantasy", nodes: nodes)?.id, "home")
        XCTAssertEqual(DiscoveryCategory.match("sci fi", nodes: nodes)?.id, "science")
        XCTAssertThrowsError(try DiscoveryCategory.parse(Data("{}".utf8)))
    }
}
