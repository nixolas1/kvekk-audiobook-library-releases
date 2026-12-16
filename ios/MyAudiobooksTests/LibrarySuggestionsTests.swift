import SwiftData
import XCTest
@testable import MyAudiobooks

private actor SuggestionModelFixture {
    let answer: String
    private(set) var prompts: [String] = []
    init(_ answer: String) { self.answer = answer }
    func respond(_ prompt: String) -> String {
        prompts.append(prompt)
        return answer
    }
}

@MainActor final class LibrarySuggestionsTests: XCTestCase {
    private func book(_ id: String, _ title: String, author: String = "Lou Reed", series: String? = nil,
                      narrator: String? = nil, description: String = "", duration: Double = 0) -> LibraryBook {
        let row = LibraryBook(id: id, title: title, author: author)
        row.addedAt = Date(timeIntervalSince1970: 100)
        row.series = series
        row.narrator = narrator
        row.summary = description
        row.recordingDurationSeconds = duration
        return row
    }

    private func engine(_ books: [LibraryBook], follows: [LibraryFollow] = []) -> LibrarySuggestionEngine {
        LibrarySuggestionEngine(books: books.map { LibrarySuggestionBook($0) }, follows: follows)
    }

    func testNextUsesFollowsAndRequiresACompleteUnambiguousReadingOrder() async throws {
        let first = book("first", "The Crossing", series: "Mist #1")
        let duplicate = book("other", "Crossing (Unabridged)")
        let second = book("second", "The Storm", series: "Mist, Book 2")
        let third = book("third", "The Sun", series: "Mist #3")
        let standalone = book("a", "A Garden", author: "Jo Fox")
        let follows = [LibraryFollow(kind: "series", name: "Mist")]
        let picks = try await engine([third, second, duplicate, first, standalone], follows: follows).suggest(.next)
        XCTAssertEqual(picks.picks.map(\.id), ["first", "a"])
        XCTAssertEqual(picks.picks.first?.reason, "Series you follow")

        duplicate.trackIndex = 1
        let paused = try await engine([first, duplicate, second]).suggest(.next)
        XCTAssertTrue(paused.picks.isEmpty)
        duplicate.finished = true
        let continued = try await engine([first, duplicate, second, third]).suggest(.next)
        XCTAssertEqual(continued.picks.map(\.id), ["second"])
        XCTAssertTrue(continued.picks.first?.reason.contains("Book 2") == true)
        let gap = try await engine([first, duplicate, third]).suggest(.next)
        XCTAssertTrue(gap.picks.isEmpty)
        let conflict = book("conflict", "Another Volume", series: "Mist #1")
        let ambiguous = try await engine([first, second, conflict]).suggest(.next)
        XCTAssertTrue(ambiguous.picks.isEmpty)
        let wrongAuthor = book("wrong", "Elsewhere", author: "Joe Reed", series: "Mist #2")
        let unrelated = try await engine([first, duplicate, wrongAuthor]).suggest(.next)
        XCTAssertTrue(unrelated.picks.isEmpty)
    }

    func testNextRejectsExtrasBundlesPreviouslyPlayedAndMissingStarts() async throws {
        let played = book("p", "Already tried")
        played.lastPlayedAt = Date(timeIntervalSince1970: 50)
        let rows = [played, book("a", "Boxed set", series: "Rain #1"),
                    book("b", "A Side Tale", series: "Mist #1.5"),
                    book("c", "Three Books", series: "Snow #1–3"),
                    book("d", "A Later Book", series: "Dawn, Volume 4"),
                    book("e", "Puzzle", author: "Unknown author", series: "Cloud #1")]
        let result = try await engine(rows).suggest(.next)
        XCTAssertTrue(result.picks.isEmpty)
        let read = book("read", "Beginnings", series: "Ocean #1")
        read.addedAt = LibraryBook.readStatusDate
        read.finished = true
        let next = book("next", "New Waves", series: "Ocean")
        var fields = next.portableFields
        fields["seriesPosition"] = .integer(2)
        next.portableFields = fields
        let library = engine([read, next])
        let pick = try await library.suggest(.next)
        XCTAssertEqual(pick.picks.map(\.id), ["next"])
        let list = try await library.suggest(.list)
        XCTAssertEqual(list.picks.map(\.id), ["next"])
    }

