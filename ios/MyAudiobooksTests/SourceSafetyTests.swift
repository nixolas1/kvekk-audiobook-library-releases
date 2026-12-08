import Foundation
import SwiftSoup
import XCTest
@testable import MyAudiobooks

final class SourceSafetyTests: XCTestCase {
    private func spec(_ value: [String: Any]) throws -> SourceJSON {
        try JSONDecoder().decode(SourceJSON.self, from: JSONSerialization.data(withJSONObject: value))
    }
    func testTextCleaningPreservesOrdinaryHtmlEntitiesAndUnterminatedOpeners() {
        XCTAssertEqual(sourceText("<p>A &amp; B</p>\n <b>Book</b>"), "A & B Book")
        XCTAssertEqual(sourceText("A < unfinished"), "A < unfinished")
        XCTAssertEqual(sourceText(String(repeating: "<", count: 1024), limit: 32), String(repeating: "<", count: 32))
        XCTAssertEqual(sourceText("anything", limit: 0), "")
    }
    func testMappedJsonValuesHaveAnAggregateScalarAndCountBudget() throws {
        let root: SourceJSON = .object(["names": .array((0..<300).map { .string("Author \($0)") })])
        let values = try root.mapped(.string("names"))
        XCTAssertEqual(values.count, 200)
        let long: SourceJSON = .object(["text": .string(String(repeating: "é", count: 21_000))])
        XCTAssertEqual(try long.mapped(.string("text")).first?.unicodeScalars.count, 20_000)
    }
    func testRawTextStopsAtLengthAndSharedPageNodeBudget() throws {
        let document = try SwiftSoup.parse("<div>First<br>Second</div>")
        let raw = try spec(["selector": "div", "text": "raw"])
        XCTAssertEqual(try HTMLSourceRules.values(raw, in: document), ["First\nSecond"])
        let shared = HTMLSourceRules.ExtractionBudget(nodes: 6)
        _ = try HTMLSourceRules.values(raw, in: document, budget: shared)
        XCTAssertThrowsError(try HTMLSourceRules.values(raw, in: document, budget: shared))
        let full = try SwiftSoup.parse("<div>" + String(repeating: "a", count: 20_000) + String(repeating: "<i></i>", count: 128) + "</div>")
        XCTAssertEqual(try HTMLSourceRules.values(raw, in: full).first?.unicodeScalars.count, 20_000)
    }
    func testOwnTextChargesOnlyDirectChildrenOfTheSelectedElement() throws {
        let document = try SwiftSoup.parse("<div>Own<span>" + String(repeating: "<b>Nested</b>", count: 100) + "</span> tail</div>")
        let own = try spec(["selector": "div", "text": "own"])
        XCTAssertEqual(try HTMLSourceRules.values(own, in: document, budget: .init(nodes: 4)), ["Own tail"])
        let full = try spec(["selector": "div", "text": "text"])
        XCTAssertThrowsError(try HTMLSourceRules.values(full, in: document, budget: .init(nodes: 4)))
    }
    func testExpandingTransformsAndJoinRejectBeforeProducingOversizedFields() throws {
        let document = try SwiftSoup.parse("<div>" + String(repeating: "a", count: 200) + "</div>")
        let expanding = try spec(["selector": "div", "transforms": Array(repeating: ["type": "replace", "from": "a", "to": "aaaa"], count: 8)])
        try HTMLSourceRules.validateField(expanding)
        XCTAssertThrowsError(try HTMLSourceRules.values(expanding, in: document))
        let normal = try spec(["selector": "div", "transforms": [["type": "replace", "from": "a", "to": "b"], ["type": "prefix", "text": "Book "]]])
        XCTAssertEqual(try HTMLSourceRules.values(normal, in: document), ["Book " + String(repeating: "b", count: 200)])
        let rows = try SwiftSoup.parse(String(repeating: "<b>" + String(repeating: "x", count: 1200) + "</b>", count: 20))
        let joined = try spec(["selector": "b", "pick": "all", "join": ", "])
        XCTAssertThrowsError(try HTMLSourceRules.values(joined, in: rows))
    }
    @MainActor func testCancelledExtractionStopsBeforeEvaluatingFields() async throws {
        let document = try SwiftSoup.parse("<b>Book</b>")
        let task = Task { try HTMLSourceRules.values(.string("b"), in: document) }
        task.cancel()
        do { _ = try await task.value; XCTFail("Cancelled extraction must stop") }
        catch { XCTAssertTrue(error is CancellationError) }
    }
    @MainActor func testParsingRunsAwayFromMainThread() async throws {
        let wasMain = try await SourceParsing.run { Thread.isMainThread }
        XCTAssertFalse(wasMain)
    }
}
