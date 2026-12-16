import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class DiscoverySessionParityTests: XCTestCase {
    private func library() throws -> LibraryStore {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [configuration])
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return try LibraryStore(container: container, audioRoot: root)
    }

    private func book(_ id: String, title: String? = nil, author: String = "Robin Cole", source: String = "catalog",
                      series: String? = nil, tags: [String] = [], summary: String = "",
                      rating: Double? = nil, count: Int? = nil, language: String? = nil) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title ?? id, author: author, summary: summary, coverURL: nil,
                   series: series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil,
                   availability: nil, tags: tags, audibleRating: rating, audibleRatingCount: count, language: language)
    }

    func testOwnershipHandlesProviderAliasesRolesAndSharedWorkMatchingWithVolumeGuard() throws {
        let saved = book("A123", title: "Silver Moon", author: "Robin Cole - Author, Voice A - Narrator",
                         source: "audible.owned", series: "Night #2")
        let index = DiscoveryOwnership([saved])
        XCTAssertTrue(index.contains(book("A123", title: "Retitled", author: "Other", source: "audible.catalog")))
        XCTAssertFalse(index.contains(book("A123", title: "Other", source: "another-provider")))
        XCTAssertTrue(index.contains(book("audio", title: "Silver Moon (Unabridged)", series: "Night #2")))
        XCTAssertTrue(index.contains(book("alt", title: "Night Book 2: Silver Moon", series: "Night #2")))
        XCTAssertFalse(index.contains(book("three", title: "Silver Moon", series: "Night #3")))
        XCTAssertFalse(index.contains(book("other", title: "Silver Moon: A Field Guide to Astronomy", series: "Night #2")))
        XCTAssertFalse(index.contains(book("other-writer", title: "Silver Moon", author: "Another Writer")))
        XCTAssertFalse(DiscoveryOwnership([]).contains(saved), "Provider ownership alone does not grant a Library badge")
        XCTAssertTrue(DiscoveryOwnership([]).excludesRecommendation(saved))
    }

    func testNewlyAddedUnreadWorkIsNotRecommendedButRemainsInSeriesContinuation() throws {
        let saved = book("owned", title: "Lantern Road", series: "Lantern #1")
        let other = book("other", title: "Lantern Book 1: Lantern Road", source: "metadata", series: "Lantern #1")
        let candidate = book("new", title: "Blue Hill", series: "Lantern #2")
        let snapshot = DiscoverySavedSnapshot(id: "local", book: saved, finished: false)
        let result = try MergedDiscoverProjection.make(candidates: [other, candidate], additional: [], saved: [snapshot],
                                                      seeds: [saved], taste: [], follows: [], hidden: [],
                                                      metadataOnly: ["metadata"], authors: ["Robin Cole"])
        XCTAssertEqual(result.next.map(\.id), [saved.id])
        XCTAssertEqual(result.visible.map(\.id), [candidate.id])
        XCTAssertEqual(result.localIDs[saved.id], "local")
        let combined = result.related + result.releases
        XCTAssertFalse(combined.contains { $0.id == other.id || $0.id == saved.id })
        let group = SourceGroup(id: "group", offers: [candidate, other])
        XCTAssertTrue(DiscoveryRanking.rank([group], seeds: [saved], followedAuthors: ["Robin Cole"],
                                           followedSeries: [], feedback: [], excluded: []).isEmpty)
    }

    func testDistanceIsOneClassificationAndDistanceAloneDoesNotSupportFar() {
        let seed = book("Seed", tags: ["Fantasy"], summary: "A witty comedy")
        let close = book("Close", tags: ["History"])
        let followed = book("Followed", author: "A new writer", series: "Selected #4")
        let step = book("Step", author: "Other writer", tags: ["Fantasy"], summary: "Humorous comic",
                        rating: 4.9, count: 12_000)
        let far = book("Far", author: "Different writer", tags: ["History"], summary: "Comic biography",
                       rating: 4.7, count: 9_000)
        let weak = book("Weak", author: "Third writer", tags: ["History"], summary: "Funny", rating: 5, count: 1)
        let unsupported = book("Unknown", author: "Fourth writer", tags: ["Travel"], rating: 5, count: 20_000)
        let rejected = book("Rejected")
        let archived = book("Archived")
        let candidates = [seed, close, followed, step, far, far, weak, unsupported, rejected, archived]
        let groups = ExploreDistance.allCases.map { distance in
            ExploreDialRanking.rank(candidates: candidates, saved: [seed], follows: [LibraryFollow(kind: "series", name: "Selected")],
                                    taste: [DiscoveryTaste(book: rejected, verdict: "not-for-me")],
                                    interested: [], distance: distance, archived: [archived.workKey])
        }
        XCTAssertEqual(Set(groups[0].map(\.id)), [close.workKey, followed.workKey])
        XCTAssertEqual(Set(groups[1].map(\.id)), [step.workKey, weak.workKey])
        XCTAssertEqual(groups[2].map(\.id), [far.workKey])
        XCTAssertTrue(groups[2].first?.reason.contains("Audible") == true)
        let keys = groups.flatMap { $0.map(\.id) }
        XCTAssertEqual(keys.count, Set(keys).count)
        XCTAssertFalse(keys.contains(unsupported.workKey))
    }

    func testPrivateRankingUsesOnlySessionVotesButRetainsOwnershipBarrier() {
        let owned = book("Saved", author: "Library Author", tags: ["Fantasy"])
        let privateLike = book("Session", author: "Session Author")
        let related = book("Related", author: "Session Author")
        let personal = book("Habit", author: "Library Author")
        let candidates = [owned, privateLike, related, personal]
        let ranked = ExploreDialRanking.rank(candidates: candidates, saved: [owned],
                                             follows: [LibraryFollow(kind: "author", name: "Library Author")],
                                             taste: [DiscoveryTaste(book: privateLike, verdict: "liked")],
                                             interested: [related], distance: .close, privateMode: true)
        XCTAssertEqual(ranked.map(\.id), [related.workKey])
        let cold = ExploreDialRanking.rank(candidates: candidates, saved: [owned], follows: [], taste: [],
                                           interested: [], distance: .close, privateMode: true)
        XCTAssertEqual(Set(cold.map(\.id)), [privateLike.workKey, related.workKey, personal.workKey])
    }

    func testArchiveAndRecommendationDislikeAreIndependentOfFinishedRatings() throws {
        let store = try library(), subject = book("Suggestion")
        var archive = RecommendationArchive()
        archive.archive(subject)
        let restored = try XCTUnwrap(RecommendationArchive(rawValue: archive.rawValue))
        XCTAssertTrue(restored.keys.contains(subject.workKey))
        XCTAssertTrue(store.discoveryFeedback.isEmpty)
        XCTAssertTrue(store.books.isEmpty)
        archive.restore(subject)
        XCTAssertTrue(archive.keys.isEmpty)
        try store.dislikeRecommendation(subject)
        XCTAssertEqual(store.feedback(for: subject), "not-for-me")
        XCTAssertEqual(DiscoveryTaste.decode(store.discoveryFeedback).first?.verdict, "not-for-me")
        XCTAssertEqual(DiscoveryRules.hiddenKeys(store.discoveryFeedback), [subject.workKey])
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertTrue(store.interestedBooks.isEmpty)
    }

    func testFeedbackAcceptsLegacySeedsButNeverImportsPlaybackAuthority() throws {
        let legacy = #"{"title":"Legacy story","author":"Robin Cole","description":"An older import","tags":["Fantasy"]}"#
        var recording = book("recording", rating: 4.2, count: 501)
        recording.audioURL = "https://example.invalid/audio"
        recording.audioKind = "http"
        recording.sourceURL = "https://example.invalid/detail"
        recording.sampleURL = "https://example.invalid/preview"
        let native = String(decoding: try JSONEncoder().encode(recording), as: UTF8.self)
        let decoded = DiscoveryTaste.decode([
            ["verdict": .string("liked"), "bookJson": .string(legacy)],
            ["verdict": .string("not-for-me"), "bookJson": .string(native)],
            ["verdict": .string("disliked"), "bookJson": .string("invalid")]
        ])
        XCTAssertEqual(decoded.map(\.verdict), ["liked", "not-for-me"])
        XCTAssertEqual(decoded.first?.book.summary, "An older import")
        XCTAssertEqual(decoded.first?.book.tags, ["Fantasy"])
        let result = try XCTUnwrap(decoded.last?.book)
        XCTAssertEqual(result.id, recording.id)
        XCTAssertEqual(result.audibleRatingCount, 501)
        XCTAssertNil(result.audioURL)
        XCTAssertNil(result.audioKind)
        XCTAssertNil(result.sourceURL)
        XCTAssertNil(result.sampleURL)
    }

    func testPartialFollowingRefreshKeepsCachedResultsAndRetriesOnlyFailedAuthor() async throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let following = FollowingCatalogStore(defaults: defaults)
        defer { following.cancel() }
        func settle() async throws {
            for _ in 0..<400 {
                if !following.loading { return }
                try await Task.sleep(for: .milliseconds(5))
            }
            XCTFail("Following refresh did not settle")
        }
        let authors = ["Robin Cole", "Other Writer"]
        let old = book("old"), recent = book("new"), other = book("another", author: "Other Writer")
        following.refresh(authors: authors, scope: "fixture") { $0 == old.author ? [old] : [other] }
        try await settle()
        following.refresh(authors: authors, scope: "fixture", force: true) { name in
            if name == old.author { throw FollowingPartialResult(books: [recent], warning: "Unavailable source") }
            return [other]
        }
        try await settle()
        XCTAssertEqual(following.failed, [old.author])
        let partial = try XCTUnwrap(following.shelves.first { $0.name == old.author })
        XCTAssertEqual(Set(partial.books.map(\.bookID)), ["old", "new"])
        var requested: [String] = []
        following.refresh(authors: authors, scope: "fixture", retryAuthor: old.author) { name in
            requested.append(name)
            return [recent]
        }
        try await settle()
        XCTAssertEqual(requested, [old.author])
        XCTAssertTrue(following.errors.isEmpty)
        XCTAssertTrue(following.failed.isEmpty)
        XCTAssertEqual(following.shelves.flatMap(\.books).map(\.bookID), ["new", "another"])
    }

    func testFreshSessionDoesNotReadOrWriteNormalCacheAndEndsWithoutLeakingVotes() async throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = try library()
        let catalog = SourceCatalog(packages: [], defaults: defaults, includesNative: false)
        let saved = book("Regular", source: "discovery.starter")
        _ = try store.rateFinishedBook(saved, verdict: "liked")
        let context = "fixture", key = "explore.feed.v1." + Data("fixture".utf8).base64EncodedString()
        let baseline = try JSONEncoder().encode([saved])
        defaults.set(baseline, forKey: key)
        defaults.set("far", forKey: "explore.distance.v1")
        let normal = ExploreDialState(library: store, defaults: defaults)
        normal.ratingLimit = 54
        let privateState = ExploreDialState(library: store, defaults: defaults, privateMode: true)
        privateState.feed.configure(catalog: catalog, saved: [saved], taste: [], context: context)
        XCTAssertFalse(privateState.feed.knownBooks.contains { $0.id == saved.id })
        let starter = try XCTUnwrap(privateState.feed.knownBooks.first)
        privateState.rate(starter, verdict: "liked")
        XCTAssertEqual(privateState.verdict(starter.workKey), "liked")
        privateState.rate(starter, verdict: "disliked")
        XCTAssertEqual(privateState.verdict(starter.workKey), "disliked")
        privateState.undoRating()
        XCTAssertEqual(privateState.verdict(starter.workKey), "liked")
        privateState.rate(starter, verdict: "liked")
        XCTAssertNil(privateState.verdict(starter.workKey))
        privateState.privateRatings.dismiss(starter, dislike: false)
        privateState.changeDistance(.stepOut)
        privateState.feed.loadMore(catalog: catalog, taste: [])
        for _ in 0..<200 where privateState.feed.loading { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertFalse(privateState.feed.loading)
        XCTAssertEqual(defaults.data(forKey: key), baseline)
        XCTAssertEqual(defaults.string(forKey: "explore.distance.v1"), "far")
        XCTAssertEqual(normal.ratingLimit, 54)
        XCTAssertEqual(normal.distance, .far)
        XCTAssertEqual(store.books.count, 1)
        XCTAssertEqual(store.feedback(for: saved), "liked")
        XCTAssertNil(store.feedback(for: starter))
        let reset = ExploreDialState(library: store, defaults: defaults, privateMode: true)
        XCTAssertTrue(reset.privateRatings.taste.isEmpty)
        XCTAssertTrue(reset.privateRatings.archived.isEmpty)
        XCTAssertEqual(reset.distance, .close)
        XCTAssertEqual(reset.ratingLimit, 18)
        _ = try store.acquisitionTarget(for: starter)
        XCTAssertEqual(store.books.count, 2)
        XCTAssertNil(store.feedback(for: starter))
        privateState.feed.cancel()
    }

    func testReadUndoRestoresVisiblePickBeforeAnyNewRankingAndNoticeExpiresByEvent() async throws {
        let store = try library()
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let catalog = SourceCatalog(packages: [], defaults: defaults, includesNative: false)
        let feed = ExploreDialStore(defaults: defaults)
        feed.configure(catalog: catalog, saved: [], taste: [], context: "fixture")
        await feed.rerank(saved: [], follows: [], taste: [], interested: [], distance: .close, freshGenre: nil,
                          language: .init(), reveal: false, limit: 3)
        let before = feed.picks.map(\.id)
        let first = try XCTUnwrap(feed.picks.first)
        let undo = try store.setCatalogReadWithUndo(first.book, finished: true)
        feed.remove([first.id], after: undo)
        XCTAssertEqual(feed.picks.map(\.id), Array(before.dropFirst()))
        XCTAssertEqual(store.books.first?.finished, true)
        let now = ContinuousClock.Instant.now
        let notice = DiscoveryReadNotice(undo, now: now)
        XCTAssertFalse(notice.expires(event: undo.event, at: now.advanced(by: .milliseconds(2999))))
        XCTAssertTrue(notice.expires(event: undo.event, at: now.advanced(by: .seconds(3))))
        XCTAssertFalse(notice.expires(event: UUID(), at: now.advanced(by: .seconds(4))))
        try store.undoDiscoveryMutation(undo)
        feed.restore(undo)
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertEqual(feed.picks.map(\.id), before)
        feed.cancel()
    }

    func testRatingGridUsesCrossSourceMembershipAndLanguageRevealWithoutInferringInterest() async throws {
        let suite = UUID().uuidString
        let scoped = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { scoped.removePersistentDomain(forName: suite) }
        let catalog = SourceCatalog(packages: [], defaults: scoped, includesNative: false)
        let feed = ExploreDialStore(defaults: scoped, privateMode: true)
        let saved = book("local", title: "Silver Moon", series: "Night #1")
        let alternate = book("other", title: "Night Book 1: Silver Moon", series: "Night #1", language: "en")
        let hidden = book("hidden", language: "de")
        let filter = DiscoveryLanguageFilter(allowed: ["en"], includeUnknown: true)
        feed.configure(catalog: catalog, saved: [saved], taste: [], context: "fixture", language: filter)
        feed.addTopicCandidates([alternate, hidden], label: "Fantasy", taste: [])
        for _ in 0..<200 where feed.feedRevision == 0 { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(try XCTUnwrap(feed.feed.first { $0.id == alternate.workKey }).inLibrary)
        XCTAssertEqual(feed.hiddenRatings, 1)
        XCTAssertFalse(feed.feed.contains { $0.id == hidden.workKey })
        let revision = feed.feedRevision
        feed.configure(catalog: catalog, saved: [saved], taste: [], context: "fixture", language: filter, reveal: true)
        for _ in 0..<200 where feed.feedRevision == revision { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertFalse(try XCTUnwrap(feed.feed.first { $0.id == hidden.workKey }).inLibrary)
        feed.cancel()
    }
}
