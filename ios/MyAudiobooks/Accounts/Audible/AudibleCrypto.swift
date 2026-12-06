import CommonCrypto
import CryptoKit
import Foundation
import Security

/// Native implementations of the documented protocol primitives; not upstream runtime code.
enum AudibleCrypto {
    static func random(_ count: Int) throws -> Data {
        var bytes = [UInt8](repeating: 0, count: count)
        guard SecRandomCopyBytes(kSecRandomDefault, count, &bytes) == errSecSuccess else { throw AudibleError.randomFailure }
        return Data(bytes)
    }
    static func base64URL(_ data: Data) -> String {
        data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
    static func challenge(_ verifier: String) -> String { base64URL(Data(SHA256.hash(data: Data(verifier.utf8)))) }
    static func sign(method: String, pathAndQuery: String, body: Data, timestamp: String, credentials: AudibleCredentials) throws -> [String: String] {
        let keyData = try rsaPrivateKeyDER(credentials.privateKeyPEM)
        let attributes: [CFString: Any] = [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPrivate, kSecAttrIsPermanent: false]
        guard let key = SecKeyCreateWithData(keyData as CFData, attributes as CFDictionary, nil) else { throw AudibleError.invalidKey }
        var message = Data("\(method)\n\(pathAndQuery)\n\(timestamp)\n".utf8)
        message.append(body); message.append(Data("\n\(credentials.adpToken)".utf8))
        guard let signature = SecKeyCreateSignature(key, .rsaSignatureMessagePKCS1v15SHA256, message as CFData, nil) as Data? else { throw AudibleError.unsupportedSigningKey }
        return ["x-adp-token": credentials.adpToken, "x-adp-alg": "SHA256withRSA:1.0", "x-adp-signature": signature.base64EncodedString() + ":" + timestamp]
    }
    static func rsaPrivateKeyDER(_ pem: String) throws -> Data {
        let pkcs1 = pem.contains("-----BEGIN RSA PRIVATE KEY-----")
        let pkcs8 = pem.contains("-----BEGIN PRIVATE KEY-----")
        guard pkcs1 || pkcs8, !pem.contains("ENCRYPTED") else { throw AudibleError.invalidKey }
        let payload = pem.split(whereSeparator: \.isNewline).filter { !$0.hasPrefix("-----") }.joined()
        guard let data = Data(base64Encoded: payload), !data.isEmpty else { throw AudibleError.invalidKey }
        if pkcs1 { return data }
        var outer = DERReader(data: data)
        let sequence = try outer.read(tag: 0x30)
        guard outer.finished else { throw AudibleError.invalidKey }
        var reader = DERReader(data: sequence)
        let version = try reader.read(tag: 0x02)
        guard version == Data([0]) else { throw AudibleError.invalidKey }
        var algorithm = DERReader(data: try reader.read(tag: 0x30))
        guard try algorithm.read(tag: 0x06) == Data([0x2a,0x86,0x48,0x86,0xf7,0x0d,0x01,0x01,0x01]) else { throw AudibleError.invalidKey }
        if !algorithm.finished { guard try algorithm.read(tag: 0x05).isEmpty else { throw AudibleError.invalidKey } }
        guard algorithm.finished else { throw AudibleError.invalidKey }
        let privateKey = try reader.read(tag: 0x04)
        guard reader.finished else { throw AudibleError.invalidKey }
        return privateKey
    }
    static func decryptVoucher(_ encrypted: String, credentials: AudibleCredentials, asin: String) throws -> (key: Data, iv: Data) {
        guard [credentials.deviceType, credentials.deviceSerial, credentials.customerID, asin].allSatisfy({ $0.canBeConverted(to: .ascii) && !$0.isEmpty }),
              let input = Data(base64Encoded: encrypted, options: .ignoreUnknownCharacters), !input.isEmpty,
              input.count <= 1024 * 1024, input.count % 16 == 0 else { throw AudibleError.invalidVoucher }
        let digest = Data(SHA256.hash(data: Data((credentials.deviceType + credentials.deviceSerial + credentials.customerID + asin).utf8)))
        let key = digest.prefix(16), iv = digest.suffix(16)
        var output = Data(count: input.count + kCCBlockSizeAES128)
        var written = 0
        let capacity = output.count
        let status = key.withUnsafeBytes { keyBytes in iv.withUnsafeBytes { ivBytes in input.withUnsafeBytes { inputBytes in output.withUnsafeMutableBytes { result in
            CCCrypt(CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), 0,
                    keyBytes.baseAddress, kCCKeySizeAES128, ivBytes.baseAddress,
                    inputBytes.baseAddress, input.count, result.baseAddress, capacity, &written)
        } } } }
        guard status == kCCSuccess else { throw AudibleError.invalidVoucher }
        output.count = written
        while output.last == 0 { output.removeLast() }
        return try voucherMaterial(output)
    }
    static func voucherMaterial(_ plain: Data) throws -> (key: Data, iv: Data) {
        guard plain.count <= 1024 * 1024 else { throw AudibleError.invalidVoucher }
        var values: (String, String)?
        if let json = try? JSONSerialization.jsonObject(with: plain) as? [String: Any],
           let key = json["key"] as? String, let iv = json["iv"] as? String {
            values = (key, iv)
        } else if let text = String(data: plain, encoding: .isoLatin1) {
            // Same anchored key/iv prefix as Android; accept no loose substring matches.
            let expression = try NSRegularExpression(pattern: #"^\{"key":"([A-Fa-f0-9]{32})","iv":"([A-Fa-f0-9]{32})","#)
            if let match = expression.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
               let keyRange = Range(match.range(at: 1), in: text), let ivRange = Range(match.range(at: 2), in: text) {
                values = (String(text[keyRange]), String(text[ivRange]))
            }
        }
        guard let values, let key = hex16(values.0), let iv = hex16(values.1) else { throw AudibleError.invalidVoucher }
        return (key, iv)
    }
    private static func hex16(_ value: String) -> Data? {
        guard value.utf8.count == 32, value.allSatisfy(\.isHexDigit) else { return nil }
        let chars = Array(value.utf8)
        var data = Data()
        for index in stride(from: 0, to: 32, by: 2) {
            guard let byte = UInt8(String(decoding: chars[index...index+1], as: UTF8.self), radix: 16) else { return nil }
            data.append(byte)
        }
        return data
    }
}

private struct DERReader {
    let data: Data
    var offset = 0
    var finished: Bool { offset == data.count }
    mutating func read(tag: UInt8) throws -> Data {
        let bytes = [UInt8](data)
        guard offset + 2 <= bytes.count, bytes[offset] == tag else { throw AudibleError.invalidKey }
        offset += 1
        let first = bytes[offset]; offset += 1
        var count = Int(first)
        if first >= 0x80 {
            let lengthBytes = Int(first & 0x7f)
            guard lengthBytes > 0, lengthBytes <= 4, offset + lengthBytes <= bytes.count else { throw AudibleError.invalidKey }
            count = 0
            for _ in 0..<lengthBytes { count = count * 256 + Int(bytes[offset]); offset += 1 }
        }
        guard count >= 0, count <= bytes.count - offset else { throw AudibleError.invalidKey }
        defer { offset += count }
        return Data(bytes[offset..<offset+count])
    }
}
