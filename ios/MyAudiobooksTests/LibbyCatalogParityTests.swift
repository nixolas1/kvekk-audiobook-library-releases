import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private actor LibbyCatalogFixture: SourceTransport {
    private(set) var urls: [URL] = []
    private var active = 0
    private(set) var peak = 0
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        guard url.host == "thunder.api.overdrive.com", url.pathComponents.count == 5,
              url.pathComponents[2] == "libraries" else { throw SourceError.unknownSource }
        urls.append(url)
        active += 1
        peak = max(peak, active)
        defer { active -= 1 }
        let key = url.pathComponents[3]
        try await Task.sleep(for: .milliseconds(key == "north" ? 20 : 5))
        if key == "broken" { throw SourceError.response(503) }
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        if items.contains(where: { $0.name == "perPage" && $0.value == "1" }) {
            return Data(#"{"facets":{"subjects":{"items":[{"id":"1","name":"Fiction"},{"id":"2","name":"\#(key) subject"}]}}}"#.utf8)
        }
        return Data(#"{"items":[{"id":42,"title":"Fixture","creators":[{"name":"Author","role":"Author"},{"name":"\#(key) reader","role":"Narrator"}],"subjects":[{"name":"History"}],"formats":[{"duration":180,"fileSize":1234}],"isAvailable":false,"holdsCount":7,"estimatedWaitDays":21}]}"#.utf8)
    }
}

@MainActor final class LibbyCatalogParityTests: XCTestCase {
    private let north = LibbyLibrary(key: "north", name: "North Library")
    private let south = LibbyLibrary(key: "south", name: "South Library")
    private let west = LibbyLibrary(key: "west", name: "West Library")
    private let broken = LibbyLibrary(key: "broken", name: "Offline Library")
    private func package() throws -> SourcePackage {
        let bundle = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_TEST_APP_BUNDLE"].flatMap { Bundle(path: $0) } ?? Bundle.main
        let url = try XCTUnwrap(bundle.url(forResource: "deichman-libby.source", withExtension: "json"))
        return try SourcePackage(data: Data(contentsOf: url))
    }

    func testSearchKeepsLibraryScopeAndRecordingFactsInSelectionOrderWithPartialFailures() async throws {
        let fixture = LibbyCatalogFixture()
        let client = SourceClient(transport: fixture)
        let source = try package()
        let books = try await LibbyCatalogAdapter.search("Fixture & Reader", package: source, client: client,
                                                          library: [north, broken, south, north, west, .deichman])
        XCTAssertEqual(books.map(\.bookID), ["north:42", "south:42", "west:42", "deichman:42"])
        XCTAssertEqual(books.map(\.narrator), ["north reader", "south reader", "west reader", "deichman reader"])
        XCTAssertTrue(books.allSatisfy { $0.sizeBytes == 1234 && $0.tags == ["History"] })
        XCTAssertTrue(books[1].availability?.contains("South Library · 7 waiting · About 21 days") == true)
        let urls = await fixture.urls
        let peak = await fixture.peak
        XCTAssertEqual(urls.count, 5)
        XCTAssertGreaterThan(peak, 1)
        XCTAssertLessThanOrEqual(peak, 4)
        XCTAssertTrue(urls.allSatisfy { url in
            URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "query" }?.value == "Fixture & Reader"
        })
        guard case .external(let link, _) = try LibbyCatalogAdapter.resolve(books[1]) else { return XCTFail("Expected a title link") }
        XCTAssertEqual(link.absoluteString, "https://libbyapp.com/library/south/everything/page-1/42")
        do {
            _ = try await LibbyCatalogAdapter.search("Fixture", package: source, client: client, library: [broken])
            XCTFail("All failures were presented as empty results")
        } catch SourceError.response(503) {}
    }

    func testTopicsMergeFirstThreeLibrariesAndBrowseOnlyTheSelectedLibrary() async throws {
        let fixture = LibbyCatalogFixture()
        let directory = SourceTopicDirectory(transport: fixture)
        let source = try package()
        let topics = try await directory.topics(package: source, market: AudibleMarket.all[0], library: [north, south, west, .deichman])
        XCTAssertEqual(topics.map(\.value), ["north:1", "north:2", "south:2", "west:2"])
        let selected = try XCTUnwrap(topics.first { $0.value == "south:2" })
        let books = try await directory.books(topic: selected, package: source, market: AudibleMarket.all[0], library: [north, south])
        XCTAssertEqual(books.map(\.bookID), ["south:42"])
        XCTAssertTrue(books.first?.availability?.contains("South Library") == true)
        do {
            _ = try await directory.books(topic: selected, package: source, market: AudibleMarket.all[0], library: [north])
            XCTFail("Removed library was browsed")
        } catch SourceError.invalid(_) {}
        let urls = await fixture.urls
        XCTAssertEqual(urls.count, 4)
        XCTAssertEqual(urls.last?.path, "/v2/libraries/south/media")
        XCTAssertFalse(urls.contains { $0.path.contains("deichman") })
    }

    func testExplicitLibraryChoicesSurviveConnectionSyncAndFilteringIncludesEmptyLibraries() throws {
        let name = "LibbyLibraries-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let root: [String: Any] = ["cards": [
            ["cardId": "a", "library": ["baseKey": "north", "preferredKey": "n", "name": "North Library"]],
            ["cardId": "b", "library": ["preferredKey": "south", "name": "South Library"]]],
            "loans": [["cardId": "a", "id": "42", "title": "Fixture", "type": "audiobook"]]]
        let state = try LibbyProtocol.snapshot(root, accountID: "fixture")
        XCTAssertEqual(LibbyLibrary.selectedLibraries(in: defaults), [.deichman])
        // A manually chosen legacy default must not be replaced as if it were an untouched install.
        defaults.set(try JSONEncoder().encode(LibbyLibrary.deichman), forKey: "libby.library.v1")
        try LibbyLibrary.merge(cards: state.cards, in: defaults)
        XCTAssertEqual(LibbyLibrary.selectedLibraries(in: defaults), [.deichman, north, south])
        try south.remove(in: defaults)
        try LibbyLibrary.merge(cards: state.cards, in: defaults)
        XCTAssertEqual(LibbyLibrary.selectedLibraries(in: defaults), [.deichman, north])
        try south.add(in: defaults)
        try north.save(in: defaults)
        XCTAssertEqual(LibbyLibrary.selectedLibraries(in: defaults), [north, .deichman, south])
        try south.remove(in: defaults)
        try LibbyLibrary.deichman.remove(in: defaults)
        try north.remove(in: defaults)
        XCTAssertEqual(LibbyLibrary.selectedLibraries(in: defaults), [north])
        let filters = LibbyLoanFilter.filters(loans: state.loans, cards: state.cards)
        XCTAssertEqual(filters.map(\.count), [1, 0])
        XCTAssertEqual(filters.first?.id, LibbyLoanFilter.key(for: try XCTUnwrap(state.loans.first)))
        XCTAssertTrue(LibbyLoanFilter.filters(loans: [], cards: state.cards).isEmpty)
        XCTAssertTrue(LibbyLoanFilter.filters(loans: state.loans, cards: Array(state.cards.prefix(1))).isEmpty)
    }

    func testInvalidIdentityAndUntrustedPlayersAreRejectedAndRosterStaysOnPlayerOrigin() async throws {
        XCTAssertNil(LibbyTitleReference(libraryKey: "../bad", titleID: "42"))
        XCTAssertNil(LibbyTitleReference(libraryKey: "valid", titleID: "42?other"))
        XCTAssertThrowsError(try LibbyProtocol.snapshot(["cards": [["cardId": "a"]], "loans": [
            ["id": "42", "cardId": "b", "type": "audiobook", "title": "Fixture"]]], accountID: "fixture"))
        XCTAssertThrowsError(try LibbyProtocol.snapshot(["cards": [["cardId": "a", "advantageKey": "home"]], "loans": [
            ["id": "42", "cardId": "a", "libraryKey": "other", "type": "audiobook", "title": "Fixture"]]], accountID: "fixture"))
        for raw in ["https://a.listen.libbyshelf.com.evil.example/", "https://evil@a.listen.libbyshelf.com/",
                    "https://a.listen.libbyshelf.com:8080/", "http://a.listen.libbyshelf.com/", "https://other.libbyshelf.com/"] {
            XCTAssertFalse(LibbyProtocol.trustedPlayer(try XCTUnwrap(URL(string: raw))))
        }
        let response = #"{"message":"synthetic","urls":{"web":"https://a.listen.libbyshelf.com/book","rosters":"https://a.listen.libbyshelf.com/roster","openbook":"https://unrelated.example/open"}}"#
        let transport = LibbyParityTransport([.init("/open/audiobook/card/a/title/42", response)])
        let client = LibbyClient(transport: transport)
        let loan = LibbyLoan(titleID: "42", cardID: "a", title: "Fixture", author: "Author", coverURL: nil,
                             libraryKey: "home", websiteID: nil, dueAt: nil, libraryName: "Home")
        let result = try await client.authorize(loan: loan, identity: LibbyDeviceIdentity(identity: "fixture", chip: "chip"))
        XCTAssertEqual(result.rosters?.path, "/roster")
        XCTAssertNil(result.openBook)
    }

    func testPersistedOfflineReceiptStaysWithTheOriginalCardEditionAndAudioDirectory() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: container, audioRoot: root)
        let loan = LibbyLoan(titleID: "42", cardID: "a", title: "Fixture", author: "Author", coverURL: nil,
                             libraryKey: "north", websiteID: "7", dueAt: nil, libraryName: "North", reserveID: UUID().uuidString)
        let target = try store.createLocalBook(title: "Fixture")
        let before = LibbyLoanDestination(store: store, targetBookID: target.id)
        target.positionSeconds = 12
        let dir = root.appending(path: target.id)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        target.tracks = [AudioTrack(filename: "part.mp3", title: "Part", duration: 60)]
        let url = dir.appending(path: "part.mp3")
        try Data("local fixture".utf8).write(to: url)
        XCTAssertFalse(before.isCurrent(in: store))
        XCTAssertNil(LibbyLoanAcquisition.offlineBook(for: loan, in: store))
        try store.recordLibbyAudio(loan: loan, bookID: target.id)
        try store.reload()
        XCTAssertEqual(LibbyLoanAcquisition.offlineBook(for: loan, in: store)?.id, target.id)
        XCTAssertEqual(target.positionSeconds, 12)
        XCTAssertNil(target.sourceID)
        var wrongEdition = loan
        wrongEdition.reserveID = UUID().uuidString
        XCTAssertNil(LibbyLoanAcquisition.offlineBook(for: wrongEdition, in: store))
        let wrongCard = LibbyLoan(titleID: "42", cardID: "b", title: "Fixture", author: "Author", coverURL: nil,
                                  libraryKey: "north", websiteID: "7", dueAt: nil, libraryName: "North", reserveID: loan.reserveID)
        XCTAssertNil(LibbyLoanAcquisition.offlineBook(for: wrongCard, in: store))
        try FileManager.default.removeItem(at: url)
        XCTAssertNil(LibbyLoanAcquisition.offlineBook(for: loan, in: store))
        let epoch = LibbyLoanDestination(store: store, targetBookID: nil)
        store.didRemoveLibraryData()
        XCTAssertFalse(epoch.isCurrent(in: store))
    }

    func testNewLoanProtectsPartialOrUnreadableAudioButAcceptsDeletedPlaceholders() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: container, audioRoot: root)
        let book = try store.createLocalBook(title: "Fixture")
        let part = AudioTrack(filename: "part.mp3", title: "Part 1", duration: 60)
        let deleted = AudioTrack(filename: "", title: "Part 2", duration: 20)
        book.tracks = [part, deleted]
        XCTAssertFalse(store.hasAudio(book))
        XCTAssertFalse(LibbyLoanDestination(store: store, targetBookID: book.id).canReceiveNewAudio(in: store))
        book.tracksData = Data("broken".utf8)
        XCTAssertFalse(LibbyLoanDestination(store: store, targetBookID: book.id).canReceiveNewAudio(in: store))
        book.tracks = [deleted]
        book.audioDirectory = "not-empty"
        XCTAssertFalse(LibbyLoanDestination(store: store, targetBookID: book.id).canReceiveNewAudio(in: store))
        book.audioDirectory = nil
        let destination = LibbyLoanDestination(store: store, targetBookID: book.id)
        XCTAssertTrue(destination.canReceiveNewAudio(in: store))
        book.tracks = [part]
        XCTAssertFalse(destination.canReceiveNewAudio(in: store))
    }
}
