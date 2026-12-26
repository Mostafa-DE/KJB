import Foundation
import Security

/// What KJB leaves for its notification extension, as NotifyKeys.kt writes it: one keychain item on this iPhone, there once it was
/// unlocked after a restart, never in a backup or on another device. KJB writes it, the extension only reads it.
struct NotifyItem: Decodable {
    struct Friend: Decodable {
        let box: String
        let key: String
        let name: String
        let level: Int
    }

    let openCamps: Bool
    let asks: Bool
    let friends: [Friend]

    /// `item` in place of the one before, nil for none; false when it could not be written.
    static func put(_ item: String?, service: String = kept) -> Bool {
        guard let item else {
            let gone = SecItemDelete(query(service) as CFDictionary)
            return gone == errSecSuccess || gone == errSecItemNotFound
        }
        let new: [CFString: Any] = [kSecValueData: Data(item.utf8), kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        let changed = SecItemUpdate(query(service) as CFDictionary, new as CFDictionary)
        guard changed == errSecItemNotFound else { return changed == errSecSuccess }
        return SecItemAdd(query(service).merging(new) { $1 } as CFDictionary, nil) == errSecSuccess
    }

    static func read(service: String = kept) -> NotifyItem? {
        var found: CFTypeRef?
        let one = query(service).merging([kSecReturnData: true]) { $1 }
        guard SecItemCopyMatching(one as CFDictionary, &found) == errSecSuccess, let data = found as? Data else { return nil }
        return try? JSONDecoder().decode(NotifyItem.self, from: data)
    }

    static let kept = "app.lyrify.kjb.notify"

    /// No access group: KJB's own is the one it writes to, and the extension's entitlement lets it look there.
    private static func query(_ service: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: "huddle", kSecAttrSynchronizable: false]
    }
}
