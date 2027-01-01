import SwiftUI

enum AppTab: Hashable {
    case ask, tap, screen, mac
}

/// Something the Mac wants a yes for before it goes ahead.
enum Approval: Identifiable {
    case tap(label: String, tool: String, args: JSONBody)
    case task(RunReply.Pending)

    var id: String {
        switch self {
        case .tap(let label, let tool, _): "tap-\(tool)-\(label)"
        case .task(let pending): "task-\(pending.id)"
        }
    }
}

/// A link the user opened while another pairing is in place.
enum NewPairing {
    case ready(Pairing)
    case code(PairingOffer)

    var macName: String {
        switch self {
        case .ready(let pairing): pairing.macName
        case .code(let offer): offer.address.macName
        }
    }
}

/// A code being traded for a key.
struct PairingAttempt: Identifiable {
    /// How long after opening a link the same code is worth another try.
    static let lifetime: TimeInterval = 120

    let id = UUID()
    let offer: PairingOffer
    let opened = Date.now
    /// Nil while the phone is still trying.
    var trouble: Trouble?

    var canRetry: Bool { trouble?.canRetryCode == true && Date.now < opened + Self.lifetime }
}

@MainActor @Observable
final class AppModel {
    private(set) var pairing: Pairing? {
        didSet { client = pairing.map(MacClient.init) }
    }
    /// Kept between requests, because it remembers where the Mac answered.
    fileprivate var client: MacClient?
    var newPairing: NewPairing?
    private(set) var attempt: PairingAttempt?
    private var trade: Task<Void, Never>?
    private let save: (Pairing) -> Bool
    var tab = AppTab.ask
    var approval: Approval?
    var notice: String?

    fileprivate(set) var trouble: Trouble?
    /// How the phone reaches the Mac, for pairings that have a choice.
    private(set) var connection: String?
    private(set) var status: StatusReply?

    // Tap
    private(set) var window: MacWindow?
    private(set) var rows: [NodeRow] = []
    private(set) var loadingNodes = false
    private(set) var nodesError: String?
    private(set) var busyNode: String?
    private enum Keystroke { case text(String), press(String) }
    private var keys: [Keystroke] = []
    private var sendingKeys = false
    /// Modifiers tapped on the key row, waiting for the next key.
    var held: Set<String> = []
    private var snapshot = 0

    // Mac
    private(set) var windows: [MacWindow] = []
    private(set) var foundApps: [MacApp] = []
    private(set) var brainLoaded: Bool?
    private(set) var brainText: String?
    private(set) var brainBusy = false

    // Ask
    private(set) var running = false
    private(set) var stopping = false
    private(set) var goal: String?
    private(set) var steps: [RunStep] = []
    private(set) var result: (success: Bool, summary: String)?
    private(set) var recent = UserDefaults.standard.stringArray(forKey: "recent") ?? []
    private var nextStep = 0
    private var poll: Task<Void, Never>?
    private var answered: Int?
    private var runID: Int?
    private(set) var queue: [QueuedTask] = []
    /// Newest first, as the Mac keeps them.
    private(set) var finished: [FinishedTask] = []
    var currentRun: Int? { runID }

    // Screen and trackpad
    fileprivate(set) var pointer: CGPoint?
    fileprivate var travel = CGSize.zero
    fileprivate var mover: Task<Void, Never>?
    fileprivate var scrollTravel: CGFloat = 0
    fileprivate var scroller: Task<Void, Never>?

    /// Bumped after every action, so the Screen tab knows its picture is old.
    fileprivate(set) var changes = 0

    init(_ pairing: Pairing? = .load(), save: @escaping (Pairing) -> Bool = { $0.save() }) {
        self.pairing = pairing
        self.save = save
        client = pairing.map(MacClient.init)
    }

    // MARK: Pairing

