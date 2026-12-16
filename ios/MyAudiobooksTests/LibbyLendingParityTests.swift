import Foundation
import XCTest
@testable import MyAudiobooks

@MainActor final class LibbyLendingParityTests: XCTestCase {
    private typealias Reply = LibbyParityTransport.Reply
    private let reference = LibbyTitleReference(libraryKey: "branch", titleID: "42")!
    private let device = LibbyDeviceIdentity(identity: "test-bearer", chip: "test-device")
    private let cards = #"[{"cardId":"a","cardName":"First","library":{"preferredKey":"branch","baseKey":"base","name":"Test Library","websiteId":"7"},"canPlaceHolds":true},{"cardId":"b","cardName":"Restricted","library":{"baseKey":"branch"},"isSuspended":true},{"cardId":"elsewhere","library":{"preferredKey":"other","name":"Test Library"}}]"#
    private let media = #"{"id":"42","title":"Provider title","type":"audiobook","reserveId":"76DFE7EF-DF78-40F8-AB0F-B27DD2C0478D"}"#
    private let borrowed = #"[{"id":"42","cardId":"a","title":"Provider title","type":"audiobook","reserveId":"76DFE7EF-DF78-40F8-AB0F-B27DD2C0478D","expireDate":"2099-01-01T00:00:00Z"}]"#
    private let available = #"{"items":[{"id":"42","availableCopies":1,"isAvailable":true}]}"#
    private let holdable = #"{"items":[{"id":"42","availableCopies":0,"isHoldable":true}]}"#
    private let periods = #"{"preference":[21,"days"]}"#

