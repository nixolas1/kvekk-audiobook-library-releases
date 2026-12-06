import Foundation
import Security

protocol AccountSecretStore: Sendable {
    func read(account: String) throws -> Data?
    func write(_ data: Data, account: String) throws
    func remove(account: String) throws
}

struct KeychainAccountSecretStore: AccountSecretStore {
    /// QA gets its own service namespace; no credentials enter UserDefaults or backups.
    let service: String
    init(namespace: String = "personal") {
        service = "app.mybooks.native.accounts." + namespace
    }
    private func query(_ account: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: account,
         kSecAttrSynchronizable: false]
    }
    func read(account: String) throws -> Data? {
        var q = query(account); q[kSecReturnData] = true; q[kSecMatchLimit] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = item as? Data else { throw AudibleError.keychain(status) }
        return data
    }
    func write(_ data: Data, account: String) throws {
        let q = query(account)
        let attributes: [CFString: Any] = [kSecValueData: data, kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        let status = SecItemUpdate(q as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            var entry = q; attributes.forEach { entry[$0] = $1 }
            let added = SecItemAdd(entry as CFDictionary, nil)
            guard added == errSecSuccess else { throw AudibleError.keychain(added) }
        } else if status != errSecSuccess { throw AudibleError.keychain(status) }
    }
    func remove(account: String) throws {
        let status = SecItemDelete(query(account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw AudibleError.keychain(status) }
    }
}