    func open(_ url: URL) {
        if let offer = PairingOffer(link: url) {
            // The same link can arrive twice while its code is already on the way.
            if let attempt, attempt.offer == offer, attempt.trouble == nil { return }
            if pairing == nil { pair(.code(offer)) } else { newPairing = .code(offer) }
        } else if let new = Pairing(link: url) {
            if pairing == nil { pair(.ready(new)) } else if new != pairing { newPairing = .ready(new) }
        } else {
            notice = "That pairing link isn't valid."
        }
    }

    func paste(_ text: String) {
        guard let url = URL(string: text.trimmingCharacters(in: .whitespacesAndNewlines)), url.scheme == "diveremote" else {
            notice = "That isn't a pairing link. Press Copy link on the Mac, then paste it here."
            return
        }
        open(url)
    }

    /// Only the certificate proves a link comes from the Mac already paired.
    func isSameMac(_ new: NewPairing) -> Bool {
        guard case .code(let offer) = new else { return false }
        return offer.address.fingerprint == pairing?.address?.fingerprint
    }

    func pair(_ new: NewPairing) {
        switch new {
        case .ready(let pairing):
            cancelPairing()
            use(pairing)
        case .code(let offer):
            attempt = PairingAttempt(offer: offer)
            tradeCode()
        }
    }

    func retryPairing() {
        attempt?.trouble = nil
        tradeCode()
    }

    func cancelPairing() {
        trade?.cancel()
        trade = nil
        attempt = nil
    }

    /// The old pairing stays until the Mac has given this phone a key.
    private func tradeCode() {
        guard let offer = attempt?.offer else { return }
        trade?.cancel()
        trade = Task {
            do {
                let new = try await MacClient.pair(offer)
                try Task.checkCancellation()
                attempt = nil
                use(new)
            } catch {
                guard !Task.isCancelled else { return }
                attempt?.trouble = Trouble(pairing: error, address: offer.address)
            }
        }
    }

    private func use(_ new: Pairing) {
        guard save(new) else {
            notice = "The iPhone couldn't save the pairing."
            return
        }
        if let address = new.address, address.fingerprint == pairing?.address?.fingerprint {
            poll?.cancel()
            poll = nil
        } else {
            forget()
        }
        pairing = new
        Task { await connect() }
    }

    func unpair() {
        Pairing.erase()
        forget()
    }

    private func forget() {
        poll?.cancel()
        poll = nil
        pairing = nil
        status = nil
        trouble = nil
        connection = nil
        window = nil
        rows = []
        windows = []
        foundApps = []
        brainLoaded = nil
        brainText = nil
        running = false
        goal = nil
        steps = []
        result = nil
        nextStep = 0
        approval = nil
        runID = nil
        queue = []
        finished = []
        pointer = nil
        travel = .zero
        scrollTravel = 0
    }

    // MARK: Connection

    /// Runs whenever the app comes to the front.
    func connect() async {
        guard let client else { return }
        await client.route?.recheck()
        do {
            status = try await client.call("status")
            trouble = nil
            follow()
        } catch {
            note(error)
            // A task goes on behind the lock screen.
            if case .locked = trouble { follow() }
        }
        await checkConnection()
    }

    func checkConnection() async {
        connection = await client?.route?.usesTailscale.map { $0 ? "Tailscale" : "Wi-Fi" }
    }

    /// Sorts a failure into something that stands in the way of everything, or an answer to one request.
    @discardableResult
    fileprivate func note(_ error: any Error) -> String? {
        guard let new = Trouble(error, address: pairing?.address) else { return nil }
        if case .said = new, (error as? MacError)?.status != 502 { trouble = nil } else { trouble = new }
        if new == .unpaired {
            poll?.cancel()
            poll = nil
            running = false
            stopping = false
        }
        return new.message
    }

    // MARK: Tap

    func observe() async {
        guard let client else { return }
        loadingNodes = true
        defer { loadingNodes = false }
        do {
            var reply: ObserveReply = try await client.call("observe")
            // Web pages fill in their list a moment after the first look.
            if reply.sparse || reply.nodes.isEmpty {
                show(reply)
                try await Task.sleep(for: .milliseconds(700))
                reply = try await client.call("observe")
            }
            show(reply)
            trouble = nil
        } catch {
            guard let message = note(error) else { return }
            nodesError = message
            rows = []
        }
    }

