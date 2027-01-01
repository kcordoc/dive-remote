import CryptoKit
import Foundation
import Network

typealias JSONBody = [String: any Sendable]

struct MacError: LocalizedError {
    let status: Int
    let message: String

    var errorDescription: String? { message }
    /// The Mac's screen no longer matches the list on the phone.
    var isStale: Bool { status == 409 }
}

struct MacWindow: Decodable, Identifiable, Hashable, Sendable {
    let id: Int
    let app: String
    let title: String
    let front: Bool
    let minimized: Bool
}

struct MacNode: Decodable, Identifiable, Hashable, Sendable {
    let id: String
    let role: String
    let name: String
    let help: String?
    let state: String?
    let value: String?
    let interactive: Bool
    let enabled: Bool
    let focused: Bool
    let protected: Bool
    let x: Int
    let y: Int
    let w: Int
    let h: Int
}

struct MacApp: Decodable, Identifiable, Hashable, Sendable {
    let name: String
    let target: String
    var id: String { target }
}

struct RunStep: Decodable, Identifiable, Hashable, Sendable {
    let n: Int
    let kind: String
    let title: String
    var id: Int { n }
    /// The Mac ends each step with how long it took, such as "(15ms)".
    var label: String { title.replacing(/\s\(\d+ ?ms\)$/, with: "") }
}

struct StatusReply: Decodable, Sendable {
    /// Missing from an older BUA Dive, which only answers phones on a Mac.
    let platform: String?
    let front: MacWindow
    let main_model: String
    let local_model: String?
    let local_control: Bool?
    let models: [ModelChoice]?
    let running: Bool
}

struct ModelChoice: Decodable, Identifiable, Sendable {
    let id: String
    let name: String
}

struct ObserveReply: Decodable, Sendable {
    let snapshot: Int
    let window: MacWindow
    let sparse: Bool
    let nodes: [MacNode]
}

struct ActReply: Decodable, Sendable {
    let ok: Bool
    let needs_approval: String?
    /// Goes back with the same action once the user says yes.
    let approval: Int?
}

struct AppsReply: Decodable, Sendable {
    let windows: [MacWindow]
    let apps: [MacApp]
}

struct RunReply: Decodable, Sendable {
    struct Pending: Decodable, Hashable, Sendable {
        let id: Int
        let action: String
        let target: String
    }

    let running: Bool
    let pending: Pending?
    let goal: String?
    let brain: String?
    let steps: [RunStep]
    let next: Int
    let success: Bool?
    let summary: String?
    let run: Int?
    let queue: [QueuedTask]?
    let done: [FinishedTask]?
}

struct QueuedTask: Decodable, Identifiable, Hashable, Sendable {
    let id: Int
    let goal: String
    let brain: String
}

struct FinishedTask: Decodable, Identifiable, Hashable, Sendable {
    let id: Int
    let goal: String
    let success: Bool
    let summary: String
}

struct StartReply: Decodable, Sendable {
    let ok: Bool
    let queued: Bool?
}

struct PointerReply: Decodable, Sendable {
    let x: Int
    let y: Int
}

struct BrainReply: Decodable, Sendable {
    let loaded: Bool
    let text: String
}

struct OKReply: Decodable, Sendable {
    let ok: Bool
}

struct ScreenShot: Sendable {
    let jpeg: Data
    /// The part of the Mac's screen the picture shows, in the coordinates a click uses.
    let rect: CGRect
}

/// One look at the Mac. `shot` is nil when nothing changed since the frame the phone already has.
struct ScreenFrame: Sendable {
    let shot: ScreenShot?
    let id: String?
    let pointer: CGPoint?
}

/// Talks to BUA Dive on the Mac: JSON over HTTPS, reachable only over the user's own networks.
struct MacClient: Sendable {
    let pairing: Pairing
    /// Finds a Mac that made the pairing itself. Other pairings have one fixed address.
    let route: MacRoute?

