import Foundation
import XCTest
@testable import MyAudiobooks

/// All credentials and responses are synthetic. The production Keychain and network are never consulted.
final class LibbyParitySecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var data: Data?
    private var rejectWrites = false
    init(_ device: LibbyDeviceIdentity? = nil) throws {
        if let device { data = try JSONEncoder().encode(device) }
    }
    func blockWrites() { lock.withLock { rejectWrites = true } }
    func read(account: String) throws -> Data? {
        guard account == "libby.device.v1" else { throw LibbyError.invalidResponse }
        return lock.withLock { data }
    }
    func write(_ data: Data, account: String) throws {
        guard account == "libby.device.v1" else { throw LibbyError.invalidResponse }
        try lock.withLock {
            guard !rejectWrites else { throw LibbyError.connectionUnreadable }
            self.data = data
        }
    }
    func remove(account: String) throws {
        guard account == "libby.device.v1" else { throw LibbyError.invalidResponse }
        lock.withLock { data = nil }
    }
}

actor LibbyParityTransport: LibbyTransport {
    struct Reply: Sendable {
        let path: String
        let data: Data
        let status: Int
        init(_ path: String, _ payload: String, status: Int = 200) {
            self.path = path; data = Data(payload.utf8); self.status = status
        }
    }
    private var replies: [Reply]
    private(set) var requests: [URLRequest] = []
    private(set) var invalidRequest = false
    init(_ replies: [Reply]) { self.replies = replies }
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int) {
        requests.append(request)
        guard let url = request.url, let host = url.host, url.scheme == "https", allowedHosts == [host],
              !replies.isEmpty, replies.first?.path == url.path else {
            invalidRequest = true
            throw CancellationError()
        }
        let reply = replies.removeFirst()
        return (reply.data, reply.status)
    }
}

private actor LibbyHeldSync: LibbyTransport {
    private var waiting: CheckedContinuation<(Data, Int), Never>?
    private var started: CheckedContinuation<Void, Never>?

    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int) {
        await withCheckedContinuation { continuation in
            waiting = continuation
            started?.resume()
            started = nil
        }
    }
    func waitUntilRequested() async {
        if waiting == nil { await withCheckedContinuation { started = $0 } }
    }
    func finish(_ response: String) {
        waiting?.resume(returning: (Data(response.utf8), 200))
        waiting = nil
    }
}

@MainActor final class LibbyAccountParityTests: XCTestCase {
    private typealias Reply = LibbyParityTransport.Reply
    private let old = LibbyDeviceIdentity(identity: "fixture-token-a", chip: "fixture-chip-a")
    private let first = #"{"cards":[{"cardId":"a","cardName":"Home","library":{"baseKey":"home","preferredKey":"home-alias","name":"Home Library","websiteId":18}}],"loans":[{"cardId":"a","id":"42","title":"Fixture","type":{"id":"audiobook"},"reserveId":"7B8CD109-41EA-4567-AE3E-7E478DD2E140","expireDate":"2099-08-01T12:00:00.000Z"}]}"#
    private let second = #"{"cards":[{"cardId":"b","cardName":"City","advantageKey":"city","library":{"name":"City Library"}}],"loans":[{"cardId":"b","id":"42","title":"Fixture","type":"audiobook"}]}"#

