import XCTest
@testable import MyAudiobooks

final class DiscoverySeriesAgendaParityTests: XCTestCase {
    private let today = ReleaseDay(year: 2026, month: 11, day: 14)
    private let english = Locale(identifier: "en_US")

    private func book(_ id: String, title: String? = nil, author: String = "A. Writer", series: String? = nil,
                      date: String? = nil, cover: Bool = false, language: String? = nil,
                      narrator: String? = nil, source: String = "audio", coverURL: String? = nil) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title ?? id, author: author, summary: "",
                   coverURL: coverURL ?? (cover ? "https://covers.example.org/" + id : nil), series: series, narrator: narrator,
                   releaseDate: date, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [], language: language)
    }
    private func entry(_ id: String, _ date: String?, available: Bool = false, language: String? = nil,
                       work: String? = nil) -> ReleaseObservation {
        let recording = book(id, date: date, language: language)
        return ReleaseObservation(key: id, workKey: work ?? recording.workKey, book: recording, market: "us",
                                  date: date, precision: ReleaseDay.precision(date), explicitFollow: true,
                                  checkedAt: Date(timeIntervalSince1970: 0), reason: "Following A. Writer",
                                  available: available)
    }

    func testSeriesClustersRetainEditionFactsKeepConflictsAndSeparateExtras() throws {
        let first = book("one", title: "Opening", author: "A. Writer and B. Writer", series: "Saga #1")
        let two = book("two", title: "The Crossing", author: "B. Writer, A. Writer", series: "Saga #2",
                       date: "2025-03-01", language: "en", narrator: "Older voice")
        let better = book("other", title: "The Crossing (Unabridged)", author: "B. Writer, A. Writer", series: "Saga #2",
                          date: "2026-03-01", cover: true, language: "no", narrator: "New voice", source: "second")
        let other = book("unrelated", author: "A. Writer", series: "Saga #2")
        let conflict = book("conflict", title: "A Different Journey", author: first.author, series: "Saga #2")
        let third = book("three", author: first.author, series: "Saga #3")
        let novella = book("extra", title: "A Novella", author: first.author, series: "Saga #4")
        let decimal = book("half", title: "A Side Story", author: first.author, series: "Saga #1.5")
        let candidates = [third, two, decimal, other, better, novella]
        let complete = SeriesOverviewProjection.make(seed: first, candidates: candidates, saved: [(first, "offline", true, true)])
        XCTAssertEqual(complete.works.filter { !$0.extra }.compactMap(\.position), [1, 2, 3])
        XCTAssertEqual(Set(complete.works.filter(\.extra).map(\.preferred.bookID)), ["extra", "half"])
        let selected = try XCTUnwrap(complete.works.first { $0.id == complete.nextID })
        XCTAssertEqual(selected.preferred, better)
        XCTAssertEqual(Set(selected.editions.compactMap(\.narrator)), ["Older voice", "New voice"])
        XCTAssertEqual(selected.editions.first { $0.id == two.id }?.language, "en")
        XCTAssertEqual(complete.works.first?.localID, "offline")
        let ambiguous = SeriesOverviewProjection.make(seed: first, candidates: candidates + [conflict],
                                                       saved: [(first, "offline", true, true)])
        XCTAssertNil(ambiguous.nextID)
        XCTAssertEqual(ambiguous.works.filter(\.ambiguous).count, 2)
        XCTAssertFalse(ambiguous.works.flatMap(\.editions).contains(other))
    }

    func testSeriesLanguageFilterOnlyHidesCatalogBooksAndLegacyFollowStillMatches() {
        let one = book("one", series: "Saga #1", language: "de")
        let two = book("two", series: "Saga #2", language: "de")
        let filter = DiscoveryLanguageFilter(allowed: ["en"], includeUnknown: true)
        let saved = [(book: one, id: "saved", finished: true, audio: true)]
        let filtered = SeriesOverviewProjection.make(seed: one, candidates: [two, one], saved: saved, language: filter)
        XCTAssertEqual(filtered.works.map(\.preferred.id), [one.id])
        XCTAssertEqual(filtered.hiddenByLanguage, 1)
        let revealed = SeriesOverviewProjection.make(seed: one, candidates: [two, one], saved: saved, language: filter, reveal: true)
        XCTAssertEqual(revealed.works.map(\.preferred.id), [one.id, two.id])
        XCTAssertEqual(SeriesOverviewProjection.name(one), "Saga")
        XCTAssertTrue(SeriesOverviewProjection.matchesFollow(LibraryFollow(kind: "series", name: "Saga #4"), name: "Saga"))
        XCTAssertFalse(SeriesOverviewProjection.matchesFollow(LibraryFollow(kind: "series", name: "Saga North"), name: "Saga"))
        XCTAssertFalse(SeriesOverviewProjection.matchesFollow(LibraryFollow(kind: "author", name: "Saga"), name: "Saga"))
    }

    func testSeriesFanUsesAtMostFiveExistingCoversAndOpensOncePerVisit() {
        let books = (1...8).map { i in book("item\(i)", series: "Saga #\(i)", cover: i != 1 && i != 4) }
        let result = SeriesOverviewProjection.make(seed: books[0], candidates: books, saved: [])
        XCTAssertEqual(result.covers.map(\.bookID), ["item2", "item3", "item5", "item6", "item7"])
        var visit = SeriesCoverFan()
        visit.open(count: 1)
        XCTAssertFalse(visit.opened)
        XCTAssertEqual(visit.spread(count: 1, reduceMotion: false), 0)
        XCTAssertEqual(visit.spread(count: 5, reduceMotion: false), 0)
        XCTAssertEqual(visit.spread(count: 5, reduceMotion: true), 1)
        let stack = (0..<5).map { SeriesCoverFan.placement(index: $0, count: 5, spread: 0) }
        XCTAssertTrue(stack.allSatisfy { $0.x == 0 && $0.y == 0 && $0.angle == 0 && $0.scale == 1 })
        XCTAssertGreaterThan(stack[2].depth, stack[1].depth)
        visit.open(count: 5)
        let half = SeriesCoverFan.placement(index: 0, count: 5, spread: 0.5)
        XCTAssertEqual(half.x, -39)
        let settled = (0..<5).map { SeriesCoverFan.placement(index: $0, count: 5, spread: 1) }
        XCTAssertEqual(settled.map(\.x), [-78, -39, 0, 39, 78])
        XCTAssertEqual(settled.map(\.angle), [-22, -11, 0, 11, 22])
        XCTAssertGreaterThan(settled[2].depth, settled[3].depth)
        visit.open(count: 0)
        XCTAssertEqual(visit.spread(count: 3, reduceMotion: false), 1)
        XCTAssertEqual(SeriesCoverFan().spread(count: 3, reduceMotion: false), 0)
        let single = SeriesCoverFan.placement(index: 0, count: 1, spread: 1)
        XCTAssertEqual(single.x, 0)
        XCTAssertEqual(single.angle, 0)
    }

    func testFanCoverBoundariesSkipBlanksAndDuplicatesAndUseOneEditionPerWork() {
        func projection(_ editions: [[SourceBook]]) -> SeriesOverviewProjection {
            let works = editions.enumerated().map { index, books in
                SeriesOverviewWork(id: String(index), position: Double(index + 1), editions: books,
                                   finished: false, localID: nil, title: String(index), extra: false)
            }
            return SeriesOverviewProjection(works: works, nextID: nil)
        }
        let first = book("1", cover: true)
        let duplicate = book("duplicate", coverURL: "  https://covers.example.org/1\n")
        let blank = book("blank", coverURL: "\n   ")
        let missing = book("missing")
        XCTAssertTrue(projection([]).covers.isEmpty)
        XCTAssertTrue(projection([[missing], [blank]]).covers.isEmpty)
        XCTAssertEqual(projection([[blank, first], [duplicate]]).covers, [first])
        let second = book("2", cover: true)
        let pairs = [[first, book("unused", cover: true)], [duplicate, second]]
        let five = pairs + (3...5).map { [book(String($0), cover: true)] }
        let result = projection(five)
        let expected = ["1", "2", "3", "4", "5"]
        XCTAssertEqual(result.covers.map(\.bookID), expected)
        XCTAssertEqual(result.covers.map(\.bookID), expected, "Repeated reads must be stable")
        XCTAssertEqual(projection(five + [[book("6", cover: true)]]).covers.map(\.bookID), expected)
        let left = SeriesCoverFan.placement(index: 0, count: 2, spread: 1)
        let right = SeriesCoverFan.placement(index: 1, count: 2, spread: 1)
        XCTAssertEqual(left.x, -right.x)
        XCTAssertEqual(left.angle, -right.angle)
        XCTAssertEqual(left.y, right.y)
    }

    func testDateLabelsAndCountdownNeverInventAnExactDay() {
        func text(_ date: String?, available: Bool = false) -> DiscoveryReleaseDate {
            DiscoveryReleaseDate(entry("item", date, available: available), today: today, locale: english)
        }
        XCTAssertEqual(text("2026-11-18").countdown, 4)
        XCTAssertEqual(text("2026-11-25").compact, "11 days · Nov 25th")
        XCTAssertEqual(text("2026-11-15").compact, "Tomorrow · Nov 15th")
        XCTAssertNil(text("2026-11-15").countdown)
        XCTAssertEqual(text("2026-11-14").lead, "Scheduled for today")
        XCTAssertEqual(text("2026-11-14", available: true).lead, "Available today")
        XCTAssertEqual(text("2026-11-13").lead, "Date passed")
        XCTAssertEqual(text("2026-11-11").date, "Nov 11th")
        XCTAssertEqual(text("2026-11-12").date, "Nov 12th")
        XCTAssertEqual(text("2026-11-13").date, "Nov 13th")
        XCTAssertEqual(text("2026-11-21").date, "Nov 21st")
        XCTAssertEqual(text("2026-11-22").date, "Nov 22nd")
        XCTAssertEqual(text("2026-11-23").date, "Nov 23rd")
        XCTAssertEqual(text("2027-01-01").date, "Jan 1st, 2027")
        XCTAssertEqual(text("2026-12").compact, "December 2026")
        XCTAssertNil(text("2026-12").countdown)
        XCTAssertNil(text("2026-12").lead)
        XCTAssertEqual(text(nil).compact, "Date to be announced")
        XCTAssertEqual(text("2026-02-31").compact, "Date to be announced")
        let localized = DiscoveryReleaseDate(entry("item", "2026-11-18"), today: today, locale: Locale(identifier: "nb_NO"))
        XCTAssertEqual(localized.date.lowercased(), "18. nov")
    }

    func testAgendaPartitionsTodayByAvailabilityAndFiltersBeforeDeduplication() {
        var state = ReleaseAgendaState()
        state.entries = [
            entry("gone", "2026-11-20"), entry("future", "2027-01-01"),
            entry("unconfirmed", "2026-11-14"), entry("released", "2026-11-14", available: true),
            entry("past", "2026-10-13"), entry("month", "2026-12"), entry("unknown", nil),
            entry("de", "2026-11-15", language: "de", work: "same"),
            entry("en", "2026-11-16", language: "en", work: "same"),
            entry("blocked", "2026-11-17", language: "de")
        ]
        state.hidden = ["gone"]
        let filter = DiscoveryLanguageFilter(allowed: ["en"], includeUnknown: true)
        let upcoming = DiscoveryReleaseAgenda(state: state, released: false, today: today, language: filter)
        XCTAssertEqual(upcoming.entries.map(\.id), ["unconfirmed", "en", "future", "month", "unknown"])
        XCTAssertEqual(upcoming.hiddenByLanguage, 1)
        XCTAssertEqual(upcoming.months, ["2026-11", "2027-01"])
        let november = DiscoveryReleaseAgenda(state: state, released: false, today: today, month: "2026-11", language: filter)
        XCTAssertEqual(november.entries.map(\.id), ["unconfirmed", "en"])
        let revealed = DiscoveryReleaseAgenda(state: state, released: false, today: today, month: "2026-11", language: filter, reveal: true)
        XCTAssertEqual(revealed.entries.map(\.id), ["unconfirmed", "de", "blocked"])
        let released = DiscoveryReleaseAgenda(state: state, released: true, today: today, month: "2027-01", language: filter)
        XCTAssertNil(released.selectedMonth)
        XCTAssertEqual(released.entries.map(\.id), ["released", "past"])
        XCTAssertEqual(released.months, ["2026-10", "2026-11"])
    }

    func testFollowingSortUsesOnlyValidReleasedRecordingDates() {
        let books = [
            book("future", date: "2028-01-01"), book("invalid", date: "2026-02-31"),
            book("metadata", date: "2026-10-10", source: "metadata"), book("month", date: "2026-11"),
            book("actual", date: "2026-08-01"), book("newest", date: "2026-09-04T12:00:00Z")
        ]
        let rows = FollowingShelfProjection.books(author: "A. Writer", candidates: books, metadataOnly: ["metadata"], today: today.text)
        XCTAssertEqual(rows.prefix(3).map(\.bookID), ["newest", "actual", "future"])
        XCTAssertEqual(FollowingAuthorShelf(name: "A. Writer", books: rows, metadataOnly: ["metadata"], today: today.text).newest, "2026-09-04")
        XCTAssertNil(FollowingShelfProjection.recordingDay(books[1], metadataOnly: []))
        XCTAssertNil(FollowingShelfProjection.recordingDay(books[2], metadataOnly: ["metadata"]))
        XCTAssertNil(FollowingShelfProjection.recordingDay(books[3], metadataOnly: []))
    }

    func testRecommendationRowLimitsNarratorsAndRetainsIndependentProviderEvidence() {
        var source = book("record", date: "2026-11-17", narrator: "Robin, Kerry and Lee & Taylor")
        source.audibleRating = 4.7; source.audibleRatingCount = 9000
        source.goodreadsRating = 4.2; source.goodreadsRatingCount = 120
        let facts = ExploreRecommendationFacts(source, metadataOnly: false, today: today)
        XCTAssertEqual(facts.narrators, ["Robin", "Kerry", "Lee"])
        XCTAssertTrue(facts.moreNarrators)
        XCTAssertEqual(facts.ratings, ["Audible 4.7 ★ (9k)", "Goodreads 4.2 ★ (120)"])
        XCTAssertTrue(facts.release?.hasPrefix("Releases ") == true)
        XCTAssertNil(ExploreRecommendationFacts(source, metadataOnly: true, today: today).release)
    }
}
