import XCTest
import SwiftData
@testable import MyAudiobooks

private actor FollowingConcurrencyProbe {
    var active = 0, peak = 0
    func fetch(_ author: String) async throws -> [SourceBook] {
        active += 1; peak = max(peak, active)
        try await Task.sleep(for: .milliseconds(15)); active -= 1
        return []
    }
}
@MainActor final class DiscoveryPhaseTwoTests: XCTestCase {
    private func book(_ id: String, title: String, author: String = "Writer", series: String? = "Saga #1", language: String? = nil, release: String? = nil, source: String = "audio") -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title, author: author, summary: "", coverURL: nil, series: series, narrator: nil, releaseDate: release, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [], language: language)
    }
    func testLanguageAliasesUnknownAndAllDefault() {
        var filter = DiscoveryLanguageFilter()
        XCTAssertTrue(filter.accepts(book("1", title: "One", language: "French")))
        filter.allowed = ["no"]
        XCTAssertTrue(filter.accepts(book("1", title: "One", language: "nb-NO")))
        XCTAssertTrue(filter.accepts(book("1", title: "One")))
        filter.includeUnknown = false
        XCTAssertFalse(filter.accepts(book("1", title: "One")))
        XCTAssertFalse(filter.accepts(book("1", title: "One", language: "en-US")))
        XCTAssertEqual(DiscoveryLanguageFilter.languages.prefix(10).map(\.code), ["en", "no", "es", "de", "fr", "sv", "da", "nl", "it", "pt"])
    }
    func testLanguagePreferencePersistsWithoutTouchingLibrary() {
        let name = UUID().uuidString, defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let preferences = LanguagePreferences(defaults: defaults)
        preferences.set("fr", enabled: true); preferences.includeUnknown(false)
        let reopened = LanguagePreferences(defaults: defaults)
        XCTAssertEqual(reopened.filter.allowed, ["fr"]); XCTAssertFalse(reopened.filter.includeUnknown)
    }
    func testSeriesKeepsConflictingPositionsExtrasAndCompleteAuthorBoundaries() {
        let seed = book("1", title: "One", author: "Writer and Coauthor")
        let translation = book("de", title: "Eins", author: "Writer and Coauthor", language: "de")
        let conflict = book("x", title: "Conflicting", author: "Writer and Coauthor")
        let wrongAuthors = book("other", title: "Unrelated", author: "Writer")
        let extra = book("extra", title: "Extra", author: "Writer and Coauthor", series: "Saga #1.5")
        let projection = SeriesOverviewProjection.make(seed: seed, candidates: [seed, translation, conflict, wrongAuthors, extra], saved: [])
        XCTAssertFalse(projection.works.contains { $0.preferred.title == "Unrelated" })
        XCTAssertTrue(projection.works.contains { $0.editions.contains { $0.title == "Conflicting" } })
        XCTAssertTrue(projection.works.contains { $0.extra })
        XCTAssertNil(projection.nextID, "Two different known titles at position1 are ambiguous")
    }
    func testSeriesOfflineSavedAudioAndContiguousNext() {
        let one = book("1", title: "One"), two = book("2", title: "Two", series: "Saga #2"), four = book("4", title: "Four", series: "Saga #4")
        let result = SeriesOverviewProjection.make(seed: one, candidates: [two, four], saved: [(one, "saved", true, true)])
        XCTAssertEqual(result.works.first?.localID, "saved")
        XCTAssertEqual(result.works.first(where: { $0.id == result.nextID })?.preferred.title, "Two")
        let gap = SeriesOverviewProjection.make(seed: one, candidates: [four], saved: [(one, "saved", true, false)])
        XCTAssertNil(gap.nextID)
    }
    func testFollowingRecordingDatesAndWrongAuthor() {
        let old = book("old", title: "Older", release: "2025-01-01"), recent = book("new", title: "Recent", release: "2026-10-01")
        let metadata = book("print", title: "Print", release: "2026-11-01", source: "metadata")
        let future = book("future", title: "Future", release: "2027-01-01")
        let wrong = book("wrong", title: "Wrong", author: "Someone Else", release: "2026-11-09")
        let result = FollowingShelfProjection.books(author: "Writer", candidates: [old, recent, metadata, future, wrong], metadataOnly: ["metadata"], today: "2026-11-10")
        XCTAssertEqual(result.map(\.bookID), ["new", "old", "future", "print"])
    }
    func testSeriesReadUndoPreservesLaterPlaybackAndIndependentCompletion() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: URL.temporaryDirectory.appending(path: UUID().uuidString))
        let one = book("1", title: "One"), two = book("2", title: "Two", series: "Saga #2")
        let saved = try library.acquisitionTarget(for: one)
        let undo = try library.markSeriesReadWithUndo([one, two])
        saved.positionSeconds = 30; saved.lastPlayedAt = Date()
        let independentlySaved = try library.acquisitionTarget(for: two)
        library.setFinished(independentlySaved, true)
        try library.undoDiscoveryMutation(undo)
        XCTAssertEqual(library.books.count, 2)
        XCTAssertTrue(saved.finished); XCTAssertEqual(saved.positionSeconds, 30)
        XCTAssertTrue(independentlySaved.finished)
    }
    func testFollowingCanceledGenerationCannotPublishStaleResult() async throws {
        let name = UUID().uuidString, defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let following = FollowingCatalogStore(defaults: defaults)
        let old = book("old", title: "Old"), new = book("new", title: "New")
        following.refresh(authors: ["Writer"], scope: "old") { _ in try? await Task.sleep(for: .milliseconds(30)); return [old] }
        following.refresh(authors: ["Writer"], scope: "new") { _ in [new] }
        for _ in 0..<100 { if !following.loading { break }; try await Task.sleep(for: .milliseconds(5)) }
        try await Task.sleep(for: .milliseconds(40))
        XCTAssertEqual(following.shelves.first?.books.map(\.bookID), ["new"])
    }
    func testFreshFollowingCacheStillFetchesNewAuthorsAndExtendedCoverage() async throws {
        let name = UUID().uuidString, defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let following = FollowingCatalogStore(defaults: defaults)
        var calls: [String] = []
        func wait() async throws { for _ in 0..<200 { if !following.loading { return }; try await Task.sleep(for: .milliseconds(5)) }; XCTFail("Following did not settle") }
        following.refresh(authors: ["Writer"], scope: "same") { author in calls.append(author); return [] }
        try await wait()
        calls = []
        following.refresh(authors: ["Writer", "New Author"], scope: "same") { author in calls.append(author); return [] }
        try await wait()
        XCTAssertEqual(calls, ["New Author"])
        let authors = (0..<15).map { "Author \($0)" }
        following.refresh(authors: authors, scope: "many") { author in calls.append(author); return [] }
        try await wait(); calls = []
        following.extend()
        following.refresh(authors: authors, scope: "many") { author in calls.append(author); return [] }
        try await wait()
        XCTAssertEqual(Set(calls), Set(authors.suffix(3)))
    }
    func testFollowingBoundsTwoTargetsAndTwelveInitialChecks() async throws {
        let name = UUID().uuidString, defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let following = FollowingCatalogStore(defaults: defaults), probe = FollowingConcurrencyProbe()
        following.refresh(authors: (0..<20).map { "Author \($0)" }, scope: "fixture") { try await probe.fetch($0) }
        for _ in 0..<200 { if !following.loading { break }; try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertEqual(following.checked, 12); XCTAssertTrue(following.hasMore)
        let peak = await probe.peak; XCTAssertLessThanOrEqual(peak, 2)
        following.cancel()
    }
}
