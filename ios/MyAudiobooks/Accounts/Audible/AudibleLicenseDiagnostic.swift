import Foundation

/// Only fixed enumerated values survive parsing. Never includes provider messages,
/// account/title IDs, signed addresses, voucher data, keys or credentials.
struct AudibleLicenseDiagnostic: Sendable, Equatable {
    enum Status: String, Sendable { case granted = "Granted", denied = "Denied", other = "Other" }
    enum Reason: String, Sendable {
        case customerThrottled = "CustomerThrottled", requesterEligibility = "RequesterEligibility"
        case contentEligibility = "ContentEligibility", notProvided = "NotProvided", other = "Other"
    }
    enum Validation: String, Sendable { case client = "Client", ownership = "Ownership", membership = "Membership", aycl = "AYCL", notProvided = "NotProvided", other = "Other" }
    enum Protection: String, Sendable { case adrm = "Adrm", mpeg = "Mpeg", widevine = "Widevine", missing = "NotProvided", other = "Other" }
    struct Rule: Sendable, Equatable { let reason: Reason; let validation: Validation }
    let status: Status
    let rules: [Rule]
    let protection: Protection
    let hasOfflineURL: Bool
    let hasVoucher: Bool
    var summary: String {
        let reasons = rules.map { $0.reason.rawValue + "/" + $0.validation.rawValue }.joined(separator: ", ")
        return "License \(status.rawValue); \(protection.rawValue); " + (reasons.isEmpty ? "no structured reasons" : reasons)
    }
    init(response root: [String: Any]) {
        let license = root["content_license"] as? [String: Any] ?? [:]
        switch (license["status_code"] as? String)?.lowercased() {
        case "granted": status = .granted
        case "denied": status = .denied
        default: status = .other
        }
        switch (license["drm_type"] as? String)?.lowercased() {
        case "adrm": protection = .adrm
        case "mpeg": protection = .mpeg
        case "widevine": protection = .widevine
        case nil: protection = .missing
        default: protection = .other
        }
        rules = (license["license_denial_reasons"] as? [[String: Any]] ?? []).prefix(16).map { value in
            let reason: Reason
            switch (value["rejectionReason"] as? String)?.lowercased() {
            case "customerthrottled": reason = .customerThrottled
            case "requestereligibility": reason = .requesterEligibility
            case "contenteligibility": reason = .contentEligibility
            case nil: reason = .notProvided
            default: reason = .other
            }
            let validation: Validation
            switch (value["validationType"] as? String)?.lowercased() {
            case "client": validation = .client
            case "ownership": validation = .ownership
            case "membership": validation = .membership
            case "aycl": validation = .aycl
            case nil: validation = .notProvided
            default: validation = .other
            }
            return Rule(reason: reason, validation: validation)
        }
        let meta = license["content_metadata"] as? [String: Any]
        let content = meta?["content_url"] as? [String: Any]
        hasOfflineURL = (content?["offline_url"] as? String)?.isEmpty == false
        hasVoucher = (license["license_response"] as? String)?.isEmpty == false
    }
}
struct AudibleResolvedLicense: Sendable {
    let outcome: AudibleLicenseOutcome
    let diagnostic: AudibleLicenseDiagnostic
}
