import Foundation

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

/// Talks to BUA Dive on the Mac: JSON over HTTPS, reachable only inside the tailnet.
struct MacClient: Sendable {
    let pairing: Pairing

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.waitsForConnectivity = false
        return URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }()

    func call<Reply: Decodable>(_ path: String, _ body: JSONBody = [:], timeout: TimeInterval = 20) async throws -> Reply {
        try JSONDecoder().decode(Reply.self, from: try await send(path, body, timeout: timeout).0)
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
            throw MacError(status: 0, message: "The Mac sent a picture without its position.")
        }
        let shot = ScreenShot(jpeg: data, rect: CGRect(x: parts[0], y: parts[1], width: parts[2], height: parts[3]))
        return ScreenFrame(shot: shot, id: id, pointer: pointer)
    }

    private func send(_ path: String, _ body: JSONBody, timeout: TimeInterval) async throws -> (Data, HTTPURLResponse) {
        var request = URLRequest(url: pairing.url.appending(path: "v1/\(path)"), timeoutInterval: timeout)
        request.httpMethod = "POST"
        request.setValue("Bearer \(pairing.key)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, response) = try await Self.session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard http.statusCode == 200 || http.statusCode == 204 else {
            let reply = try? JSONDecoder().decode([String: String].self, from: data)
            let fallback = http.statusCode == 502 ? "BUA Dive isn't running on the Mac." : "The Mac answered with error \(http.statusCode)."
            throw MacError(status: http.statusCode, message: reply?["error"] ?? fallback)
        }
        return (data, http)
    }
}

/// The key must never follow a redirect to another address.
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest
    ) async -> URLRequest? { nil }
}
