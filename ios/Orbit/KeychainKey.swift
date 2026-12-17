import Foundation
import Security

/// 32 random bytes that encrypt Orbit's state file, kept in the Keychain
/// (this device only, never synced to iCloud).
enum KeychainKey {
    private static let account = "orbit-storage-key"

    static func get() -> Data {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrAccount as String: account,
            kSecMatchLimit as String: kSecMatchLimitOne,
            kSecReturnData as String: true,
        ]
        // A read can fail for a moment (e.g. right after an install). Never make
        // a new key unless the Keychain says there is none: a new key would
        // lock Orbit out of its own saved state.
        var status = errSecItemNotFound
        for attempt in 0..<10 {
            var out: CFTypeRef?
            status = SecItemCopyMatching(query as CFDictionary, &out)
            if status == errSecSuccess, let d = out as? Data, d.count == 32 { return d }
            if status == errSecItemNotFound { break }
            NSLog("orbit keychain read failed: %d (attempt %d)", status, attempt)
            Thread.sleep(forTimeInterval: 0.3)
        }
        var bytes = [UInt8](repeating: 0, count: 32)
        precondition(SecRandomCopyBytes(kSecRandomDefault, 32, &bytes) == errSecSuccess)
        let data = Data(bytes)
        let add: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrAccount as String: account,
            kSecValueData as String: data,
            // Readable after first unlock so background location updates work.
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let added = SecItemAdd(add as CFDictionary, nil)
        if added == errSecDuplicateItem {
            // There is a key after all: use it, not the one just made.
            var out: CFTypeRef?
            if SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess, let d = out as? Data, d.count == 32 { return d }
        }
        if added != errSecSuccess { NSLog("orbit keychain add failed: %d (read status %d)", added, status) }
        return data
    }
}
