import Foundation
import Observation
import SwiftUI

enum LibroAccess: Equatable, Sendable {
    case signedOut, notOwned, ready, files
}

@MainActor @Observable final class LibroProvider: NativeSourceProvider {
    let id = LibroRecording.sourceID
    let name = "Libro.fm"
    let summary = "Search Libro.fm and download audiobooks you own."
    let hosts = LibroRecording.hosts

    private(set) var isSignedIn = false
    private(set) var keychainUnavailable = false
    private(set) var revision = UUID()
    @ObservationIgnored private let client: LibroClient
    @ObservationIgnored private let secrets: any AccountSecretStore
    @ObservationIgnored private let uptime: () -> TimeInterval
    @ObservationIgnored private var credentials: LibroCredentials?
    @ObservationIgnored private var session = UUID()
    @ObservationIgnored private var loginAttempt: UUID?
    @ObservationIgnored private var refreshing: Task<LibroCredentials, Error>?
    @ObservationIgnored private var loading: Task<[SourceBook], Error>?
    @ObservationIgnored private var snapshot: (at: TimeInterval, result: Result<[SourceBook], LibroError>)?
    @ObservationIgnored private var preflights: [String: Task<LibroAccess, Error>] = [:]
    @ObservationIgnored weak var downloads: DownloadStore?
    @ObservationIgnored weak var libraryStore: LibraryStore?
    private var detailsCache: [String: (at: TimeInterval, recording: LibroRecording)] = [:]

    static let secretKey = "librofm.account.v1"