    private func pairing(_ response: String, chip: String = "fixture-chip-b", token: String = "fixture-token-b") -> [Reply] {
        [Reply("/", "version:'9.6.0'"),
         Reply("/chip", #"{"identity":"initial","chip":"\#(chip)"}"#),
         Reply("/chip", #"{"identity":"waiting","chip":"\#(chip)"}"#),
         Reply("/chip/clone/code", #"{"code":"12345678","expiry":4102444800}"#),
         Reply("/chip/clone/code", "temporary", status: 503),
         Reply("/chip/clone/code", #"{"code":"12345678","result":"fulfilled","blessing":"fixture-only"}"#),
         Reply("/chip/clone", #"{"result":"cloned"}"#),
         Reply("/chip", #"{"identity":"\#(token)","chip":"\#(chip)"}"#),
         Reply("/chip/sync", response)]
    }

    func testLegacyAccountPairsAlongsideNewCardAndDisconnectOnlyRemovesOwner() async throws {
        let secrets = try LibbyParitySecrets(old)
        let suite = "LibbyParity-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let transport = LibbyParityTransport(pairing(second) + [Reply("/chip/sync", first)])
        let account = LibbyAccountService(client: LibbyClient(transport: transport, pairingInterval: .zero),
                                          secrets: secrets, preferences: defaults)
        XCTAssertTrue(account.isConnected)
        await account.pair()
        XCTAssertNil(account.errorMessage)
        XCTAssertNil(account.pairingCode)
        XCTAssertEqual(account.accounts.count, 2)
        XCTAssertEqual(Set(account.loans.map(\.id)), ["a:42", "b:42"])
        XCTAssertEqual(Set(LibbyLibrary.selectedLibraries(in: defaults).map(\.key)), ["home", "city"])
        let a = try XCTUnwrap(account.loans.first { $0.cardID == "a" })
        let b = try XCTUnwrap(account.loans.first { $0.cardID == "b" })
        let generation = account.accountGeneration
        XCTAssertEqual(a.reserveID, "7b8cd109-41ea-4567-ae3e-7e478dd2e140")
        XCTAssertEqual(a.websiteID, "18")
        XCTAssertNotNil(a.dueAt)
        XCTAssertTrue(a.matches(try XCTUnwrap(LibbyTitleReference(libraryKey: "home-alias", titleID: "42"))))
        XCTAssertFalse(b.matches(try XCTUnwrap(LibbyTitleReference(libraryKey: "home-alias", titleID: "42"))))
        XCTAssertEqual(try account.authorizedIdentity(for: a, generation: generation), old)
        XCTAssertEqual(try account.authorizedIdentity(for: b, generation: generation).chip, "fixture-chip-b")
        var forged = b
        forged.accountID = a.accountID
        XCTAssertNil(account.accountFingerprint(for: forged))
        XCTAssertThrowsError(try account.authorizedIdentity(for: forged, generation: generation))
        var swapped = a
        swapped.reserveID = UUID().uuidString
        XCTAssertThrowsError(try account.authorizedIdentity(for: swapped, generation: generation))
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.url?.path == "/chip/clone" }.count, 1)
        XCTAssertEqual(requests.filter { $0.url?.path == "/chip/sync" }.map { $0.value(forHTTPHeaderField: "Authorization") },
                       ["Bearer fixture-token-b", "Bearer fixture-token-a"])
        XCTAssertTrue(requests.filter { $0.url?.path == "/chip/clone/code" }.allSatisfy {
            $0.httpMethod == "GET" && $0.url?.query?.contains("role=pointer") == true
        })
        let values = try PropertyListSerialization.data(fromPropertyList: defaults.persistentDomain(forName: suite) ?? [:],
                                                       format: .xml, options: 0)
        for secret in ["fixture-token", "fixture-chip", "12345678", "fixture-only"] {
            XCTAssertNil(values.range(of: Data(secret.utf8)))
            for case let data as Data in (defaults.persistentDomain(forName: suite) ?? [:]).values {
                XCTAssertNil(data.range(of: Data(secret.utf8)))
            }
        }
        let restored = LibbyAccountService(client: LibbyClient(transport: transport), secrets: secrets)
        XCTAssertEqual(restored.accounts.count, 2)
        let fingerprint = try XCTUnwrap(account.accountFingerprint(for: a))
        try account.disconnect(accountID: XCTUnwrap(b.accountID))
        XCTAssertEqual(account.loans, [a])
        XCTAssertEqual(account.accountFingerprint(for: a), fingerprint)
        XCTAssertNil(account.accountFingerprint(for: b))
        XCTAssertThrowsError(try account.authorizedIdentity(for: a, generation: generation))
        XCTAssertEqual(try account.authorizedIdentity(for: a, generation: account.accountGeneration), old)
        XCTAssertEqual(try LibbyAccountStorage(secrets: secrets).read().map(\.device), [old])
        XCTAssertEqual(LibbyDeviceIdentity(identity: "rotated-token", chip: old.chip).fingerprint, fingerprint)
    }

    func testRepairedOverlappingCardKeepsOtherCardAndCannotResurrectAfterDisconnect() async throws {
        let combined = #"{"cards":[{"cardId":"a","advantageKey":"home"},{"cardId":"b","advantageKey":"city"}],"loans":[{"cardId":"a","id":"42","title":"A","type":"audiobook"},{"cardId":"b","id":"42","title":"B","type":"audiobook"}]}"#
        let secrets = try LibbyParitySecrets(old)
        let transport = LibbyParityTransport(pairing(second) + [Reply("/chip/sync", combined), Reply("/chip/sync", combined)])
        let client = LibbyClient(transport: transport, pairingInterval: .zero)
        let account = LibbyAccountService(client: client, secrets: secrets)
        await account.pair()
        XCTAssertEqual(account.cards.count, 2)
        XCTAssertEqual(account.accounts.count, 2)
        let b = try XCTUnwrap(account.loans.first { $0.cardID == "b" })
        XCTAssertEqual(try account.authorizedIdentity(for: b, generation: account.accountGeneration).chip, "fixture-chip-b")
        try account.disconnect(accountID: XCTUnwrap(b.accountID))
        let restored = LibbyAccountService(client: client, secrets: secrets)
        await restored.refresh()
        XCTAssertEqual(restored.accounts.count, 1)
        XCTAssertEqual(restored.cards.map(\.id), ["a"])
        XCTAssertEqual(restored.loans.map(\.id), ["a:42"])
    }

    func testCompleteOverlapDeduplicatesAndFailedSiblingCannotProvideAnAuthorization() async throws {
        let secrets = try LibbyParitySecrets(old)
        let replies = pairing(first) + [Reply("/chip/sync", first)] + pairing(second, chip: "chip-c", token: "token-c")
            + [Reply("/chip/sync", first), Reply("/chip/sync", second), Reply("/chip/sync", "denied", status: 403)]
        let transport = LibbyParityTransport(replies)
        let account = LibbyAccountService(client: LibbyClient(transport: transport, pairingInterval: .zero), secrets: secrets)
        await account.pair()
        XCTAssertEqual(account.accounts.count, 1)
        let a = try XCTUnwrap(account.loans.first)
        XCTAssertNotEqual(a.accountID, old.fingerprint)
        await account.pair()
        XCTAssertEqual(account.accounts.count, 2)
        await account.refresh()
        XCTAssertEqual(account.accounts.count, 2)
        XCTAssertEqual(account.failedAccountIDs.count, 1)
        XCTAssertEqual(account.loans.map(\.id), ["b:42"])
        XCTAssertNil(account.accountFingerprint(for: a))
        XCTAssertNotNil(account.errorMessage)
        XCTAssertEqual(try LibbyAccountStorage(secrets: secrets).read().count, 2)
    }

    func testCancelledApprovalAndWrongChipNeverCloneOrReplaceSavedIdentity() async throws {
        let replies = Array(pairing(first).prefix(4))
        let transport = LibbyParityTransport(replies)
        let client = LibbyClient(transport: transport, pairingInterval: .zero)
        do {
            _ = try await client.pairDevice { display in
                XCTAssertEqual(display?.code, "12345678")
                throw CancellationError()
            }
            XCTFail("Cancelled code continued")
        } catch is CancellationError {}
        let requests = await transport.requests
        XCTAssertFalse(requests.contains { $0.url?.path == "/chip/clone" })
        let mismatch = LibbyParityTransport(Array(replies.prefix(2)) + [Reply("/chip", #"{"chip":"other","identity":"unexpected"}"#)])
        let secrets = try LibbyParitySecrets(old)
        let account = LibbyAccountService(client: LibbyClient(transport: mismatch, pairingInterval: .zero), secrets: secrets)
        await account.pair()
        XCTAssertNotNil(account.errorMessage)
        XCTAssertNil(account.pairingCode)
        XCTAssertEqual(try LibbyAccountStorage(secrets: secrets).read().map(\.device), [old])
    }

    func testExpiredCodeGetsFinalReadAndRejectedCodeRenewsBeforeApprovedClone() async throws {
        for late in [true, false] {
            let fixture = pairing(second)
            let checks: [Reply] = late ? [
                Reply("/chip/clone/code", #"{"code":"12345678","expiry":1}"#)
            ] : [
                fixture[3], Reply("/chip/clone/code", "gone", status: 410), Reply("/chip/clone/code", "gone", status: 410),
                Reply("/chip/clone/code", #"{"code":"23456789","expiry":4102444800}"#)
            ]
            let approval = Reply("/chip/clone/code", late
                ? #"{"result":"fulfilled","code":"12345678","blessing":"yes"}"#
                : #"{"result":"fulfilled","code":"23456789","blessing":"yes"}"#)
            let transport = LibbyParityTransport(Array(fixture.prefix(3)) + checks + [approval] + Array(fixture.suffix(3)))
            var codes: [String] = []
            let result = try await LibbyClient(transport: transport, pairingInterval: .zero).pairDevice { pairing in
                if let pairing { codes.append(pairing.code) }
            }
            XCTAssertEqual(codes, late ? ["12345678"] : ["12345678", "23456789"])
            XCTAssertEqual(result.1.cards.map(\.id), ["b"])
        }
    }

    func testUnreadableStorageAndWriteFailureLeaveOriginalCredentialsIntact() async throws {
        let secrets = try LibbyParitySecrets(old)
        let original = try secrets.read(account: "libby.device.v1")
        secrets.blockWrites()
        let transport = LibbyParityTransport(pairing(second) + [Reply("/chip/sync", first)])
        let account = LibbyAccountService(client: LibbyClient(transport: transport, pairingInterval: .zero), secrets: secrets)
        await account.pair()
        XCTAssertEqual(account.accounts.map(\.id), [old.fingerprint])
        XCTAssertEqual(try secrets.read(account: "libby.device.v1"), original)
        XCTAssertNotNil(account.errorMessage)
        let corrupt = try LibbyParitySecrets()
        try corrupt.write(Data("broken".utf8), account: "libby.device.v1")
        let isolated = LibbyParityTransport([])
        let blocked = LibbyAccountService(client: LibbyClient(transport: isolated), secrets: corrupt)
        await blocked.pair()
        let requests = await isolated.requests
        XCTAssertTrue(requests.isEmpty)
        XCTAssertTrue(blocked.connectionUnreadable)
        XCTAssertEqual(try corrupt.read(account: "libby.device.v1"), Data("broken".utf8))
    }

    func testLateSyncAfterDisconnectCannotBringBackCardsLoansOrCredentials() async throws {
        let transport = LibbyHeldSync()
        let secrets = try LibbyParitySecrets(old)
        let account = LibbyAccountService(client: LibbyClient(transport: transport), secrets: secrets)
        let refresh = Task { await account.refresh() }
        await transport.waitUntilRequested()
        try account.disconnect(accountID: old.fingerprint)
        await transport.finish(first)
        await refresh.value
        XCTAssertFalse(account.isConnected)
        XCTAssertFalse(account.isBusy)
        XCTAssertTrue(account.cards.isEmpty)
        XCTAssertTrue(account.loans.isEmpty)
        XCTAssertNil(try secrets.read(account: "libby.device.v1"))
    }
}
