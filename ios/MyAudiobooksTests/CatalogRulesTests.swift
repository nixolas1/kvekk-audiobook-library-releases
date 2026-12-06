import XCTest
import SharedCore

final class CatalogRulesTests: XCTestCase {
    func testNativeNormalizationAndIdentityBridge() {
        let rules = CatalogRules()
        XCTAssertEqual(rules.normalize(text: "Amélie — Déjà vu!"), "amelie deja vu")
        XCTAssertEqual(rules.normalize(text: "Ame\u{301}lie"), "amelie")
        XCTAssertEqual(rules.normalize(text: "文化"), "文化")
        XCTAssertEqual(rules.workKey(sourceID: "a", bookID: "1", title: "The Good Omens (Unabridged)", author: "Neil Gaiman & Terry Pratchett"),
                       rules.workKey(sourceID: "b", bookID: "2", title: "Good Omens", author: "Terry Pratchett, Neil Gaiman"))
        XCTAssertNotEqual(rules.workKey(sourceID: "a", bookID: "1", title: "Dune", author: "Unknown author"),
                          rules.workKey(sourceID: "b", bookID: "1", title: "Dune", author: "Unknown author"))
        XCTAssertGreaterThan(rules.score(query: "dune", title: "Dune", author: "Frank Herbert", series: nil),
                             rules.score(query: "dune", title: "Dune Messiah", author: "Frank Herbert", series: nil))
    }
}
