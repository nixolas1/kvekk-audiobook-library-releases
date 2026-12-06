import Foundation
import Observation

@MainActor @Observable final class LibbyAccountService {
    private(set) var loans: [LibbyLoan] = []
    private(set) var isConnected = false
    private(set) var isBusy = false
    private(set) var errorMessage: String?
    private(set) var accountGeneration = UUID()
    @ObservationIgnored private let client: LibbyClient
    @ObservationIgnored private let secrets: any AccountSecretStore
    @ObservationIgnored private var identity: LibbyDeviceIdentity?
    @ObservationIgnored private var operation = UUID()
    init(client: LibbyClient = LibbyClient(), secrets: any AccountSecretStore = KeychainAccountSecretStore()) {
        self.client = client; self.secrets = secrets
        do {
            if let saved = try secrets.read(account: "libby.device.v1") {
                let decoded = try JSONDecoder().decode(LibbyDeviceIdentity.self, from: saved)
                guard !decoded.identity.isEmpty, !decoded.chip.isEmpty else { throw LibbyError.invalidResponse }
                identity = decoded; isConnected = true
            }
        } catch { errorMessage = "The saved Libby connection could not be opened. Reconnect Libby; saved audio was kept." }
    }
    func pair(code: String) async {
        let token = UUID(); operation = token; isBusy = true; errorMessage = nil
        defer { if operation == token { isBusy = false } }
        do {
            let result = try await client.pair(code: code)
            try Task.checkCancellation(); guard operation == token else { return }
            try secrets.write(try JSONEncoder().encode(result.0), account: "libby.device.v1")
            identity = result.0; loans = result.1; isConnected = true; accountGeneration = UUID()
        } catch is CancellationError { }
        catch { if operation == token { errorMessage = (error as? LibbyError)?.localizedDescription ?? "Libby could not complete the request. Try again." } }
    }
    func refresh() async {
        guard let identity else { errorMessage = LibbyError.notConnected.localizedDescription; return }
        let account = accountGeneration, token = UUID(); operation = token; isBusy = true; errorMessage = nil
        defer { if operation == token { isBusy = false } }
        do {
            let found = try await client.loans(identity: identity)
            try Task.checkCancellation(); guard operation == token, accountGeneration == account else { return }
            loans = found
        } catch is CancellationError { }
        catch { if operation == token, accountGeneration == account { errorMessage = (error as? LibbyError)?.localizedDescription ?? "Libby could not complete the request. Try again." } }
    }
    func cancelLookup() { operation = UUID(); isBusy = false }
    func disconnect() throws {
        try secrets.remove(account: "libby.device.v1")
        operation = UUID(); accountGeneration = UUID(); identity = nil; loans = []; isConnected = false; isBusy = false; errorMessage = nil
    }
    func authorizedIdentity(for loan: LibbyLoan, generation: UUID, now: Date = Date()) throws -> LibbyDeviceIdentity {
        guard generation == accountGeneration, let identity, isConnected, loans.contains(where: { $0 == loan }) else { throw LibbyError.staleOperation }
        if let due = loan.dueAt, due <= now { throw LibbyError.expiredLoan }
        return identity
    }
}
