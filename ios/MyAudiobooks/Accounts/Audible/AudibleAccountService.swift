import Foundation
import Observation

@MainActor @Observable
final class AudibleAccountService {
    private(set) var market: AudibleMarket
    private(set) var isSignedIn = false
    private(set) var isWorking = false
    private(set) var loginAttempt: AudibleLoginAttempt?
    private(set) var library: [AudibleLibraryItem] = []
    private(set) var errorMessage: String?
    private(set) var notice: String?
    private(set) var lastLegacyDiagnostic: AudibleLegacyDiagnostic?
    private(set) var lastLicenseDiagnostic: AudibleLicenseDiagnostic?
    var onAccountChanged: (() -> Void)?
    var onLibrarySnapshot: ((AudibleLibrarySnapshot) throws -> Void)?
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let secrets: any AccountSecretStore
    @ObservationIgnored private let api: AudibleAPI
    @ObservationIgnored private let now: () -> Date
    @ObservationIgnored private var credentials: AudibleCredentials?
    private(set) var downloadInfoScope = UUID()
    @ObservationIgnored private var generation = UUID() {
        didSet { downloadInfoCache.removeAll(); downloadInfoScope = UUID() }
    }
    private struct DownloadInfoKey: Hashable {
        let account: UUID
        let market: String
        let asin: String
        let family = "High/Adrm"
    }
    private struct CachedDownloadInfo { let value: AudibleDownloadInfo; let expires: Date }
    @ObservationIgnored private var downloadInfoCache: [DownloadInfoKey: CachedDownloadInfo] = [:]
    @ObservationIgnored private var registrationTask: Task<AudibleCredentials, Error>?
    @ObservationIgnored private var licenseInProgress = false
    @ObservationIgnored private var refreshTask: Task<AudibleCredentials, Error>?

    init(defaults: UserDefaults = .standard, keychainNamespace: String = "personal",
         secretStore: (any AccountSecretStore)? = nil, transport: any AudibleTransport = AudibleURLSessionTransport(),
         now: @escaping () -> Date = Date.init) {
        self.defaults = defaults
        self.secrets = secretStore ?? KeychainAccountSecretStore(namespace: keychainNamespace)
        self.now = now
        api = AudibleAPI(transport: transport, now: now)
        market = AudibleMarket.all.first { $0.id == defaults.string(forKey: "audible.market.v1") } ?? AudibleMarket.all[0]
        do {
            if let data = try secrets.read(account: "audible." + market.id) {
                let value = try JSONDecoder().decode(AudibleCredentials.self, from: data)
                guard value.marketID == market.id else { throw AudibleError.malformedResponse }
                credentials = value; isSignedIn = true
            }
        } catch { errorMessage = "The saved Audible account could not be opened. Its secure record was preserved." }
    }
    func selectMarket(_ value: AudibleMarket) throws {
        guard AudibleMarket.all.contains(value) else { throw AudibleError.unsupportedMarket }
        guard value != market else { return }
        // Decode before changing selection so storage failures leave the current account intact.
        let restored = try secrets.read(account: "audible." + value.id).map { try JSONDecoder().decode(AudibleCredentials.self, from: $0) }
        if let restored, restored.marketID != value.id { throw AudibleError.malformedResponse }
        generation = UUID(); refreshTask?.cancel(); refreshTask = nil
        registrationTask?.cancel(); registrationTask = nil
        loginAttempt = nil; isWorking = false
        market = value; credentials = restored; isSignedIn = restored != nil; library = []
        errorMessage = nil; notice = nil; lastLicenseDiagnostic = nil; lastLegacyDiagnostic = nil
        defaults.set(value.id, forKey: "audible.market.v1")
        onAccountChanged?()
    }
    @discardableResult
    func beginLogin() throws -> AudibleLoginAttempt {
        guard !isWorking else { throw AudibleError.staleOperation }
        let attempt = try AudibleProtocol.begin(market: market, now: now())
        generation = UUID(); refreshTask?.cancel(); refreshTask = nil
        loginAttempt = attempt; errorMessage = nil; notice = nil; lastLicenseDiagnostic = nil; lastLegacyDiagnostic = nil
        return attempt
    }
    func cancelLogin() {
        guard loginAttempt != nil || registrationTask != nil else { return }
        loginAttempt = nil
        registrationTask?.cancel(); registrationTask = nil
        generation = UUID(); isWorking = false
    }

