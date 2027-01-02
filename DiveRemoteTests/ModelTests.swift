import Foundation
import Testing
@testable import DiveRemote

@MainActor @Suite(.serialized)
struct ModelTests {
    private let plain = MacAddress(hosts: ["My-Mac.local"], port: 1, fingerprint: Data(count: 32))
    private let both = MacAddress(hosts: ["My-Mac.local", "100.100.1.2"], port: 1, fingerprint: Data(count: 32))

    init() {
        for key in ["route", "recent", "history"] { UserDefaults.standard.removeObject(forKey: key) }
    }

    private func address(_ mac: TestMac) -> MacAddress {
        MacAddress(hosts: ["127.0.0.1"], port: mac.port, fingerprint: TestMac.fingerprint(.right))
    }

    private func pairing(_ mac: TestMac, key: String = "old-key") -> Pairing { Pairing(address: address(mac), key: key, name: "Studio") }

    private func wait(_ done: () -> Bool) async throws {
        for _ in 0..<100 where !done() { try await Task.sleep(for: .milliseconds(50)) }
        try #require(done())
    }

    @Test func everyProblemHasItsOwnWords() {
        let errors: [any Error] = [
            RouteError.unreachable, RouteError.blocked, RouteError.mismatch, RouteError.unsure,
            MacError(status: 401, message: "Wrong or missing key"), MacError(status: 423, message: "The Mac is locked."),
        ]
        var messages = errors.compactMap { Trouble($0, address: plain)?.message }
        let pairingErrors: [any Error] = [RouteError.unsure, MacError(status: 403, message: "x")]
        messages += pairingErrors.compactMap { Trouble(pairing: $0, address: plain)?.message }
        #expect(Set(messages).count == 8)
        #expect(!messages.contains { $0.contains("Tailscale") })
        #expect(Trouble(RouteError.unreachable, address: both)?.message.contains("Tailscale") == true)
        #expect(Trouble(URLError(.timedOut), address: nil)?.message.contains("Tailscale") == true)
        #expect(Trouble(CancellationError(), address: plain) == nil)
    }

    @Test func aRefusedKeyStopsPolling() async throws {
        let mac = try await TestMac("127.0.0.1") { _ in TestMac.response("401 Unauthorized", #"{"error":"Wrong or missing key"}"#) }
        let model = AppModel(pairing(mac)) { _ in true }
        await model.connect()
        #expect(model.trouble == .unpaired)
        #expect(model.pairing != nil)
        let count = mac.requests.count
        try await Task.sleep(for: .milliseconds(1500))
        #expect(mac.requests.count == count)
    }

    @Test func aLockedMacStaysPaired() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            request.path == "/v1/run/status"
                ? TestMac.ok(#"{"running":false,"steps":[],"next":0}"#)
                : TestMac.response("423 Locked", #"{"error":"The Mac is locked. Unlock it to keep going."}"#)
        }
        let model = AppModel(pairing(mac)) { _ in true }
        await model.connect()
        try await Task.sleep(for: .milliseconds(500))
        #expect(model.trouble == .locked("The Mac is locked. Unlock it to keep going."))
        #expect(model.pairing != nil)
    }

    @Test func aFailedPairingKeepsTheOldOne() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            request.path == "/v1/pair" ? TestMac.response("403 Forbidden", #"{"error":"used"}"#) : TestMac.ok("{}")
        }
        let old = pairing(mac)
        var saves = 0
        let model = AppModel(old) { _ in saves += 1; return true }
        model.pair(.code(PairingOffer(address: address(mac), code: "code")))
        try await wait { model.attempt?.trouble != nil }
        #expect(model.attempt?.trouble == .usedCode)
        #expect(model.attempt?.canRetry == false)
        #expect(model.pairing == old)
        #expect(saves == 0)
    }

    @Test func pairingAgainTakesTheNewKey() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            request.path == "/v1/pair" ? TestMac.ok(#"{"key":"new-key","name":"Studio"}"#) : TestMac.ok("{}")
        }
        let model = AppModel(pairing(mac)) { _ in true }
        let offer = PairingOffer(address: address(mac), code: "code")
        #expect(model.isSameMac(.code(offer)))
        model.pair(.code(offer))
        try await wait { model.pairing?.key == "new-key" }
        #expect(model.attempt == nil)
        try await wait { mac.requests.last?.key == "Bearer new-key" }
    }

