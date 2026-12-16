import Foundation

struct SourcePackage: Identifiable, Sendable {
    let id: String
    let name: String
    let summary: String
    let version: String
    let hosts: Set<String>
    let raw: SourceJSON
    let metadataOnly: Bool
    static let reservedNativeIDs: Set<String> = NativeSourceProviders.ids.union(NativeSourceProviders.hiddenIDs).union([
        "audible", "audible.catalog", "audible.owned", "audiobookdb", "org.librivox.official",
        "audiobookshelf", "librarything"
    ])
    let declarationHash: String
    let isNativeDeclaration: Bool
    var isBuiltIn: Bool { isNativeDeclaration && id == AudibleCatalog.sourceID }
    var isHTML: Bool { raw["execution"].text == "declarative-html" }
    var supportsPublicLibrary: Bool { raw["capabilities"].strings.contains("library.public") }
    var supportsDetails: Bool { isHTML ? !raw["detail"].object.isEmpty : !raw["details"].object.isEmpty }
    var canDownload: Bool { !metadataOnly && (isHTML ? raw["capabilities"].strings.contains("acquisition.resolve") : (raw["acquisition"]["type"].text == "files" || !raw["search"]["fields"]["audioUrl"].strings.isEmpty || raw["search"]["templates"]["audioUrl"].text != nil || !raw["details"]["fields"]["audioUrl"].strings.isEmpty || raw["details"]["templates"]["audioUrl"].text != nil)) }

    /// Native account providers do their own access checks. In particular a
    /// public search match must never count as a downloadable file manifest.
    @MainActor init(provider: any NativeSourceProvider) {
        id = provider.id
        name = provider.name
        summary = provider.summary
        version = "1"
        hosts = provider.hosts
        raw = .object(["execution": .string("native")])
        metadataOnly = false
        isNativeDeclaration = true
        declarationHash = "native." + provider.id
    }

