import Foundation
import Network
import Security

/// The computer this phone controls, a Mac or a Windows PC. The code calls either one the Mac. The key lives in the Keychain and stays on this device.
struct Pairing: Codable, Equatable, Sendable {
    let url: URL
    let key: String
    /// Set when the Mac made the pairing itself, missing when it came from `remote.json`.
    var name: String?
    var address: MacAddress?
    /// "macos" or "windows", missing when the pairing came from an older BUA Dive or `remote.json`.
    var platform: String?

    var host: String { url.host() ?? "" }
    var macName: String { name ?? host.split(separator: ".").first.map(String.init) ?? host }

    init?(url: URL, key: String) {
        // The key goes out with every request, so only an encrypted tailnet address will do.
        guard url.scheme == "https", let host = url.host(), host.hasSuffix(".ts.net"), url.user() == nil, key.count >= 32 else { return nil }
        self.url = url
        self.key = key
    }

    init(address: MacAddress, key: String, name: String?, platform: String? = nil) {
        url = address.url(address.hosts[0])
        self.key = key
        self.name = name
        self.address = address
        self.platform = platform
    }

    /// `diveremote://pair?url=https://….ts.net:8447&key=…`
    init?(link: URL) {
        guard link.scheme == "diveremote", link.host() == "pair",
              let items = URLComponents(url: link, resolvingAgainstBaseURL: false)?.queryItems,
              let address = items.value("url").flatMap(URL.init(string:)),
              let key = items.value("key")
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
        let values: [CFString: Any] = [kSecValueData: data, kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        // Replaces the old pairing in place, so a failed save leaves it working.
        let status = SecItemUpdate(Self.query as CFDictionary, values as CFDictionary)
        guard status == errSecItemNotFound else { return status == errSecSuccess }
        return SecItemAdd(Self.query.merging(values) { $1 } as CFDictionary, nil) == errSecSuccess
    }

    static func erase() {
        SecItemDelete(query as CFDictionary)
    }
}

/// Where a Mac may answer, and the certificate it has to show.
struct MacAddress: Codable, Equatable, Sendable {
    /// In the order to try them: its name, its Wi-Fi or Ethernet addresses, then Tailscale's.
    let hosts: [String]
    let port: Int
    /// SHA-256 of the certificate.
    let fingerprint: Data

    var macName: String { hosts[0].hasSuffix(".local") ? String(hosts[0].dropLast(6)) : hosts[0] }
    var hasTailscale: Bool { hosts.contains(where: Self.isTailscale) }

    func url(_ host: String) -> URL { URL(string: "https://\(host):\(port)")! }

    static func isTailscale(_ host: String) -> Bool {
        guard let ip = bytes(host) else { return false }
        return ip[0] == 100 && (64..<128).contains(ip[1])
    }

    /// Only names and addresses that stay on the user's own networks.
    static func isNearby(_ host: String) -> Bool {
        guard let ip = bytes(host) else { return host.wholeMatch(of: /[A-Za-z0-9-]{1,63}\.local/) != nil }
        return ip[0] == 10 || (ip[0] == 172 && (16..<32).contains(ip[1])) || (ip[0] == 192 && ip[1] == 168) || isTailscale(host)
    }

    private static func bytes(_ host: String) -> [UInt8]? {
        guard let ip = IPv4Address(host), "\(ip)" == host else { return nil }
        return [UInt8](ip.rawValue)
    }
}

/// A one-time code from the Mac, which it trades for a key.
struct PairingOffer: Equatable, Sendable {
    let address: MacAddress
    let code: String
}

extension PairingOffer {
    /// `diveremote://pair?v=2&h=My-Mac.local,192.168.1.5&p=47847&f=…&c=…`
    init?(link: URL) {
        guard link.scheme == "diveremote", link.host() == "pair",
              let items = URLComponents(url: link, resolvingAgainstBaseURL: false)?.queryItems,
              items.value("v") == "2",
              let hosts = items.value("h")?.split(separator: ",", omittingEmptySubsequences: false).map(String.init),
              (1...6).contains(hosts.count), hosts.allSatisfy(MacAddress.isNearby),
              let port = items.value("p").flatMap(Int.init), (1...65535).contains(port),
              let fingerprint = items.value("f").flatMap(Data.init(base64URL:)), fingerprint.count == 32,
              let code = items.value("c"), !code.isEmpty
        else { return nil }
        self.init(address: MacAddress(hosts: hosts, port: port, fingerprint: fingerprint), code: code)
    }
}

private extension [URLQueryItem] {
    func value(_ name: String) -> String? { first { $0.name == name }?.value }
}

private extension Data {
    init?(base64URL text: String) {
        let text = text.replacing("-", with: "+").replacing("_", with: "/")
        self.init(base64Encoded: text + String(repeating: "=", count: (4 - text.count % 4) % 4))
    }
}
