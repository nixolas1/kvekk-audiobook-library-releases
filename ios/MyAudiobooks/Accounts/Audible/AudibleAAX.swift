import Foundation

/// Local, account-bound throttle state. Stored only in the account secret store.
struct AudibleAAXCooldown: Codable {
    let serial: String
    let until: Date
    var deniedASINs: [String]
    func applies(serial: String, now: Date) -> Bool { self.serial == serial && until > now && until.timeIntervalSince(now) <= 3600 }
    mutating func record(_ asin: String) {
        if !deniedASINs.contains(asin) { deniedASINs.append(asin) }
        if deniedASINs.count > 256 { deniedASINs.removeFirst(deniedASINs.count - 256) }
    }
}

/// Fixed values only: safe to show without exposing a signed address or account material.
struct AudibleLegacyDiagnostic: Sendable, Equatable {
    enum Stage: String, Sendable { case libraryMetadata, codecSelection, downloadRedirect, contentProbe, activationRegister, activationDecode, complete }
    enum Reason: String, Sendable {
        case requesting, accepted, httpStatus, throttled, malformedMetadata, mismatchedBook, noSupportedCodec
        case missingLocation, invalidLocation, unexpectedContentType, missingFileSignature, redirectLimit, invalidActivationLength
    }
    enum MIME: String, Sendable { case aax, mp4, octetStream, html, json, xml, otherAudio, missing, other }
    var mime: MIME? = nil
    var has12Bytes: Bool? = nil
    var hasFileSignature: Bool? = nil
    let stage: Stage
    let reason: Reason
    let httpStatus: Int?
    var summary: String {
        var value = "Alternate AAX: " + stage.rawValue + "/" + reason.rawValue + (httpStatus.map { " (HTTP \($0))" } ?? "")
        if let mime { value += "; MIME=" + mime.rawValue }
        if let has12Bytes { value += "; prefix12=" + String(has12Bytes) }
        if let hasFileSignature { value += "; ftyp=" + String(hasFileSignature) }
        return value
    }
    static func mimeToken(_ raw: String?) -> String {
        raw?.split(separator: ";", omittingEmptySubsequences: false).first?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
    }
    static func probe(_ response: AudibleHTTPResponse, reason: Reason) -> Self {
        let token = mimeToken(response.header("Content-Type"))
        let mime: MIME
        switch token {
        case "audio/aax", "audio/vnd.audible.aax", "audio/audible": mime = .aax
        case "audio/mp4": mime = .mp4
        case "application/octet-stream": mime = .octetStream
        case "text/html", "application/xhtml+xml": mime = .html
        case "application/json", "text/json": mime = .json
        case "application/xml", "text/xml": mime = .xml
        case "": mime = .missing
        default: mime = token.hasPrefix("audio/") ? .otherAudio : .other
        }
        let has12 = response.data.count >= 12
        let signature = has12 && response.data.subdata(in: 4..<8) == Data("ftyp".utf8)
        return Self(mime: mime, has12Bytes: has12, hasFileSignature: signature, stage: .contentProbe, reason: reason, httpStatus: response.status)
    }
}

