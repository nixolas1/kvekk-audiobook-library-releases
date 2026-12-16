import Foundation

extension LibbyClient {
    func clientVersion() async throws -> String {
        let html = String(decoding: try await request(URL(string: "https://libbyapp.com/")!), as: UTF8.self)
        let pattern = try NSRegularExpression(pattern: #"version:\s*['"]([0-9]+(?:\.[0-9]+){1,4})['"]"#)
        guard let match = pattern.firstMatch(in: html, range: NSRange(html.startIndex..., in: html)),
              let range = Range(match.range(at: 1), in: html), html[range].count <= 40 else { throw LibbyError.invalidResponse }
        return String(html[range])
    }

    /// The shell exchanges a new device for an approved one. Only the final, synced identity can be saved.
    func pairDevice(onCode: @escaping @MainActor @Sendable (LibbyPairingCode?) throws -> Void)
        async throws -> (LibbyDeviceIdentity, LibbySnapshot) {
        let version = try await clientVersion()
        let created = try await acquireChip(version: version)
        let device = try await acquireChip(version: version, existing: created)
        let blessing = try await waitForApproval(device, onCode: onCode)
        try Task.checkCancellation()
        try await onCode(nil)
        let data = try JSONSerialization.data(withJSONObject: ["blessing": blessing])
        let clone = try await json(api.appending(path: "chip/clone"), identity: device.identity, method: "POST", body: data)
        guard clone["result"] as? String == "cloned" else { throw LibbyError.pairingDenied }
        let paired = try await acquireChip(version: version, existing: device)
        let snapshot = try await sync(identity: paired)
        guard !snapshot.cards.isEmpty else { throw LibbyError.noCards }
        return (paired, snapshot)
    }

    private func acquireChip(version: String, existing: LibbyDeviceIdentity? = nil) async throws -> LibbyDeviceIdentity {
        var url = URLComponents(url: api.appending(path: "chip"), resolvingAgainstBaseURL: false)!
        url.queryItems = [URLQueryItem(name: "c", value: "d:" + version), URLQueryItem(name: "s", value: "n-a:9.6.0")]
        if let existing {
            url.queryItems?.append(URLQueryItem(name: "v", value: String(existing.chip.prefix { $0 != "-" })))
        }
        let source = existing?.identity ?? "cudlkahllcnsjxhbmddl"
        let letters = source.utf8.filter { (97...122).contains($0) }
        let language = String(decoding: letters.reversed().dropFirst(4).prefix(2), as: UTF8.self)
        let response = try await json(url.url!, identity: existing?.identity, method: "POST", body: Data(), language: language)
        guard let token = response["identity"] as? String, let chip = response["chip"] as? String,
              existing == nil || chip == existing?.chip else { throw LibbyError.invalidResponse }
        let device = LibbyDeviceIdentity(identity: token, chip: chip)
        guard device.valid else { throw LibbyError.invalidResponse }
        return device
    }

    private func waitForApproval(_ device: LibbyDeviceIdentity,
        onCode: @escaping @MainActor @Sendable (LibbyPairingCode?) throws -> Void) async throws -> String {
        func approval(_ code: String?) async throws -> [String: Any] {
            var url = URLComponents(url: api.appending(path: "chip/clone/code"), resolvingAgainstBaseURL: false)!
            url.queryItems = [URLQueryItem(name: "role", value: "pointer")]
            if let code { url.queryItems?.append(URLQueryItem(name: "code", value: code)) }
            return try await json(url.url!, identity: device.identity, reportStatus: code != nil)
        }
        func parseCode(_ response: [String: Any]) throws -> LibbyPairingCode {
            guard let value = response["code"] as? String,
                  value.range(of: #"^[0-9]{8}\z"#, options: .regularExpression) != nil else { throw LibbyError.invalidCode }
            let expiry = LibbyProtocol.number(response["expiry"]).flatMap { $0 > 0 ? Date(timeIntervalSince1970: Double($0)) : nil }
            return LibbyPairingCode(code: value, expiresAt: expiry ?? Date().addingTimeInterval(60))
        }
        func approved(_ response: [String: Any], for displayed: String) throws -> String? {
            guard response["result"] as? String == "fulfilled" else { return nil }
            if let code = response["code"] as? String, code != displayed { throw LibbyError.pairingDenied }
            guard let blessing = LibbyProtocol.text(response["blessing"], limit: 16_384), blessing != "failure" else {
                throw LibbyError.pairingDenied
            }
            return blessing
        }
        while true {
            try Task.checkCancellation()
            var displayed = try parseCode(await approval(nil))
            try await onCode(displayed)
            while Date() < displayed.expiresAt {
                try await Task.sleep(for: pairingInterval)
                try Task.checkCancellation()
                let response: [String: Any]
                do { response = try await approval(displayed.code) }
                catch is CancellationError { throw CancellationError() }
                catch let failure as LibbyHTTPFailure {
                    if [408, 429].contains(failure.status) || (500...599).contains(failure.status) { continue }
                    break
                } catch {
                    // Keep the visible code through a transient network or malformed poll response.
                    try Task.checkCancellation()
                    continue
                }
                if let blessing = try approved(response, for: displayed.code) { return blessing }
                if let code = response["code"] as? String, code != displayed.code {
                    displayed = try parseCode(response)
                    try await onCode(displayed)
                }
            }
            // The approving device may have answered while this app was suspended.
            try Task.checkCancellation()
            if let late = try? await approval(displayed.code),
               let blessing = try approved(late, for: displayed.code) { return blessing }
            try Task.checkCancellation()
            try await onCode(nil)
        }
    }
}
