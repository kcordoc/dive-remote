import CryptoKit
import Foundation
import Network
import Security

/// A small HTTPS server on this machine that stands in for the Mac.
final class TestMac: @unchecked Sendable {
    /// Certificates made for these tests. Nothing else uses them.
    enum Certificate: String {
        case right = "MIIDGgIBAzCCAuAGCSqGSIb3DQEHAaCCAtEEggLNMIICyTCCAb8GCSqGSIb3DQEHBqCCAbAwggGsAgEAMIIBpQYJKoZIhvcNAQcBMBwGCiqGSIb3DQEMAQYwDgQIqZ74Cu6KH/0CAggAgIIBeG+t1c5+44MKWGjo+k4VZ8SJLYzCgrV5JrrqMss9JYhpy30+K3cYarA3L0BGrqKACgTCEsTDLYLz2CZNInUkLw0Wp9Rb41WrMzXIGSv5wo1nrco2fLdkBruiRtRoUwomtwwCzl6JpCX8axu6K9QVOg9mt4dN97EwLc6Cz9ctYa/uHBHIgwx22NMJNGMFlGasE/R3GYvZ6drPdkSZBiNBcgtWOJ+z9ERnA1/e7rz9tPL/eziK4gKcCVQLs/vuwFXG5DStumrSQtCawhzz6avcO3NuzOhkGmF6NJDtywJzHj97hCMZzIYgIZIVLouA2L0+KA90OP7rvuIB748h15JPc07KhYcV49Lcs3B8ZyzpqSmoNEfnB2sCzKK3R0hZ4qj0x4Y1ZRdcoMdRTyNt/yqL4kDZmtuFAzfi/vUIhvBMytgaMdjmZNf5U1QveL3fgpEaOnOg1dPZVZiuzpkp5JKgfRZeNfJ6V1Q3etgcTCpKJJrHzm1/fmx9p/wwggECBgkqhkiG9w0BBwGggfQEgfEwge4wgesGCyqGSIb3DQEMCgECoIG0MIGxMBwGCiqGSIb3DQEMAQMwDgQI9gqvzTzANwICAggABIGQjA1+r+FVa3zxfRksRtRpMN/RB2basPIlrG63f5HdYjlzTVIOEPg+JpJ1A6riod2d65A1pkPpZLo7XgiMz2pNOGH4AP7tbfQ8JaQkQ3w47EuZiJsDsUJh3SzUG34UdNjT4Yey4cTDKc+Kf8tLOf0zE7D/x5VCddI8U+p5ptJgTzertQPCTRY1cWRTM0gjH1EGMSUwIwYJKoZIhvcNAQkVMRYEFGx/rFYDFfNNNsw33bc6qaTYzFavMDEwITAJBgUrDgMCGgUABBREcovhEP8n7wJKLXcpim3NEuVZ1gQIFkMRgZGaSpYCAggA"
        case wrong = "MIIDGgIBAzCCAuAGCSqGSIb3DQEHAaCCAtEEggLNMIICyTCCAb8GCSqGSIb3DQEHBqCCAbAwggGsAgEAMIIBpQYJKoZIhvcNAQcBMBwGCiqGSIb3DQEMAQYwDgQI1GznuAUm7ZcCAggAgIIBeIr8GcmFh+iCdoQy+HZWWE/y8XKupPYv4zmm9OHx+Rej5a9505y6MtSex375A2o/Fp94zCGAVqytLgBr1sKFa4Jz22Jp1Qq+N4wqyy9qUTW46bPpEJmywrMd3LALvGQKh6sJu+EjNss+G9G8wKheFuwbFySDZ52bUapa3tzcrhBCrYGq6obmNAhHVPDdfbDOXMRqop6defDykBA3VU8aB09oY40bZ7vvwwM55g/vljW7Ds2EWxhd4Z2H+Zj3nryqPCmCl3hlR7tFBtR6t4lhvDehhf3bd+CWmq/eiyMVUCMRJ+enRS4av6e2N0WoTfDyEsxiIeAH+Qj+ANo4gz0z4SfXUw5bS7JjY2JGciDiSlo72vsmL9YtB+TIe1iyZvf027dpjKI+CAgewPBNp28qG0RwvfxI3UAOZFPmgxoUVl09mWYRh2BlNyB+nEGS3CKA/uHNSDr6OlblfFApcIgX53oG342BP1TFWd3poBNDCIEL2T42I7csYR0wggECBgkqhkiG9w0BBwGggfQEgfEwge4wgesGCyqGSIb3DQEMCgECoIG0MIGxMBwGCiqGSIb3DQEMAQMwDgQI2ZK9cpLEwYACAggABIGQec7AEcg0GiNCbWJaVj6LIQuy+AOg3tLbVIh0e+6QZ/5RdKwWsTXjFhXTgb4KxaxoQN9rVAi5rcktgbSudeunlnPBCGiLtQb4b4E6rb85s8zDsbOaWtk3oWY3yNtaKui3TlBkRIHdP1HetKkKN3oCUduJV8s0JSeNJZ0Ko54SWwCuzpPMX0ITjCLj1MeXbEOIMSUwIwYJKoZIhvcNAQkVMRYEFAAUJKJ8RNY+q32psD/BH1U0fZneMDEwITAJBgUrDgMCGgUABBQlsFwPVj28Y1c1MWYeIzdIaefFsQQIn4/V1edZHzcCAggA"
    }

