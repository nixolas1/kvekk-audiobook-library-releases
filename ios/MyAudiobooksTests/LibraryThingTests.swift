import Foundation
import XCTest
@testable import MyAudiobooks

private final class LTSecrets: AccountSecretStore, @unchecked Sendable {
    let lock = NSLock(); var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { values.removeValue(forKey: account) } }
}
private actor LTHTTPFixture: LibraryThingHTTP {
    var count = 0
    let data: Data
    init(_ data: Data) { self.data = data }
    func get(_ url: URL, limit: Int) async throws -> Data {
        count += 1
        guard url.host == "www.librarything.com", url.path == "/api/multirecommendations.php" else { throw LibraryThingFailure.unavailable }
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        guard query.first(where: { $0.name == "apiKey" })?.value == "personal-fixture", query.first(where: { $0.name == "isbns" })?.value == "9780441172719,9780441478125" else { throw LibraryThingFailure.invalidResponse }
        return data
    }
}
private actor LTHeldHTTP: LibraryThingHTTP {
    var waiting = false
    var continuation: CheckedContinuation<Data, Never>?
    let data: Data
    init(_ data: Data) { self.data = data }
    func get(_ url: URL, limit: Int) async throws -> Data { waiting = true; return await withCheckedContinuation { continuation = $0 } }
    func release() { continuation?.resume(returning: data); continuation = nil }
}
private struct LTStaticHTTP: LibraryThingHTTP {
    let data: Data
    func get(_ url: URL, limit: Int) async throws -> Data { data }
}
private struct LTBibliographyFixture: LibraryThingBibliography {
    let output: SourceBook
    func isbn(for book: SourceBook) async throws -> String? { book.isbn }
    func books(for isbns: [String]) async throws -> [String: SourceBook] { ["9780141439518": output] }
}
final class LibraryThingTests: XCTestCase {
    private func book(_ title: String, _ author: String, _ isbn: String) -> SourceBook {
        var book = SourceBook(sourceID: "fixture", bookID: isbn, title: title, author: author, summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        book.isbn = isbn; return book
    }
    func testISBNCanonicalChecksumsAndWorkOriginMappingRejectUnmappedInputs() throws {
        XCTAssertEqual(LibraryThingProtocol.isbn("0-441-17271-7"), "9780441172719")
        XCTAssertEqual(LibraryThingProtocol.isbn("0441478123"), "9780441478125")
        XCTAssertTrue(try LibraryThingProtocol.evidence(Data(#"{"errorCode":"bnf00003"}"#.utf8), inputs: [:]).isEmpty)
        XCTAssertNil(LibraryThingProtocol.isbn("9780441172718")); XCTAssertNil(LibraryThingProtocol.isbn("0000000000000"))
        let data = Data(#"{"request":[{"isbn":"0441172717","work":"1"}],"recommendations":[]}"#.utf8)
        XCTAssertThrowsError(try LibraryThingProtocol.evidence(data, inputs: ["9780441172719": "one", "9780441478125": "two"]))
    }
    func testRollingQuotaPersistsAcrossInstancesCountsFailuresAndFailsClosedOnCorruption() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appending(path: "quota.json"), start = Date(timeIntervalSince1970: 100000)
        for i in 0..<25 { try LibraryThingQuota(file: file).reserve(now: start.addingTimeInterval(Double(i))) }
        XCTAssertThrowsError(try LibraryThingQuota(file: file).reserve(now: start.addingTimeInterval(25)))
        try LibraryThingQuota(file: file).reserve(now: start.addingTimeInterval(86400))
        XCTAssertThrowsError(try LibraryThingQuota(file: file).reserve(now: start.addingTimeInterval(86400)))
        try Data("corrupt".utf8).write(to: file)
        XCTAssertThrowsError(try LibraryThingQuota(file: file).reserve(now: start.addingTimeInterval(90000)))
        XCTAssertEqual(try Data(contentsOf: file), Data("corrupt".utf8))
    }
    func testForeignRedirectNeverReceivesPersonalKeyRequest() {
        let original = URL(string: "https://www.librarything.com/api/multirecommendations.php?apiKey=personal-fixture")!
        let response = HTTPURLResponse(url: original, statusCode: 302, httpVersion: nil, headerFields: ["Location": "https://foreign.example/"])!
        let task = URLSession.shared.dataTask(with: original)
        LibraryThingNoRedirect().urlSession(URLSession.shared, task: task, willPerformHTTPRedirection: response,
            newRequest: URLRequest(url: URL(string: "https://foreign.example/?apiKey=personal-fixture")!)) { redirected in
                XCTAssertNil(redirected, "Redirects must not forward a personal API key")
            }
        task.cancel()
    }
    func testMetadataIdentityMismatchAndForeignEndpointsFailClosed() async throws {
        let data = Data(#"{"ISBN:9780141439518":{"title":"Wrong edition","authors":[{"name":"Author"}],"identifiers":{"isbn_13":["9780441172719"]}}}"#.utf8)
        let output = try await OpenLibraryThingBibliography(http: LTStaticHTTP(data: data)).books(for: ["9780141439518"])
        XCTAssertTrue(output.isEmpty, "A neighboring edition must never supply the requested ISBN identity")
        for value in ["http://www.librarything.com/api/multirecommendations.php", "https://www.librarything.com.evil.example/api/multirecommendations.php", "https://secret@www.librarything.com/api/multirecommendations.php"] {
            do { _ = try await NativeLibraryThingHTTP().get(URL(string: value)!, limit: 100); XCTFail("Unsafe endpoint") } catch LibraryThingFailure.unavailable { }
        }
    }
    @MainActor func testDisconnectDropsLateContributionAndFailedDispatchKeepsQuotaReservation() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let suite = UUID().uuidString, defaults = UserDefaults(suiteName: suite)!; defer { defaults.removePersistentDomain(forName: suite) }
        let seeds = [book("Dune", "Frank Herbert", "9780441172719"), book("The Left Hand of Darkness", "Ursula K. Le Guin", "9780441478125")]
        let response = Data(#"{"request":[{"isbn":"0441172717","work":"1"},{"isbn":"0441478123","work":"2"}],"recommendations":[{"work":"3","fromworks":["1","2"],"isbns":["0141439513"]}]}"#.utf8)
        let held = LTHeldHTTP(response), secrets = LTSecrets()
        let bibliography = LTBibliographyFixture(output: book("Pride and Prejudice", "Jane Austen", "9780141439518"))
        let service = LibraryThingService(defaults: defaults, secretStore: secrets, http: held, bibliography: bibliography, root: root)
        try service.saveKey("personal-fixture")
        let loading = Task { await service.load(liked: seeds, metadataEnabled: true) }
        for _ in 0..<300 { if await held.waiting { break }; try await Task.sleep(for: .milliseconds(10)) }
        let waiting = await held.waiting; XCTAssertTrue(waiting)
        try service.disconnect(); await held.release()
        let late = await loading.value; XCTAssertTrue(late.books.isEmpty); XCTAssertTrue(late.support.isEmpty)
        let dispatched = try JSONDecoder().decode([TimeInterval].self, from: Data(contentsOf: root.appending(path: "quota.json")))
        XCTAssertEqual(dispatched.count, 1, "A dispatched request remains charged even when disconnected or its result is dropped")
    }
    @MainActor func testOptionalKeyGateExactMultiSeedMetadataOnlyContributionAndCache() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let suite = UUID().uuidString, defaults = UserDefaults(suiteName: suite)!; defer { defaults.removePersistentDomain(forName: suite) }
        let seeds = [book("Dune", "Frank Herbert", "9780441172719"), book("The Left Hand of Darkness", "Ursula K. Le Guin", "9780441478125")]
        let response = Data(#"{"request":[{"isbn":"0441172717","work":"1"},{"isbn":"0441478123","work":"2"}],"recommendations":[{"work":"3","fromworks":["1","2"],"isbns":["0141439513"]}]}"#.utf8)
        let http = LTHTTPFixture(response), secrets = LTSecrets()
        let service = LibraryThingService(defaults: defaults, secretStore: secrets, http: http,
            bibliography: LTBibliographyFixture(output: book("Pride and Prejudice", "Jane Austen", "9780141439518")), root: root)
        let before = await service.load(liked: seeds, metadataEnabled: true); XCTAssertTrue(before.books.isEmpty)
        try service.saveKey("personal-fixture")
        let disabledMetadata = await service.load(liked: seeds, metadataEnabled: false); XCTAssertNotNil(disabledMetadata.warning)
        let result = await service.load(liked: seeds, metadataEnabled: true)
        XCTAssertEqual(result.books.first?.sourceID, "librarything"); XCTAssertEqual(result.books.first?.bookID, "3")
        XCTAssertNil(result.books.first?.audioURL); XCTAssertEqual(result.support.values.first, Set(seeds.map(\.workKey)))
        _ = await service.load(liked: seeds, metadataEnabled: true)
        let count = await http.count; XCTAssertEqual(count, 1)
        let revision = service.revision; try service.disconnect(); XCTAssertNotEqual(service.revision, revision)
        XCTAssertNil(try secrets.read(account: "librarything.personal-key"))
        let after = await service.load(liked: seeds, metadataEnabled: true); XCTAssertTrue(after.books.isEmpty)
        for file in try FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil) where file.pathExtension == "json" {
            XCTAssertFalse(String(decoding: try Data(contentsOf: file), as: UTF8.self).contains("personal-fixture"))
        }
    }
}
