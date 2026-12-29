import Foundation
import Security

// Store operation identifiers before sending. A relaunch can check an uncertain
// receipt without keeping chat text on disk or reissuing a command.
struct Vault: Codable {
    var computers: [Computer] = []
    var selectedComputer: String?
    var pending: [Operation] = []

    private static let match: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "dev.codexlan.remote.ios.v1",
        kSecAttrAccount as String: "profiles"
    ]

    static func load() throws -> Vault {
        var query = match
        query[kSecReturnData as String] = true
        var result: CFTypeRef?
        let code = SecItemCopyMatching(query as CFDictionary, &result)
        if code == errSecItemNotFound { return Vault() }
        guard code == errSecSuccess, let bytes = result as? Data,
              let vault = try? JSONDecoder().decode(Vault.self, from: bytes) else { throw LANError.credentials }
        return vault
    }

    func save() throws {
        let fields = [kSecValueData as String: try JSONEncoder().encode(self),
                      kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly] as [String: Any]
        let result = SecItemUpdate(Self.match as CFDictionary, fields as CFDictionary)
        if result == errSecItemNotFound {
            let request = Self.match.merging(fields) { _, new in new }
            guard SecItemAdd(request as CFDictionary, nil) == errSecSuccess else { throw LANError.credentials }
        } else if result != errSecSuccess {
            throw LANError.credentials
        }
    }
}
