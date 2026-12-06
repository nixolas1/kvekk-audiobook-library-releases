import Foundation
import Security
import XCTest
@testable import MyAudiobooks

final class AudibleSecurityDiagnosticTests: XCTestCase {
    func testNativeKeyImportShapeAndAppleGeneratedPKCS1PKCS8() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "audible-signing", withExtension: "json"))
        let fixture = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        let pem = try XCTUnwrap(fixture["device_private_key"] as? String)
        let der = try AudibleCrypto.rsaPrivateKeyDER(pem)
        let attributes: [CFString: Any] = [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPrivate, kSecAttrIsPermanent: false]
        var importError: Unmanaged<CFError>?
        let upstreamKey = SecKeyCreateWithData(der as CFData, attributes as CFDictionary, &importError)
        let importCode = importError.map { CFErrorGetCode($0.takeRetainedValue()) } ?? 0
        XCTAssertNotNil(upstreamKey)
        XCTAssertEqual(importCode, 0)
        if let upstreamKey, let first = (fixture["cases"] as? [[String: Any]])?.first {
            let token = fixture["adp_token"] as! String, timestamp = fixture["timestamp"] as! String
            let message = Data("\(first["method"] as! String)\n\(first["path"] as! String)\n\(timestamp)\n\(first["body"] as! String)\n\(token)".utf8)
            var signError: Unmanaged<CFError>?
            let signature = SecKeyCreateSignature(upstreamKey, .rsaSignatureMessagePKCS1v15SHA256, message as CFData, &signError) as Data?
            let code = signError.map { CFErrorGetCode($0.takeRetainedValue()) } ?? 0
            if let signature {
                let expected = first["expected_headers"] as! [String: String]
                XCTAssertEqual(signature.base64EncodedString() + ":" + timestamp, expected["x-adp-signature"])
            } else {
                // Current iOS Security imports this mathematically valid, unbalanced-prime
                // Python fixture but rejects its private signing operation with errSecParam.
                XCTAssertEqual(code, Int(errSecParam))
                let credentials = AudibleCredentials(marketID: "us", adpToken: token, privateKeyPEM: pem,
                    accessToken: "synthetic", refreshToken: "synthetic", expiresAt: .distantFuture,
                    deviceSerial: "synthetic", deviceType: AudibleProtocol.deviceType, customerID: "synthetic")
                XCTAssertThrowsError(try AudibleCrypto.sign(method: first["method"] as! String,
                    pathAndQuery: first["path"] as! String, body: Data((first["body"] as! String).utf8), timestamp: timestamp,
                    credentials: credentials)) { XCTAssertEqual($0 as? AudibleError, .unsupportedSigningKey) }
            }
        }

        var generationError: Unmanaged<CFError>?
        let generated = try XCTUnwrap(SecKeyCreateRandomKey([kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeySizeInBits: 2048,
            kSecPrivateKeyAttrs: [kSecAttrIsPermanent: false]] as CFDictionary, &generationError))
        let data = try XCTUnwrap(SecKeyCopyExternalRepresentation(generated, nil) as Data?)
        func wrap(_ tag: UInt8, _ bytes: Data) -> Data {
            var count = bytes.count, length: [UInt8] = []
            repeat { length.insert(UInt8(count & 255), at: 0); count >>= 8 } while count > 0
            return Data([tag]) + (bytes.count < 128 ? Data([UInt8(bytes.count)]) : Data([0x80 | UInt8(length.count)]) + Data(length)) + bytes
        }
        let algorithm = wrap(0x30, Data([0x06,0x09,0x2a,0x86,0x48,0x86,0xf7,0x0d,0x01,0x01,0x01,0x05,0x00]))
        let pkcs8 = wrap(0x30, Data([0x02,0x01,0x00]) + algorithm + wrap(0x04, data))
        let token = "synthetic-apple-generated-key"
        let timestamp = "2026-10-23T00:00:00Z"
        let message = Data("GET\n/1.0/library?num_results=200\n\(timestamp)\n\n\(token)".utf8)
        let direct = try XCTUnwrap(SecKeyCreateSignature(generated, .rsaSignatureMessagePKCS1v15SHA256, message as CFData, nil) as Data?)
        for (body, label) in [(data, "RSA PRIVATE KEY"), (pkcs8, "PRIVATE KEY")] {
            let wrappedPEM = "-----BEGIN \(label)-----\n" + body.base64EncodedString() + "\n-----END \(label)-----"
            let credentials = AudibleCredentials(marketID: "us", adpToken: token, privateKeyPEM: wrappedPEM,
                accessToken: "synthetic", refreshToken: "synthetic", expiresAt: .distantFuture,
                deviceSerial: "synthetic", deviceType: AudibleProtocol.deviceType, customerID: "synthetic")
            let result = try AudibleCrypto.sign(method: "GET", pathAndQuery: "/1.0/library?num_results=200", body: Data(), timestamp: timestamp, credentials: credentials)
            XCTAssertEqual(result["x-adp-signature"], direct.base64EncodedString() + ":" + timestamp)
        }
    }
}
