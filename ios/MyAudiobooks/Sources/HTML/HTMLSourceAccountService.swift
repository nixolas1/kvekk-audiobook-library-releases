import Foundation
import Observation

@MainActor @Observable final class HTMLSourceAccountService: HTMLSourcePageProvider {
    private struct Envelope: Codable {
        let fingerprint: String
        let cookies: [HTMLSourceCookie]
    }
    private(set) var statuses: [String: HTMLSourceAccountStatus] = [:]
    private(set) var errorMessage: String?
    @ObservationIgnored private let secrets: any AccountSecretStore
    @ObservationIgnored private let transport: any HTMLSourceSessionTransport
    @ObservationIgnored private var envelopes: [String: Envelope] = [:]
    @ObservationIgnored private var generations: [String: UUID] = [:]
    @ObservationIgnored private var attempts: [String: UUID] = [:]
    @ObservationIgnored private var attemptFingerprints: [String: String] = [:]
    @ObservationIgnored private var checked: [String: Date] = [:]
    @ObservationIgnored private var revoked = Set<String>()
    init(secrets: any AccountSecretStore, transport: any HTMLSourceSessionTransport = URLSessionHTMLSourceTransport()) {
        self.secrets = secrets; self.transport = transport
    }
    func status(sourceID: String) -> HTMLSourceAccountStatus { statuses[sourceID] ?? .signedOut }
    func beginLogin(package: SourcePackage) throws -> UUID {
        let config = try HTMLSourceAccountConfiguration(package: package)
        _ = try load(config)
        let token = UUID(); generations[package.id] = token; attempts[package.id] = token; attemptFingerprints[package.id] = config.fingerprint; errorMessage = nil
        // A fresh ephemeral web view never receives previous cookies. Cancelled replacement
        // leaves the independently verified envelope intact; no passwords enter this service.
        return token
    }
    func cancelLogin(sourceID: String, attempt: UUID) {
        guard attempts[sourceID] == attempt else { return }
        attempts[sourceID] = nil; attemptFingerprints[sourceID] = nil; generations[sourceID] = UUID()
        if statuses[sourceID] == .checking { statuses[sourceID] = envelopes[sourceID] == nil ? .signedOut : .saved }
    }
    func verifyLogin(package: SourcePackage, cookies: [HTTPCookie], attempt: UUID) async throws {
        let config = try HTMLSourceAccountConfiguration(package: package)
        guard attempts[package.id] == attempt, generations[package.id] == attempt, attemptFingerprints[package.id] == config.fingerprint else { throw HTMLSourceSessionError.stale }
        guard cookies.count <= 256 else { throw HTMLSourceSessionError.invalid }
        let accepted = cookies.compactMap { HTMLSourceCookie($0, allowedHosts: config.cookieHosts) }
        guard !accepted.isEmpty, accepted.count <= 64 else { throw HTMLSourceSessionError.notVerified }
        let prior = status(sourceID: package.id); statuses[package.id] = .checking
        do {
            let page = try await transport.get(config.verifyURL, hosts: config.hosts, cookieHosts: config.cookieHosts, cookies: accepted)
            guard attempts[package.id] == attempt, generations[package.id] == attempt, attemptFingerprints[package.id] == config.fingerprint else { throw HTMLSourceSessionError.stale }
            try validate(page, config: config)
            guard try HTMLSourceRuntime.verify(page: page, configurationRaw: package.raw["authentication"]) == .authenticated else {
                throw HTMLSourceSessionError.notVerified
            }
            let valid = page.cookies.filter { $0.isValid(hosts: config.cookieHosts, now: Date()) }
            guard !valid.isEmpty, valid.count <= 64 else { throw HTMLSourceSessionError.notVerified }
            let envelope = Envelope(fingerprint: config.fingerprint, cookies: valid)
            try persist(envelope, sourceID: package.id)
            revoked.remove(package.id)
            envelopes[package.id] = envelope; checked[package.id] = Date(); statuses[package.id] = .signedIn
            attempts[package.id] = nil; attemptFingerprints[package.id] = nil; errorMessage = nil
        } catch {
            if generations[package.id] == attempt { statuses[package.id] = prior; errorMessage = safe(error).localizedDescription }
            throw safe(error)
        }
    }
    func logout(package: SourcePackage) throws { try logout(sourceID: package.id) }
    func logout(sourceID: String) throws {
        generations[sourceID] = UUID(); attempts[sourceID] = nil; attemptFingerprints[sourceID] = nil
        // Anonymous evidence or explicit logout revokes in-memory authority even if
        // Keychain deletion fails. Do not reload the retained envelope in this process.
        revoked.insert(sourceID); envelopes[sourceID] = nil; checked[sourceID] = nil; statuses[sourceID] = .signedOut
        do { try secrets.remove(account: key(sourceID)) }
        catch { errorMessage = HTMLSourceSessionError.storage.localizedDescription; throw HTMLSourceSessionError.storage }
        errorMessage = nil
    }
    func revalidate(package: SourcePackage) async throws {
        let config = try HTMLSourceAccountConfiguration(package: package)
        guard let stored = try load(config) else { return }
        let token = generation(package.id)
        do {
            let page = try await transport.get(config.verifyURL, hosts: config.hosts, cookieHosts: config.cookieHosts, cookies: stored.cookies)
            guard generations[package.id] == token else { throw HTMLSourceSessionError.stale }
            try validate(page, config: config)
            let result = try HTMLSourceRuntime.verify(page: page, configurationRaw: package.raw["authentication"])
            if result == .anonymous { try logout(sourceID: package.id); return }
            guard result == .authenticated else { statuses[package.id] = .saved; throw HTMLSourceSessionError.notVerified }
            let valid = page.cookies.filter { $0.isValid(hosts: config.cookieHosts, now: Date()) }
            guard !valid.isEmpty else { try logout(sourceID: package.id); return }
            let updated = Envelope(fingerprint: config.fingerprint, cookies: valid)
            try persist(updated, sourceID: package.id)
            envelopes[package.id] = updated; checked[package.id] = Date(); statuses[package.id] = .signedIn; errorMessage = nil
        } catch {
            if generations[package.id] == token { statuses[package.id] = .saved; errorMessage = safe(error).localizedDescription }
            throw safe(error)
        }
    }
    func page(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage {
        let auth = package.raw["authentication"]
        guard auth["type"].text == "html-form" else {
            return try await transport.get(url, hosts: package.hosts, cookieHosts: [], cookies: [])
        }
        let config = try HTMLSourceAccountConfiguration(package: package)
        _ = try load(config)
        let token = generation(package.id)
        if envelopes[package.id] != nil, Date().timeIntervalSince(checked[package.id] ?? .distantPast) >= config.recheckSeconds {
            do { try await revalidate(package: package) }
            catch is CancellationError { throw CancellationError() }
            catch HTMLSourceSessionError.stale { throw HTMLSourceSessionError.stale }
            catch { /* Optional sign-in never blocks public search; retain the scoped candidate without claiming authentication. */ }
        }
        guard generations[package.id] == token else {
            // Anonymous verification invalidates a dead session; use a new guarded anonymous request.
            guard envelopes[package.id] == nil, attempts[package.id] == nil else { throw HTMLSourceSessionError.stale }
            return try await anonymousPage(url, package: package)
        }
        let requestCookies = envelopes[package.id]?.cookies ?? []
        var page = try await transport.get(url, hosts: config.hosts, cookieHosts: config.cookieHosts, cookies: requestCookies)
        if !requestCookies.isEmpty { page.requestHadCookies = true }
        guard generations[package.id] == token else { throw HTMLSourceSessionError.stale }
        try validate(page, config: config)
        if envelopes[package.id] != nil {
            let valid = page.cookies.filter { $0.isValid(hosts: config.cookieHosts, now: Date()) }
            guard !valid.isEmpty else { try logout(sourceID: package.id); return page }
            let updated = Envelope(fingerprint: config.fingerprint, cookies: valid)
            try persist(updated, sourceID: package.id); envelopes[package.id] = updated
        }
        return page
    }
    private func anonymousPage(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage {
        let token = generation(package.id)
        let page = try await transport.get(url, hosts: package.hosts, cookieHosts: [], cookies: [])
        guard generations[package.id] == token else { throw HTMLSourceSessionError.stale }; return page
    }
    private func load(_ config: HTMLSourceAccountConfiguration) throws -> Envelope? {
        guard !revoked.contains(config.sourceID) else { statuses[config.sourceID] = .signedOut; return nil }
        if let envelope = envelopes[config.sourceID], envelope.fingerprint == config.fingerprint,
           envelope.cookies.allSatisfy({ $0.isValid(hosts: config.cookieHosts, now: Date()) }) { return envelope }
        let data: Data?
        do { data = try secrets.read(account: key(config.sourceID)) } catch { throw HTMLSourceSessionError.storage }
        guard let data else { statuses[config.sourceID] = .signedOut; envelopes[config.sourceID] = nil; return nil }
        guard data.count <= 128 * 1024, let envelope = try? JSONDecoder().decode(Envelope.self, from: data),
              envelope.fingerprint == config.fingerprint, !envelope.cookies.isEmpty, envelope.cookies.count <= 64,
              envelope.cookies.allSatisfy({ $0.isValid(hosts: config.cookieHosts, now: Date()) }) else {
            try logout(sourceID: config.sourceID); return nil
        }
        envelopes[config.sourceID] = envelope; statuses[config.sourceID] = .saved
        return envelope
    }
    private func validate(_ page: HTMLSourcePage, config: HTMLSourceAccountConfiguration) throws {
        _ = try SourceURLPolicy.validate(page.finalURL, hosts: config.hosts)
        guard page.body.count <= URLSessionHTMLSourceTransport.maximumBytes, page.cookies.count <= 64 else { throw HTMLSourceSessionError.invalid }
    }
    private func persist(_ envelope: Envelope, sourceID: String) throws {
        do {
            let data = try JSONEncoder().encode(envelope)
            guard data.count <= 128 * 1024 else { throw HTMLSourceSessionError.invalid }
            try secrets.write(data, account: key(sourceID))
        } catch { throw HTMLSourceSessionError.storage }
    }
    private func generation(_ id: String) -> UUID {
        if let value = generations[id] { return value }; let value = UUID(); generations[id] = value; return value
    }
    private func key(_ id: String) -> String { "html." + id + ".session.v1" }
    private func safe(_ error: Error) -> Error {
        if error is CancellationError { return CancellationError() }
        return (error as? HTMLSourceSessionError) ?? HTMLSourceSessionError.notVerified
    }
}
