import XCTest
@testable import MyAudiobooks

private struct FixtureTransport: SourceTransport {
    let files: [String: Data]
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        guard let data = files[url.host ?? ""] else { throw SourceError.unknownSource }
        return data
    }
}
private struct DelayedTransport: SourceTransport {
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first?.value ?? ""
        if query == "old" { try? await Task.sleep(for: .milliseconds(200)) }
        return Data("{\"items\":[{\"id\":\"\(query)\",\"title\":\"\(query)\",\"author\":\"Author\"}]}".utf8)
    }
}
private struct RefusingTransport: SourceTransport {
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data { throw SourceError.unknownSource }
}

@MainActor final class SourceRuntimeTests: XCTestCase {
    private func resource(_ name: String) throws -> Data {
        let bundle = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_TEST_APP_BUNDLE"].flatMap { Bundle(path: $0) } ?? Bundle.main
        XCTAssertEqual(bundle.bundleIdentifier, "app.mybooks.ios", "Fixtures must come from the actual built app")
        return try Data(contentsOf: XCTUnwrap(bundle.url(forResource: name, withExtension: "json")))
    }
    private func package(_ name: String) throws -> SourcePackage { try SourcePackage(data: resource(name + ".source"), metadataOnly: name == "openlibrary-metadata") }
    private func minimal() -> [String: Any] {
        ["id": "org.test.books", "name": "Test", "version": "1", "protocolVersion": 1,
         "execution": "declarative-json", "capabilities": ["catalog.search"], "domains": ["books.example.com"],
         "baseUrl": "https://books.example.com/", "search": ["url": "https://books.example.com/search?q={query}", "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author"]]]
    }
    private func data(_ root: [String: Any]) throws -> Data { try JSONSerialization.data(withJSONObject: root) }
    func testRefreshedLinksKeepOnlySelectedChaptersInManifestOrder() throws {
        let files = (1...3).map { SourceFile(url: URL(string: "https://archive.org/chapter\($0).mp3?fresh=1")!, title: "Chapter \($0)", expectedBytes: 100) }
        let selected = try SourceDownloadSelection.refresh(files, selectedFilenames: ["chapter3.mp3", "chapter1.mp3"])
        XCTAssertEqual(selected.map(\.title), ["Chapter 1", "Chapter 3"])
        XCTAssertThrowsError(try SourceDownloadSelection.refresh(files, selectedFilenames: ["missing.mp3"]))
        XCTAssertThrowsError(try SourceDownloadSelection.refresh(files + [files[0]], selectedFilenames: ["chapter1.mp3"]))
    }
    func testPublicLibraryCapabilityRequiresStrictMatchingDeclaration() throws {
        let goodreads = try SourcePackage(data: resource("goodreads.source"), metadataOnly: true)
        XCTAssertTrue(goodreads.supportsPublicLibrary)
        XCTAssertTrue(goodreads.metadataOnly)
        XCTAssertFalse(goodreads.canDownload)
        let spec = try PublicLibrarySpec(package: goodreads)
        XCTAssertEqual(try spec.url(profileID: "123", shelf: "read", page: 1).host, "www.goodreads.com")
        var raw = try XCTUnwrap(JSONSerialization.jsonObject(with: resource("goodreads.source")) as? [String: Any])
        raw["capabilities"] = ["catalog.search"]
        XCTAssertThrowsError(try SourcePackage(data: data(raw)))
        raw["capabilities"] = ["catalog.search", "library.public"]
        var declaration = try XCTUnwrap(raw["publicLibrary"] as? [String: Any])
        declaration["format"] = "html"; raw["publicLibrary"] = declaration
        XCTAssertThrowsError(try SourcePackage(data: data(raw)))
        declaration["format"] = "rss"; declaration["url"] = "https://www.goodreads.com/{profileId}?shelf={shelf}&page={page}&secret={token}"; raw["publicLibrary"] = declaration
        XCTAssertThrowsError(try SourcePackage(data: data(raw)))
        raw.removeValue(forKey: "publicLibrary")
        XCTAssertThrowsError(try SourcePackage(data: data(raw)))
    }
    func testAllFourActualManifestsLoad() throws {
        for name in ["librivox-archive", "openlibrary-metadata", "deichman-libby"] { XCTAssertFalse(try package(name).name.isEmpty) }
        XCTAssertTrue(try package("librivox-archive").canDownload)
        XCTAssertTrue(try package("openlibrary-metadata").metadataOnly)
    }
    func testUnsupportedCapabilitiesAndNestedPathsRejectAtPreview() throws {
        var root = minimal(); root["capabilities"] = ["catalog.search", "javascript.execute"]
        XCTAssertThrowsError(try SourcePackage(data: data(root)))
        root = minimal(); var search = root["search"] as! [String: Any]
        search["vars"] = ["cover": "items[*].id"]; root["search"] = search
        XCTAssertThrowsError(try SourcePackage(data: data(root)))
        search.removeValue(forKey: "vars"); search["extract"] = ["author": ["from": "creators[]", "where": ["path": "role[*]", "equals": ["Author"]]]]; root["search"] = search
        XCTAssertThrowsError(try SourcePackage(data: data(root)))
    }
    func testTemplatesEncodePathAndQueryAndRefuseAuthorityInjection() throws {
        let hosts: Set<String> = ["books.example.com"]
        let template = try SourceURLTemplate("https://books.example.com/books/{id:path}?q={query}", hosts: hosts, variables: ["id", "query"])
        let url = try template.expand(["id": "/works/Space & Time", "query": "A&B?x=#/文化"])
        XCTAssertEqual(url.absoluteString, "https://books.example.com/books/works/Space%20%26%20Time?q=A%26B%3Fx%3D%23%2F%E6%96%87%E5%8C%96")
        XCTAssertThrowsError(try template.expand(["id": "../secret", "query": "x"]))
        XCTAssertThrowsError(try SourceURLTemplate("https://{id}.example.com/?q={query}", hosts: hosts, variables: ["id", "query"]))
        XCTAssertThrowsError(try SourceURLTemplate("https://books.example.com/?{query}=value", hosts: hosts, variables: ["query"]))
    }
    func testDeclaredSubdomainsOnlyAndRedirectDenial() throws {
        XCTAssertFalse(SourceURLPolicy.validateHost("*.archive.org"), "Current Android manifests disallow wildcards")
        XCTAssertThrowsError(try SourceURLPolicy.validate(URL(string: "https://ia1.us.archive.org/file")!, hosts: ["archive.org"]))
        XCTAssertNoThrow(try SourceURLPolicy.validate(URL(string: "https://ia1.us.archive.org/file")!, hosts: ["archive.org", "ia1.us.archive.org"]))
        XCTAssertThrowsError(try SourceURLPolicy.validate(URL(string: "https://archive.org.attacker.com/file")!, hosts: ["archive.org"]))
        let initial = URL(string: "https://archive.org/metadata/book")!
        let guardDelegate = SourceRedirectGuard(hosts: ["archive.org"])
        let task = URLSession.shared.dataTask(with: initial)
        let response = HTTPURLResponse(url: initial, statusCode: 302, httpVersion: nil, headerFields: nil)!
        var selected: URLRequest? = URLRequest(url: initial)
        guardDelegate.urlSession(.shared, task: task, willPerformHTTPRedirection: response, newRequest: URLRequest(url: URL(string: "https://evil.example.com/file")!)) { selected = $0 }
        XCTAssertNil(selected)
        task.cancel()
    }
    func testCurrentLibriVoxManifestExtractsArchiveIdentityAndAuthorCredits() async throws {
        let source = try package("librivox-archive")
        let client = SourceClient(transport: FixtureTransport(files: ["librivox.org": try resource("librivox-api-search-pride")]))
        let books = try await client.search("Pride", package: source)
        let first = try XCTUnwrap(books.first)
        XCTAssertEqual(first.author, "Jane Austen")
        XCTAssertEqual(first.bookID, "pride_and_prejudice_librivox")
        XCTAssertEqual(first.coverURL, "https://archive.org/services/img/pride_and_prejudice_librivox")
        XCTAssertFalse(first.title.isEmpty)
        XCTAssertGreaterThan(first.durationSeconds, 0)
    }
    func testLibriVoxMapsMetadataAndSelectsOneOrderedOriginalRendition() async throws {
        let source = try package("librivox-archive")
        let client = SourceClient(transport: FixtureTransport(files: ["archive.org": try resource("archive-metadata-pride-and-prejudice")]))
        let record = try JSONDecoder().decode(SourceJSON.self, from: resource("archive-metadata-pride-and-prejudice"))
        let seed = try XCTUnwrap(source.map(record, block: source.raw["details"], base: sample(id: "prideandprejudice_1005_librivox")))
        XCTAssertEqual(seed.author, "Jane Austen")
        XCTAssertEqual(seed.sizeBytes, 0, "Archive item_size includes other renditions and non-audio files")
        let plan = try await client.resolve(seed, package: source)
        guard case .files(let files) = plan else { return XCTFail("Expected chapter files") }
        XCTAssertEqual(files.count, 4)
        XCTAssertEqual(files.map(\.url.lastPathComponent), (1...4).map { "prideandprejudice_0\($0)_austen.mp3" })
        XCTAssertTrue(files.allSatisfy { ($0.expectedBytes ?? 0) > 0 })
        XCTAssertEqual(files.compactMap(\.expectedBytes).reduce(0, +), 25_291_264)
    }
    func testArchiveSizeExceptionDoesNotDiscardAnActualRecordingSize() throws {
        let source = try package("librivox-archive")
        let record = SourceJSON.object(["audio_bytes": .number(700), "item_size": .number(900)])
        let block = SourceJSON.object(["fields": .object(["sizeBytes": .string("audio_bytes")])])
        let recording = try XCTUnwrap(source.map(record, block: block, base: sample(id: "recording")))
        XCTAssertEqual(recording.sizeBytes, 700)
        XCTAssertEqual(try source.map(record, block: source.raw["details"], base: recording)?.sizeBytes, 700)
        let other = try SourcePackage(data: data(minimal()))
        XCTAssertEqual(try other.map(record, block: source.raw["details"], base: recording)?.sizeBytes, 900)
    }
    func testLibbyPreservesRecordingFactsAndResolvesExactAction() async throws {
        let libby = try package("deichman-libby")
        let client = SourceClient(transport: FixtureTransport(files: ["thunder.api.overdrive.com": try resource("deichman-libby-search")]))
        let loan = try await client.search("systems", package: libby)
        let borrowed = try XCTUnwrap(loan.first)
        XCTAssertGreaterThan(borrowed.durationSeconds, 0)
        XCTAssertNotNil(borrowed.availability)
        guard case .external(let link, _) = try await client.resolve(borrowed, package: libby) else { return XCTFail("Expected borrowing action") }
        XCTAssertEqual(link.absoluteString, "https://share.libbyapp.com/title/" + borrowed.bookID)
    }
    func testOpenLibraryRemainsMetadataOnlyWithWorkPath() async throws {
        let source = try package("openlibrary-metadata")
        let client = SourceClient(transport: FixtureTransport(files: ["openlibrary.org": try resource("openlibrary-search")]))
        let books = try await client.search("Pride", package: source)
        let book = try XCTUnwrap(books.first)
        XCTAssertEqual(book.durationSeconds, 0); XCTAssertEqual(book.sizeBytes, 0); XCTAssertNil(book.price)
        guard case .external(let url, let label) = try await client.resolve(book, package: source) else { return XCTFail("Metadata cannot supply audio") }
        XCTAssertEqual(url.absoluteString, "https://openlibrary.org/works/OL66554W")
        XCTAssertTrue(label.contains("metadata only"))
    }
    func testGroupingNeverTransfersRecordingFactsBetweenOffers() async throws {
        var a = minimal(), b = minimal()
        a["id"] = "org.test.a"; b["id"] = "org.test.b"
        for (host, isA) in [("a.example.com", true), ("b.example.com", false)] {
            var value = isA ? a : b
            value["domains"] = [host]; value["baseUrl"] = "https://" + host + "/"
            value["search"] = ["url": "https://" + host + "/search?q={query}", "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author", "durationSeconds": "seconds", "priceLabel": "price", "narrator": "narrator"]]
            if isA { a = value } else { b = value }
        }
        let first = Data("{\"items\":[{\"id\":\"1\",\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"seconds\":100,\"price\":\"USD 2\",\"narrator\":\"Reader A\"}]}".utf8)
        let second = Data("{\"items\":[{\"id\":\"2\",\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"seconds\":300,\"price\":\"USD 9\",\"narrator\":\"Reader B\"}]}".utf8)
        let catalog = SourceCatalog(packages: [try SourcePackage(data: data(a)), try SourcePackage(data: data(b))], client: SourceClient(transport: FixtureTransport(files: ["a.example.com": first, "b.example.com": second])), defaults: UserDefaults(suiteName: UUID().uuidString)!)
        catalog.search("Dune")
        let deadline = Date().addingTimeInterval(2)
        while catalog.isLoading && Date() < deadline { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(catalog.groups.count, 1)
        let offers = try XCTUnwrap(catalog.groups.first).offers
        XCTAssertEqual(offers.map(\.durationSeconds).sorted(), [100, 300])
        XCTAssertEqual(Set(offers.compactMap(\.price)), ["USD 2", "USD 9"])
        XCTAssertEqual(Set(offers.compactMap(\.narrator)), ["Reader A", "Reader B"])
    }
    func testStaleSearchCannotReplaceLatestQuery() async throws {
        let source = try SourcePackage(data: data(minimal()))
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let catalog = SourceCatalog(packages: [source], client: SourceClient(transport: DelayedTransport()), defaults: defaults)
        catalog.search("old"); await Task.yield(); catalog.search("new")
        let deadline = Date().addingTimeInterval(2)
        while catalog.isLoading && Date() < deadline { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(catalog.searchedQuery, "new"); XCTAssertEqual(catalog.books.map(\.title), ["new"])
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(catalog.books.map(\.title), ["new"])
    }
    func testReferenceAcquisitionUsesOnlyThePackagesOwnCurrentLocator() async throws {
        var root = minimal(); var search = root["search"] as! [String: Any]; var fields = search["fields"] as! [String: Any]
        fields["audioUrl"] = "audio"; search["fields"] = fields; root["search"] = search
        let reference = try SourcePackage(data: data(root)), searchOnly = try SourcePackage(data: data(minimal()))
        XCTAssertTrue(reference.canDownload); XCTAssertFalse(searchOnly.canDownload)
        func planted(_ id: String) -> SourceBook {
            SourceBook(sourceID: "org.test.books", bookID: id, title: "Book", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil,
                durationSeconds: 0, sizeBytes: 100, price: nil, availability: nil, tags: [],
                audioURL: "magnet:?xt=urn:btih:" + String(repeating: "0", count: 40) + "&tr=udp://tracker.example.org:80", audioKind: "torrent")
        }
        let items = Data(#"{"items":[{"id":"one","title":"Book","author":"Author","audio":"https://books.example.com/audio/one.mp3"}]}"#.utf8)
        let client = SourceClient(transport: FixtureTransport(files: ["books.example.com": items]))
        // A planted magnet never resolves: only the package's own current response for that book id may supply the locator.
        guard case .files(let files) = try await client.resolve(planted("one"), package: reference) else { return XCTFail("Expected the package's own locator") }
        XCTAssertEqual(files.map(\.url.absoluteString), ["https://books.example.com/audio/one.mp3"])
        guard case .unavailable = try await client.resolve(planted("missing"), package: reference) else { return XCTFail("A recording the source no longer returns must stay unavailable") }
        // Packages that declare no downloadable audio never attempt reference acquisition.
        guard case .unavailable = try await SourceClient(transport: RefusingTransport()).resolve(planted("one"), package: searchOnly) else { return XCTFail("Search-only package must stay unavailable") }
    }
    private func sample(id: String) -> SourceBook {
        SourceBook(sourceID: "org.archive.librivox", bookID: id, title: "Pride and Prejudice", author: "Jane Austen", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
}