    func testSimilarKeepsSeriesOrderAndNeverSuggestsAnotherRecordingOfTheSeed() async throws {
        let seed = book("seed", "Trail", series: "Forest #1", narrator: "May Jay")
        let rows = [seed, book("alt", "Trail (Unabridged)", narrator: "May Jay"),
                    book("three", "Autumn", series: "Forest #3", narrator: "May Jay"),
                    book("two", "Winter", series: "Forest #2"),
                    book("author", "Other Work"), book("voice", "Drifting", author: "Jo", narrator: "May Jay"),
                    book("unrelated", "Bark", author: "Someone Else", series: "Forest #2")]
        let result = try await engine(rows).suggest(.similar, seedID: seed.id)
        XCTAssertEqual(result.picks.map(\.id), ["two", "three", "author", "voice"])
        XCTAssertEqual(result.picks.last?.reason, "Same narrator")
        let missing = try await engine(rows).suggest(.similar, seedID: "removed")
        XCTAssertTrue(missing.picks.isEmpty)
    }

    func testShortAndResumeUseTheActualRecordingAndProgress() async throws {
        let done = book("done", "The Orchard", duration: 700)
        done.finished = true
        let alternate = book("alt", "Orchard (Unabridged)", duration: 400)
        let short = book("short", "An Hour", duration: 3_600)
        short.positionSeconds = 600
        short.lastPlayedAt = Date(timeIntervalSince1970: 500)
        let multi = book("multi", "Two Tracks")
        multi.tracks = [AudioTrack(filename: "first.mp3", title: "First", duration: 1_200),
                        AudioTrack(filename: "second.mp3", title: "Second", duration: 700)]
        multi.trackIndex = 1
        multi.positionSeconds = 100
        multi.lastPlayedAt = Date(timeIntervalSince1970: 800)
        let incomplete = book("partial", "Partly measured")
        incomplete.tracks = [AudioTrack(filename: "part-one.mp3", title: "Known", duration: 300),
                             AudioTrack(filename: "part-two.mp3", title: "Unknown", duration: 0)]
        let library = engine([done, alternate, short, multi, incomplete, book("long", "Two Hours", duration: 7_200),
                              book("near", "Almost", duration: 7_199), book("unknown", "Unsure")])
        let brief = try await library.suggest(.short)
        XCTAssertEqual(brief.picks.map(\.id), ["multi", "short", "near"])
        let resume = try await library.suggest(.resume)
        XCTAssertEqual(resume.picks.map(\.id), ["multi", "short"])
        XCTAssertEqual(resume.picks.map(\.reason), ["10 min left", "50 min left"])
    }

    func testLegacyCompanionCarriesSeriesAndReadStateWithoutCopyingRecordingFacts() async throws {
        let acquired = book("audio", "Dawn", narrator: "Ann Bell", duration: 8_000)
        let metadata = book("save", "Dawn", series: "Sunrise #1", narrator: "Another Voice",
                            description: "Not the chosen description", duration: 500)
        metadata.finished = true
        let row = LibrarySuggestionBook(acquired, companion: metadata)
        XCTAssertTrue(row.finished)
        XCTAssertEqual(row.series, "Sunrise #1")
        XCTAssertEqual(row.narrator, "Ann Bell")
        XCTAssertEqual(row.duration, 8_000)
        XCTAssertEqual(row.description, "")
        let second = LibrarySuggestionBook(book("second", "Noon", series: "Sunrise #2"))
        let next = try await LibrarySuggestionEngine(books: [row, second]).suggest(.next)
        XCTAssertEqual(next.picks.map(\.id), ["second"])
    }

    func testBasicModesNeverInvokeGenerationEvenWhenAModelIsProvided() async throws {
        let library = engine([book("seed", "Snow"), book("next", "Snowfall"), book("last", "Snow Days")])
        let probe = SuggestionModelFixture("1")
        for mode in LibrarySuggestionMode.available(modelReady: false) {
            _ = try await library.suggest(mode, query: "snow", seedID: "seed") { prompt in await probe.respond(prompt) }
        }
        let prompts = await probe.prompts
        XCTAssertTrue(prompts.isEmpty)
    }