    @Test func aWindowsPCGetsWindowsKeys() async throws {
        let pc = try await TestMac("127.0.0.1") { request in
            switch request.path {
            case "/v1/pair": TestMac.ok(#"{"key":"new-key","name":"Office","platform":"windows"}"#)
            case "/v1/act": TestMac.ok(#"{"ok":true}"#)
            default: TestMac.ok("{}")
            }
        }
        let model = AppModel(nil) { _ in true }
        #expect(!model.onWindows)
        model.pair(.code(PairingOffer(address: address(pc), code: "code")))
        try await wait { model.pairing?.key == "new-key" }
        #expect(model.pairing?.platform == "windows")
        #expect(model.onWindows)
        model.held = ["win", "shift"]
        model.tapKey("s")
        try await wait { pc.requests.contains { $0.body.contains("shift+win+s") } }
    }

    /// A pairing from `remote.json` doesn't say, so the status does.
    @Test func theStatusSaysWhichComputer() async throws {
        let pc = try await TestMac("127.0.0.1") { request in
            guard request.path == "/v1/status" else { return TestMac.ok(#"{"running":false,"steps":[],"next":0}"#) }
            return TestMac.ok(#"{"platform":"windows","front":{"id":1,"app":"Notepad","title":"","front":true,"minimized":false},"main_model":"m","running":false}"#)
        }
        let model = AppModel(pairing(pc)) { _ in true }
        #expect(!model.onWindows)
        await model.connect()
        #expect(model.onWindows)
    }

    @Test func onlyTheCertificateProvesTheSameMac() async throws {
        let mac = try await TestMac("127.0.0.1")
        let model = AppModel(pairing(mac)) { _ in true }
        #expect(!model.isSameMac(.code(PairingOffer(address: plain, code: "code"))))
        let old = Pairing(url: URL(string: "https://my-mac.example.ts.net")!, key: String(repeating: "k", count: 32))!
        #expect(!model.isSameMac(.ready(old)))
        #expect(!AppModel(old) { _ in true }.isSameMac(.code(PairingOffer(address: plain, code: "code"))))
    }

    @Test func aLinkAlwaysAsksFirst() {
        let link = URL(string: "diveremote://pair?v=2&h=My-Mac.local&p=1&f=\(String(repeating: "A", count: 43))&c=code")!
        let fresh = AppModel(nil) { _ in true }
        fresh.open(link)
        #expect(fresh.attempt == nil)
        fresh.pair(fresh.newPairing!)
        #expect(fresh.newPairing == nil)
        #expect(fresh.attempt?.offer.code == "code")
        fresh.cancelPairing()
        #expect(fresh.attempt == nil)

        let paired = AppModel(Pairing(address: plain, key: "key", name: nil)) { _ in true }
        paired.paste(" \(link)\n")
        #expect(paired.attempt == nil)
        #expect(paired.newPairing != nil)
    }

    @Test func aYesGoesBackWithItsId() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            guard request.path == "/v1/act" else { return TestMac.ok(#"{"running":false,"steps":[],"next":0}"#) }
            return TestMac.ok(request.body.contains(#""approval":31"#) ? #"{"ok":true}"# : #"{"ok":false,"needs_approval":"Delete","approval":31}"#)
        }
        let model = AppModel(pairing(mac)) { _ in true }
        await model.press("delete")
        let asked = try #require(model.approval)
        await model.answer(asked, yes: true)
        #expect(model.approval == nil)
        let acts = mac.requests.filter { $0.path == "/v1/act" }
        #expect(acts.map { $0.body.contains(#""approval":31"#) } == [false, true])
    }

    @Test func aNewLinkGoesInFrontOfWhateverIsOpen() {
        let model = AppModel(Pairing(address: plain, key: "key", name: nil)) { _ in true }
        model.approval = .tap(label: "Send", tool: "click", args: [:], id: nil)
        #expect(model.sheet?.id == "tap-click-Send")
        model.newPairing = .code(PairingOffer(address: both, code: "code"))
        #expect(model.sheet?.id == "pairing")
        model.newPairing = nil
        #expect(model.sheet?.id == "tap-click-Send")
    }

    @Test func aLateAnswerFromTheOldMacIsDropped() async throws {
        let old = try await TestMac("127.0.0.1") { request in
            guard request.path == "/v1/act" else { return TestMac.ok(#"{"running":false,"steps":[],"next":0}"#) }
            Thread.sleep(forTimeInterval: 1)
            return TestMac.response("401 Unauthorized", #"{"error":"Wrong or missing key"}"#)
        }
        let model = AppModel(pairing(old)) { _ in true }
        model.held = ["cmd"]
        async let tap: Void = model.press("return")
        try await wait { old.requests.contains { $0.path == "/v1/act" } }
        let new = Pairing(url: URL(string: "https://my-mac.example.ts.net")!, key: String(repeating: "k", count: 32))!
        model.pair(.ready(new))
        #expect(model.held.isEmpty)
        #expect(model.busyNode == nil)
        await tap
        #expect(model.pairing == new)
        #expect(model.trouble != .unpaired)
        #expect(model.notice == nil)
    }

    @Test func anErrorFromTheLocalModelKeepsTheLockedMessage() async throws {
        let mac = try await TestMac("127.0.0.1") { request in
            switch request.path {
            case "/v1/brain": TestMac.response("500 Internal Server Error", #"{"error":"No such model"}"#)
            case "/v1/run/status": TestMac.ok(#"{"running":false,"steps":[],"next":0}"#)
            default: TestMac.response("423 Locked", #"{"error":"The Mac is locked."}"#)
            }
        }
        let model = AppModel(pairing(mac)) { _ in true }
        await model.connect()
        await model.brain("start")
        #expect(model.notice == "No such model")
        #expect(model.trouble == .locked("The Mac is locked."))
    }

    @Test func pastingSomethingElseSaysSo() {
        let model = AppModel(nil) { _ in true }
        model.paste("buy milk")
        #expect(model.notice?.contains("isn't a pairing link") == true)
        model.notice = nil
        model.paste("https://example.com")
        #expect(model.notice != nil)
        #expect(model.attempt == nil)
    }

    @Test func historyKeepsWhatTheMacForgets() {
        let studio = Pairing(address: plain, key: "k", name: "Studio")
        let other = Pairing(address: MacAddress(hosts: ["pc.local"], port: 1, fingerprint: Data(repeating: 1, count: 32)), key: "k", name: "PC")
        let one = FinishedTask(id: 1, goal: "Open Safari", success: true, summary: "Opened.")
        let two = FinishedTask(id: 2, goal: "Send it", success: false, summary: "No such button.")
        var history = [PastTask]().adding([one], from: studio, watched: true)
        #expect(history.adding([one], from: studio, watched: true) == history)
        history = history.adding([two, one], from: studio, watched: false)
        #expect(history.map(\.goal) == ["Send it", "Open Safari"])
        #expect(history.map(\.watched) == [false, true])
        // Another computer counts from one too.
        history = history.adding([one], from: other, watched: true)
        #expect(history.map(\.macName) == ["PC", "Studio", "Studio"])
        // BUA Dive restarted, then did the very same task again under the same number.
        history = history.adding([], from: studio, watched: true).adding([one], from: studio, watched: true)
        #expect(history.count == 4)
        for id in 10..<200 { history = history.adding([FinishedTask(id: id, goal: "\(id)", success: true, summary: "")], from: studio, watched: true) }
        #expect(history.count == 100)
        #expect(history.first?.goal == "199")
    }

    @Test func historyOutlivesTheApp() async throws {
        defer { Pairing.erase() }
        let mac = try await TestMac("127.0.0.1") { request in
            request.path == "/v1/run/status"
                ? TestMac.ok(#"{"running":false,"steps":[],"next":0,"done":[{"id":1,"goal":"Open Safari","success":true,"summary":"Opened."}]}"#)
                : TestMac.response("423 Locked", #"{"error":"The Mac is locked."}"#)
        }
        let model = AppModel(pairing(mac)) { _ in true }
        await model.connect()
        try await wait { !model.history.isEmpty }
        #expect(model.history.first?.watched == false)
        let next = AppModel(pairing(mac)) { _ in true }
        #expect(next.history == model.history)
        await next.connect()
        try await wait { !next.finished.isEmpty }
        #expect(next.history == model.history)
        next.unpair()
        #expect(AppModel(nil) { _ in true }.history.isEmpty)
    }

    #if targetEnvironment(simulator)
    @Test func savingReplacesTheOldPairing() {
        defer { Pairing.erase() }
        let first = Pairing(address: plain, key: "one", name: nil), second = Pairing(address: both, key: "two", name: "Studio")
        #expect(first.save())
        #expect(second.save())
        #expect(Pairing.load() == second)
    }
    #endif
}
