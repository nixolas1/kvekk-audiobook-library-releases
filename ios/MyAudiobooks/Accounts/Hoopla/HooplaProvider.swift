import Foundation
import Observation
import SwiftUI

struct HooplaConfirmation: Identifiable, Sendable {
    let id = UUID()
    let action: HooplaAction
    let cardName: String
    fileprivate let offer: HooplaOffer
    var title: String { offer.book.title }
    var titleID: String { offer.id }

    fileprivate init(action: HooplaAction, cardName: String, offer: HooplaOffer) {
        self.action = action
        self.cardName = cardName
        self.offer = offer
    }
}

@MainActor @Observable final class HooplaProvider: NativeSourceProvider {
    let id = "hoopla"
    let name = "Hoopla"
    let summary = "Borrow audiobooks with your library card and listen in Hoopla."
    let hosts: Set<String> = [HooplaID.gateway, "www.hoopladigital.com", "marvel-b1-cdn.bc0a.com"]
    private static let secretKey = "hoopla.account.v1"
    private let client: HooplaClient
    private let secrets: any AccountSecretStore
    private var session: HooplaSession?
    @ObservationIgnored private var genreCache: (Date, [SourceTopicReference])?
    private var refreshID: UUID?
    private(set) var scope = UUID()
    private(set) var shelf: HooplaShelf?
    private(set) var storageError: HooplaError?
    private(set) var isSigningIn = false
    private(set) var isMutating = false
    private var submitted = false

    var isRefreshing: Bool { refreshID != nil }
    var isBusy: Bool { isSigningIn || isMutating || isRefreshing }
    var patrons: [HooplaPatron] { session?.patrons ?? [] }
    var patron: HooplaPatron? { session?.patron }

    convenience init(defaults: UserDefaults, secrets: any AccountSecretStore) {
        self.init(defaults: defaults, secrets: secrets, client: HooplaClient())
    }

    init(defaults: UserDefaults, secrets: any AccountSecretStore, client: HooplaClient) {
        self.secrets = secrets
        self.client = client
        // The injected secret store already owns the installation namespace.
        // No connection, card selection, loan data or credentials go to defaults.
        do {
            if let data = try secrets.read(account: Self.secretKey) {
                let stored = try JSONDecoder().decode(HooplaSession.self, from: data)
                guard stored.isValid else { throw HooplaError.storage }
                session = stored
            }
        } catch { storageError = .storage }
    }

    func search(_ query: String) async throws -> [SourceBook] {
        try await client.search(query)
    }

    func details(_ book: SourceBook) async throws -> SourceBook {
        guard book.sourceID == id else { throw HooplaError.invalidTitle }
        return try await client.detail(book.bookID)
    }

    func topics(force: Bool) async throws -> [SourceTopicReference] {
        if !force, let (date, genres) = genreCache, Date().timeIntervalSince(date) < 600 { return genres }
        let genres = try await client.genres()
        try Task.checkCancellation()
        genreCache = (Date(), genres)
        return genres
    }

    func books(topic: SourceTopicReference) async throws -> [SourceBook] {
        guard topic.sourceID == id, HooplaID.valid(topic.value) else { throw HooplaError.response }
        return try await client.search(topic.value, genre: true)
    }

