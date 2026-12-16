import XCTest
import UIKit
import SwiftData
@testable import MyAudiobooks

private struct ArchiveCoverFixture: SourceTransport {
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        guard hosts == ["archive.org"], url.host == "archive.org", url.path == "/advancedsearch.php" else {
            throw URLError(.unsupportedURL)
        }
        return Data(#"""
        {"response":{"docs":[
          {"identifier":"pride-and-prejudice","title":"Pride and Prejudice","creator":["Austen, Jane, 1775-1817"]},
          {"identifier":["signed-edition"],"title":"Pride and Prejudice (Illustrated)","creator":"Jane Austen","isbn":["0-14-143951-3"]},
          {"identifier":"bad/../path","title":"Pride and Prejudice","creator":"Jane Austen"},
          {"identifier":"imposter","title":"Pride and Prejudice","creator":"Not the Author"},
          {"identifier":"other","title":"Sense and Sensibility","creator":"Jane Austen"}
        ]}}
        """#.utf8)
    }
}

@MainActor final class CoverSearchTests: XCTestCase {
    private func book(_ title: String = "Pride and Prejudice", author: String = "Jane Austen",
                      id: String = "local", provider: String = "local", image: String? = nil) -> SourceBook {
        SourceBook(sourceID: provider, bookID: id, title: title, author: author, summary: "",
                   coverURL: image, series: nil, narrator: "Narrator", releaseDate: nil, durationSeconds: 3600,
                   sizeBytes: 0, price: nil, availability: nil, tags: [])
    }

    func testArchiveUsesPublicTermsOnlyAndRanksISBNWithoutImportingOtherEditionFacts() async throws {
        var seed = book(id: "sensitive-local-id")
        seed.isbn = "9780141439518"
        seed.sourceURL = "https://example.org/private?sensitive=secret"
        let url = try XCTUnwrap(InternetArchiveCovers.queryURL(for: seed))
        let items = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        let query = try XCTUnwrap(items.first { $0.name == "q" }?.value)
        XCTAssertTrue(query.contains("title:\"Pride and Prejudice\""))
        XCTAssertTrue(query.contains("creator:(Jane AND Austen)"))
        XCTAssertTrue(query.contains("isbn:\"9780141439518\""))
        XCTAssertFalse(url.absoluteString.contains("sensitive"))
        let covers = try await InternetArchiveCovers(transport: ArchiveCoverFixture()).search(seed)
        XCTAssertEqual(covers.map(\.exactEdition), [false, true])
        XCTAssertEqual(covers.first?.author, "Jane Austen")
        XCTAssertEqual(covers.first?.image.absoluteString, "https://archive.org/services/img/pride-and-prejudice")
        XCTAssertEqual(covers.first?.page?.absoluteString, "https://archive.org/details/pride-and-prejudice")
        XCTAssertTrue(covers.allSatisfy { $0.provider == "Internet Archive" && $0.thumbnail })
    }

    func testUnknownAuthorRequiresExactTitleAndUnsafeImagesAreRejected() throws {
        let seed = book(author: "Unknown author")
        let page = book(id: "/works/OL12W", provider: "org.openlibrary.metadata",
                        image: "https://covers.openlibrary.org/b/id/142-S.jpg?default=true")
        let cover = try XCTUnwrap(CoverCandidate(seed: seed, book: page, provider: "Open Library"))
        XCTAssertEqual(cover.image.absoluteString, "https://covers.openlibrary.org/b/id/142-L.jpg?default=false")
        XCTAssertEqual(cover.page?.absoluteString, "https://openlibrary.org/works/OL12W")
        XCTAssertNil(CoverCandidate(seed: book("Pride", author: ""), book: page, provider: "Open Library"))
        for raw in ["file:///private/book.jpg", "https://127.0.0.1/a", "https://id:token@cover.example.org/a", "http://example.org/"] {
            XCTAssertNil(CoverCandidate(seed: seed, book: book(image: raw), provider: "Unsafe"))
        }
        let unknown = try XCTUnwrap(InternetArchiveCovers.queryURL(for: seed))
        let items = try XCTUnwrap(URLComponents(url: unknown, resolvingAgainstBaseURL: false)?.queryItems)
        let query = try XCTUnwrap(items.first { $0.name == "q" }?.value)
        XCTAssertFalse(query.contains("creator:"))
        XCTAssertTrue(items.contains(URLQueryItem(name: "fl[]", value: "creator")))
    }

    func testDistinctCoverLimitIsStableAtSliceBoundariesAndAcrossDuplicateBatches() throws {
        let seed = book()
        let covers = try (0..<61).map { index in
            try XCTUnwrap(CoverCandidate(seed: seed, book: book(id: String(index), provider: "catalog",
                image: "https://images.example.org/\(index).jpg"), provider: "Catalog"))
        }
        for count in [0, 1, 59, 60, 61] {
            let batch = Array(covers.prefix(count))
            let expected = Array(batch.prefix(60))
            XCTAssertEqual(CoverSearch.rankedMatches([batch, batch]), expected)
            XCTAssertEqual(CoverSearch.rankedMatches([batch.flatMap { [$0, $0] }]), expected)
        }
    }

    func testPartialSearchFailureRetainsOrderedDistinctMatchesAndBoundedResults() async throws {
        let seed = book()
        let covers = try (0..<62).map { index in
            try XCTUnwrap(CoverCandidate(seed: seed, book: book(id: String(index), provider: "catalog",
                image: "https://images.example.org/\(index).jpg"), provider: "Catalog"))
        }
        let providers: [CoverSearch.Provider] = [
            .init(name: "Missing") { _ in throw URLError(.notConnectedToInternet) },
            .init(name: "Catalog") { _ in covers + covers },
            .init(name: "Archive") { seed in
                var exact = seed
                exact.isbn = "9780141439518"
                return try await InternetArchiveCovers(transport: ArchiveCoverFixture()).search(exact)
            }
        ]
        var updates: [CoverSearch.Result] = []
        await CoverSearch.search(seed: seed, providers: providers) { updates.append($0) }
        XCTAssertEqual(updates.map(\.completed), [0, 1, 2, 3])
        let result = try XCTUnwrap(updates.last)
        XCTAssertFalse(result.searching)
        XCTAssertEqual(result.unavailable, ["Missing"])
        XCTAssertEqual(result.candidates.count, 60)
        XCTAssertEqual(Set(result.candidates.map(\.image)).count, 60)
        XCTAssertEqual(result.candidates.first?.exactEdition, true)
        XCTAssertEqual(result.candidates.dropFirst().first, covers.first)
    }

    func testReplacingLegacyLocalCoverKeepsRecordingProgressAudioAndProvenanceSeparate() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let folder = root.appending(path: "UserCovers", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let saved = try library.acquisitionTarget(for: book(provider: "catalog", image: "https://covers.example.org/original.jpg"))
        let audio = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b", subdirectory: "Playback")
            ?? Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b"))
        await library.importAudio([audio], relinkBookID: saved.id)
        XCTAssertTrue(library.hasAudio(saved))
        let attached = try XCTUnwrap(library.urls(for: saved).first)
        let originalBytes = try Data(contentsOf: attached)
        saved.positionSeconds = 721
        saved.finished = true
        try library.context.save()
        let oldTracks = saved.tracksData, oldMetadata = saved.portableData
        let data = UIGraphicsImageRenderer(size: CGSize(width: 20, height: 20)).pngData { _ in }
        try data.write(to: folder.appending(path: "user-cover-old.jpg"))
        try JSONEncoder().encode([saved.id: "user-cover-old.jpg"]).write(to: folder.appending(path: "index.json"))
        let covers = UserCoverStore(root: root)
        XCTAssertNotNil(covers.coverURL(bookID: saved.id))
        XCTAssertNil(covers.provider(bookID: saved.id))
        try await covers.replace(data: data, bookID: saved.id, provider: "Internet Archive") {
            try library.retainForIndependentAction(bookID: saved.id)
            return true
        }
        let reopened = UserCoverStore(root: root)
        XCTAssertEqual(reopened.provider(bookID: saved.id), "Internet Archive")
        XCTAssertEqual(saved.positionSeconds, 721)
        XCTAssertTrue(saved.finished)
        XCTAssertEqual(saved.tracksData, oldTracks)
        XCTAssertEqual(library.urls(for: saved), [attached])
        XCTAssertEqual(try Data(contentsOf: attached), originalBytes)
        XCTAssertEqual(saved.portableData, oldMetadata)
        XCTAssertEqual(saved.coverURL, "https://covers.example.org/original.jpg")
        try reopened.remove(bookID: saved.id)
        XCTAssertNil(reopened.provider(bookID: saved.id))
    }
}