    init(defaults _: UserDefaults, secrets: any AccountSecretStore, transport: any LibroTransport = LibroHTTPTransport(),
         uptime: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime }) {
        self.secrets = secrets
        self.client = LibroClient(transport: transport)
        self.uptime = uptime
        restoreSignIn()
    }

    func restoreSignIn() {
        guard credentials == nil else { return }
        do {
            keychainUnavailable = false
            guard let data = try secrets.read(account: Self.secretKey) else { return }
            let saved = try JSONDecoder().decode(LibroCredentials.self, from: data)
            guard saved.valid else { throw LibroError.keychain }
            credentials = saved
            isSignedIn = true
            invalidateLibrary()
        } catch { keychainUnavailable = true }
    }

    func signIn(email: String, password: String) async throws {
        let attempt = UUID()
        loginAttempt = attempt
        defer { if loginAttempt == attempt { loginAttempt = nil } }
        let result = try await client.signIn(email: email, password: password)
        try Task.checkCancellation()
        guard loginAttempt == attempt else { throw LibroError.changed }
        try persist(result)
        changeAccount(to: result)
    }

    func disconnect() throws {
        loginAttempt = nil
        do { try secrets.remove(account: Self.secretKey) }
        catch { throw LibroError.keychain }
        changeAccount(to: nil)
    }

    private func persist(_ result: LibroCredentials) throws {
        do { try secrets.write(JSONEncoder().encode(result), account: Self.secretKey) }
        catch { throw LibroError.keychain }
    }

    private func changeAccount(to value: LibroCredentials?) {
        session = UUID()
        refreshing?.cancel()
        refreshing = nil
        credentials = value
        isSignedIn = value != nil
        keychainUnavailable = false
        invalidateLibrary()
        downloads?.discardTransientPlans(sourceID: id)
    }

    /// One refresh per rejected access token. A password grant need not include a refresh token.
    private func renew(_ previous: LibroCredentials) async throws -> LibroCredentials {
        guard let current = credentials else { throw LibroError.disconnected }
        if current.access != previous.access { return current }
        if let refreshing { return try await refreshing.value }
        guard let token = current.refresh else { throw LibroError.expired }
        let epoch = session
        let task = Task { @MainActor [self] in
            defer { if epoch == session { refreshing = nil } }
            let result = try await client.refresh(token)
            try Task.checkCancellation()
            guard epoch == session else { throw LibroError.changed }
            try persist(result)
            credentials = result
            return result
        }
        refreshing = task
        return try await task.value
    }

    private func authorized<T: Sendable>(_ perform: (String) async throws -> T) async throws -> T {
        try Task.checkCancellation()
        guard var current = credentials else { throw keychainUnavailable ? LibroError.keychain : LibroError.disconnected }
        let epoch = session
        let needsRefresh = current.expiresAt.map { $0 <= Date() } ?? false
        if needsRefresh { current = try await renew(current) }
        try Task.checkCancellation()
        guard epoch == session else { throw LibroError.changed }
        let result: T
        do { result = try await perform(current.access) }
        catch LibroError.expired where !needsRefresh {
            try Task.checkCancellation()
            guard epoch == session else { throw LibroError.changed }
            current = try await renew(current)
            try Task.checkCancellation()
            guard epoch == session else { throw LibroError.changed }
            result = try await perform(current.access)
        }
        try Task.checkCancellation()
        guard epoch == session else { throw LibroError.changed }
        return result
    }

    /// Visible shelves and offers observe the revision and join the same new read.
    func invalidateLibrary() {
        revision = UUID()
        loading?.cancel()
        loading = nil
        snapshot = nil
        for task in preflights.values { task.cancel() }
        preflights.removeAll()
    }

    func sceneBecameActive() {
        if isSignedIn { invalidateLibrary() }
    }

    func library(force: Bool = false) async throws -> [SourceBook] {
        try Task.checkCancellation()
        guard isSignedIn else { throw keychainUnavailable ? LibroError.keychain : LibroError.disconnected }
        let epoch = revision
        if let loading {
            let books = try await loading.value
            try Task.checkCancellation()
            guard epoch == revision else { throw LibroError.changed }
            return books
        }
        if !force, let snapshot, (0..<120).contains(uptime() - snapshot.at) { return try snapshot.result.get() }
        let task = Task { @MainActor [self] in
            defer { if epoch == revision { loading = nil } }
            do {
                let books = try await authorized { try await client.library(access: $0) }
                guard epoch == revision else { throw LibroError.changed }
                snapshot = (uptime(), .success(books))
                preflights.removeAll()
                return books
            } catch let error as LibroError {
                if epoch == revision {
                    snapshot = (uptime(), .failure(error))
                    preflights.removeAll()
                }
                throw error
            }
        }
        loading = task
        let books = try await task.value
        try Task.checkCancellation()
        guard epoch == revision else { throw LibroError.changed }
        return books
    }

    func check(_ book: SourceBook) async throws -> LibroAccess {
        try LibroRecording.requireIdentity(book)
        guard !keychainUnavailable else { throw LibroError.keychain }
        guard isSignedIn else { return .signedOut }
        let epoch = revision
        let books = try await library()
        guard epoch == revision else { throw LibroError.changed }
        guard books.contains(where: { $0.bookID == book.bookID }) else { return .notOwned }
        let isbn = book.bookID
        let task: Task<LibroAccess, Error>
        if let pending = preflights[isbn] { task = pending }
        else {
            task = Task { @MainActor [self] in
                guard revision == epoch else { throw LibroError.changed }
                let link = try await authorized { try await client.delivery(isbn: isbn, access: $0) }
                // A check remembers only the supported format. It never queues or caches the URL.
                return link == nil ? .files : .ready
            }
            preflights[isbn] = task
        }
        let access = try await task.value
        try Task.checkCancellation()
        guard epoch == revision else { throw LibroError.changed }
        return access
    }

    func search(_ query: String) async throws -> [SourceBook] {
        guard !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return [] }
        let epoch = session
        async let publicBooks = publicSearch(query)
        let shelf = isSignedIn ? (try? await library()) ?? [] : []
        try Task.checkCancellation()
        var owned = try await Self.matches(query, in: shelf)
        let results: [SourceBook]
        do { results = try await publicBooks }
        catch is CancellationError { throw CancellationError() }
        catch {
            try Task.checkCancellation()
            guard epoch == session, !owned.isEmpty else { throw error }
            return owned
        }
        try Task.checkCancellation()
        if session != epoch { owned.removeAll() }
        let byISBN = Dictionary(uniqueKeysWithValues: results.map { ($0.bookID, $0) })
        let ownedIDs = Set(owned.map(\.bookID))
        let combined = owned.map { item in
            byISBN[item.bookID].map { LibroRecording.supplement($0, from: item) } ?? item
        } + results.filter { !ownedIDs.contains($0.bookID) }
        return Array(combined.prefix(50))
    }

    nonisolated private static func matches(_ query: String, in shelf: [SourceBook]) async throws -> [SourceBook] {
        let terms = query.split(whereSeparator: \.isWhitespace)
        var found: [SourceBook] = []
        for book in shelf {
            try Task.checkCancellation()
            let text = book.title + " " + book.author + " " + book.bookID
            if terms.allSatisfy({ text.localizedStandardContains(String($0)) }) { found.append(book) }
            if found.count == 50 { break }
        }
        return found
    }

    private func publicSearch(_ query: String) async throws -> [SourceBook] {
        var results = try await client.search(query)
        await withTaskGroup(of: (Int, SourceBook?).self) { group in
            for (index, book) in results.prefix(5).enumerated() {
                group.addTask { [self] in (index, try? await details(book)) }
            }
            for await (index, detail) in group {
                if let detail { results[index] = detail }
            }
        }
        try Task.checkCancellation()
        return results
    }

    func details(_ book: SourceBook) async throws -> SourceBook {
        try LibroRecording.requireIdentity(book)
        try Task.checkCancellation()
        if let entry = detailsCache[book.bookID], (0..<600).contains(uptime() - entry.at) { return entry.recording.book }
        let recording = try await client.detail(isbn: book.bookID)
        try Task.checkCancellation()
        detailsCache[book.bookID] = (uptime(), recording)
        if detailsCache.count > 32, let oldest = detailsCache.min(by: { $0.value.at < $1.value.at })?.key {
            detailsCache.removeValue(forKey: oldest)
        }
        return recording.book
    }

    func recommendations(for isbn: String) -> [LibroRecording.Recommendation] {
        detailsCache[isbn]?.recording.recommendations ?? []
    }

    func resolve(_ book: SourceBook) async throws -> SourceAcquisition {
        try LibroRecording.requireIdentity(book)
        let product = try LibroRecording.product(book.bookID)
        if !isSignedIn && !keychainUnavailable { return .external(product, label: "View on Libro.fm") }
        // Signed delivery links belong only to the account-aware queue. The
        // generic recording picker can safely open the official page instead.
        let owned = try await library()
        guard owned.contains(where: { $0.bookID == book.bookID }) else {
            return .external(product, label: "View on Libro.fm")
        }
        return .external(LibroRecording.libraryURL, label: "Open Libro.fm Files")
    }

    func freshPlan(for book: SourceBook) async throws -> (SourceBook, DownloadPlan) {
        try LibroRecording.requireIdentity(book)
        let epoch = session
        let books = try await library(force: true)
        guard let owned = books.first(where: { $0.bookID == book.bookID }) else { throw LibroError.notOwned }
        guard epoch == session else { throw LibroError.changed }
        guard let url = try await authorized({ try await client.delivery(isbn: owned.bookID, access: $0) }) else {
            throw LibroError.files
        }
        guard epoch == session else { throw LibroError.changed }
        return (owned, try LibroDelivery.plan(url: url, book: owned))
    }

    func connectDownloads(_ downloads: DownloadStore, store: LibraryStore) {
        self.downloads = downloads
        self.libraryStore = store
    }

    func accountView(catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(LibroAccountView(provider: self, catalog: catalog, store: store))
    }

    func offerView(book: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(LibroOfferView(provider: self, catalog: catalog, store: store, book: book, targetBookID: targetBookID)
            .id(book.id + "|" + (targetBookID ?? "")))
    }
}