    func completeLogin(callbackURL: URL, attemptID: UUID) async throws {
        guard let attempt = loginAttempt, attempt.id == attemptID else { throw AudibleError.noPendingLogin }
        loginAttempt = nil // Consume before parsing/network, including invalid or failed returns.
        guard now().timeIntervalSince(attempt.createdAt) >= 0, now().timeIntervalSince(attempt.createdAt) <= 600 else { throw AudibleError.loginExpired }
        let code = try AudibleProtocol.callbackCode(callbackURL, attempt: attempt)
        let token = generation
        isWorking = true
        defer { if generation == token { isWorking = false; registrationTask = nil } }
        do {
            let task = Task { try await api.register(attempt, code: code) }
            registrationTask = task
            let result = try await task.value
            guard generation == token, market == attempt.market else { throw AudibleError.staleOperation }
            try secrets.write(try JSONEncoder().encode(result), account: "audible." + market.id)
            // Old registration remains usable until the replacement is fully validated and durably stored.
            credentials = result; isSignedIn = true; library = []; errorMessage = nil
            registrationTask = nil
            generation = UUID(); refreshTask?.cancel(); refreshTask = nil; isWorking = false
            onAccountChanged?()
            notice = "Signed in. Refresh your Audible library to choose a book."
        } catch {
            if generation == token { errorMessage = safeMessage(error) }
            throw error
        }
    }
    func refreshLibrary() async throws {
        guard !isWorking else { throw AudibleError.staleOperation }
        let token = generation, selectedMarket = market
        isWorking = true
        defer { if token == generation { isWorking = false } }
        do {
            let current = try await freshCredentials()
            guard token == generation, selectedMarket == market else { throw AudibleError.staleOperation }
            let snapshot = try await api.library(current, market: selectedMarket)
            guard token == generation else { throw AudibleError.staleOperation }
            try onLibrarySnapshot?(snapshot)
            library = snapshot.items; errorMessage = nil
            notice = onLibrarySnapshot == nil ? nil : "Audible books synced to your Library."
        } catch { if token == generation { errorMessage = safeMessage(error) }; throw error }
    }
    func downloadLicense(asin: String, marketID: String) async throws -> AudibleLicenseOutcome {
        guard market.id == marketID else { throw AudibleError.unsupportedMarket }
        guard !licenseInProgress else { throw AudibleError.staleOperation }
        licenseInProgress = true
        lastLegacyDiagnostic = nil
        defer { licenseInProgress = false }
        let token = generation, selectedMarket = market
        let current = try await freshCredentials()
        func validate() throws {
            guard token == generation, selectedMarket == market else { throw AudibleError.staleOperation }
        }
        try validate()
        let cooldownKey = "audible.aax-cooldown.v1." + selectedMarket.id
        // Optional throttle state may be unreadable without invalidating registration.
        var cooldown = (try? secrets.read(account: cooldownKey)).flatMap { try? JSONDecoder().decode(AudibleAAXCooldown.self, from: $0) }
        if cooldown?.applies(serial: current.deviceSerial, now: now()) != true { cooldown = nil }
        var unavailableLegacy: AudibleLicenseOutcome?
        if let cooldown {
            let legacy = try await api.legacyAAX(asin: asin, credentials: current, market: selectedMarket, validate: validate, onDiagnostic: { self.lastLegacyDiagnostic = $0 })
            try validate()
            if case .ready = legacy { return legacy }
            if cooldown.deniedASINs.contains(asin) { return legacy }
            unavailableLegacy = legacy
        }
        let result = try await api.license(asin: asin, credentials: current, market: selectedMarket)
        try validate()
        lastLicenseDiagnostic = result.diagnostic
        if case .denied(.throttled) = result.outcome {
            var updated = cooldown ?? AudibleAAXCooldown(serial: current.deviceSerial, until: now().addingTimeInterval(3600), deniedASINs: [])
            updated.record(asin)
            // Persist before any fallback; storage failure must not silently bypass the throttle.
            try secrets.write(try JSONEncoder().encode(updated), account: cooldownKey)
            if let unavailableLegacy { return unavailableLegacy }
            return try await api.legacyAAX(asin: asin, credentials: current, market: selectedMarket, validate: validate, onDiagnostic: { self.lastLegacyDiagnostic = $0 })
        }
        return result.outcome
    }

