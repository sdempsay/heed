import Foundation
import Security

/// Supplies the shared API key sent as `X-Heed-Api-Key` on every request.
public protocol ApiKeyProviding: Sendable {
    /// Returns the current API key, or throws `ApiKeyError`.
    func apiKey() throws -> String
}

/// Why the API key could not be read.
public enum ApiKeyError: Error {
    /// The Keychain has no API key item for the service/account.
    case keyMissing(service: String, account: String)

    /// The Keychain refused or failed the lookup (`OSStatus` attached).
    case keychainUnavailable(status: Int32)

    /// The Keychain item exists but is empty or not UTF-8 text.
    case keyMalformed
}

/// Reads one generic-password item from a keychain. Abstracted so key
/// handling is unit-testable without touching the real Keychain.
public protocol KeychainReading: Sendable {
    /// Returns the item's secret bytes, or nil when no item exists. Throws
    /// `ApiKeyError.keychainUnavailable` for any other failure.
    func readPassword(service: String, account: String) throws -> Data?
}

/// The real login Keychain, read through the Security framework.
public struct SecurityKeychainReader: KeychainReading {
    public init() {}

    public func readPassword(service: String, account: String) throws -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        switch status {
        case errSecSuccess:
            return item as? Data
        case errSecItemNotFound:
            return nil
        default:
            throw ApiKeyError.keychainUnavailable(status: status)
        }
    }
}

/// Reads the API key from the macOS Keychain. There is deliberately no
/// plaintext-file fallback: if the Keychain has no key, the lookup fails.
/// Store it with
/// `security add-generic-password -s org.dempsay.heed.agent -a api-key -w`.
public struct KeychainApiKeyProvider: ApiKeyProviding {
    private let reader: any KeychainReading
    private let service: String
    private let account: String

    /// Creates a provider. `reader`, `service`, and `account` are
    /// injectable for tests.
    public init(reader: any KeychainReading = SecurityKeychainReader(),
                service: String = HeedDefaults.keychainService,
                account: String = HeedDefaults.keychainAccount) {
        self.reader = reader
        self.service = service
        self.account = account
    }

    public func apiKey() throws -> String {
        guard let data = try reader.readPassword(service: service, account: account) else {
            throw ApiKeyError.keyMissing(service: service, account: account)
        }
        guard let text = String(data: data, encoding: .utf8) else {
            throw ApiKeyError.keyMalformed
        }
        let key = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else { throw ApiKeyError.keyMalformed }
        return key
    }
}