    func testKeywordListsScoreFieldsAndDoNotMatchSubstringsOrRequireAModel() async throws {
        let rows = [book("mention", "Sky", description: "A day of rains and showers."),
                    book("title", "Rain"), book("train", "Train"),
                    book("finished", "The Café", author: "Ann"), book("duplicate", "Rain (Unabridged)")]
        let library = engine(rows)
        let probe = SuggestionModelFixture("3")
        let rain = try await library.suggest(.list, query: "rain") { prompt in await probe.respond(prompt) }
        XCTAssertEqual(rain.picks.count, 2)
        XCTAssertEqual(rain.picks.last?.id, "mention")
        XCTAssertTrue(rain.picks.first?.reason.contains("title") == true)
        let cafe = try await library.suggest(.list, query: "cafe")
        XCTAssertEqual(cafe.picks.map(\.id), ["finished"])
        let empty = try await library.suggest(.list, query: "mystery")
        XCTAssertTrue(empty.picks.isEmpty)
        let captured = await probe.prompts
        XCTAssertTrue(captured.isEmpty)
    }

    func testBlankListPrefersFollowedGroupsOverLargerGroupsAndCapsTheDraft() async throws {
        let rows = (1...15).map { book("a\($0)", "Sky \($0)") }
            + [book("x", "North", author: "April Bell"), book("y", "South", author: "April Bell")]
        let focused = try await engine(rows, follows: [LibraryFollow(kind: "author", name: "April Bell")]).suggest(.list)
        XCTAssertEqual(focused.title, "April Bell")
        XCTAssertEqual(focused.picks.map(\.id), ["x", "y"])
        let automatic = try await engine(rows).suggest(.list)
        XCTAssertEqual(automatic.picks.count, 8)
        let picks = try await engine(rows).suggest(.next)
        XCTAssertEqual(picks.picks.count, 6)
    }

    func testModelOnlyModesAreHiddenUntilReadyAndNumbersAreStrictlyValidated() {
        XCTAssertEqual(LibrarySuggestionMode.available(modelReady: false), [.next, .list, .similar, .short, .resume])
        XCTAssertEqual(LibrarySuggestionMode.available(modelReady: true), LibrarySuggestionMode.allCases)
        XCTAssertEqual(LibrarySuggestionModel.selection("3, 1, 3, 82", count: 3), [2, 0])
        XCTAssertEqual(LibrarySuggestionModel.selection("0.", count: 3), [])
        XCTAssertEqual(LibrarySuggestionModel.selection("None", count: 3), [])
        for invalid in ["", "3 books", "1.5", "-1", "44", String(repeating: "1 ", count: 150)] {
            XCTAssertNil(LibrarySuggestionModel.selection(invalid, count: 3))
        }
    }

    func testMoodUsesDiverseBoundedCandidatesWithoutPaddingAndHonorsNoMatch() async throws {
        let rows = (1...18).map { book("a\($0)", "North \($0)", description: String(repeating: "rain ", count: 100)) }
            + [book("z", "A Quiet Shore", author: "Another Writer")]
        let library = engine(rows)
        let probe = SuggestionModelFixture("2, 2, 88")
        let result = try await library.suggest(.mood, query: "wistful") { prompt in await probe.respond(prompt) }
        XCTAssertTrue(result.usedModel)
        XCTAssertEqual(result.picks.map(\.id), ["z"])
        let prompts = await probe.prompts
        let prompt = try XCTUnwrap(prompts.first)
        XCTAssertTrue(prompt.contains("A Quiet Shore"))
        XCTAssertTrue(prompt.contains("12. "))
        XCTAssertFalse(prompt.contains("\n13. "))
        XCTAssertLessThan(prompt.count, 5_500)
        let none = try await library.suggest(.mood, query: "rain") { _ in "0" }
        XCTAssertTrue(none.usedModel)
        XCTAssertTrue(none.picks.isEmpty)
        let failed = try await library.suggest(.mood, query: "rain") { _ in "use every book" }
        XCTAssertFalse(failed.usedModel)
        XCTAssertEqual(failed.picks.count, 8)
        XCTAssertTrue(failed.detail.contains("unavailable"))
    }