    struct Request: Equatable {
        let path: String
        let key: String?
        let body: String
    }

    private let queue = DispatchQueue(label: "test-mac")
    private let listener: NWListener
    private let reply: @Sendable (Request) -> String?
    private var seen: [Request] = []

    var requests: [Request] { queue.sync { seen } }
    var port: Int { Int(listener.port!.rawValue) }

    /// `reply` returns the whole response, or nil to hang up without one.
    init(_ host: String, port: Int = 0, certificate: Certificate = .right, reply: @escaping @Sendable (Request) -> String? = { _ in TestMac.ok("{}") }) async throws {
        self.reply = reply
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, sec_identity_create(Self.identity(certificate))!)
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv13)
        let parameters = NWParameters(tls: tls)
        parameters.requiredLocalEndpoint = .hostPort(host: .init(host), port: .init(rawValue: UInt16(port))!)
        listener = try NWListener(using: parameters)
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { return }
            connection.start(queue: queue)
            read(connection, Data())
        }
        try await withCheckedThrowingContinuation { (ready: CheckedContinuation<Void, any Error>) in
            listener.stateUpdateHandler = { [listener] state in
                switch state {
                case .ready: ready.resume()
                case .failed(let error): ready.resume(throwing: error)
                default: return
                }
                listener.stateUpdateHandler = nil
            }
            listener.start(queue: queue)
        }
    }

    deinit { listener.cancel() }

    func stop() { listener.cancel() }

    static func ok(_ body: String) -> String { response("200 OK", body) }

    static func response(_ status: String, _ body: String, headers: String = "") -> String {
        "HTTP/1.1 \(status)\r\n\(headers)Content-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
    }

    static func fingerprint(_ certificate: Certificate) -> Data {
        var found: SecCertificate?
        SecIdentityCopyCertificate(identity(certificate), &found)
        return Data(SHA256.hash(data: SecCertificateCopyData(found!) as Data))
    }

    private static func identity(_ certificate: Certificate) -> SecIdentity {
        var items: CFArray?
        let status = SecPKCS12Import(Data(base64Encoded: certificate.rawValue)! as CFData, [kSecImportExportPassphrase: "test"] as CFDictionary, &items)
        precondition(status == errSecSuccess, "import failed: \(status)")
        return (items as! [[CFString: Any]])[0][kSecImportItemIdentity] as! SecIdentity
    }

    private func read(_ connection: NWConnection, _ sofar: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, done, error in
            guard let self else { return }
            let all = sofar + (data ?? Data())
            guard let request = Self.parse(all) else {
                if done || error != nil { connection.cancel() } else { read(connection, all) }
                return
            }
            seen.append(request)
            guard let text = reply(request) else { return connection.forceCancel() }
            connection.send(content: Data(text.utf8), isComplete: true, completion: .contentProcessed { _ in connection.cancel() })
        }
    }

    private static func parse(_ data: Data) -> Request? {
        guard let parts = String(data: data, encoding: .utf8)?.split(separator: "\r\n\r\n", maxSplits: 1, omittingEmptySubsequences: false), parts.count == 2 else { return nil }
        let lines = parts[0].components(separatedBy: "\r\n")
        func header(_ name: String) -> String? {
            lines.first { $0.lowercased().hasPrefix(name + ": ") }.map { String($0.dropFirst(name.count + 2)) }
        }
        guard parts[1].utf8.count >= Int(header("content-length") ?? "0")! else { return nil }
        return Request(path: lines[0].components(separatedBy: " ")[1], key: header("authorization"), body: String(parts[1]))
    }
}