extension AudibleAPI {
    /// No eligibility bypass: use only after the provider's explicit CustomerThrottled outcome.
    @MainActor func legacyAAX(asin: String, credentials: AudibleCredentials, market: AudibleMarket,
                   validate: @MainActor () throws -> Void,
                   onDiagnostic: @MainActor (AudibleLegacyDiagnostic) -> Void = { _ in }) async throws -> AudibleLicenseOutcome {
        guard asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil else { throw AudibleError.malformedResponse }
        func signed(_ url: URL) throws -> URLRequest {
            var request = URLRequest(url: url)
            let parts = URLComponents(url: url, resolvingAgainstBaseURL: false)!
            let path = parts.percentEncodedPath + (parts.percentEncodedQuery.map { "?" + $0 } ?? "")
            try AudibleCrypto.sign(method: "GET", pathAndQuery: path, body: Data(), timestamp: timestamp(), credentials: credentials).forEach {
                request.setValue($0.value, forHTTPHeaderField: $0.key)
            }
            return request
        }
        func report(_ stage: AudibleLegacyDiagnostic.Stage, _ reason: AudibleLegacyDiagnostic.Reason, _ status: Int? = nil) {
            onDiagnostic(AudibleLegacyDiagnostic(stage: stage, reason: reason, httpStatus: status))
        }
        func rejectThrottle(_ response: AudibleHTTPResponse, stage: AudibleLegacyDiagnostic.Stage) throws {
            if response.status == 429 {
                report(stage, .throttled, 429)
                let delay = response.header("Retry-After").flatMap(Int.init).flatMap { $0 >= 0 ? $0 : nil }
                throw AudibleError.rateLimited(delay)
            }
        }
        let unavailable = AudibleLicenseOutcome.unsupported("The alternate Audible download stopped before a playable file was available. Your account and book were kept.")
        try validate()
        report(.libraryMetadata, .requesting)
        let itemResponse = try await transport.send(signed(URL(string: "https://\(market.apiHost)/1.0/library/\(asin)?response_groups=product_attrs,relationships")!))
        try validate()
        try rejectThrottle(itemResponse, stage: .libraryMetadata)
        guard itemResponse.status == 200 else { report(.libraryMetadata, .httpStatus, itemResponse.status); return unavailable }
        guard itemResponse.data.count <= 1024 * 1024,
              let root = (try? JSONSerialization.jsonObject(with: itemResponse.data)) as? [String: Any] else {
            report(.libraryMetadata, .malformedMetadata, itemResponse.status); return unavailable
        }
        let item = root["item"] as? [String: Any] ?? root
        guard item["asin"] as? String == asin else { report(.libraryMetadata, .mismatchedBook, 200); throw AudibleError.malformedResponse }
        let codecs = Set((item["available_codecs"] as? [[String: Any]] ?? []).compactMap { ($0["enhanced_codec"] as? String)?.lowercased() })
        guard let codec = ["LC_128_44100_stereo", "LC_64_44100_stereo", "LC_64_22050_stereo", "LC_32_22050_stereo", "aax"].first(where: { codecs.contains($0.lowercased()) }) else {
            report(.codecSelection, .noSupportedCodec, 200); return unavailable
        }
        report(.codecSelection, .accepted, 200)
        var components = URLComponents(string: "https://cde-ta-g7g.amazon.com/FionaCDEServiceEngine/FSDownloadContent")!
        components.queryItems = [URLQueryItem(name: "type", value: "AUDI"), URLQueryItem(name: "currentTransportMethod", value: "WIFI"), URLQueryItem(name: "key", value: asin), URLQueryItem(name: "codec", value: codec)]
        report(.downloadRedirect, .requesting)
        let redirect = try await transport.send(signed(components.url!))
        try validate()
        try rejectThrottle(redirect, stage: .downloadRedirect)
        guard redirect.status == 302 else { report(.downloadRedirect, .httpStatus, redirect.status); return unavailable }
        guard let location = redirect.header("Location") else { report(.downloadRedirect, .missingLocation, 302); return unavailable }
        let initial: URL
        do {
            initial = try AudibleProtocol.contentURL(location)
            guard initial.host == "cds.audible.com" || initial.host == "cds.audible.\(market.domain)" else { throw AudibleError.invalidDownloadURL }
        } catch { report(.downloadRedirect, .invalidLocation, 302); throw error }
        var localized = URLComponents(url: initial, resolvingAgainstBaseURL: false)!
        localized.host = "cds.audible.\(market.domain)"
        var contentURL = localized.url!
        var accepted = false
        for _ in 0..<6 {
            try validate()
            var request = URLRequest(url: contentURL)
            request.setValue("com.audible.playersdk.player/3.96.1", forHTTPHeaderField: "User-Agent")
            report(.contentProbe, .requesting)
            let probe = try await transport.probe(request) // Deliberately unsigned; never send Range.
            try validate()
            try rejectThrottle(probe, stage: .contentProbe)
            if [301, 302, 303, 307, 308].contains(probe.status) {
                guard let next = probe.header("Location"), let resolved = URL(string: next, relativeTo: contentURL)?.absoluteURL else {
                    report(.contentProbe, .missingLocation, probe.status); throw AudibleError.invalidDownloadURL
                }
                do { contentURL = try AudibleProtocol.contentURL(resolved.absoluteString) }
                catch { report(.contentProbe, .invalidLocation, probe.status); throw error }
                continue
            }
            let mime = AudibleLegacyDiagnostic.mimeToken(probe.header("Content-Type"))
            func reportProbe(_ reason: AudibleLegacyDiagnostic.Reason) { onDiagnostic(.probe(probe, reason: reason)) }
            guard probe.status == 200 else { reportProbe(.httpStatus); return unavailable }
            guard ["audio/aax", "audio/vnd.audible.aax", "audio/audible", "audio/mp4", "application/octet-stream"].contains(mime) else {
                reportProbe(.unexpectedContentType); return unavailable
            }
            guard probe.data.count >= 12, String(data: probe.data.subdata(in: 4..<8), encoding: .ascii) == "ftyp" else {
                reportProbe(.missingFileSignature); return unavailable
            }
            reportProbe(.accepted)
            accepted = true; break
        }
        guard accepted else { report(.contentProbe, .redirectLimit); return unavailable }
        report(.activationRegister, .requesting)
        let activation = try await transport.send(signed(URL(string: "https://www.audible.com/license/token?action=register&player_manuf=Audible,Android&player_model=Android")!))
        try validate()
        try rejectThrottle(activation, stage: .activationRegister)
        guard activation.status == 200 else { report(.activationRegister, .httpStatus, activation.status); return unavailable }
        guard AudibleLegacyDiagnostic.mimeToken(activation.header("Content-Type")) == "application/audible-activation" else {
            report(.activationRegister, .unexpectedContentType, 200); return unavailable
        }
        let bytes: Data
        do { bytes = try Self.activationBytes(activation.data) }
        catch { report(.activationDecode, .invalidActivationLength, 200); throw error }
        report(.complete, .accepted, 200)
        return .ready(AudibleDownloadLicense(asin: asin, downloadURL: contentURL, contentFormat: "AAX", fileExtension: "aax", chapters: [], protection: .aax(activationBytes: bytes)))
    }
    static func activationBytes(_ data: Data) throws -> Data {
        guard data.count >= 0x238, data.count <= 64 * 1024 else { throw AudibleError.malformedResponse }
        let offset = data.count - 0x238
        return Data(data[offset..<(offset + 4)].reversed())
    }
}
