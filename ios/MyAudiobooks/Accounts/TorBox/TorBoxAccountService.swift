import Foundation
import Observation

enum TorrentProviderChoice: String {
    case native, torBox
}

@MainActor @Observable
final class TorBoxAccountService {
    private(set) var isSignedIn = false
    private(set) var accountScope: UUID?
    private(set) var torrentProvider: TorrentProviderChoice?
    var onAccountChanged: (() -> Void)?
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let secrets: any AccountSecretStore
    @ObservationIgnored private let api: any TorBoxServing
    @ObservationIgnored private var secret: TorBoxSecret?
    @ObservationIgnored private var generation = UUID()
    private static let key = "torbox.api.v1"
    private static let providerKey = "torrent.provider.v1"
    private struct StoredCredential: Codable {
        let apiKey: String
        let scope: UUID
    }

    init(secrets: any AccountSecretStore, defaults: UserDefaults, api: any TorBoxServing) {
        self.secrets = secrets; self.api = api; self.defaults = defaults
        torrentProvider = defaults.string(forKey: Self.providerKey).flatMap(TorrentProviderChoice.init(rawValue:))
        // One Keychain record binds key + scope atomically; an interrupted replacement
        // cannot accidentally authorize an old account's remote transfer IDs with a new key.
        if let data = try? secrets.read(account: Self.key),
           let stored = try? JSONDecoder().decode(StoredCredential.self, from: data),
           let token = try? TorBoxSecret(stored.apiKey) {
            secret = token; isSignedIn = true; accountScope = stored.scope
        }
    }
    func chooseProvider(_ provider: TorrentProviderChoice) {
        guard provider != .torBox || isSignedIn else { return }
        torrentProvider = provider
        defaults.set(provider.rawValue, forKey: Self.providerKey)
    }
    func signIn(apiKey: String) async throws {
        let token = try TorBoxSecret(apiKey.trimmingCharacters(in: .whitespacesAndNewlines))
        let request = UUID(); generation = request
        try await api.verify(secret: token)
        guard generation == request else { throw TorBoxError.staleAccount }
        let changed = secret != token
        let scope = changed ? UUID() : (accountScope ?? UUID())
        do { try secrets.write(JSONEncoder().encode(StoredCredential(apiKey: token.value, scope: scope)), account: Self.key) }
        catch { throw TorBoxError.storage }
        secret = token; accountScope = scope; isSignedIn = true
        chooseProvider(.torBox)
        generation = UUID()
        if changed { onAccountChanged?() }
    }
    func signOut() throws {
        do { try secrets.remove(account: Self.key) } catch { throw TorBoxError.storage }
        generation = UUID(); secret = nil; accountScope = nil; isSignedIn = false
        chooseProvider(.native)
        onAccountChanged?()
    }
    func create(magnet: String) async throws -> TorBoxRemoteReference {
        let hash = try Self.infoHash(magnet)
        let (token, scope, request) = try credentials()
        let id = try await api.create(magnet: magnet, secret: token)
        try current(request)
        return TorBoxRemoteReference(accountScope: scope, remoteID: id, infoHash: hash)
    }
    func status(reference: TorBoxRemoteReference) async throws -> TorBoxStatus {
        let (token, scope, request) = try credentials()
        guard scope == reference.accountScope else { throw TorBoxError.staleAccount }
        let result = try await api.status(remoteID: reference.remoteID, secret: token)
        try current(request); return result
    }
    func download(reference: TorBoxRemoteReference, fileID: Int64) async throws -> TorBoxDownloadLink {
        let (token, scope, request) = try credentials()
        guard scope == reference.accountScope else { throw TorBoxError.staleAccount }
        let result = try await api.download(remoteID: reference.remoteID, fileID: fileID, secret: token)
        try current(request); return result
    }
    private func credentials() throws -> (TorBoxSecret, UUID, UUID) {
        guard let secret, let accountScope else { throw TorBoxError.notSignedIn }
        return (secret, accountScope, generation)
    }
    private func current(_ request: UUID) throws {
        guard request == generation else { throw TorBoxError.staleAccount }
    }
    nonisolated static func infoHash(_ magnet: String) throws -> String {
        guard magnet.utf8.count <= 32_768, !magnet.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }),
              let parts = URLComponents(string: magnet), parts.scheme?.lowercased() == "magnet",
              let xt = parts.queryItems?.first(where: { $0.name == "xt" })?.value,
              xt.lowercased().hasPrefix("urn:btih:") else { throw TorBoxError.invalidInput }
        let hash = String(xt.dropFirst(9)).lowercased()
        if hash.utf8.count == 40, hash.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) { return hash }
        guard hash.utf8.count == 32 else { throw TorBoxError.invalidInput }
        let alphabet = Array("abcdefghijklmnopqrstuvwxyz234567".utf8)
        var accumulator: UInt32 = 0, bitCount = 0, bytes = Data()
        for character in hash.utf8 {
            guard let value = alphabet.firstIndex(of: character) else { throw TorBoxError.invalidInput }
            accumulator = (accumulator << 5) | UInt32(value); bitCount += 5
            if bitCount >= 8 {
                bitCount -= 8; bytes.append(UInt8((accumulator >> bitCount) & 255))
                accumulator &= (1 << bitCount) - 1
            }
        }
        guard bytes.count == 20 else { throw TorBoxError.invalidInput }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }
}
