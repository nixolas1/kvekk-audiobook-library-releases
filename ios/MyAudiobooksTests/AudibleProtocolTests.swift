import Foundation
import Security
import XCTest
@testable import MyAudiobooks

final class AudibleProtocolTests: XCTestCase {
    private func fixture(_ name: String) throws -> [String: Any] {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "json"))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }
    private func credentials(key: String, token: String = "synthetic") -> AudibleCredentials {
        AudibleCredentials(marketID: "us", adpToken: token, privateKeyPEM: key, accessToken: "synthetic-access", refreshToken: "synthetic-refresh",
            expiresAt: Date.distantFuture, deviceSerial: "0123456789ABCDEF", deviceType: AudibleProtocol.deviceType, customerID: "amzn1.account.SYNTHETICFIXTUREUSER")
    }
    func testAndroidSixFractionUTCTimestampAndBoundedVoucherPrefix() throws {
        let api = AudibleAPI(transport: AudibleURLSessionTransport(), now: { Date(timeIntervalSince1970: 1700000000.125) })
        XCTAssertEqual(api.timestamp(), "2023-11-14T22:13:20.125000Z")
        let key = String(repeating: "12", count: 16), iv = String(repeating: "ab", count: 16)
        let prefix = "{\"key\":\"\(key)\",\"iv\":\"\(iv)\","
        let material = try AudibleCrypto.voucherMaterial(Data((prefix + "malformed provider trailer").utf8))
        XCTAssertEqual(material.key, Data(repeating: 0x12, count: 16))
        XCTAssertEqual(material.iv, Data(repeating: 0xab, count: 16))
        XCTAssertThrowsError(try AudibleCrypto.voucherMaterial(Data(("garbage" + prefix).utf8)))
        XCTAssertThrowsError(try AudibleCrypto.voucherMaterial(Data(prefix.replacingOccurrences(of: key, with: "invalid").utf8)))
        XCTAssertThrowsError(try AudibleCrypto.voucherMaterial(Data(repeating: 65, count: 1024 * 1024 + 1)))
    }
    func testPKCERFC7636AndExactSingleCallbackShape() throws {
        XCTAssertEqual(AudibleCrypto.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"), "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
        let attempt = try AudibleProtocol.begin(market: AudibleMarket.all[0], random: { Data(repeating: 7, count: $0) })
        let expected = "https://www.amazon.com/ap/maplanding?openid.oa2.authorization_code=synthetic-code"
        XCTAssertEqual(try AudibleProtocol.callbackCode(URL(string: expected)!, attempt: attempt), "synthetic-code")
        for invalid in [expected.replacingOccurrences(of: "https:", with: "http:"), expected.replacingOccurrences(of: "www.amazon.com", with: "www.amazon.com.attacker.test"),
                        expected.replacingOccurrences(of: "www.amazon.com", with: "user@www.amazon.com"), expected.replacingOccurrences(of: "/ap/maplanding", with: "/ap/%6daplanding"),
                        expected + "&openid.oa2.authorization_code=second", expected + "#fragment", expected.replacingOccurrences(of: ".com/", with: ".com:444/")] {
            XCTAssertThrowsError(try AudibleProtocol.callbackCode(URL(string: invalid)!, attempt: attempt))
        }
    }
    func testBalancedRSASignaturesMatchIndependentOpenSSLGoldensForPKCS1AndPKCS8() throws {
        let data = try fixture("audible-balanced-signing")
        let pem = try XCTUnwrap(data["device_private_key"] as? String)
        let token = try XCTUnwrap(data["adp_token"] as? String)
        let timestamp = try XCTUnwrap(data["timestamp"] as? String)
        let key = try AudibleCrypto.rsaPrivateKeyDER(pem)
        func der(_ tag: UInt8, _ data: Data) -> Data {
            var length = data.count
            var bytes: [UInt8] = []
            repeat { bytes.insert(UInt8(length & 255), at: 0); length >>= 8 } while length > 0
            return Data([tag]) + (data.count < 128 ? Data([UInt8(data.count)]) : Data([0x80 | UInt8(bytes.count)]) + Data(bytes)) + data
        }
        let algorithm = der(0x30, Data([0x06,0x09,0x2a,0x86,0x48,0x86,0xf7,0x0d,0x01,0x01,0x01,0x05,0x00]))
        let pkcs8 = der(0x30, Data([0x02,0x01,0x00]) + algorithm + der(0x04, key))
        let wrapped = "-----BEGIN PRIVATE KEY-----\n" + pkcs8.base64EncodedString() + "\n-----END PRIVATE KEY-----"
        XCTAssertEqual(try AudibleCrypto.rsaPrivateKeyDER(wrapped), key)
        let cases = try XCTUnwrap(data["cases"] as? [[String: Any]])
        for keyPEM in [pem, wrapped] {
            for item in cases {
                let result = try AudibleCrypto.sign(method: item["method"] as! String, pathAndQuery: item["path"] as! String,
                    body: Data((item["body"] as! String).utf8), timestamp: timestamp, credentials: credentials(key: keyPEM, token: token))
                XCTAssertEqual(result, item["expected_headers"] as? [String: String])
            }
        }
        XCTAssertThrowsError(try AudibleCrypto.rsaPrivateKeyDER("-----BEGIN PRIVATE KEY-----\nMAMCAQA=\n-----END PRIVATE KEY-----"))
    }
    func testUnchangedUpstreamGoldensVerifyWithNativePublicKeyAndRejectChangedMessages() throws {
        let value = try fixture("audible-signing")
        let der = try AudibleCrypto.rsaPrivateKeyDER(value["device_private_key"] as! String)
        func element(_ bytes: [UInt8], _ offset: inout Int) throws -> (UInt8, [UInt8]) {
            guard offset + 2 <= bytes.count else { throw AudibleError.invalidKey }
            let tag = bytes[offset]; offset += 1
            var count = Int(bytes[offset]); offset += 1
            if count >= 128 {
                let size = count & 127
                guard size > 0, size <= 4, offset + size <= bytes.count else { throw AudibleError.invalidKey }
                count = 0
                for _ in 0..<size { count = count * 256 + Int(bytes[offset]); offset += 1 }
            }
            guard count <= bytes.count - offset else { throw AudibleError.invalidKey }
            defer { offset += count }
            return (tag, Array(bytes[offset..<offset+count]))
        }
        func wrap(_ tag: UInt8, _ bytes: [UInt8]) -> Data {
            var count = bytes.count, length: [UInt8] = []
            repeat { length.insert(UInt8(count & 255), at: 0); count >>= 8 } while count > 0
            return Data([tag]) + (bytes.count < 128 ? Data([UInt8(bytes.count)]) : Data([0x80 | UInt8(length.count)]) + Data(length)) + Data(bytes)
        }
        var offset = 0
        let sequence = try element(Array(der), &offset).1
        offset = 0
        _ = try element(sequence, &offset) // Private-key version.
        let modulus = try element(sequence, &offset).1
        let exponent = try element(sequence, &offset).1
        let publicDER = wrap(0x30, Array(wrap(0x02, modulus) + wrap(0x02, exponent)))
        let publicKey = try XCTUnwrap(SecKeyCreateWithData(publicDER as CFData, [kSecAttrKeyType: kSecAttrKeyTypeRSA,
            kSecAttrKeyClass: kSecAttrKeyClassPublic, kSecAttrIsPermanent: false] as CFDictionary, nil))
        let token = value["adp_token"] as! String, timestamp = value["timestamp"] as! String
        for item in value["cases"] as! [[String: Any]] {
            let message = Data("\(item["method"] as! String)\n\(item["path"] as! String)\n\(timestamp)\n\(item["body"] as! String)\n\(token)".utf8)
            let header = (item["expected_headers"] as! [String: String])["x-adp-signature"]!
            let signature = try XCTUnwrap(Data(base64Encoded: String(header.prefix { $0 != ":" })))
            XCTAssertTrue(SecKeyVerifySignature(publicKey, .rsaSignatureMessagePKCS1v15SHA256, message as CFData, signature as CFData, nil))
            var changed = message; changed.append(0)
            XCTAssertFalse(SecKeyVerifySignature(publicKey, .rsaSignatureMessagePKCS1v15SHA256, changed as CFData, signature as CFData, nil))
        }
    }

    func testLicenseDiagnosticsExposeOnlyWhitelistedStatusAndRules() {
        let secret = "synthetic-private-content-never-exposed"
        let diagnostic = AudibleLicenseDiagnostic(response: ["content_license": ["status_code": "Denied", "drm_type": "Adrm",
            "message": secret, "license_response": secret,
            "content_metadata": ["content_url": ["offline_url": "https://cdn.example.test/a?token=" + secret]],
            "license_denial_reasons": [
                ["rejectionReason": "RequesterEligibility", "validationType": "Client", "message": secret],
                ["validationType": "Ownership", "message": secret],
                ["rejectionReason": secret, "validationType": secret, "message": secret]
            ]]])
        XCTAssertEqual(diagnostic.status, .denied)
        XCTAssertEqual(diagnostic.rules[0], .init(reason: .requesterEligibility, validation: .client))
        XCTAssertEqual(diagnostic.rules[1], .init(reason: .notProvided, validation: .ownership))
        XCTAssertEqual(diagnostic.rules[2], .init(reason: .other, validation: .other))
        XCTAssertTrue(diagnostic.hasVoucher); XCTAssertTrue(diagnostic.hasOfflineURL)
        XCTAssertFalse(diagnostic.summary.contains(secret))
        XCTAssertFalse(String(describing: diagnostic).contains(secret))
        let unknown = AudibleLicenseDiagnostic(response: ["content_license": ["status_code": secret, "drm_type": secret]])
        XCTAssertEqual(unknown.status, .other); XCTAssertEqual(unknown.protection, .other)
        XCTAssertFalse(unknown.summary.contains(secret))
    }

    func testVoucherMatchesSyntheticGoldenAndWrongDeviceFails() throws {
        let value = try fixture("audible-voucher")
        let creds = AudibleCredentials(marketID: "us", adpToken: "synthetic", privateKeyPEM: "unused", accessToken: "unused", refreshToken: "unused", expiresAt: .distantFuture,
            deviceSerial: value["device_serial"] as! String, deviceType: value["device_type"] as! String, customerID: value["customer_id"] as! String)
        let result = try AudibleCrypto.decryptVoucher(value["encrypted_voucher"] as! String, credentials: creds, asin: value["asin"] as! String)
        func hex(_ data: Data) -> String { data.map { String(format: "%02x", $0) }.joined() }
        let expected = value["expected"] as! [String: String]
        XCTAssertEqual(hex(result.key), expected["key"]); XCTAssertEqual(hex(result.iv), expected["iv"])
        XCTAssertThrowsError(try AudibleCrypto.decryptVoucher(value["encrypted_voucher"] as! String, credentials: creds, asin: "WRONGASIN1"))
    }
    func testLicenseDenialsUnsupportedFormatsAndUnsafeURLsAreExplicit() throws {
        let creds = credentials(key: "unused")
        if case .denied(.throttled) = try AudibleProtocol.license(["content_license": ["status_code": "Denied", "license_denial_reasons": [["rejectionReason": "CustomerThrottled"]]]], asin: "B000000001", credentials: creds) {} else { XCTFail("Expected throttling") }
        if case .unsupported = try AudibleProtocol.license(["content_license": ["status_code": "Granted", "drm_type": "Widevine", "content_metadata": ["content_reference": ["content_format": "DASH"]]]], asin: "B000000001", credentials: creds) {} else { XCTFail("Expected unsupported") }
        for url in ["http://cdn.example.test/a", "https://127.0.0.1/a", "https://user:pass@cdn.example.test/a", "https://cdn.example.test:444/a", "https://cdn.example.test/a#secret", "https://host.local/a"] {
            XCTAssertThrowsError(try AudibleProtocol.contentURL(url))
        }
        XCTAssertNoThrow(try AudibleProtocol.contentURL("https://cdn.example.test/a?Expires=100"))
    }
    func testNestedChapterMetadataUsesSourceTimesAndBoundedLeaves() {
        let result = AudibleProtocol.chapters(["chapters": [["title": "Part", "chapters": [["title": "Second", "start_offset_ms": 2000, "length_ms": 3000], ["title": "First", "start_offset_ms": 0, "length_ms": 2000]]], ["title": "Bad", "start_offset_ms": -1, "length_ms": 3]]])
        XCTAssertEqual(result.map(\.title), ["First", "Second"])
        XCTAssertEqual(result.map(\.startSeconds), [0, 2]); XCTAssertEqual(result.map(\.durationSeconds), [2, 3])
    }
    func testLibraryMetadataDoesNotInventMissingNarratorOrDuration() {
        let item = AudibleAPI.libraryItem(["asin": "B000000001", "title": "  Original\n title ", "authors": [["name": "Author"]]])
        XCTAssertEqual(item?.title, "Original title"); XCTAssertNil(item?.narrator); XCTAssertNil(item?.durationSeconds)
        XCTAssertNil(AudibleAPI.libraryItem(["asin": "../unsafe", "title": "Title"]))
    }
    func testKeychainNamespacesAreIsolatedWithSyntheticValues() throws {
        let first = KeychainAccountSecretStore(namespace: "qa." + UUID().uuidString)
        let second = KeychainAccountSecretStore(namespace: "qa." + UUID().uuidString)
        defer { try? first.remove(account: "synthetic"); try? second.remove(account: "synthetic") }
        try first.write(Data("synthetic-only".utf8), account: "synthetic")
        XCTAssertNil(try second.read(account: "synthetic"))
        XCTAssertEqual(try first.read(account: "synthetic"), Data("synthetic-only".utf8))
        try first.remove(account: "synthetic")
        XCTAssertNil(try first.read(account: "synthetic"))
    }
}