    /// Requests that change nothing, so a lost reply doesn't matter.
    private static let looks: Set = ["status", "observe", "run/status", "screen", "apps"]

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.waitsForConnectivity = false
        return URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }()

    init(_ pairing: Pairing) {
        self.pairing = pairing
        route = pairing.address.map { MacRoute($0, key: pairing.key) }
    }

    /// Trades the code for a key. Keeps looking for the Mac for a while, because nothing gets
    /// through until the user answers the local network prompt.
    static func pair(_ offer: PairingOffer, patience: Duration = .seconds(30)) async throws -> Pairing {
        struct Reply: Decodable { let key: String, name: String?, platform: String? }
        let route = MacRoute(offer.address, key: nil)
        let deadline = ContinuousClock.now + patience
        while true {
            do {
                try await route.find()
                break
            } catch let error as RouteError where error != .mismatch && ContinuousClock.now < deadline {
                try await Task.sleep(for: .seconds(1))
            }
        }
        let (data, _) = try answer(try await route.send("pair", ["code": offer.code], timeout: 20))
        let reply = try JSONDecoder().decode(Reply.self, from: data)
        return Pairing(address: offer.address, key: reply.key, name: reply.name, platform: reply.platform)
    }

    /// `look` marks a request that changes nothing on a path that otherwise does.
    func call<Reply: Decodable>(_ path: String, _ body: JSONBody = [:], timeout: TimeInterval = 20, look: Bool = false) async throws -> Reply {
        try JSONDecoder().decode(Reply.self, from: try await send(path, body, timeout: timeout, look: look).0)
    }

    func screen(_ region: CGRect? = nil, since: String? = nil) async throws -> ScreenFrame {
        var body: JSONBody = [:]
        if let region {
            body = ["x": Int(region.minX), "y": Int(region.minY), "w": Int(region.width), "h": Int(region.height)]
        }
        if let since { body["since"] = since }
        let (data, response) = try await send("screen", body, timeout: 20)
        let spot = (response.value(forHTTPHeaderField: "X-Pointer") ?? "").split(separator: ",").compactMap { Double($0) }
        let pointer = spot.count == 2 ? CGPoint(x: spot[0], y: spot[1]) : nil
        let id = response.value(forHTTPHeaderField: "X-Frame")
        if response.statusCode == 204 { return ScreenFrame(shot: nil, id: id, pointer: pointer) }
        let parts = (response.value(forHTTPHeaderField: "X-Screen-Rect") ?? "").split(separator: ",").compactMap { Double($0) }
        guard parts.count == 4, parts[2] > 0, parts[3] > 0 else {
            throw MacError(status: 0, message: "The computer sent a picture without its position.")
        }
        let shot = ScreenShot(jpeg: data, rect: CGRect(x: parts[0], y: parts[1], width: parts[2], height: parts[3]))
        return ScreenFrame(shot: shot, id: id, pointer: pointer)
    }

    private func send(_ path: String, _ body: JSONBody, timeout: TimeInterval, look: Bool = false) async throws -> (Data, HTTPURLResponse) {
        do {
            if let route { return try Self.answer(try await route.send(path, body, timeout: timeout)) }
            let request = try Self.request(pairing.url, path, body, key: pairing.key, timeout: timeout)
            return try Self.answer(try await Self.session.data(for: request))
        } catch let error as URLError where error.code != .cancelled {
            let problem = RouteError(error)
            throw problem == .unsure && (look || Self.looks.contains(path)) ? .unreachable : problem
        } catch RouteError.unsure where look || Self.looks.contains(path) {
            throw RouteError.unreachable
        }
    }

    fileprivate static func request(_ base: URL, _ path: String, _ body: JSONBody, key: String?, timeout: TimeInterval) throws -> URLRequest {
        var request = URLRequest(url: base.appending(path: "v1/\(path)"), timeoutInterval: timeout)
        request.httpMethod = "POST"
        if let key { request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization") }
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        return request
    }

    private static func answer(_ reply: (data: Data, response: URLResponse)) throws -> (Data, HTTPURLResponse) {
        guard let http = reply.response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard http.statusCode == 200 || http.statusCode == 204 else {
            let error = try? JSONDecoder().decode([String: String].self, from: reply.data)
            let fallback = http.statusCode == 502 ? "BUA Dive isn't running on the computer." : "The computer answered with error \(http.statusCode)."
            throw MacError(status: http.statusCode, message: error?["error"] ?? fallback)
        }
        return (reply.data, http)
    }
}

enum RouteError: Error {
    /// No address answered.
    case unreachable
    /// iOS kept the app off the local network.
    case blocked
    /// Something answered, but not with the paired Mac's certificate.
    case mismatch
    /// The request went out and no reply came back.
    case unsure