    private func show(_ reply: ObserveReply) {
        snapshot = reply.snapshot
        window = reply.window
        nodesError = nil
        rows = NodeRow.build(reply.nodes)
    }

    func click(_ node: MacNode, _ extra: JSONBody = [:]) async {
        await act("click", extra.merging(["id": node.id]) { $1 }, node: node.id)
    }

    /// Types into one field, or wherever the Mac's cursor is.
    func type(_ text: String, into node: MacNode?, replace: Bool, pressReturn: Bool) async {
        var args: JSONBody = ["text": text, "press_enter": pressReturn]
        if let node {
            args["id"] = node.id
            args["clear"] = replace
        }
        await act("type_text", args, node: node?.id)
    }

    func keystroke(_ text: String) {
        // Return goes as a key press, so the Mac can ask before it sends a message.
        if text == "\n" {
            tapKey("return")
            return
        }
        // With a modifier waiting, the letter is a shortcut. A capital means Shift was on too.
        if !held.isEmpty, text.count == 1 {
            if text != text.lowercased() { held.insert("shift") }
            tapKey(text == " " ? "space" : text.lowercased())
            return
        }
        if case .text(let waiting) = keys.last {
            keys[keys.count - 1] = .text(waiting + text)
        } else {
            keys.append(.text(text))
        }
        sendKeys()
    }

    /// A key press, along with whatever modifiers are waiting for it.
    func tapKey(_ key: String) {
        let combo = ["ctrl", "option", "shift", "cmd"].filter(held.contains) + [key]
        held = []
        keys.append(.press(combo.joined(separator: "+")))
        sendKeys()
    }

    func backspace() {
        if !held.isEmpty {
            tapKey("backspace")
            return
        }
        if case .text(var waiting) = keys.last {
            waiting.removeLast()
            if waiting.isEmpty { keys.removeLast() } else { keys[keys.count - 1] = .text(waiting) }
        } else {
            keys.append(.press("backspace"))
        }
        sendKeys()
    }

    /// One request at a time keeps the letters in order; whatever is typed meanwhile goes together.
    private func sendKeys() {
        guard !sendingKeys, let client else { return }
        sendingKeys = true
        Task {
            defer { sendingKeys = false }
            while !keys.isEmpty {
                let (tool, args): (String, JSONBody) = switch keys.removeFirst() {
                case .text(let text): ("type_text", ["text": text])
                case .press(let key): ("hotkey", ["keys": key])
                }
                do {
                    let reply: ActReply = try await client.call(
                        "act", ["tool": tool, "args": args, "snapshot": snapshot], timeout: 30)
                    trouble = nil
                    if let label = reply.needs_approval {
                        keys = []
                        approval = .tap(label: label, tool: tool, args: args)
                    }
                } catch {
                    keys = []
                    if let message = note(error) { notice = message }
                }
            }
            changes += 1
        }
    }

    func press(_ keys: String) async {
        await act("hotkey", ["keys": keys])
    }

    func scroll(_ direction: String, at point: CGPoint? = nil) async {
        var args: JSONBody = ["direction": direction, "amount": 5]
        if let point {
            args["x"] = Int(point.x)
            args["y"] = Int(point.y)
        }
        await act("scroll", args)
    }

    func click(at point: CGPoint, _ extra: JSONBody = [:]) async {
        await act("click", extra.merging(["x": Int(point.x), "y": Int(point.y)]) { $1 })
    }

    func openApp(_ app: MacApp) async {
        await act("open_app", ["app": app.name])
        tab = .tap
    }

