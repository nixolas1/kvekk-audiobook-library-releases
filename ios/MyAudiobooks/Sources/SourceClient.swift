import Foundation

actor SourceClient {
    let transport: any SourceTransport
    let htmlPages: any HTMLSourcePageProvider
    private let audibleMarket: @Sendable () async -> AudibleMarket
    private let allowLocalTorrentFixture: Bool
    private let categoryCache = AudibleCategoryCache()
    init(transport: any SourceTransport = URLSessionSourceTransport(), htmlPages: any HTMLSourcePageProvider = URLSessionHTMLSourcePageProvider(), allowLocalTorrentFixture: Bool = false, audibleMarket: @escaping @Sendable () async -> AudibleMarket = { AudibleMarket.all[0] }) {
        self.transport = transport; self.htmlPages = htmlPages; self.audibleMarket = audibleMarket
        #if DEBUG
        self.allowLocalTorrentFixture = allowLocalTorrentFixture
        #else
        self.allowLocalTorrentFixture = false
        #endif
    }
    nonisolated private func html(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage {
        _ = try SourceURLPolicy.validate(url, hosts: package.hosts)
        let page = try await htmlPages.page(url, package: package)
        try Task.checkCancellation()
        _ = try SourceURLPolicy.validate(page.finalURL, hosts: package.hosts)
        guard (200..<300).contains(page.status) else { throw SourceError.response(page.status) }
        guard page.body.count <= 3 * 1024 * 1024 else { throw SourceError.tooLarge }
        return page
    }
    nonisolated private func fetch(_ url: URL, package: SourcePackage) async throws -> SourceJSON {
        let data = try await transport.fetch(url, hosts: package.hosts)
        try Task.checkCancellation()
        guard data.count <= 8 * 1024 * 1024 else { throw SourceError.tooLarge }
        do { return try JSONDecoder().decode(SourceJSON.self, from: data) }
        catch { throw SourceError.invalid("The source returned unreadable JSON.") }
    }
    nonisolated func browse(_ topic: String, package: SourcePackage) async throws -> [SourceBook] {
        if package.isBuiltIn { return try await AudibleCatalog.browse(topic, market: await audibleMarket(), transport: transport, cache: categoryCache) }
        return try await search(topic, package: package)
    }
    nonisolated func search(_ query: String, package: SourcePackage) async throws -> [SourceBook] {
        if LibriVoxCatalog.applies(package) { return try await LibriVoxCatalog.search(query, transport: transport) }
        if package.isNativeDeclaration && package.id == "audiobookdb" { return try await AudiobookDBClient(transport: transport).search(query, package: package) }
        if package.isBuiltIn { return try await AudibleCatalog.search(query, market: await audibleMarket(), transport: transport) }
        if package.isHTML {
            let page = try await html(HTMLSourceRuntime.searchURL(query, package: package), package: package)
            return try HTMLSourceRuntime.search(page.body, package: package, pageURL: page.finalURL,
                                                sessionCookies: page.requestHadCookies || !page.cookies.isEmpty)
        }
        let block = package.raw["search"]
        let url = try package.template(block["url"], variables: ["query"]).expand(["query": query])
        let root = try await fetch(url, package: package)
        let selected = try root.select(block["resultsPath"].text ?? "").flatMap { if case .array(let values) = $0 { return values }; return [$0] }
        var books: [SourceBook] = []
        for record in selected.prefix(300) {
            try Task.checkCancellation()
            if let book = try package.map(record, block: block) { books.append(book) }
        }
        return books
    }
    nonisolated func newAudioByAuthor(_ author: String) async throws -> [SourceBook] {
        try await AudibleCatalog.newAudioByAuthor(author, market: await audibleMarket(), transport: transport)
    }
    nonisolated func details(_ book: SourceBook, package: SourcePackage) async throws -> SourceBook {
        if LibriVoxCatalog.applies(package) { return try await LibriVoxCatalog.details(book, transport: transport) }
        if package.isBuiltIn { return try await AudibleCatalog.details(book, market: AudibleCatalog.market(for: book, fallback: await audibleMarket()), transport: transport) }
        guard package.supportsDetails else { return book }
        if package.isHTML {
            guard book.sourceID == package.id else { throw SourceError.invalid("This book belongs to another source.") }
            let page = try await html(HTMLSourceRuntime.detailURL(book.bookID, package: package), package: package)
            try HTMLSourceRuntime.validateDetailIdentity(page.finalURL, bookID: book.bookID, package: package)
            // The HTML declaration maps recording fields on search; its detail title is
            // only the torrent display name. Keep mapped author/size/metadata intact.
            _ = try HTMLSourceRuntime.document(page.body, package: package, detail: true, pageURL: page.finalURL)
            return book
        }
        let block = package.raw["details"]
        let root = try await fetch(package.template(block["url"], variables: ["id"]).expand(["id": book.bookID]), package: package)
        return try package.map(root, block: block, base: book) ?? book
    }
    nonisolated func resolve(_ book: SourceBook, package: SourcePackage) async throws -> SourceAcquisition {
        if LibriVoxCatalog.applies(package) { return try await LibriVoxCatalog.resolve(book, transport: transport) }
        if package.isBuiltIn { return .external(try AudibleCatalog.landingURL(book, market: AudibleCatalog.market(for: book, fallback: await audibleMarket())), label: "View on Audible") }
        if package.isHTML {
            guard package.canDownload else { return .unavailable("This source provides metadata only.") }
            guard book.sourceID == package.id else { throw SourceError.invalid("This book belongs to another source.") }
            let page = try await html(HTMLSourceRuntime.detailURL(book.bookID, package: package), package: package)
            return try HTMLSourceRuntime.torrent(page.body, book: book, package: package, pageURL: page.finalURL, allowLocalTorrentFixture: allowLocalTorrentFixture)
        }
        let block = package.raw["acquisition"]
        if block["type"].text == "external" {
            let url = try package.template(block["externalUrl"], variables: ["id"]).expand(["id": book.bookID])
            return .external(url, label: block["label"].text ?? "Open source website")
        }
        guard !package.metadataOnly else { return .unavailable("This source provides metadata only.") }
        guard package.canDownload else { return .unavailable("This source does not provide downloadable audio.") }
        if block.object.isEmpty {
            // Never treat a caller-supplied locator as a current source response: only the
            // package's own search for this recording may supply the reference.
            guard let current = try await search(book.title, package: package).first(where: { $0.bookID == book.bookID && $0.sourceID == book.sourceID }) else {
                return .unavailable("This recording is no longer returned by its source.")
            }
            return try await SourceReferenceAcquisition.resolve(current, hosts: package.hosts, transport: transport)
        }
        let url = try package.template(block["url"].text == nil ? package.raw["details"]["url"] : block["url"], variables: ["id"]).expand(["id": book.bookID])
        let root: SourceJSON
        do { root = try await fetch(url, package: package) }
        catch is CancellationError { throw CancellationError() }
        catch {
            if Self.canUseExternalFallback(error), let external = try externalFallback(book, package: package) { return external }
            throw error
        }
        var records = try root.select(block["filesPath"].text ?? "").flatMap { if case .array(let values) = $0 { return values }; return [$0] }
        for filter in block["filters"].array {
            records = try records.filter { record in
                !(try record.select(filter["path"].text ?? "").flatMap(\.strings)).filter(filter["equals"].strings.contains).isEmpty
            }
        }
        let preference = block["formatPreference"]
        if !preference.object.isEmpty {
            var rendition: [SourceJSON] = []
            for format in preference["order"].strings {
                rendition = try records.filter { try $0.select(preference["path"].text ?? "").flatMap(\.strings).contains(format) }
                if !rendition.isEmpty { break }
            }
            records = rendition
        }
        guard !records.isEmpty else { return try externalFallback(book, package: package) ?? .unavailable("No supported original audio files were found.") }
        guard records.count <= (Int(block["maxFiles"].text ?? "300") ?? 300) else { return .unavailable("This recording has more files than the source supports.") }
        func field(_ record: SourceJSON, _ key: String) throws -> String? { try record.mapped(block["fileFields"][key]).first }
        if block["sort"].text == "name" {
            records = try records.map { (try field($0, "name") ?? "", $0) }.sorted {
                $0.0.compare($1.0, options: [.numeric, .caseInsensitive], range: nil, locale: Locale(identifier: "en_US_POSIX")) == .orderedAscending
            }.map(\.1)
        }
        let template = try package.template(block["fileUrl"], variables: Set(block["fileFields"].object.keys).union(["id"]))
        var files: [SourceFile] = []; var seen = Set<URL>()
        for record in records {
            var values = ["id": book.bookID]
            for key in block["fileFields"].object.keys { values[key] = try field(record, key) }
            let url = try template.expand(values)
            guard seen.insert(url).inserted else { continue }
            let size = values["size"].flatMap(Int64.init).flatMap { $0 > 0 ? $0 : nil }
            files.append(SourceFile(url: url, title: sourceText(values["title"] ?? values["name"] ?? "Audio file", limit: 300), expectedBytes: size))
        }
        return .files(files)
    }
    nonisolated private func externalFallback(_ book: SourceBook, package: SourcePackage) throws -> SourceAcquisition? {
        let block = package.raw["acquisition"]
        guard block["externalUrl"].text != nil else { return nil }
        let url = try package.template(block["externalUrl"], variables: ["id"]).expand(["id": book.bookID])
        return .external(url, label: block["label"].text ?? "Open source website")
    }
    private static func canUseExternalFallback(_ error: Error) -> Bool {
        guard let source = error as? SourceError else { return false }
        switch source {
        case .response(let status): return status < 500 && status != 408 && status != 429
        case .invalid, .tooLarge, .noResults: return true
        case .unknownSource: return false
        }
    }

}
