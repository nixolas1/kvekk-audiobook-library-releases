import Foundation
import XCTest
@testable import MyAudiobooks

final class RecordingComparisonTests: XCTestCase {
    private func edition(_ source: String, _ id: String, narrator: String? = nil, seconds: Double = 0,
                         bytes: Int64 = 0, price: String? = nil, sample: String? = nil,
                         date: String? = nil, market: String? = nil) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: "Dune", author: "Frank Herbert", summary: "",
                   coverURL: nil, series: "Dune #1", narrator: narrator, releaseDate: date,
                   durationSeconds: seconds, sizeBytes: bytes, price: price, availability: nil, tags: [],
                   sourceMarketplace: market, sampleURL: sample)
    }
    func testSelectingEditionMovesOnlyItsOwnFactsSampleAndAcquisitionTarget() throws {
        let first = edition("librofm", "9780141439518", narrator: "First Reader", seconds: 860, bytes: 120, price: "USD 10",
                            sample: "https://samples.libro.fm/9780141439518_sample.mp3")
        let second = edition("librofm", "9780141439600", narrator: "Second Reader", seconds: 3200,
                             sample: "https://samples.libro.fm/9780141439600_sample.m4a")
        let third = edition("audible", "B012345678", narrator: "Third Reader", market: "uk")
        let rows = RecordingComparison.groups([first, third, second, first], selections: ["librofm": second.recordingID])
        XCTAssertEqual(rows.map(\.id), ["librofm", "audible"])
        XCTAssertEqual(rows[0].editions, [first, second])
        XCTAssertEqual(rows[0].selected, second)
        XCTAssertNil(rows[0].selected.price)
        XCTAssertEqual(rows[0].selected.sizeBytes, 0)
        XCTAssertEqual(rows[0].selected.validatedSample?.lastPathComponent, "9780141439600_sample.m4a")
        XCTAssertEqual(rows[1].selected, third)
        let retried = RecordingComparison.groups([first], selections: ["librofm": second.recordingID])
        XCTAssertEqual(retried.first?.selected, first)
        XCTAssertEqual(first.withDetails(second), first)
        XCTAssertEqual(first.withDetails(edition("librofm", first.bookID)), first)
    }

    func testOnlyConfirmedAvailableExactMarketplaceCanLeadWhenNothingIsPlayableOrTransferring() throws {
        let original = edition("audible.owned", "B012345678", market: "us")
        let saved = original.catalogRecording
        let foreign = edition("audible", saved.bookID, price: "GBP 8.00", market: "uk")
        let future = edition("audible", "B012345679", date: "2999-01-01", market: "us")
        let owned = AudibleLibraryItem(id: saved.bookID, title: saved.title, author: saved.author,
            narrator: nil, summary: "", coverURL: nil, durationSeconds: nil, isPlayable: true, isFinished: nil)
        XCTAssertEqual(saved.sourceID, "audible")
        XCTAssertEqual(original.recordingID, saved.recordingID)
        XCTAssertNotEqual(saved.recordingID, foreign.recordingID)
        XCTAssertFalse(saved.matchesDetailOffer(foreign))
        XCTAssertEqual(saved.withDetails(foreign), saved)
        XCTAssertTrue(RecordingComparison.confirmedAudible(saved, signedIn: true, market: "us", library: [owned]))
        XCTAssertFalse(RecordingComparison.confirmedAudible(saved, signedIn: false, market: "us", library: [owned]))
        XCTAssertFalse(RecordingComparison.confirmedAudible(saved, signedIn: true, market: "us", library: []))
        XCTAssertFalse(RecordingComparison.confirmedAudible(foreign, signedIn: true, market: "us", library: [owned]))
        var comingSoon = owned
        comingSoon.releaseDate = "2999"
        XCTAssertFalse(RecordingComparison.confirmedAudible(saved, signedIn: true, market: "us", library: [comingSoon]))
        let groups = RecordingComparison.groups([edition("audiobookbay", "free"), saved], selections: [:])
        let authorized: (SourceBook) -> Bool = { $0.recordingID == saved.recordingID }
        XCTAssertEqual(RecordingComparison.primary(in: groups, alreadyPlayable: false, hasTransfer: false, eligible: authorized), saved)
        XCTAssertNil(RecordingComparison.primary(in: groups, alreadyPlayable: true, hasTransfer: false, eligible: authorized))
        XCTAssertNil(RecordingComparison.primary(in: groups, alreadyPlayable: false, hasTransfer: true, eligible: authorized))
        XCTAssertNil(RecordingComparison.primary(in: groups, alreadyPlayable: false, hasTransfer: false) { _ in false })
        XCTAssertNil(RecordingComparison.primary(in: RecordingComparison.groups([future], selections: [:]),
                                                alreadyPlayable: false, hasTransfer: false) { _ in true })
    }

    func testSampleMenuPreservesOrderRejectsSpoofedOrDisabledPreviewAndNeverAuthorizesAudio() throws {
        let audible = edition("audible", "B012345678", sample: "https://samples.audible.com/book_sample.mp3", market: "us")
        let libro = edition("librofm", "9780141439518", sample: "https://samples.libro.fm/9780141439518_sample.m4a")
        let mismatched = edition("librofm", "9780141439600", sample: libro.sampleURL)
        let kobo = edition("kobo", "dune", sample: "https://cdn.kobo.com/dune/preview.mp3")
        let downpour = edition("downpour", "book-dune", sample: "https://cdn.shopify.com/audio/dune-sample.mp3")
        let alternatives = [libro, audible, mismatched, kobo, downpour, audible]
        let all = RecordingComparison.samples(seed: audible, offers: alternatives, enabled: ["kobo", "librofm", "audible", "downpour"])
        XCTAssertEqual(all, [audible, libro, kobo, downpour])
        XCTAssertTrue(all.allSatisfy { $0.audioURL == nil })
        XCTAssertEqual(RecordingComparison.samples(seed: audible, offers: alternatives, enabled: ["librofm"]), [libro])
        XCTAssertTrue(RecordingComparison.samples(seed: audible, offers: alternatives, enabled: []).isEmpty)
        for url in ["http://samples.audible.com/one_sample.mp3", "https://samples.audible.com/full.mp3",
                    "https://user@tim.example.org/one_sample.mp3", "https://samples.audible.com/a_sample.mp3?token=abc",
                    "https://samples.audible.com.foreign.org/a_sample.mp3"] {
            XCTAssertNil(edition("audible", audible.bookID, sample: url).validatedSample)
        }
    }

    func testPublicAudibleSummaryPriceAndSampleDoNotImplyOwnership() throws {
        var product: [String: Any] = [
            "asin": "B012345678", "title": "Dune", "authors": [["name": "Frank Herbert"]],
            "publisher_summary": "<p>First paragraph.</p><p>Second &amp; final.</p>",
            "sample_url": "https://samples.audible.com/one_sample.mp3",
            "price": ["list_price": ["type": "list", "base": "14.99", "currency_code": "USD"], "credit_price": 1]
        ]
        let book = try XCTUnwrap(AudibleCatalog.map(product, market: AudibleMarket.all[0]))
        XCTAssertEqual(book.summary, "First paragraph.\n\nSecond & final.")
        XCTAssertEqual(book.price, "USD 14.99 retail · 1 credit")
        XCTAssertEqual(book.sampleURL, "https://samples.audible.com/one_sample.mp3")
        XCTAssertNil(book.audioURL)
        product["sample_url"] = "https://samples.audible.com/full.mp3"
        product["price"] = ["list_price": ["type": "list", "base": "1e2147483647", "currency_code": "USD"]]
        let bad = try XCTUnwrap(AudibleCatalog.map(product, market: AudibleMarket.all[0]))
        XCTAssertNil(bad.sampleURL)
        XCTAssertNil(bad.price)
    }

    func testDetailOpeningDoesNotPromoteOrReplaceUnrelatedAudioWithSameTitle() throws {
        let seed = edition("audible", "B012345678", market: "us")
        let alternate = edition("librofm", "9780141439518")
        let unrelated = RecordingComparison.Saved(id: "other", book: edition("librofm", "9780141439600"), acceptsAudio: false)
        let foreign = RecordingComparison.Saved(id: "uk", book: edition("audible.owned", seed.bookID, market: "uk"), acceptsAudio: true)
        let exact = RecordingComparison.Saved(id: "us", book: edition("audible.owned", seed.bookID, market: "us"), acceptsAudio: false)
        let secondExact = RecordingComparison.Saved(id: "copy", book: seed, acceptsAudio: false)
        let confirmed = RecordingComparison.Saved(id: "libro", book: alternate, acceptsAudio: false)
        XCTAssertNil(try RecordingComparison.savedID(for: seed, alternatives: [alternate], in: [unrelated, foreign]))
        XCTAssertEqual(try RecordingComparison.savedID(for: seed, alternatives: [alternate], in: [confirmed, unrelated]), "libro")
        XCTAssertEqual(try RecordingComparison.savedID(for: seed, alternatives: [alternate], in: [confirmed, exact]), "us")
        XCTAssertNil(try RecordingComparison.savedID(for: seed, alternatives: [alternate], in: [exact, secondExact]))
        let metadata = RecordingComparison.Saved(id: "metadata", book: edition("goodreads", "123"), acceptsAudio: true)
        XCTAssertEqual(try RecordingComparison.savedID(for: seed, alternatives: [], in: [metadata]), "metadata")
    }

    func testExactTargetRoutingNeverFollowsAnotherSavedRecordOrMarket() {
        let us = edition("audible", "B012345678", market: "us")
        let uk = edition("audible", us.bookID, market: "uk")
        let index = AcquisitionStatusIndex(entries: [
            .init(book: us, route: .listen(bookID: "A")),
            .init(book: us, route: .download(jobID: "pending", bookID: "B")),
            .init(book: uk, route: .listen(bookID: "C"))
        ])
        XCTAssertNil(index.route(for: us), "Two distinct saved destinations require an explicit choice")
        XCTAssertEqual(index.route(for: us, targetBookID: "B"), .download(jobID: "pending", bookID: "B"))
        XCTAssertEqual(index.route(for: us, targetBookID: "A"), .listen(bookID: "A"))
        XCTAssertNil(index.route(for: uk, targetBookID: "A"))
        XCTAssertNil(index.route(for: us, targetBookID: "unknown"))
    }

    func testReadableParagraphsPreserveWordsAndReleaseCountdownPreservesPrecision() throws {
        let text = Array(repeating: "The story continues as the listener turns the page.", count: 28).joined(separator: " ")
        let result = RecordingSummary.readable(text)
        XCTAssertTrue(result.contains("\n\n"))
        XCTAssertEqual(result.replacingOccurrences(of: "\n\n", with: " "), text)
        XCTAssertEqual(RecordingSummary.readable("One.\n\nTwo."), "One.\n\nTwo.")
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(secondsFromGMT: 0))
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 1, hour: 16)))
        XCTAssertEqual(ReleaseDatePresentation.countdown("2026-12-02", now: now, calendar: calendar), "tomorrow")
        XCTAssertEqual(ReleaseDatePresentation.countdown("2026-12-15", now: now, calendar: calendar), "in 2 weeks")
        XCTAssertNil(ReleaseDatePresentation.countdown("2026-12-01", now: now, calendar: calendar))
        XCTAssertNil(ReleaseDatePresentation.countdown("2027", now: now, calendar: calendar))
        XCTAssertTrue(ReleaseDatePresentation.upcoming("2027", now: now, calendar: calendar))
        XCTAssertNil(ReleaseDatePresentation.countdown("2027-02-30", now: now, calendar: calendar))
    }
}