    func browse(_ topic: String) async throws -> [SourceBook] {
        let name = topic.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return [] }
        let genres = try await topics(force: false)
        if let genre = genres.first(where: { $0.value == name || $0.label.localizedCaseInsensitiveCompare(name) == .orderedSame }) {
            return try await books(topic: genre)
        }
        return try await search(name)
    }

    func resolve(_ book: SourceBook) async throws -> SourceAcquisition {
        guard book.sourceID == id, let url = HooplaID.product(book.bookID) else { throw HooplaError.invalidTitle }
        // The documented delivery contract is Widevine DASH. There is no established
        // iOS license or persistable-key agreement for these protected recordings.
        return .external(url, label: "Open in Hoopla")
    }

    func accountView(catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(HooplaAccountView(provider: self))
    }

    func offerView(book: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(HooplaOfferView(provider: self, book: book).id(book.id))
    }

    func cardName(_ card: HooplaPatron) -> String {
        let sameLibrary = patrons.filter { $0.library == card.library }
        guard sameLibrary.count > 1, let index = sameLibrary.firstIndex(of: card) else { return card.library }
        return "\(card.library) · Card \(index + 1)"
    }

    private func persist(_ next: HooplaSession, newScope: UUID = UUID()) throws {
        guard next.isValid else { throw HooplaError.response }
        do { try secrets.write(try JSONEncoder().encode(next), account: Self.secretKey) }
        catch { throw HooplaError.storage }
        session = next
        storageError = nil
        invalidate(newScope)
    }

    private func invalidate(_ next: UUID = UUID()) {
        scope = next
        shelf = nil
        refreshID = nil
    }

    func sceneBecameActive() {
        // Only visible account/recording views reload after returning from Hoopla.
        if session != nil, !isMutating, !isSigningIn { invalidate() }
    }

    func signIn(email: String, password: String) async throws {
        guard !isBusy else { throw HooplaError.busy }
        let expected = scope
        isSigningIn = true
        defer { isSigningIn = false }
        let token = try await client.token(email: email, password: password)
        try check(expected)
        let next = try await client.profile(token: token)
        try check(expected)
        try persist(next)
    }

    func selectPatron(_ id: String) throws {
        guard !submitted, !isSigningIn else { throw HooplaError.busy }
        guard var next = session, next.patrons.contains(where: { $0.id == id }) else { throw HooplaError.changed }
        guard next.patronID != id else { return }
        next.patronID = id
        try persist(next)
    }

    func disconnect() throws {
        guard !submitted else { throw HooplaError.busy }
        do { try secrets.remove(account: Self.secretKey) }
        catch { throw HooplaError.storage }
        session = nil
        storageError = nil
        invalidate()
    }

    private func check(_ expected: UUID) throws {
        try Task.checkCancellation()
        guard expected == scope else { throw HooplaError.changed }
    }

    func refresh(reloadCards: Bool = false) async throws {
        guard var current = session else { throw HooplaError.signIn }
        guard !isMutating, !isSigningIn else { throw HooplaError.busy }
        let expected = scope
        let request = UUID()
        refreshID = request
        defer { if refreshID == request { refreshID = nil } }
        do {
            var resultScope = expected
            if reloadCards {
                var profile = try await client.profile(token: current.token)
                try check(expected)
                guard refreshID == request else { throw CancellationError() }
                // A reordered list must never move the listener to the first card.
                guard profile.userID == current.userID, let selected = current.patron,
                      profile.patrons.contains(selected) else { throw HooplaError.changed }
                if profile.patrons != current.patrons {
                    profile.patronID = selected.id
                    current = profile
                    resultScope = UUID()
                }
            }
            let result = try await client.shelf(session: current, scope: resultScope)
            try check(expected)
            guard refreshID == request else { throw CancellationError() }
            if resultScope != expected { try persist(current, newScope: resultScope) }
            shelf = result
        } catch {
            if refreshID == request, scope == expected, !Task.isCancelled { shelf = nil }
            throw error
        }
    }

    func offer(for book: SourceBook) async throws -> HooplaOffer {
        guard book.sourceID == id else { throw HooplaError.invalidTitle }
        guard let session else { throw HooplaError.signIn }
        let expected = scope
        let result = try await client.offer(book.bookID, session: session, scope: expected)
        try check(expected)
        return result
    }

    func confirmation(for action: HooplaAction, offer: HooplaOffer) throws -> HooplaConfirmation {
        guard !isBusy else { throw HooplaError.busy }
        guard let patron, offer.scope == scope, offer.book.sourceID == id,
              HooplaID.product(offer.id) != nil,
              offer.allows(action, patronID: patron.id, allowance: shelf?.allowance ?? HooplaAllowance(), now: Date())
        else { throw HooplaError.changed }
        return HooplaConfirmation(action: action, cardName: cardName(patron), offer: offer)
    }

    /// Only the explicit confirmation button calls this. Re-read account ownership,
    /// current card limits and the exact recording before issuing a single write.
    func confirm(_ confirmation: HooplaConfirmation) async throws {
        let offer = confirmation.offer
        let action = confirmation.action
        _ = try self.confirmation(for: action, offer: offer)
        guard let session else { throw HooplaError.signIn }
        isMutating = true
        defer {
            submitted = false
            isMutating = false
            if scope == offer.scope { invalidate() }
        }
        let profile = try await client.profile(token: session.token)
        try check(offer.scope)
        guard profile.userID == session.userID, let selected = session.patron, profile.patrons.contains(selected) else {
            throw HooplaError.changed
        }
        let before = try await client.shelf(session: session, scope: offer.scope)
        try check(offer.scope)
        let fresh = try await client.offer(offer.id, session: session, scope: offer.scope)
        try check(offer.scope)
        let previous = before.loans.first { $0.id == offer.id }
        guard fresh.book.title == offer.book.title, fresh.access == offer.access,
              fresh.allows(action, patronID: session.patronID, allowance: before.allowance, now: Date()),
              action == .borrow ? previous == nil : previous?.access == fresh.access
        else { throw HooplaError.changed }

        submitted = true
        do {
            try await client.submit(confirmation, session: session)
            let next = UUID()
            let after = try await client.shelf(session: session, scope: next)
            let verified = try await client.offer(offer.id, session: session, scope: next)
            try check(offer.scope)
            let current = after.loans.first { $0.id == offer.id }
            switch (action, verified.access) {
            case (.borrow, .borrowed(let loan)):
                guard current?.access == verified.access, loan.dueAt > Date() else { throw HooplaError.unconfirmed }
            case (.renew, .borrowed(let loan)):
                guard case .borrowed(let old) = offer.access, current?.access == verified.access,
                      loan.dueAt > old.dueAt else { throw HooplaError.unconfirmed }
            case (.returnLoan, .unknown), (.returnLoan, .borrowable):
                guard current == nil else { throw HooplaError.unconfirmed }
            default: throw HooplaError.unconfirmed
            }
            scope = next
            shelf = after
        } catch {
            // A lost response may follow a successful charge against the patron's quota.
            // Never infer success from HTTP status or automatically repeat the request.
            throw HooplaError.unconfirmed
        }
    }
}