    func testOnlyDisplayMetadataReachesMoodAndOnlyOneDescriptionReachesSummary() async throws {
        let row = book("private-id", "Night https://private-title.invalid", author: "Ann /Users/private-author",
                       description: "<b>Moonlight</b>\u{0001} file:///private-file /Users/secret-path https://private-link.invalid token=secret-value")
        row.audioDirectory = "private-directory"
        row.coverURL = "https://private-cover.invalid"
        row.sourceBookID = "private-source-id"
        row.tracks = [AudioTrack(filename: "private-filename.m4b", title: "private-track", duration: 1_000)]
        let other = book("other", "Morning", description: "Another publisher description")
        let library = engine([row, other])
        let probe = SuggestionModelFixture("1")
        _ = try await library.suggest(.mood, query: "peaceful /private/query") { prompt in await probe.respond(prompt) }
        let summary = try await library.suggest(.summary, seedID: row.id) { prompt in
            _ = await probe.respond(prompt)
            return "**Moonlight** <b>falls</b> over a lake. https://private-response.invalid"
        }
        XCTAssertTrue(summary.usedModel)
        XCTAssertTrue(summary.detail.contains("Moonlight falls over a lake."))
        XCTAssertTrue(summary.detail.contains("errors"))
        XCTAssertFalse(summary.detail.contains("private-response"))
        let prompts = await probe.prompts
        XCTAssertEqual(prompts.count, 2)
        for prompt in prompts {
            XCTAssertTrue(prompt.contains("Moonlight"))
            for forbidden in ["private-", "secret-", "/Users", "/private", "https:", "<b>", "\u{0001}"] {
                XCTAssertFalse(prompt.contains(forbidden), "Unexpected metadata in the prompt")
            }
        }
        XCTAssertFalse(prompts.last?.contains("Another publisher description") == true)
        XCTAssertFalse(prompts.last?.contains("Night") == true)
    }

    func testMissingSeedEmptyDescriptionErrorsAndCancellationDoNotInventSummaries() async throws {
        let library = engine([book("empty", "Unsure"), book("known", "Clouds", description: "The publisher’s text.")])
        let probe = SuggestionModelFixture("invented")
        for seed in ["removed", "empty"] {
            let result = try await library.suggest(.summary, seedID: seed) { prompt in await probe.respond(prompt) }
            XCTAssertFalse(result.usedModel)
        }
        let prompts = await probe.prompts
        XCTAssertTrue(prompts.isEmpty)
        let fallback = try await library.suggest(.summary, seedID: "known") { _ in throw LibraryError.missingBook }
        XCTAssertFalse(fallback.usedModel)
        XCTAssertEqual(fallback.title, "Publisher description")
        XCTAssertTrue(fallback.detail.contains("The publisher’s text."))
        do {
            _ = try await library.suggest(.summary, seedID: "known") { _ in throw CancellationError() }
            XCTFail("Cancellation must not publish a fallback")
        } catch is CancellationError { }
    }

    func testDraftReviewAndNamespacedOptInLeaveExistingListsIntact() async throws {
        let names = (0..<2).map { _ in "app.mybooks.qa." + UUID().uuidString }
        let suites = try names.map { try XCTUnwrap(UserDefaults(suiteName: $0)) }
        defer { for (suite, name) in zip(suites, names) { suite.removePersistentDomain(forName: name) } }
        let key = LibrarySuggestionsPreference.key
        XCTAssertFalse(LibrarySuggestionsPreference.defaultValue)
        XCTAssertFalse(suites[0].bool(forKey: key))
        suites[0].set(true, forKey: key)
        XCTAssertFalse(suites[1].bool(forKey: key))

        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let model = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
                                       configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: model, audioRoot: root)
        store.context.insert(book("a", "Rain One"))
        store.context.insert(book("b", "Rain Two"))
        try store.context.save()
        try store.reload()
        let original = try store.createLibraryList(name: "Earlier", bookIDs: ["a", "b"])
        let result = try await engine(store.books).suggest(.list, query: "rain")
        var draft = LibrarySuggestionDraft(result)
        XCTAssertEqual(draft.selected, ["a", "b"])
        draft.toggle("b")
        draft.toggle("missing")
        XCTAssertEqual(store.libraryLists, [original])
        draft.name = "Default"
        XCTAssertThrowsError(try draft.save(in: store))
        XCTAssertEqual(draft.selected, ["a"])
        XCTAssertEqual(store.libraryLists, [original])
        draft.name = "  Rainy days  "
        draft.toggle("a")
        XCTAssertThrowsError(try draft.save(in: store))
        draft.toggle("a")
        let saved = try draft.save(in: store)
        XCTAssertEqual(saved.name, "Rainy days")
        suites[0].set(false, forKey: key)
        let reopened = try LibraryStore(container: model, audioRoot: root)
        XCTAssertEqual(reopened.listIDs(for: "a"), [original.id, saved.id])
        XCTAssertEqual(reopened.listIDs(for: "b"), [original.id])
    }
}
