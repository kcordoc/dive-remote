import Foundation
import Testing
@testable import DiveRemote

struct PairingTests {
    private let print = String(repeating: "A", count: 43)

    private func offer(v: String = "2", h: String = "My-Mac.local,192.168.1.5,100.100.1.2", p: String = "47847", f: String? = nil, c: String = "&c=code") -> PairingOffer? {
        PairingOffer(link: URL(string: "diveremote://pair?v=\(v)&h=\(h)&p=\(p)&f=\(f ?? print)\(c)")!)
    }

    @Test func savedByTheFirstVersion() throws {
        let saved = #"{"url":"https:\/\/my-mac.example.ts.net:8447","key":"0123456789abcdef0123456789abcdef"}"#
        let pairing = try JSONDecoder().decode(Pairing.self, from: Data(saved.utf8))
        #expect(pairing.macName == "my-mac")
        #expect(pairing.address == nil)
        #expect(MacClient(pairing).route == nil)
    }

    @Test func savesTheNewKind() throws {
        let address = try #require(offer()).address
        let pairing = Pairing(address: address, key: "key", name: "Studio")
        let loaded = try JSONDecoder().decode(Pairing.self, from: JSONEncoder().encode(pairing))
        #expect(loaded == pairing)
        #expect(loaded.macName == "Studio")
    }

    @Test func readsBothLinks() throws {
        let old = URL(string: "diveremote://pair?url=https://my-mac.example.ts.net:8447&key=0123456789abcdef0123456789abcdef")!
        #expect(Pairing(link: old)?.macName == "my-mac")
        #expect(PairingOffer(link: old) == nil)

        let new = try #require(offer())
        #expect(new.address.hosts == ["My-Mac.local", "192.168.1.5", "100.100.1.2"])
        #expect(new.address.port == 47847)
        #expect(new.address.fingerprint == Data(count: 32))
        #expect(new.address.hasTailscale)
        #expect(new.code == "code")
    }

    @Test(arguments: [
        "8.8.8.8", "192.168.1.5,8.8.8.8", "172.32.0.1", "100.128.0.1", "example.com", "a.b.local", "x@evil.local", "10.1", "127.0.0.1", "", "10.0.0.1,",
        "10.0.0.1,10.0.0.2,10.0.0.3,10.0.0.4,10.0.0.5,10.0.0.6,10.0.0.7",
    ])
    func refusesAddresses(_ hosts: String) { #expect(offer(h: hosts) == nil) }

    @Test func refusesBrokenLinks() {
        #expect(offer(v: "3") == nil)
        #expect(offer(p: "0") == nil)
        #expect(offer(p: "70000") == nil)
        #expect(offer(f: String(repeating: "A", count: 42)) == nil)
        #expect(offer(c: "") == nil)
        #expect(offer(c: "&c=") == nil)
    }
}
