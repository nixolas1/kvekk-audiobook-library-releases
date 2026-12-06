import Foundation

struct AudibleLoginAttempt: Identifiable, CustomStringConvertible {
    let id: UUID
    let market: AudibleMarket
    let url: URL
    let createdAt: Date
    fileprivate let verifier: String
    fileprivate let serial: String
    var description: String { "AudibleLoginAttempt(<redacted>)" }
}

enum AudibleProtocol {
    static let deviceType = "A2CZJZGLK2JJVM"
    static let appVersion = "3.56.2"
    static let userAgent = "Audible/3.56.2 (iPhone; iOS 15.0.0; Scale/3.00)"
    static let codeParameter = "openid.oa2.authorization_code"
    static func begin(market: AudibleMarket, now: Date = Date(), random: (Int) throws -> Data = AudibleCrypto.random) throws -> AudibleLoginAttempt {
        guard AudibleMarket.all.contains(market) else { throw AudibleError.unsupportedMarket }
        let verifier = AudibleCrypto.base64URL(try random(32))
        let serial = try random(16).map { String(format: "%02X", $0) }.joined()
        var url = URLComponents(); url.scheme = "https"; url.host = market.loginHost; url.path = "/ap/signin"
        let identifier = "http://specs.openid.net/auth/2.0/identifier_select"
        let values = [
            "openid.oa2.response_type": "code", "openid.oa2.code_challenge_method": "S256",
            "openid.oa2.code_challenge": AudibleCrypto.challenge(verifier),
            "openid.return_to": "https://\(market.loginHost)/ap/maplanding",
            "openid.assoc_handle": "amzn_audible_ios_\(market.id)", "openid.identity": identifier,
            "pageId": "amzn_audible_ios", "accountStatusPolicy": "P1", "openid.claimed_id": identifier,
            "openid.mode": "checkid_setup", "openid.ns.oa2": "http://www.amazon.com/ap/ext/oauth/2",
            "openid.oa2.client_id": "device:" + clientID(serial), "openid.ns.pape": "http://specs.openid.net/extensions/pape/1.0",
            "marketPlaceId": market.marketplaceID, "openid.oa2.scope": "device_auth_access",
            "forceMobileLayout": "true", "openid.ns": "http://specs.openid.net/auth/2.0", "openid.pape.max_auth_age": "0"
        ]
        url.queryItems = values.keys.sorted().map { URLQueryItem(name: $0, value: values[$0]) }
        guard let loginURL = url.url else { throw AudibleError.malformedResponse }
        return AudibleLoginAttempt(id: UUID(), market: market, url: loginURL, createdAt: now, verifier: verifier, serial: serial)
    }
    static func clientID(_ serial: String) -> String { (serial + "#" + deviceType).utf8.map { String(format: "%02x", $0) }.joined() }
    static func callbackCode(_ url: URL, attempt: AudibleLoginAttempt) throws -> String {
        guard let c = URLComponents(url: url, resolvingAgainstBaseURL: false), c.scheme == "https",
              c.host?.lowercased() == attempt.market.loginHost, c.port == nil || c.port == 443,
              c.user == nil, c.password == nil, c.fragment == nil, c.percentEncodedPath == "/ap/maplanding" else { throw AudibleError.invalidCallback }
        let codes = (c.queryItems ?? []).filter { $0.name == codeParameter }
        guard codes.count == 1, let code = codes.first?.value, !code.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              code.utf8.count <= 2048, code.rangeOfCharacter(from: .controlCharacters) == nil else { throw AudibleError.invalidCallback }
        return code
    }
    static func registrationBody(attempt: AudibleLoginAttempt, code: String) -> [String: Any] {
        ["requested_token_type": ["bearer", "mac_dms", "website_cookies", "store_authentication_cookie"],
         "cookies": ["website_cookies": [], "domain": ".amazon.\(attempt.market.domain)"] as [String: Any],
         "auth_data": ["client_id": clientID(attempt.serial), "authorization_code": code, "code_verifier": attempt.verifier,
                       "code_algorithm": "SHA-256", "client_domain": "DeviceLegacy"],
         "requested_extensions": ["device_info", "customer_info"],
         "registration_data": ["domain": "Device", "app_version": appVersion, "device_serial": attempt.serial,
                               "device_type": deviceType, "device_name": "%FIRST_NAME%%FIRST_NAME_POSSESSIVE_STRING%%DUPE_STRATEGY_1ST%Audible for iPhone",
                               "os_version": "15.0.0", "software_version": "35602678", "device_model": "iPhone", "app_name": "Audible"]]
    }
    static func credentials(from root: [String: Any], attempt: AudibleLoginAttempt, now: Date) throws -> AudibleCredentials {
        guard let success = (root["response"] as? [String: Any])?["success"] as? [String: Any],
              let tokens = success["tokens"] as? [String: Any], let mac = tokens["mac_dms"] as? [String: Any],
              let bearer = tokens["bearer"] as? [String: Any], let ext = success["extensions"] as? [String: Any],
              let customer = ext["customer_info"] as? [String: Any],
              let adp = nonempty(mac["adp_token"]), let key = nonempty(mac["device_private_key"]),
              let access = nonempty(bearer["access_token"]), let refresh = nonempty(bearer["refresh_token"]),
              let customerID = nonempty(customer["user_id"]), let expires = number(bearer["expires_in"]), expires > 0, expires < 365 * 86400 else { throw AudibleError.malformedResponse }
        let info = ext["device_info"] as? [String: Any]
        let serial = nonempty(info?["device_serial_number"]) ?? attempt.serial
        let type = nonempty(info?["device_type"]) ?? deviceType
        guard serial == attempt.serial, type == deviceType else { throw AudibleError.malformedResponse }
        _ = try AudibleCrypto.rsaPrivateKeyDER(key)
        return AudibleCredentials(marketID: attempt.market.id, adpToken: adp, privateKeyPEM: key, accessToken: access,
            refreshToken: refresh, expiresAt: now.addingTimeInterval(expires), deviceSerial: serial, deviceType: type, customerID: customerID)
    }
    static func nonempty(_ value: Any?) -> String? { guard let s = value as? String, !s.isEmpty, s.utf8.count <= 65536 else { return nil }; return s }
    static func number(_ value: Any?) -> Double? {
        let number = (value as? NSNumber)?.doubleValue ?? (value as? String).flatMap(Double.init)
        return number.flatMap { $0.isFinite ? $0 : nil }
    }
    static func chapters(_ info: [String: Any]?) -> [AudibleChapter] {
        var result: [AudibleChapter] = []
        func walk(_ values: [[String: Any]], depth: Int) {
            guard depth < 8 else { return }
            for chapter in values.prefix(5000) where result.count < 5000 {
                if let children = chapter["chapters"] as? [[String: Any]], !children.isEmpty { walk(children, depth: depth + 1) }
                else if let start = number(chapter["start_offset_ms"]), let duration = number(chapter["length_ms"]), start >= 0, duration > 0 {
                    result.append(AudibleChapter(title: nonempty(chapter["title"]) ?? "Chapter \(result.count + 1)", startSeconds: start / 1000, durationSeconds: duration / 1000))
                }
            }
        }
        walk(info?["chapters"] as? [[String: Any]] ?? [], depth: 0)
        return result.sorted { $0.startSeconds < $1.startSeconds }
    }
    /// Android accepts a valid proleptic Gregorian yyyy-MM-dd prefix, including a time suffix.
    static func releaseDate(_ raw: String?) -> String? {
        guard let raw, raw.range(of: "^[0-9]{4}-[0-9]{2}-[0-9]{2}", options: .regularExpression) != nil else { return nil }
        let prefix = String(raw.prefix(10))
        let parts = prefix.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3, (1...12).contains(parts[1]) else { return nil }
        let leap = parts[0] % 400 == 0 || (parts[0] % 4 == 0 && parts[0] % 100 != 0)
        let days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]
        guard (1...days[parts[1] - 1]).contains(parts[2]) else { return nil }
        return prefix
    }
    static func contentURL(_ raw: String) throws -> URL {
        guard raw.utf8.count <= 8192, raw.rangeOfCharacter(from: .whitespacesAndNewlines.union(.controlCharacters)) == nil,
              let url = URL(string: raw), let c = URLComponents(url: url, resolvingAgainstBaseURL: false),
              c.scheme == "https", c.port == nil || c.port == 443, c.user == nil, c.password == nil, c.fragment == nil,
              let host = c.host?.lowercased(), host.contains("."), !host.contains(":"),
              host.range(of: "^[0-9.]+$", options: .regularExpression) == nil,
              ![".local", ".localhost", ".internal"].contains(where: host.hasSuffix) else { throw AudibleError.invalidDownloadURL }
        return url
    }
    static func license(_ root: [String: Any], asin: String, credentials: AudibleCredentials) throws -> AudibleLicenseOutcome {
        guard let license = root["content_license"] as? [String: Any] else { throw AudibleError.malformedResponse }
        guard license["status_code"] as? String == "Granted" else {
            let reasons = license["license_denial_reasons"] as? [[String: Any]] ?? []
            let throttled = reasons.contains { ($0["rejectionReason"] as? String)?.lowercased() == "customerthrottled" }
            return .denied(throttled ? .throttled : .denied)
        }
        if let returned = nonempty(license["asin"]), returned != asin { throw AudibleError.invalidVoucher }
        guard let metadata = license["content_metadata"] as? [String: Any],
              let reference = metadata["content_reference"] as? [String: Any],
              let format = nonempty(reference["content_format"]), let drm = nonempty(license["drm_type"]) else { throw AudibleError.malformedResponse }
        guard drm == "Adrm" || drm == "Mpeg" else { return .unsupported("This title requires \(drm == "Widevine" ? "Widevine" : "an unsupported DRM format"). Native iPhone playback is unavailable.") }
        guard let content = metadata["content_url"] as? [String: Any], let rawURL = nonempty(content["offline_url"]) else { throw AudibleError.malformedResponse }
        let url = try contentURL(rawURL)
        let protection: AudibleProtection
        let ext: String
        if drm == "Adrm" {
            guard format.hasPrefix("AAX"), let encrypted = nonempty(license["license_response"]) else { return .unsupported("Audible did not offer a supported AAXC download.") }
            let voucher = try AudibleCrypto.decryptVoucher(encrypted, credentials: credentials, asin: asin)
            protection = .aaxc(key: voucher.key, iv: voucher.iv); ext = "aaxc"
        } else {
            guard format.uppercased().contains("MP3") else { return .unsupported("This unprotected download uses an unsupported format.") }
            protection = .none; ext = "mp3"
        }
        return .ready(AudibleDownloadLicense(asin: asin, downloadURL: url, contentFormat: format, fileExtension: ext,
            chapters: chapters(metadata["chapter_info"] as? [String: Any]), protection: protection))
    }
}
