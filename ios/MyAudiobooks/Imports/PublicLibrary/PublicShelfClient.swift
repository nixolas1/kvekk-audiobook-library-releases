import Foundation

struct PublicShelfClient: Sendable {
    let transport: any SourceTransport
    init(transport: any SourceTransport = URLSessionSourceTransport(accept: "application/rss+xml, application/xml, text/xml", maximumBytes: PublicLibrarySpec.maxBytes)) { self.transport = transport }
    func load(spec: PublicLibrarySpec, profileID: String, shelf: String,
              onPage: @Sendable (Int) async -> Void = { _ in }) async throws -> PublicShelfLoadResult {
        var entries: [PublicShelfEntry] = []
        var seen: Set<String> = []
        var signatures: Set<[String]> = []
        for page in 1...PublicLibrarySpec.maxPages {
            try Task.checkCancellation()
            let next: [PublicShelfEntry]
            do {
                let url = try spec.url(profileID: profileID, shelf: shelf, page: page)
                next = try PublicShelfRSSParser.parse(await transport.fetch(url, hosts: spec.hosts), spec: spec, shelf: shelf)
            } catch is CancellationError { throw CancellationError() }
            catch {
                if Task.isCancelled { throw CancellationError() }
                return PublicShelfLoadResult(entries: entries, complete: false,
                    warning: "The shelf could not be loaded completely. Check that it is public, then try again.")
            }
            try Task.checkCancellation()
            if next.isEmpty { return PublicShelfLoadResult(entries: entries, complete: true, warning: nil) }
            let signature = next.map { $0.book.bookID }
            guard signatures.insert(signature).inserted else {
                return PublicShelfLoadResult(entries: entries, complete: false, warning: "The source repeated a page. Only the books shown have been loaded.")
            }
            let fresh = next.filter { seen.insert($0.book.bookID).inserted }
            guard !fresh.isEmpty else {
                return PublicShelfLoadResult(entries: entries, complete: false, warning: "The source returned no new books. Only the books shown have been loaded.")
            }
            entries.append(contentsOf: fresh)
            await onPage(entries.count)
        }
        return PublicShelfLoadResult(entries: entries, complete: false, warning: "The shelf reached the 50-page limit. Only the books shown have been loaded.")
    }
}