    func act(_ tool: String, _ args: JSONBody, node: String? = nil, approved: Bool = false) async {
        guard let client, busyNode == nil else { return }
        busyNode = node ?? "screen"
        defer { busyNode = nil }
        do {
            let reply: ActReply = try await client.call(
                "act", ["tool": tool, "args": args, "snapshot": snapshot, "approved": approved], timeout: 30)
            trouble = nil
            if let label = reply.needs_approval {
                approval = .tap(label: label, tool: tool, args: args)
                return
            }
            try? await Task.sleep(for: .milliseconds(250))
        } catch {
            if let message = note(error) { notice = message }
            guard (error as? MacError)?.isStale == true else { return }
        }
        changes += 1
        if tab == .tap { await observe() }
    }

    // MARK: Approvals

    func answer(_ approval: Approval, yes: Bool) async {
        self.approval = nil
        switch approval {
        case .tap(_, let tool, let args):
            if yes { await act(tool, args, approved: true) }
        case .task(let pending):
            answered = pending.id
            guard let client else { return }
            do {
                let _: OKReply = try await client.call("run/approve", ["id": pending.id, "approve": yes])
            } catch {
                if let message = note(error) { notice = message }
            }
        }
    }

    // MARK: Ask

    /// The models the Mac says it can use.
    var models: [ModelChoice] { status?.models ?? [] }

    /// A saved pick the Mac no longer offers falls back to the Mac's own model.
    func choice(_ saved: String) -> String { models.contains { $0.id == saved } ? saved : "main" }

    func start(_ text: String, brain: String) async -> Bool {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let client, !text.isEmpty else { return false }
        let reply: StartReply
        do {
            reply = try await client.call("run", ["goal": text, "brain": choice(brain)])
        } catch {
            if let message = note(error) { notice = message }
            return false
        }
        recent = Array(([text] + recent.filter { $0 != text }).prefix(8))
        UserDefaults.standard.set(recent, forKey: "recent")
        if reply.queued == true {
            running = true
            follow()
            return true
        }
        runID = nil
        poll?.cancel()
        poll = nil
        goal = text
        steps = []
        result = nil
        nextStep = 0
        running = true
        stopping = false
        follow()
        return true
    }

    func unqueue(_ task: QueuedTask) async {
        guard let client else { return }
        do {
            let _: OKReply = try await client.call("run/unqueue", ["id": task.id])
            queue.removeAll { $0.id == task.id }
        } catch {
            if let message = note(error) { notice = message }
        }
    }

    func stop() async {
        guard let client else { return }
        stopping = true
        do {
            let _: OKReply = try await client.call("run/stop")
        } catch {
            stopping = false
            if let message = note(error) { notice = "\(message) The task may still be running." }
        }
    }

    /// Follows the current task until it ends. Safe to call again at any time.
    private func follow() {
        guard poll == nil, let client else { return }
        poll = Task { [weak self] in
            var misses = 0
            while !Task.isCancelled {
                guard let after = self?.nextStep else { return }
                do {
                    let reply: RunReply = try await client.call("run/status", ["after": after], timeout: 10)
                    guard !Task.isCancelled, let self else { return }
                    misses = 0
                    // The Mac reports on its task even while it's locked.
                    if case .locked = self.trouble {} else { self.trouble = nil }
                    self.show(reply, after: after)
                    if !reply.running { break }
                } catch {
                    guard !Task.isCancelled, let self else { return }
                    misses += 1
                    self.note(error)
                    if misses > 20 { break }
                }
                try? await Task.sleep(for: .milliseconds(misses == 0 ? 600 : 2000))
            }
            if !Task.isCancelled { self?.poll = nil }
        }
    }