    /// Explicit alternate acquisition after an already observed throttle, including across app upgrades.
    func downloadAlternateAAX(asin: String, marketID: String) async throws -> AudibleLicenseOutcome {
        guard market.id == marketID else { throw AudibleError.unsupportedMarket }
        guard !licenseInProgress else { throw AudibleError.staleOperation }
        licenseInProgress = true
        lastLegacyDiagnostic = nil
        defer { licenseInProgress = false }
        let token = generation, selectedMarket = market
        let current = try await freshCredentials()
        func validate() throws {
            guard token == generation, selectedMarket == market else { throw AudibleError.staleOperation }
        }
        try validate()
        let key = "audible.aax-cooldown.v1." + selectedMarket.id
        var cooldown = (try? secrets.read(account: key)).flatMap { try? JSONDecoder().decode(AudibleAAXCooldown.self, from: $0) }
        if cooldown?.applies(serial: current.deviceSerial, now: now()) != true {
            cooldown = AudibleAAXCooldown(serial: current.deviceSerial, until: now().addingTimeInterval(3600), deniedASINs: [])
        }
        cooldown!.record(asin)
        try secrets.write(try JSONEncoder().encode(cooldown!), account: key)
        return try await api.legacyAAX(asin: asin, credentials: current, market: selectedMarket, validate: validate, onDiagnostic: { self.lastLegacyDiagnostic = $0 })
    }
    /// Installation-memory cache is scoped to the current account, market and exact recording.
    func downloadInfo(asin: String, marketID: String, refresh: Bool = false) async throws -> AudibleDownloadInfo {
        try Task.checkCancellation()
        guard market.id == marketID else { throw AudibleError.unsupportedMarket }
        guard isSignedIn, credentials != nil else { throw AudibleError.noAccount }
        guard asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil else { throw AudibleError.malformedResponse }
        let token = generation, selectedMarket = market
        let key = DownloadInfoKey(account: token, market: marketID, asin: asin)
        if !refresh, let cached = downloadInfoCache[key], cached.expires > now() { return cached.value }
        let current = try await freshCredentials()
        try Task.checkCancellation()
        guard token == generation, selectedMarket == market else { throw AudibleError.staleOperation }
        let result = try await api.downloadInfo(asin: asin, credentials: current, market: selectedMarket)
        try Task.checkCancellation()
        guard token == generation, selectedMarket == market else { throw AudibleError.staleOperation }
        if downloadInfoCache.count >= 64, let oldest = downloadInfoCache.min(by: { $0.value.expires < $1.value.expires })?.key {
            downloadInfoCache.removeValue(forKey: oldest)
        }
        downloadInfoCache[key] = CachedDownloadInfo(value: result, expires: now().addingTimeInterval(result.estimatedSourceBytes == nil ? 60 : 600))
        return result
    }
    func chapters(asin: String, marketID: String) async throws -> [AudibleChapter] {
        guard market.id == marketID else { throw AudibleError.unsupportedMarket }
        let token = generation, selectedMarket = market
        let current = try await freshCredentials()
        guard token == generation, selectedMarket == market else { throw AudibleError.staleOperation }
        let result = try await api.chapters(asin: asin, credentials: current, market: selectedMarket)
        guard token == generation else { throw AudibleError.staleOperation }
        return result
    }
    func signOut() async throws {
        let old = credentials, oldMarket = market
        // Local removal is independent of networking. Imported books and download history are untouched.
        try secrets.remove(account: "audible." + oldMarket.id)
        try? secrets.remove(account: "audible.aax-cooldown.v1." + oldMarket.id)
        generation = UUID(); refreshTask?.cancel(); refreshTask = nil
        registrationTask?.cancel(); registrationTask = nil
        credentials = nil; isSignedIn = false; isWorking = false; loginAttempt = nil; library = []; errorMessage = nil; lastLicenseDiagnostic = nil; lastLegacyDiagnostic = nil
        notice = "Signed out on this iPhone. Books already in your library remain."
        let token = generation
        onAccountChanged?()
        if let old {
            do {
                let usable: AudibleCredentials
                if old.expiresAt > now() { usable = old }
                else { usable = try await api.refresh(old, market: oldMarket) }
                try await api.deregister(usable, market: oldMarket)
            } catch {
                guard token == generation else { return }
                notice = "Signed out locally. Audible could not confirm device deregistration; you can remove it in your Amazon account. Your books remain."
            }
        }
    }
    private func freshCredentials() async throws -> AudibleCredentials {
        guard let current = credentials else { throw AudibleError.noAccount }
        if current.expiresAt.timeIntervalSince(now()) > 60 { return current }
        if let refreshTask {
            let token = generation
            let result = try await refreshTask.value
            guard token == generation else { throw AudibleError.staleOperation }
            return result
        }
        let selectedMarket = market, token = generation
        let task = Task { [self] in
            let result = try await api.refresh(current, market: selectedMarket)
            guard generation == token else { throw AudibleError.staleOperation }
            try secrets.write(try JSONEncoder().encode(result), account: "audible." + selectedMarket.id)
            credentials = result
            return result
        }
        refreshTask = task
        defer { if generation == token { refreshTask = nil } }
        let result = try await task.value
        guard generation == token else { throw AudibleError.staleOperation }
        return result
    }
    private func safeMessage(_ error: Error) -> String {
        if let error = error as? AudibleError { return error.localizedDescription }
        if error is CancellationError { return "The Audible request was cancelled." }
        return "Audible could not be reached. Your saved account and library were preserved."
    }
}