    init(data: Data, metadataOnly: Bool = false, nativeDeclaration: Bool = false) throws {
        guard data.count <= 64 * 1024 else { throw SourceError.invalid("Source packages must be smaller than 64 KB.") }
        let root = try JSONDecoder().decode(SourceJSON.self, from: data)
        guard root["protocolVersion"].text == "1", ["declarative-json", "declarative-html"].contains(root["execution"].text ?? ""),
              root["execution"].text == "declarative-html" || (root["authentication"]["type"].text ?? "none") == "none" else { throw SourceError.invalid("This source requires an unsupported runtime or account integration.") }
        let caps = root["capabilities"].strings
        guard caps.contains("catalog.search"), Set(caps).count == caps.count,
              Set(caps).isSubset(of: root["execution"].text == "declarative-html" ? ["catalog.search", "acquisition.resolve", "account.sign-in"] : ["catalog.search", "catalog.details", "acquisition.resolve", "library.public"]) else { throw SourceError.invalid("This source asks for unsupported capabilities.") }
        guard let id = root["id"].text, id.range(of: "^[a-z0-9][a-z0-9._-]{2,63}$", options: .regularExpression) != nil,
              let name = root["name"].text, !name.isEmpty, let version = root["version"].text else { throw SourceError.invalid("The source package is missing its identity.") }
        guard nativeDeclaration || !Self.reservedNativeIDs.contains(id) else { throw SourceError.invalid("This catalog is built in and cannot be replaced by an add-on.") }
        guard !NativeSourceProviders.isHiddenListing(name: name) else { throw SourceError.invalid("This source is unavailable.") }
        self.isNativeDeclaration = nativeDeclaration
        self.declarationHash = SourceMarketplace.hash(data)
        let hosts = root["domains"].strings
        // Audible declares an API and storefront host for each supported market.
        // Keep the original add-on limit even when an add-on claims a native ID.
        let hostLimit = nativeDeclaration && id == AudibleCatalog.sourceID ? AudibleMarket.all.count * 2 : 8
        guard (1...hostLimit).contains(hosts.count), Set(hosts).count == hosts.count, hosts.allSatisfy(SourceURLPolicy.validateHost),
              let base = root["baseUrl"].text.flatMap(URL.init(string:)) else { throw SourceError.invalid("The source package has invalid domains.") }
        self.id = id; self.name = sourceText(name, limit: 80); self.version = version
        self.summary = sourceText(root["description"].text ?? "", limit: 1000)
        self.hosts = Set(hosts); self.raw = root; self.metadataOnly = metadataOnly
        _ = try SourceURLPolicy.validate(base, hosts: self.hosts)
        if isHTML { try HTMLSourceRules.validate(root); return }
        guard (!root["search"]["fields"]["id"].strings.isEmpty || root["search"]["extract"]["id"]["from"].text != nil),
              (!root["search"]["fields"]["title"].strings.isEmpty || root["search"]["extract"]["title"]["from"].text != nil) else { throw SourceError.invalid("The source must map book IDs and titles.") }
        guard let searchURL = root["search"]["url"].text, let question = searchURL.firstIndex(of: "?"),
              searchURL[question...].contains("{query}"), !searchURL[..<question].contains("{query}") else { throw SourceError.invalid("Search query variables must appear in the query string.") }
        _ = try template(root["search"]["url"], variables: ["query"])
        _ = try SourceJSON.null.select(root["search"]["resultsPath"].text ?? "")
        for block in [root["search"], root["details"]] where !block.object.isEmpty {
            for mapping in block["fields"].object.values { for path in mapping.strings { _ = try SourceJSON.null.select(path) } }
            for mapping in block["vars"].object.values { for path in mapping.strings { _ = try SourceJSON.null.select(path) } }
            for extraction in block["extract"].object.values {
                guard let from = extraction["from"].text, !from.isEmpty else { throw SourceError.invalid("Field extraction requires a JSON path.") }
                _ = try SourceJSON.null.select(from)
                if let path = extraction["value"].text { _ = try SourceJSON.null.select(path) }
                if let path = extraction["append"].text {
                    guard extraction["value"].text != nil else { throw SourceError.invalid("Appended extraction requires a value path.") }
                    _ = try SourceJSON.null.select(path)
                }
                if let separator = extraction["afterLast"].text {
                    guard !separator.isEmpty, separator.unicodeScalars.prefix(11).count <= 10 else { throw SourceError.invalid("Invalid extraction separator.") }
                }
                if !extraction["where"].object.isEmpty {
                    guard let path = extraction["where"]["path"].text, !extraction["where"]["equals"].strings.isEmpty else { throw SourceError.invalid("Invalid extraction filter.") }
                    _ = try SourceJSON.null.select(path)
                }
            }
            let variables = Set(block["vars"].object.keys).union(["id"])
            for value in block["templates"].object.values { _ = try template(value, variables: variables) }
            if block["url"].text != root["search"]["url"].text { _ = try template(block["url"], variables: ["id"]) }
        }
        if supportsDetails { _ = try template(root["details"]["url"], variables: ["id"]) }
        let acquisition = root["acquisition"]
        if !acquisition.object.isEmpty {
            guard ["external", "files"].contains(acquisition["type"].text ?? "") else { throw SourceError.invalid("This acquisition type is not supported on iPhone.") }
            if acquisition["externalUrl"].text != nil { _ = try template(acquisition["externalUrl"], variables: ["id"]) }
            if acquisition["type"].text == "files" {
                guard !metadataOnly, acquisition["filesPath"].text != nil,
                      (1...500).contains(Int(acquisition["maxFiles"].text ?? "300") ?? 0) else { throw SourceError.invalid("Invalid source file-selection limits.") }
                _ = try SourceJSON.null.select(acquisition["filesPath"].text ?? "")
                guard !acquisition["fileFields"]["name"].strings.isEmpty else { throw SourceError.invalid("Source files must map a name.") }
                for mapping in acquisition["fileFields"].object.values { for path in mapping.strings { _ = try SourceJSON.null.select(path) } }
                for filter in acquisition["filters"].array {
                    guard let path = filter["path"].text, !filter["equals"].strings.isEmpty else { throw SourceError.invalid("Invalid source file filter.") }
                    _ = try SourceJSON.null.select(path)
                }
                if !acquisition["formatPreference"].object.isEmpty {
                    guard let path = acquisition["formatPreference"]["path"].text, !acquisition["formatPreference"]["order"].strings.isEmpty else { throw SourceError.invalid("Invalid source rendition preference.") }
                    _ = try SourceJSON.null.select(path)
                }
                guard ["name", "document"].contains(acquisition["sort"].text ?? "document") else { throw SourceError.invalid("Unsupported source file order.") }
                _ = try template(acquisition["fileUrl"], variables: Set(acquisition["fileFields"].object.keys).union(["id"]))
                _ = try template(acquisition["url"].text == nil ? root["details"]["url"] : acquisition["url"], variables: ["id"])
            }
        }
        guard caps.contains("library.public") == !root["publicLibrary"].object.isEmpty else {
            throw SourceError.invalid("Public shelf capability must match its declaration.")
        }
        if supportsPublicLibrary { _ = try PublicLibrarySpec(package: self) }
        guard caps.contains("catalog.details") == supportsDetails,
              caps.contains("acquisition.resolve") == !acquisition.object.isEmpty else { throw SourceError.invalid("Source capabilities do not match its declarations.") }
    }

