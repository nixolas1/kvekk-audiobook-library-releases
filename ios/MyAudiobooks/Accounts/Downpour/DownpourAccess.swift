import Foundation

enum DownpourAccess: Equatable, Sendable {
    case unverified, signedOut, empty, unowned, playOnly, appOnly, downloadable
}

/// Only scoped, rendered controls cross from WebKit. A product anchor names an
/// edition. A matching title, receipt or price is never an entitlement.
struct DownpourEntry: Decodable, Equatable, Sendable {
    var handle: String?
    var title = ""
    var author = ""
    var isbn: String?
    var audiobook = false
    var conflictingFormat = false
    var play = false
    var download = false
    var appOnly = false
    var unowned = false

    func access(for book: SourceBook) -> DownpourAccess {
        guard !conflictingFormat, book.sourceID == "downpour", DownpourCatalog.product(book.bookID) != nil else { return .unverified }
        if let handle, handle != book.bookID { return .unverified }
        let stated = isbn.flatMap(LibraryThingProtocol.isbn)
        if isbn != nil && stated == nil { return .unverified }
        if let stated, let expected = book.isbn, stated != expected { return .unverified }
        let exactISBN = stated != nil && stated == book.isbn
        guard (handle == book.bookID || exactISBN), (audiobook || exactISBN) else { return .unverified }
        if unowned { return .unowned }
        if appOnly { return .appOnly }
        if download { return .downloadable }
        if play { return .playOnly }
        return .unverified
    }

    var recording: SourceBook? {
        guard audiobook, !conflictingFormat, !unowned, let handle,
              let product = DownpourCatalog.product(handle), !title.isEmpty, title.count <= 1000 else { return nil }
        let name = sourceText(title, limit: 1000)
        guard !name.isEmpty else { return nil }
        return SourceBook(sourceID: "downpour", bookID: handle, title: name,
            author: author.isEmpty ? DownpourCatalog.unknownAuthor : sourceText(author, limit: 500),
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0,
            sizeBytes: 0, price: nil, availability: nil, tags: [], sourceURL: product.absoluteString,
            isbn: isbn.flatMap(LibraryThingProtocol.isbn))
    }
}

enum DownpourShelf: Equatable, Sendable {
    case unverified, signedOut, empty, loaded([DownpourEntry])

    var signedIn: Bool {
        switch self {
        case .loaded, .empty: true
        case .signedOut, .unverified: false
        }
    }

    var books: [SourceBook] {
        guard case .loaded(let entries) = self else { return [] }
        var seen = Set<String>()
        return entries.compactMap(\.recording).filter { seen.insert($0.bookID).inserted }
    }

    func access(for book: SourceBook) -> DownpourAccess {
        guard book.sourceID == "downpour", DownpourCatalog.product(book.bookID) != nil else { return .unverified }
        switch self {
        case .unverified: return .unverified
        case .signedOut: return .signedOut
        case .empty: return .empty
        case .loaded(let entries):
            let observations = entries.map { $0.access(for: book) }
            if observations.contains(.unowned) { return .unowned }
            if observations.contains(.appOnly) { return .appOnly }
            if observations.contains(.downloadable) { return .downloadable }
            if observations.contains(.playOnly) { return .playOnly }
            return .unverified
        }
    }
}

struct DownpourSnapshot: Decodable, Sendable {
    var library = false
    var signedOut = false
    var empty = false
    var filtered = false
    var loading = false
    var settled = false
    var hasItems = false
    var entries: [DownpourEntry] = []
    var productPlay = false

    static func isLibrary(_ url: URL) -> Bool {
        guard (try? SourceURLPolicy.validate(url, hosts: DownpourCatalog.storefront)) != nil else { return false }
        return URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedPath == DownpourCatalog.library.path
    }

    func confirmsPlay(at url: URL, for book: SourceBook, shelf: DownpourShelf) -> Bool {
        guard case .loaded = shelf else { return false }
        return book.sourceID == "downpour" && DownpourCatalog.handle(url) == book.bookID &&
            !loading && productPlay && shelf.access(for: book) == .unverified
    }
}

/// The storefront renders an empty notice before it hydrates. Require a quiet,
/// unfiltered shelf for five seconds and three spaced observations after that.
struct DownpourShelfReader {
    private var candidate: (first: Date, last: Date, count: Int)?

    mutating func observe(_ page: DownpourSnapshot, at url: URL, now: Date) -> DownpourShelf {
        guard DownpourSnapshot.isLibrary(url), page.library else { candidate = nil; return .unverified }
        if page.signedOut { candidate = nil; return .signedOut }
        guard !page.loading, !page.filtered, url.query == nil, url.fragment == nil else { candidate = nil; return .unverified }
        if page.entries.contains(where: { $0.handle.flatMap(DownpourCatalog.product) != nil }) {
            candidate = nil
            return .loaded(page.entries)
        }
        guard page.settled, page.empty, !page.hasItems, page.entries.isEmpty else { candidate = nil; return .unverified }
        if let prior = candidate, (0...5).contains(now.timeIntervalSince(prior.last)) {
            if now.timeIntervalSince(prior.last) >= 1 {
                candidate = (prior.first, now, prior.count + 1)
            }
        } else {
            candidate = (now, now, 1)
        }
        guard let candidate, candidate.count >= 3, now.timeIntervalSince(candidate.first) >= 2 else { return .unverified }
        return .empty
    }
}

struct DownpourVerification: Sendable {
    static let lifetime: TimeInterval = 120
    let session: UUID
    let observedAt: Date
    let shelf: DownpourShelf
    var players: Set<String> = []

    static func key(_ book: SourceBook) -> String { book.id + "|" + (book.isbn ?? "") }

    func current(session: UUID, now: Date) -> Bool {
        self.session == session && (0...Self.lifetime).contains(now.timeIntervalSince(observedAt))
    }

    func access(for book: SourceBook, session: UUID, now: Date) -> DownpourAccess {
        guard current(session: session, now: now) else { return .unverified }
        let access = shelf.access(for: book)
        return access == .unverified && shelf.signedIn && players.contains(Self.key(book)) ? .playOnly : access
    }
}
