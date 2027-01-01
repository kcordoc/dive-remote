import Foundation
import Security

/// The Mac this phone controls. The key lives in the Keychain and stays on this device.
struct Pairing: Codable, Equatable, Sendable {
    let url: URL
    let key: String

    var host: String { url.host() ?? "" }
    var macName: String { host.split(separator: ".").first.map(String.init) ?? host }

    init?(url: URL, key: String) {
        // The key goes out with every request, so only an encrypted tailnet address will do.
        guard url.scheme == "https", let host = url.host(), host.hasSuffix(".ts.net"), url.user() == nil, key.count >= 32 else { return nil }
        self.url = url
        self.key = key
    }

    /// `diveremote://pair?url=https://….ts.net:8447&key=…`
    init?(link: URL) {
        guard link.scheme == "diveremote", link.host() == "pair",
              let items = URLComponents(url: link, resolvingAgainstBaseURL: false)?.queryItems,
              let address = items.first(where: { $0.name == "url" })?.value.flatMap(URL.init(string:)),
              let key = items.first(where: { $0.name == "key" })?.value
        else { return nil }
        self.init(url: address, key: key)
    }

    private static var query: [CFString: Any] {
        [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: "\(Bundle.main.bundleIdentifier ?? "diveremote").pairing",
            kSecAttrAccount: "mac",
        ]
    }

    static func load() -> Pairing? {
        var query = query
        query[kSecReturnData] = true
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess, let data = item as? Data else { return nil }
        return try? JSONDecoder().decode(Pairing.self, from: data)
    }

    @discardableResult
    func save() -> Bool {
        guard let data = try? JSONEncoder().encode(self) else { return false }
        Self.erase()
        var item = Self.query
        item[kSecValueData] = data
        item[kSecAttrAccessible] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }

    static func erase() {
        SecItemDelete(query as CFDictionary)
    }
}
