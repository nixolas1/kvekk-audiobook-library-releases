import Foundation

protocol LibraryThingHTTP: Sendable { func get(_ url: URL, limit: Int) async throws -> Data }
final class LibraryThingNoRedirect: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) { completionHandler(nil) }
}
struct NativeLibraryThingHTTP: LibraryThingHTTP {
    func get(_ url: URL, limit: Int) async throws -> Data {
        guard url.scheme == "https", ["www.librarything.com", "openlibrary.org"].contains(url.host ?? ""), url.user == nil, url.password == nil else { throw LibraryThingFailure.unavailable }
        let config = URLSessionConfiguration.ephemeral; config.httpShouldSetCookies = false; config.timeoutIntervalForRequest = 15; config.timeoutIntervalForResource = 15
        let session = URLSession(configuration: config, delegate: LibraryThingNoRedirect(), delegateQueue: nil); defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url); request.setValue("Kvekk/OptionalRecommendations", forHTTPHeaderField: "User-Agent")
        let (bytes, response) = try await session.bytes(for: request)
        guard let response = response as? HTTPURLResponse, response.statusCode == 200, response.expectedContentLength <= limit else { throw LibraryThingFailure.unavailable }
        var data = Data()
        for try await byte in bytes { try Task.checkCancellation(); guard data.count < limit else { throw LibraryThingFailure.unavailable }; data.append(byte) }
        return data
    }
}
protocol LibraryThingBibliography: Sendable {
    func isbn(for book: SourceBook) async throws -> String?
    func books(for isbns: [String]) async throws -> [String: SourceBook]
}
struct OpenLibraryThingBibliography: LibraryThingBibliography {
    let http: any LibraryThingHTTP
    init(http: any LibraryThingHTTP = NativeLibraryThingHTTP()) { self.http = http }
    func isbn(for book: SourceBook) async throws -> String? {
        if let isbn = book.isbn.flatMap(LibraryThingProtocol.isbn) { return isbn }
        var url = URLComponents(string: "https://openlibrary.org/search.json")!
        url.queryItems = [URLQueryItem(name: "title", value: book.title), URLQueryItem(name: "author", value: book.author), URLQueryItem(name: "fields", value: "key,title,author_name,isbn"), URLQueryItem(name: "limit", value: "5")]
        let data = try await http.get(url.url!, limit: 2 * 1024 * 1024)
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        var found = Set<String>()
        for row in (root["docs"] as? [[String: Any]] ?? []).prefix(5) {
            guard let title = row["title"] as? String, let authors = row["author_name"] as? [String] else { continue }
            let candidate = Self.book(id: row["key"] as? String ?? "", title: title, author: authors.joined(separator: ", "), isbn: nil)
            guard candidate.workKey == book.workKey else { continue }
            if let isbn = (row["isbn"] as? [String] ?? []).compactMap(LibraryThingProtocol.isbn).first { found.insert(isbn) }
        }
        return found.count == 1 ? found.first : nil
    }
    func books(for isbns: [String]) async throws -> [String: SourceBook] {
        let wanted = Array(Set(isbns.compactMap(LibraryThingProtocol.isbn))).sorted().prefix(32)
        var output: [String: SourceBook] = [:]
        for start in stride(from: 0, to: wanted.count, by: 16) {
            let chunk = Array(wanted.dropFirst(start).prefix(16))
            var url = URLComponents(string: "https://openlibrary.org/api/books")!
            url.queryItems = [URLQueryItem(name: "bibkeys", value: chunk.map { "ISBN:" + $0 }.joined(separator: ",")), URLQueryItem(name: "format", value: "json"), URLQueryItem(name: "jscmd", value: "data")]
            let data = try await http.get(url.url!, limit: 2 * 1024 * 1024)
            guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { continue }
            for isbn in chunk {
                guard let row = root["ISBN:" + isbn] as? [String: Any], let identifiers = row["identifiers"] as? [String: Any],
                      ((identifiers["isbn_10"] as? [String] ?? []) + (identifiers["isbn_13"] as? [String] ?? [])).compactMap(LibraryThingProtocol.isbn).contains(isbn),
                      let title = row["title"] as? String, !title.isEmpty else { continue }
                let authors = (row["authors"] as? [[String: Any]] ?? []).compactMap { $0["name"] as? String }.filter { !$0.isEmpty }
                guard !authors.isEmpty else { continue }
                output[isbn] = Self.book(id: isbn, title: title, author: authors.joined(separator: ", "), isbn: isbn)
            }
        }
        return output
    }
    private static func book(id: String, title: String, author: String, isbn: String?) -> SourceBook {
        var result = SourceBook(sourceID: "org.openlibrary.metadata", bookID: id, title: title, author: author, summary: "", coverURL: isbn.map { "https://covers.openlibrary.org/b/isbn/\($0)-M.jpg?default=false" }, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        result.isbn = isbn; return result
    }
}