    private func state(loans: String = "[]", holds: String = "[]") -> Reply {
        Reply("/chip/sync", #"{"cards":\#(cards),"loans":\#(loans),"holds":\#(holds)}"#)
    }
    private func checks(hold: Bool = false, title: String? = nil, period: String? = nil) -> [Reply] {
        var result = [state(), Reply("/v2/libraries/branch/media/42", title ?? media),
                      Reply("/v2/libraries/branch/media/availability", hold ? holdable : available)]
        if !hold { result.append(Reply("/card/a/loan/42/periods", period ?? periods)) }
        return result
    }
    private func service(_ replies: [Reply]) throws -> (LibbyAccountService, LibbyParityTransport) {
        let transport = LibbyParityTransport(replies)
        let account = LibbyAccountService(client: LibbyClient(transport: transport), secrets: try LibbyParitySecrets(device))
        return (account, transport)
    }

    func testReadOnlyCheckThenFreshExplicitConsentOnePostAndExactReconciliation() async throws {
        let (account, transport) = try service(checks() + checks() + [
            Reply("/", "version:'9.6.0'"), Reply("/card/a/loan/42", "lost", status: 503), state(loans: borrowed)])
        let options = try await account.lendingOptions(for: reference)
        XCTAssertEqual(options.map(\.cardID), ["a", "b"])
        XCTAssertEqual(options[0].confirmedTitle, "Provider title")
        XCTAssertEqual(options[0].confirmedLibrary, "Test Library")
        XCTAssertEqual(options[0].action, .borrow(LibbyPeriod(amount: 21, units: "days")))
        XCTAssertFalse(options[1].action.canSubmit)
        let readOnly = await transport.requests
        XCTAssertEqual(readOnly.count, 4)
        XCTAssertFalse(readOnly.contains { $0.url?.path == "/card/a/loan/42" })
        guard case .borrowed(let loan) = try await account.submitLending(options[0]) else {
            return XCTFail("Missing exact, freshly confirmed loan")
        }
        XCTAssertEqual(loan.id, "a:42")
        XCTAssertEqual(loan.libraryKey, "base")
        XCTAssertEqual(try account.authorizedIdentity(for: loan, generation: account.accountGeneration), device)
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.url?.path == "/chip/sync" }.count, 3)
        let posts = requests.filter { $0.url?.path == "/card/a/loan/42" }
        XCTAssertEqual(posts.count, 1)
        let post = try XCTUnwrap(posts.first)
        XCTAssertEqual(post.httpMethod, "POST")
        XCTAssertEqual(post.value(forHTTPHeaderField: "Authorization"), "Bearer test-bearer")
        XCTAssertEqual(post.value(forHTTPHeaderField: "Content-Type"), "application/json")
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(post.httpBody)) as? [String: Any])
        XCTAssertEqual(payload["period"] as? Int, 21)
        XCTAssertEqual(payload["units"] as? String, "days")
        XCTAssertEqual(payload["lucky_day"] as? Int, 0)
        XCTAssertEqual(payload["title_format"] as? String, "audiobook")
        XCTAssertEqual((payload["reporting_context"] as? [String: String])?["clientVersion"], "9.6.0")
        XCTAssertTrue(requests.filter { $0.url?.host != "sentry.libbyapp.com" }.allSatisfy {
            $0.value(forHTTPHeaderField: "Authorization") == nil
        })
    }

    func testHoldUsesOnlyChosenCardAndReturnsConfirmedQueuePosition() async throws {
        let (account, transport) = try service(checks(hold: true) + checks(hold: true) + [
            Reply("/card/a/hold/42", "{}"), state(holds: #"[{"id":"42","cardId":"a","title":"Provider title","holdListPosition":6}]"#)])
        let options = try await account.lendingOptions(for: reference)
        XCTAssertEqual(options[0].action, .hold)
        guard case .held(let result) = try await account.submitLending(options[0]) else { return XCTFail("Expected a hold") }
        XCTAssertEqual(result.card.id, "a")
        XCTAssertEqual(result.position, 6)
        XCTAssertTrue(account.loans.isEmpty)
        let requests = await transport.requests
        let posts = requests.filter { $0.url?.path.hasPrefix("/card/") == true }
        XCTAssertEqual(posts.count, 1)
        let post = try XCTUnwrap(posts.first)
        XCTAssertEqual(post.url?.path, "/card/a/hold/42")
        XCTAssertEqual(try JSONSerialization.jsonObject(with: XCTUnwrap(post.httpBody)) as? [String: Int], ["days_to_suspend": 0])
    }

    func testChangedTitlePeriodActionOrRemovedDestinationNeverSendsCirculation() async throws {
        let replacements = [checks(title: media.replacingOccurrences(of: "Provider title", with: "Different title")),
                            checks(period: #"{"preference":[7,"days"]}"#), checks(hold: true)]
        for replacement in replacements {
            let (account, transport) = try service(checks() + replacement)
            let options = try await account.lendingOptions(for: reference)
            do { _ = try await account.submitLending(options[0]); XCTFail("Changed terms sent") }
            catch LibbyError.offerChanged {}
            let requests = await transport.requests
            XCTAssertFalse(requests.contains { $0.httpMethod == "POST" && $0.url?.path.hasPrefix("/card/") == true })
        }
        let (account, transport) = try service(checks() + checks() + [Reply("/", "version:'9.6.0'")])
        let options = try await account.lendingOptions(for: reference)
        var validations = 0
        do {
            _ = try await account.submitLending(options[0]) { validations += 1; return validations == 1 }
            XCTFail("Destination changed before POST")
        } catch LibbyError.staleOperation {}
        let requests = await transport.requests
        XCTAssertFalse(requests.contains { $0.url?.path == "/card/a/loan/42" })
    }

    func testAnAcknowledgementWrongCardOrWrongEditionNeverProducesDownload() async throws {
        let wrongCard = borrowed.replacingOccurrences(of: #""cardId":"a""#, with: #""cardId":"elsewhere""#)
        let wrongEdition = borrowed.replacingOccurrences(of: "76DFE7EF", with: "12345678")
        let wrongTitle = borrowed.replacingOccurrences(of: "Provider title", with: "Other title")
        for final in [state(), state(loans: wrongCard), state(loans: wrongEdition), state(loans: wrongTitle),
                      Reply("/chip/sync", "down", status: 500)] {
            let (account, transport) = try service(checks() + checks() + [
                Reply("/", "version:'9.6.0'"), Reply("/card/a/loan/42", #"{"result":"success"}"#), final])
            let choices = try await account.lendingOptions(for: reference)
            do { _ = try await account.submitLending(choices[0]); XCTFail("Unconfirmed loan accepted") }
            catch LibbyError.unconfirmed(let borrow) { XCTAssertTrue(borrow) }
            let requests = await transport.requests
            XCTAssertEqual(requests.filter { $0.url?.path == "/card/a/loan/42" }.count, 1)
        }
    }

    func testRemovedLibraryInvalidatesPendingConsentWithoutPosting() async throws {
        let suite = "LibbyConsent-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let branch = LibbyLibrary(key: "branch", name: "Test Library")
        try branch.add(in: defaults)
        let transport = LibbyParityTransport(checks())
        let account = LibbyAccountService(client: LibbyClient(transport: transport),
                                          secrets: try LibbyParitySecrets(device), preferences: defaults)
        let choices = try await account.lendingOptions(for: reference)
        try branch.remove(in: defaults)
        do { _ = try await account.submitLending(choices[0]); XCTFail("Removed library accepted") }
        catch LibbyError.offerChanged {}
        let requests = await transport.requests
        XCTAssertEqual(requests.count, checks().count)
        XCTAssertFalse(requests.contains { $0.url?.path == "/card/a/loan/42" })
    }

    func testRejectedHoldShowsStatusOnlyAndNeverRepeatsThePOST() async throws {
        let (account, transport) = try service(checks(hold: true) + checks(hold: true) + [
            Reply("/card/a/hold/42", "private provider text", status: 409), state()])
        let choices = try await account.lendingOptions(for: reference)
        do { _ = try await account.submitLending(choices[0]); XCTFail("Unconfirmed hold accepted") }
        catch let error as LibbyError {
            guard case .rejected(false, 409) = error else { return XCTFail("Expected a confirmed refusal") }
            XCTAssertFalse(error.localizedDescription.contains("private provider text"))
        }
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.url?.path == "/card/a/hold/42" }.count, 1)
    }

    func testCardLimitsExpiryExistingLoanHoldAndUnknownAvailabilityBlockActions() throws {
        let raw = #"{"cards":[{"cardId":"a","advantageKey":"branch","limits":{"loan":2,"hold":1},"counts":{"loan":2,"hold":1},"canPlaceHolds":true},{"cardId":"b","advantageKey":"branch","expireTime":"2020-01-01T00:00:00Z"},{"cardId":"c","advantageKey":"branch","isSuspended":true},{"cardId":"d","advantageKey":"branch"}],"loans":[]}"#
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String: Any])
        let snapshot = try LibbyProtocol.snapshot(root, accountID: device.fingerprint)
        func availability(_ fields: [String: Any]) throws -> LibbyAvailability {
            try LibbyAvailability(reference: reference, media: ["id": "42", "title": "Fixture"], response: ["items": [fields]])
        }
        let borrow = try availability(["id": "42", "availableCopies": 1])
        let hold = try availability(["id": "42", "availableCopies": 0, "isHoldable": true])
        for card in snapshot.cards.prefix(3) {
            XCTAssertEqual(borrow.decision(for: card, borrowed: false, held: false)?.canSubmit, false)
            XCTAssertEqual(hold.decision(for: card, borrowed: false, held: false)?.canSubmit, false)
        }
        let card = try XCTUnwrap(snapshot.cards.last)
        XCTAssertNil(borrow.decision(for: card, borrowed: false, held: false))
        XCTAssertEqual(hold.decision(for: card, borrowed: false, held: false)?.canSubmit, false)
        XCTAssertEqual(borrow.decision(for: card, borrowed: true, held: false)?.canSubmit, false)
        XCTAssertEqual(borrow.decision(for: card, borrowed: false, held: true)?.canSubmit, false)
        for fields: [String: Any] in [["id": "42"], ["id": "other", "availableCopies": 1],
                                      ["id": "42", "availableCopies": 1, "isLuckyDay": true],
                                      ["id": "42", "availableCopies": 1, "ownedCopies": 0],
                                      ["id": "42", "availableCopies": 1, "isAvailable": false]] {
            XCTAssertEqual(try availability(fields).decision(for: card, borrowed: false, held: false)?.canSubmit, false)
        }
    }
}