    private func show(_ reply: RunReply, after: Int) {
        queue = reply.queue ?? []
        finished = reply.done ?? []
        // A queued task took over, or one started before this phone was looking.
        let changed = reply.run != runID
        if changed {
            runID = reply.run
            steps = []
        }
        goal = reply.goal
        if changed && after > 0 {
            // These steps were cut at the old task's position, so ask again from the start.
            nextStep = 0
        } else {
            steps += reply.steps.filter { step in !steps.contains { $0.n == step.n } }
            nextStep = reply.next
        }
        if running && !reply.running { changes += 1 }
        running = reply.running
        if !running { stopping = false }
        result = reply.running ? nil : reply.success.map { ($0, reply.summary ?? "") }
        if let pending = reply.pending {
            if approval == nil, pending.id != answered { approval = .task(pending) }
        } else if case .task = approval {
            approval = nil
        }
    }

    // MARK: Mac

    func loadApps(_ query: String = "") async {
        guard let client else { return }
        do {
            let reply: AppsReply = try await client.call("apps", ["query": query])
            guard !Task.isCancelled else { return }
            windows = reply.windows
            foundApps = reply.apps
            trouble = nil
        } catch {
            note(error)
        }
    }

    func focus(_ window: MacWindow) async {
        guard let client else { return }
        do {
            let _: OKReply = try await client.call("focus", ["id": window.id])
            changes += 1
            if tab == .tap { await observe() } else { tab = .tap }
        } catch {
            if let message = note(error) { notice = message }
        }
    }

    func brain(_ action: String) async {
        guard let client, !brainBusy else { return }
        brainBusy = action != "status"
        defer { brainBusy = false }
        do {
            let reply: BrainReply = try await client.call("brain", ["action": action], timeout: 110)
            brainLoaded = reply.loaded
            brainText = action == "status" ? reply.text.capitalizedFirst : reply.loaded ? "Running" : "Not running"
        } catch {
            if let message = note(error), action != "status" { notice = message }
        }
    }

    // MARK: Screen

    func screen(_ region: CGRect? = nil, since: String? = nil) async throws -> ScreenFrame {
        guard let client else { throw CancellationError() }
        do {
            let frame = try await client.screen(region, since: since)
            trouble = nil
            if mover == nil { pointer = frame.pointer }
            return frame
        } catch {
            note(error)
            throw error
        }
    }
}

extension AppModel {
    // MARK: Trackpad

    /// Motion piles up while a request is out, then goes in one piece.
    func movePointer(by delta: CGSize) {
        travel.width += delta.width
        travel.height += delta.height
        guard mover == nil else { return }
        mover = Task {
            while abs(travel.width) >= 1 || abs(travel.height) >= 1 {
                let dx = Int(travel.width), dy = Int(travel.height)
                travel.width -= CGFloat(dx)
                travel.height -= CGFloat(dy)
                if !(await send(["dx": dx, "dy": dy])) { travel = .zero }
            }
            mover = nil
        }
    }

    /// Where the pointer is once any motion still on its way has landed.
    func settledPointer() async -> CGPoint? {
        await mover?.value
        if pointer == nil { _ = await send([:]) }
        return pointer
    }

    func clickAtPointer(_ extra: JSONBody = [:]) async {
        guard let spot = await settledPointer() else { return }
        await click(at: spot, extra)
    }

    func drag(from start: CGPoint) async {
        await mover?.value
        _ = await send(["from": [Int(start.x), Int(start.y)]])
        changes += 1
    }

    /// Positive travel means the fingers moved down, which scrolls toward the top.
    func scrollPointer(by distance: CGFloat) {
        scrollTravel += distance
        guard scroller == nil, abs(scrollTravel) >= 30 else { return }
        scroller = Task {
            while abs(scrollTravel) >= 30, let spot = await settledPointer() {
                let up = scrollTravel > 0
                scrollTravel = 0
                await scroll(up ? "up" : "down", at: spot)
            }
            scrollTravel = 0
            scroller = nil
        }
    }

    private func send(_ body: JSONBody) async -> Bool {
        guard let client else { return false }
        do {
            let reply: PointerReply = try await client.call("pointer", body, timeout: 10)
            pointer = CGPoint(x: reply.x, y: reply.y)
            trouble = nil
            return true
        } catch {
            if let message = note(error) { notice = message }
            return false
        }
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