    /// For a request that failed on the way.
    init(_ error: URLError) {
        self = switch error.code {
        case .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed, .notConnectedToInternet: .unreachable
        default: .unsure
        }
    }
}

/// Picks the address a paired Mac answers on, and sends requests only there.
actor MacRoute {
    private let address: MacAddress
    private let key: String?
    private let session: URLSession
    private let network = NWPathMonitor()
    private var path: NWPath?
    private var current: String?
    private var search: Task<String, any Error>?
    /// The address that worked last, where the next search starts.
    private var last: String? {
        didSet { UserDefaults.standard.set(last, forKey: "route") }
    }

    init(_ address: MacAddress, key: String?) {
        self.address = address
        self.key = key
        last = UserDefaults.standard.string(forKey: "route")
        let config = URLSessionConfiguration.ephemeral
        config.waitsForConnectivity = false
        config.tlsMinimumSupportedProtocolVersion = .TLSv13
        session = URLSession(configuration: config, delegate: Pin(address.fingerprint), delegateQueue: nil)
        network.pathUpdateHandler = { [weak self] path in Task { await self?.moved(to: path) } }
        network.start(queue: .global())
    }

    deinit {
        network.cancel()
        session.finishTasksAndInvalidate()
    }

    var usesTailscale: Bool? { current.map(MacAddress.isTailscale) }

    /// Looks for the Mac again before the next request.
    func recheck() {
        current = nil
        search?.cancel()
        search = nil
    }

    /// Sends a request once. A request that fails on the way is never repeated, because the Mac
    /// may already have acted on it.
    func send(_ path: String, _ body: JSONBody, timeout: TimeInterval) async throws -> (Data, URLResponse) {
        let host = try await find()
        let request = try MacClient.request(address.url(host), path, body, key: key, timeout: timeout)
        do {
            return try await session.data(for: request)
        } catch let error as URLError {
            try Task.checkCancellation()
            if current == host { current = nil }
            throw error.code == .cancelled ? RouteError.mismatch : RouteError(error)
        }
    }

    @discardableResult
    func find() async throws -> String {
        while true {
            try Task.checkCancellation()
            if let current { return current }
            let mine = search ?? Task { try await probe() }
            search = mine
            let result = await mine.result
            // A recheck replaced this search, so its answer is old.
            if mine.isCancelled { continue }
            if search == mine {
                search = nil
                current = try? result.get()
                if let current { last = current }
            }
            return try current ?? result.get()
        }
    }

    /// Asks each address for the task's status, which changes nothing and doesn't wake the display.
    private func probe() async throws -> String {
        let hosts = address.hosts.filter { $0 == last } + address.hosts.filter { $0 != last }
        var problem = RouteError.unreachable
        for host in hosts {
            let request = try MacClient.request(address.url(host), "run/status", ["after": 0], key: key, timeout: 3)
            do {
                _ = try await session.data(for: request)
                return host
            } catch let error as URLError {
                try Task.checkCancellation()
                if error.code == .cancelled {
                    problem = .mismatch
                } else if error.code == .notConnectedToInternet, problem != .mismatch, !MacAddress.isTailscale(host), onWiFi {
                    problem = .blocked
                }
            }
        }
        throw problem
    }

    private var onWiFi: Bool { path?.status == .satisfied && path?.availableInterfaces.contains { $0.type == .wifi } == true }

    private func moved(to new: NWPath) {
        defer { path = new }
        if let path, path != new { recheck() }
    }
}

/// The key must never follow a redirect to another address.
private class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest
    ) async -> URLRequest? { nil }
}

/// Accepts one certificate. Nothing is sent to a server that shows another one.
private final class Pin: NoRedirects, @unchecked Sendable {
    private let fingerprint: Data

    init(_ fingerprint: Data) { self.fingerprint = fingerprint }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge) async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        guard let trust = challenge.protectionSpace.serverTrust,
              let certificate = (SecTrustCopyCertificateChain(trust) as? [SecCertificate])?.first,
              Data(SHA256.hash(data: SecCertificateCopyData(certificate) as Data)) == fingerprint
        else { return (.cancelAuthenticationChallenge, nil) }
        return (.useCredential, URLCredential(trust: trust))
    }
}
