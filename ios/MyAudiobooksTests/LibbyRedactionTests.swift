import Foundation
import XCTest
@testable import MyAudiobooks

final class LibbyRedactionTests: XCTestCase {
    func testDescriptionsAndDumpsDoNotRevealAccountOrPlaybackSecrets() throws {
        let device = LibbyDeviceIdentity(identity: "fixture-bearer", chip: "fixture-chip")
        let account = LibbySavedAccount(device: device, cardIDs: ["fixture-card"])
        let pairing = LibbyPairingCode(code: "fixture-code", expiresAt: .distantFuture)
        let url = try XCTUnwrap(URL(string: "https://example.org/file?X-Amz-Signature=fixture-signature"))
        let auth = LibbyPlaybackAuthorization(web: url, message: "fixture-passport", openBook: url)
        let part = LibbyAudioPart(url: url, expectedBytes: 42, durationSeconds: 60)
        let plan = LibbyAudioPlan(parts: [part], chapters: [])
        let cookie = try XCTUnwrap(HTTPCookie(properties: [
            .domain: "example.org", .path: "/", .name: "session", .value: "fixture-cookie"
        ]))
        let player = LibbyResolvedPlayer(plan: plan, cookies: [cookie], web: url, validators: [url: "fixture-validator"])
        let values: [Any] = [device, account, pairing, auth, part, plan, player]
        for value in values {
            var diagnostic = ""
            dump(value, to: &diagnostic)
            for text in [String(describing: value), String(reflecting: value), diagnostic] {
                XCTAssertTrue(text.contains("(redacted)"))
                XCTAssertFalse(text.contains("fixture-"))
                XCTAssertFalse(text.contains("X-Amz-"))
                XCTAssertFalse(text.contains("Signature="))
            }
        }
        XCTAssertEqual(try JSONDecoder().decode(LibbySavedAccount.self, from: JSONEncoder().encode(account)), account)
    }
}