    func template(_ value: SourceJSON, variables: Set<String>) throws -> SourceURLTemplate {
        guard let text = value.text else { throw SourceError.invalid("The source omitted a required URL template.") }
        return try SourceURLTemplate(text, hosts: hosts, variables: variables)
    }
    func map(_ record: SourceJSON, block: SourceJSON, base: SourceBook? = nil) throws -> SourceBook? {
        let fields = block["fields"]
        func values(_ name: String) throws -> [String] {
            var output = try record.mapped(fields[name])
            let extract = block["extract"][name]
            if !extract.object.isEmpty {
                var nodes = try record.select(extract["from"].text ?? "")
                let filter = extract["where"]
                if !filter.object.isEmpty {
                    nodes = try nodes.filter { node in !(try node.select(filter["path"].text ?? "").flatMap(\.strings)).filter(filter["equals"].strings.contains).isEmpty }
                }
                var extracted: [SourceJSON] = []
                for node in nodes.prefix(200) {
                    try Task.checkCancellation()
                    let found = try extract["value"].text.map { try node.select($0) } ?? [node]
                    var text = try SourceJSON.fieldStrings(found)
                    if let append = extract["append"].text, let main = text.first,
                       let extra = try SourceJSON.fieldStrings(node.select(append)).first {
                        text = [sourcePrefix(main + " " + extra, scalars: 20_000)]
                    }
                    extracted += text.map(SourceJSON.string)
                    guard extracted.count <= 200 else { throw SourceError.tooLarge }
                }
                output = try SourceJSON.fieldStrings(extracted)
                if let separator = extract["afterLast"].text {
                    output = output.compactMap { value in
                        guard let range = value.range(of: separator, options: .backwards) else { return nil }
                        let suffix = String(value[range.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
                        return suffix.isEmpty ? nil : suffix
                    }
                }
                if let prefix = extract["stripPrefix"].text { output = output.filter { $0.hasPrefix(prefix) }.map { String($0.dropFirst(prefix.count)) } }
                if !extract["labels"].object.isEmpty { output = output.compactMap { extract["labels"][$0].text } }
                if extract["numeric"].text == "true" { output = output.filter { Double($0)?.isFinite == true } }
                if let prefix = extract["prefix"].text { output = output.map { sourcePrefix(prefix, scalars: 1000) + $0 } }
                output = Array(output.prefix(min(20, max(1, Int(extract["max"].text ?? "10") ?? 10))))
            }
            let limit = name == "description" ? 20_000 : name == "tags" ? 200 : 1000
            return try SourceJSON.fieldStrings(output.map(SourceJSON.string)).map { sourceText($0, limit: limit) }.filter { !$0.isEmpty }
        }
        func value(_ name: String) throws -> String? { try values(name).first }
        let id = try value("id") ?? base?.bookID
        guard let id, !id.isEmpty, let title = try value("title") ?? base?.title, !title.isEmpty else { return nil }
        var variables = ["id": id]
        for (name, path) in block["vars"].object { variables[name] = try record.mapped(path).first }
        var cover = try value("cover") ?? base?.coverURL
        if let template = block["templates"]["cover"].text {
            cover = try? SourceURLTemplate(template, hosts: hosts, variables: Set(variables.keys)).expand(variables).absoluteString
        }
        if let raw = cover {
            let absolute = raw.hasPrefix("//") ? "https:" + raw : raw
            cover = URL(string: absolute).flatMap { try? SourceURLPolicy.validate($0, hosts: hosts).absoluteString }
        }
        let seconds = try value("durationSeconds").flatMap(Self.seconds) ?? value("durationMs").flatMap(Double.init).map { $0 / 1000 } ?? base?.durationSeconds ?? 0
        // The archive item includes every rendition, scans and other assets.
        // Only the selected MP3 file sizes describe this LibriVox transfer.
        let archiveTotal = self.id == "org.archive.librivox" && fields["sizeBytes"].text == "item_size"
        let size = archiveTotal ? nil : (try value("sizeBytes"))
        let bytes = size.flatMap(Double.init).flatMap { $0.isFinite && $0 > 0 && $0 < Double(Int64.max) ? Int64($0) : nil } ?? base?.sizeBytes ?? 0
        var book = SourceBook(sourceID: self.id, bookID: id, title: sourceText(title, limit: 1000),
                          author: try sourceText(values("author").joined(separator: ", "), limit: 1000).nonEmpty ?? base?.author ?? "Unknown author",
                          summary: try sourceText(values("description").joined(separator: " "), limit: 20_000).nonEmpty ?? base?.summary ?? "",
                          coverURL: cover, series: try value("series") ?? base?.series,
                          narrator: try sourceText(values("narrator").joined(separator: ", "), limit: 1000).nonEmpty ?? base?.narrator,
                          releaseDate: try value("releaseDate") ?? base?.releaseDate,
                          durationSeconds: seconds.isFinite && seconds > 0 ? seconds : 0, sizeBytes: bytes,
                          price: try value("priceLabel") ?? base?.price, availability: try value("availabilityLabel") ?? base?.availability,
                          tags: try values("tags").isEmpty ? base?.tags ?? [] : values("tags"))
        book.audioURL = try value("audioUrl") ?? block["templates"]["audioUrl"].text.flatMap { try? SourceURLTemplate($0, hosts: hosts, variables: Set(variables.keys)).expand(variables).absoluteString } ?? base?.audioURL
        book.audioKind = try value("audioKind") ?? raw["audioKind"].text ?? base?.audioKind
        if let raw = try value("sourceUrl") ?? block["templates"]["sourceUrl"].text.flatMap({ try? SourceURLTemplate($0, hosts: hosts, variables: Set(variables.keys)).expand(variables).absoluteString }), let url = URL(string: raw) {
            book.sourceURL = try? SourceURLPolicy.validate(url, hosts: hosts).absoluteString
        } else if let external = raw["acquisition"]["externalUrl"].text {
            book.sourceURL = try? SourceURLTemplate(external, hosts: hosts, variables: ["id"]).expand(["id": id]).absoluteString
        } else { book.sourceURL = base?.sourceURL }
        book.language = SourceRecordingFacts.language(try value("language")) ?? base?.language
        book.uploadDate = SourceRecordingFacts.uploadDate(try value("uploadDate")) ?? base?.uploadDate
        book.seeders = SourceRecordingFacts.seeders(try value("seeders")) ?? base?.seeders
        for provider in ["goodreads", "audible"] {
            let rating = SourceRecordingFacts.providerRating(try value(provider + "Rating"), count: try value(provider + "RatingCount"))
            let template = block["templates"][provider + "Url"].text
            let mappedURL = try value(provider + "Url")
            let rawURL = template.flatMap { try? SourceURLTemplate($0, hosts: hosts, variables: Set(variables.keys)).expand(variables).absoluteString } ?? mappedURL
            if let rating, let url = SourceRecordingFacts.providerRatingURL(rawURL, hosts: hosts, provider: provider) {
                if provider == "goodreads" { book.goodreadsRating = rating.rating; book.goodreadsRatingCount = rating.count; book.goodreadsURL = url }
                else { book.audibleRating = rating.rating; book.audibleRatingCount = rating.count; book.audibleURL = url }
            } else if base?.id == book.id {
                if provider == "goodreads" { book.goodreadsRating = base?.goodreadsRating; book.goodreadsRatingCount = base?.goodreadsRatingCount; book.goodreadsURL = base?.goodreadsURL }
                else { book.audibleRating = base?.audibleRating; book.audibleRatingCount = base?.audibleRatingCount; book.audibleURL = base?.audibleURL }
            }
        }
        book.sourceMarketplace = base?.sourceMarketplace
        return book
    }
    private static func seconds(_ raw: String) -> Double? {
        let parts = raw.split(separator: ":")
        guard parts.allSatisfy({ Double($0) != nil }) else { return nil }
        return parts.reduce(0) { $0 * 60 + (Double($1) ?? 0) }
    }
}

private extension String { var nonEmpty: String? { isEmpty ? nil : self } }
