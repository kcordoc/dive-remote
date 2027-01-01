import Foundation
import Testing
@testable import DiveRemote

/// The two loopback addresses stand in for Wi-Fi and Tailscale.
@Suite(.serialized)
struct RouteTests {
    private let first = "127.0.0.1", second = "[::1]"
    private let key = "secret-key"

    init() { UserDefaults.standard.removeObject(forKey: "route") }

    private func address(_ port: Int) -> MacAddress {
        MacAddress(hosts: [first, second], port: port, fingerprint: TestMac.fingerprint(.right))
    }

    private func client(_ port: Int) -> MacClient { MacClient(Pairing(address: address(port), key: key, name: nil)) }

    @Test func skipsAnotherDevice() async throws {
        let mac = try await TestMac("::1") { _ in TestMac.ok(#"{"ok":true}"#) }
        let other = try await TestMac("127.0.0.1", port: mac.port, certificate: .wrong)
        let _: OKReply = try await client(mac.port).call("run")
        #expect(mac.requests.map(\.path) == ["/v1/run/status", "/v1/run"])
        #expect(mac.requests.allSatisfy { $0.key == "Bearer \(key)" })
        #expect(other.requests.isEmpty)
    }

    @Test func reportsAMismatch() async throws {
        let other = try await TestMac("127.0.0.1", certificate: .wrong)
        await #expect(throws: RouteError.mismatch) { let _: OKReply = try await client(other.port).call("status") }
        #expect(other.requests.isEmpty)
    }

    @Test func startsWhereItWorkedLast() async throws {
        let mac = try await TestMac("::1") { _ in TestMac.ok(#"{"ok":true}"#) }
        let _: OKReply = try await client(mac.port).call("status")
        let wifi = try await TestMac("127.0.0.1", port: mac.port)
        let _: OKReply = try await client(mac.port).call("status")
        #expect(wifi.requests.isEmpty)
        #expect(mac.requests.count == 4)
    }

    @Test func sendsATaskOnce() async throws {
        let mac = try await TestMac("127.0.0.1") { $0.path == "/v1/run" ? nil : TestMac.ok("{}") }
        let spare = try await TestMac("::1", port: mac.port)
        let client = client(mac.port)
        await #expect(throws: RouteError.unsure) { let _: StartReply = try await client.call("run", ["goal": "x"]) }
        #expect(mac.requests.filter { $0.path == "/v1/run" }.count == 1)
        #expect(spare.requests.isEmpty)
    }

    @Test func aLostLookIsOnlyUnreachable() async throws {
        let mac = try await TestMac("127.0.0.1") { $0.path == "/v1/status" ? nil : TestMac.ok("{}") }
        await #expect(throws: RouteError.unreachable) { let _: OKReply = try await client(mac.port).call("status") }
    }

    @Test func movesAfterAFailure() async throws {
        let mac = try await TestMac("127.0.0.1") { _ in TestMac.ok(#"{"ok":true}"#) }
        let spare = try await TestMac("::1", port: mac.port) { _ in TestMac.ok(#"{"ok":true}"#) }
        let client = client(mac.port)
        let _: OKReply = try await client.call("status")
        mac.stop()
        await #expect(throws: RouteError.self) { let _: OKReply = try await client.call("run") }
        #expect(spare.requests.isEmpty)
        let _: OKReply = try await client.call("run")
        #expect(spare.requests.map(\.path) == ["/v1/run/status", "/v1/run"])
    }

    @Test func aRecheckDoesNotLoseARequest() async throws {
        let mac = try await TestMac("127.0.0.1") { _ in TestMac.ok(#"{"ok":true}"#) }
        let client = client(mac.port)
        async let reply: OKReply = client.call("run")
        for _ in 0..<5 { await client.route?.recheck() }
        #expect(try await reply.ok)
        #expect(mac.requests.filter { $0.path == "/v1/run" }.count == 1)
    }

    @Test func aCancelIsNotAMismatch() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            if request.path == "/v1/run" { Thread.sleep(forTimeInterval: 1) }
            return TestMac.ok(#"{"ok":true}"#)
        }
        let client = client(mac.port)
        let request = Task { let _: OKReply = try await client.call("run") }
        try await Task.sleep(for: .milliseconds(500))
        request.cancel()
        await #expect(throws: CancellationError.self) { try await request.value }
    }

    @Test func refusesRedirects() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            request.path == "/v1/run" ? TestMac.response("307 Temporary Redirect", "{}", headers: "Location: /v1/elsewhere\r\n") : TestMac.ok("{}")
        }
        await #expect(throws: MacError.self) { let _: OKReply = try await client(mac.port).call("run") }
        #expect(!mac.requests.contains { $0.path == "/v1/elsewhere" })
    }

    @Test func tradesTheCode() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            request.path == "/v1/pair" ? TestMac.ok(#"{"key":"new-key","name":"Studio"}"#) : TestMac.response("401 Unauthorized", "{}")
        }
        let offer = try offer(mac.port)
        let pairing = try await MacClient.pair(offer)
        #expect(pairing == Pairing(address: offer.address, key: "new-key", name: "Studio"))
        #expect(mac.requests.allSatisfy { $0.key == nil })
        #expect(mac.requests.last?.body == #"{"code":"code"}"#)
    }

    @Test func keepsLookingWhilePairing() async throws {
        let port = try await TestMac("127.0.0.1").port
        let offer = try offer(port)
        let pairing = Task { try await MacClient.pair(offer) }
        try await Task.sleep(for: .milliseconds(1500))
        let mac = try await TestMac("127.0.0.1", port: port) { _ in TestMac.ok(#"{"key":"new-key"}"#) }
        #expect(try await pairing.value.key == "new-key")
        #expect(mac.requests.filter { $0.path == "/v1/pair" }.count == 1)
    }

    @Test func aLostCodeIsNotSentAgain() async throws {
        let mac = try await TestMac("127.0.0.1") { $0.path == "/v1/pair" ? nil : TestMac.ok("{}") }
        let offer = try offer(mac.port)
        await #expect(throws: RouteError.unsure) { try await MacClient.pair(offer) }
        #expect(mac.requests.filter { $0.path == "/v1/pair" }.count == 1)
    }

    private func offer(_ port: Int) throws -> PairingOffer { PairingOffer(address: address(port), code: "code") }
}
