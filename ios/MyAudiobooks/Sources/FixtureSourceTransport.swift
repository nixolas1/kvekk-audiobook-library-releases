#if DEBUG
import Foundation

/// Deterministic public response fixtures for isolated UI tests; never enabled implicitly.
struct FixtureSourceTransport: SourceTransport {
    let bundle: Bundle
    static let classics = SourceTopicReference(sourceID: "org.archive.librivox", value: "classics", label: "Classics", kind: "subject")
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        if AudibleCatalog.apiHosts.contains(url.host ?? "") { return Data("{\"products\":[],\"total_results\":0}".utf8) }
        if url.host == "www.goodreads.com", url.path == "/book/auto_complete" { return Data("[]".utf8) }
        if url.host == "sources.example.org", url.path == "/qa.source.json" {
            guard let file = bundle.url(forResource: "librivox-archive.source", withExtension: "json") else { throw SourceError.invalid("Missing source package fixture.") }
            return try Data(contentsOf: file)
        }
        if url.host == "www.goodreads.com" && url.path.hasPrefix("/review/list_rss/") {
            let page = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "page" }?.value
            let fixture = page == "1" ? "public-shelf-page" : "public-shelf-empty"
            guard let file = bundle.url(forResource: fixture, withExtension: "xml") else { throw SourceError.invalid("Missing public shelf fixture.") }
            return try Data(contentsOf: file)
        }
        if SourceFixturePolicy.localTorrentAllowed, url.host == "openlibrary.org" {
            // Metadata-origin book exercises acquisition through a different enabled provider.
            return Data("{\"docs\":[{\"key\":\"/works/QA_ORIGINAL_TONES\",\"title\":\"Original tones\",\"author_name\":[\"QA Author\"]}]}".utf8)
        }
        if url.host == "librivox.org" {
            // The 2.0 declaration starts at LibriVox. Build its response from
            // the same recording whose original chapter files we serve below.
            guard let file = bundle.url(forResource: "archive-metadata-pride-and-prejudice", withExtension: "json"),
                  let record = try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any],
                  let metadata = record["metadata"] as? [String: Any],
                  let id = metadata["identifier"] as? String, let title = metadata["title"] as? String else {
                throw SourceError.invalid("Missing recording fixture.")
            }
            let book: [String: Any] = ["title": title, "url_iarchive": "https://archive.org/details/" + id,
                                       "authors": [["first_name": "Jane", "last_name": "Austen"]],
                                       "language": "English", "genres": [["name": Self.classics.label]]]
            return try JSONSerialization.data(withJSONObject: ["books": [book]])
        }
        if url.host == "archive.org", !url.path.hasPrefix("/metadata/") {
            // Join two existing Android fixtures into a coherent cross-request UI journey.
            guard let searchURL = bundle.url(forResource: "archive-librivox-search", withExtension: "json"),
                  let metadataURL = bundle.url(forResource: "archive-metadata-pride-and-prejudice", withExtension: "json"),
                  var root = try JSONSerialization.jsonObject(with: Data(contentsOf: searchURL)) as? [String: Any],
                  var response = root["response"] as? [String: Any],
                  var docs = response["docs"] as? [[String: Any]],
                  let detail = try JSONSerialization.jsonObject(with: Data(contentsOf: metadataURL)) as? [String: Any],
                  let metadata = detail["metadata"] as? [String: Any] else { throw SourceError.invalid("Missing coherent source journey fixtures.") }
            var row = metadata
            row["item_size"] = detail["item_size"]
            if !docs.contains(where: { ($0["identifier"] as? String) == (row["identifier"] as? String) }) { docs.append(row) }
            response["docs"] = docs; root["response"] = response
            return try JSONSerialization.data(withJSONObject: root)
        }
        let name: String
        switch url.host {
        case "archive.org": name = url.path.hasPrefix("/metadata/") ? "archive-metadata-pride-and-prejudice" : "archive-librivox-search"
        case "openlibrary.org": name = "openlibrary-search"
        case "thunder.api.overdrive.com": name = "deichman-libby-search"
        default: throw SourceError.unknownSource
        }
        guard let file = bundle.url(forResource: name, withExtension: "json") else { throw SourceError.invalid("Missing source test fixture: \(name)") }
        return try Data(contentsOf: file)
    }
}
#endif
