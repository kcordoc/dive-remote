import SwiftUI

enum AppTab: Hashable {
    case ask, tap, screen, mac
}

/// Something the Mac wants a yes for before it goes ahead.
enum Approval: Identifiable {
    case tap(label: String, tool: String, args: JSONBody, id: Int?)
    case task(RunReply.Pending)

    var id: String {
        switch self {
        case .tap(let label, let tool, _, _): "tap-\(tool)-\(label)"
        case .task(let pending): "task-\(pending.id)"
        }
    }
}

/// A link the user opened, waiting for a yes. Any app or web page can open one.
enum NewPairing {
    case ready(Pairing)
    case code(PairingOffer)

    var macName: String {
        switch self {
        case .ready(let pairing): pairing.macName
        case .code(let offer): offer.address.macName
        }
    }

    var hosts: [String] {
        switch self {
        case .ready(let pairing): [pairing.host]
        case .code(let offer): offer.address.hosts
        }
    }
}

/// The app shows one sheet at a time, and pairing goes first.
enum RootSheet: Identifiable {
    case pairing
    case approval(Approval)

    var id: String {
        switch self {
        case .pairing: "pairing"
        case .approval(let approval): approval.id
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
        didSet {
            client = pairing.map(MacClient.init)
            session += 1
            loadingNodes = false
            busyNode = nil
            brainBusy = false
        }
    }
    /// Changes with each pairing, so nothing from the one before carries over.
    private(set) var session = 0
    /// Kept between requests, because it remembers where the Mac answered.
    fileprivate var client: MacClient?
    var newPairing: NewPairing?
    private(set) var attempt: PairingAttempt?
    private var trade: Task<Void, Never>?
    private let save: (Pairing) -> Bool
    var tab = AppTab.ask
    var approval: Approval?
    var sheet: RootSheet? { newPairing != nil || attempt != nil ? .pairing : approval.map(RootSheet.approval) }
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
    private(set) var history = UserDefaults.standard.data(forKey: "history").flatMap { try? JSONDecoder().decode([PastTask].self, from: $0) } ?? []
    /// When the Mac last said how its tasks are going.
    private var lastReply = Date.distantPast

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
            newPairing = .code(offer)
        } else if let new = Pairing(link: url) {
            if new != pairing { newPairing = .ready(new) }
        } else {
            notice = "That pairing link isn't valid."
        }
    }

    func paste(_ text: String) {
        guard let url = URL(string: text.trimmingCharacters(in: .whitespacesAndNewlines)), url.scheme == "diveremote" else {
            notice = "That isn't a pairing link. Press Copy link on the computer, then paste it here."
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
        newPairing = nil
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
            stopPolling()
        } else {
            forget()
        }
        pairing = new
        Task { await connect() }
    }

    func unpair() {
        Pairing.erase()
        recent = []
        history = []
        UserDefaults.standard.removeObject(forKey: "recent")
        UserDefaults.standard.removeObject(forKey: "history")
        forget()
    }

    private func stopPolling() {
        poll?.cancel()
        poll = nil
    }

    private func forget() {
        stopPolling()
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
        lastReply = .distantPast
        pointer = nil
        travel = .zero
        scrollTravel = 0
        snapshot = 0
        nodesError = nil
        keys = []
        held = []
        stopping = false
        answered = nil
    }

    // MARK: Connection

    /// Asks the Mac something. An answer that comes after the pairing changed counts as cancelled.
    fileprivate func ask<Answer: Sendable>(_ question: (MacClient) async throws -> Answer) async throws -> Answer {
        guard let client else { throw CancellationError() }
        let asked = session
        do {
            let answer = try await question(client)
            guard asked == session else { throw CancellationError() }
            return answer
        } catch {
            throw asked == session ? error : CancellationError()
        }
    }

    /// Runs whenever the app comes to the front.
    func connect() async {
        guard let client else { return }
        await client.route?.recheck()
        do {
            status = try await ask { try await $0.call("status") }
            trouble = nil
            follow()
        } catch {
            note(error)
            // A task goes on behind the lock screen.
            if trouble?.isLocked == true { follow() }
        }
        await checkConnection()
    }

    func checkConnection() async {
        let asked = session
        let usesTailscale = await client?.route?.usesTailscale
        guard asked == session else { return }
        connection = usesTailscale.map { $0 ? "Tailscale" : "Wi-Fi" }
    }

    /// Sorts a failure into something that stands in the way of everything, or an answer to one request.
    @discardableResult
    fileprivate func note(_ error: any Error) -> String? {
        guard let new = Trouble(error, address: pairing?.address) else { return nil }
        if case .said = new, (error as? MacError)?.status != 502 {
            // Tasks and the local model answer even while the Mac is locked.
            if trouble?.isLocked != true { trouble = nil }
        } else {
            trouble = new
        }
        if new == .unpaired {
            stopPolling()
            running = false
            stopping = false
        }
        return new.message
    }

    // MARK: Tap

    func observe() async {
        guard client != nil else { return }
        loadingNodes = true
        let asked = session
        defer { if asked == session { loadingNodes = false } }
        do {
            var reply: ObserveReply = try await ask { try await $0.call("observe") }
            // Web pages fill in their list a moment after the first look.
            if reply.sparse || reply.nodes.isEmpty {
                show(reply)
                try await Task.sleep(for: .milliseconds(700))
                guard asked == session else { return }
                reply = try await ask { try await $0.call("observe") }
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

    /// Windows has other shortcuts and no Command key.
    var onWindows: Bool { (status?.platform ?? pairing?.platform) == "windows" }

    /// A key press, along with whatever modifiers are waiting for it.
    func tapKey(_ key: String) {
        let combo = ["ctrl", "option", "shift", "cmd", "win"].filter(held.contains) + [key]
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
        guard !sendingKeys, client != nil else { return }
        sendingKeys = true
        Task {
            defer { sendingKeys = false }
            while !keys.isEmpty {
                let (tool, args): (String, JSONBody) = switch keys.removeFirst() {
                case .text(let text): ("type_text", ["text": text])
                case .press(let key): ("hotkey", ["keys": key])
                }
                do {
                    let body: JSONBody = ["tool": tool, "args": args, "snapshot": snapshot]
                    let reply: ActReply = try await ask { try await $0.call("act", body, timeout: 30) }
                    trouble = nil
                    if let label = reply.needs_approval {
                        keys = []
                        approval = .tap(label: label, tool: tool, args: args, id: reply.approval)
                    }
                } catch {
                    // Otherwise the keys are already for another Mac.
                    if let message = note(error) {
                        keys = []
                        notice = message
                    }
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

    func act(_ tool: String, _ args: JSONBody, node: String? = nil, approved: Bool = false, approval id: Int? = nil) async {
        guard client != nil, busyNode == nil else { return }
        busyNode = node ?? "screen"
        let asked = session
        defer { if asked == session { busyNode = nil } }
        do {
            // Versions of BUA Dive that give no id go by `approved`.
            var body: JSONBody = ["tool": tool, "args": args, "snapshot": snapshot, "approved": approved]
            if let id { body["approval"] = id }
            let reply: ActReply = try await ask { try await $0.call("act", body, timeout: 30) }
            trouble = nil
            if let label = reply.needs_approval {
                approval = .tap(label: label, tool: tool, args: args, id: reply.approval)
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
        case .tap(_, let tool, let args, let id):
            if yes { await act(tool, args, approved: true, approval: id) }
        case .task(let pending):
            answered = pending.id
            do {
                let _: OKReply = try await ask { try await $0.call("run/approve", ["id": pending.id, "approve": yes]) }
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
        guard !text.isEmpty else { return false }
        let body: JSONBody = ["goal": text, "brain": choice(brain)]
        let reply: StartReply
        do {
            reply = try await ask { try await $0.call("run", body) }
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
        stopPolling()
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
        do {
            let _: OKReply = try await ask { try await $0.call("run/unqueue", ["id": task.id]) }
            queue.removeAll { $0.id == task.id }
        } catch {
            if let message = note(error) { notice = message }
        }
    }

    func stop() async {
        stopping = true
        do {
            let _: OKReply = try await ask { try await $0.call("run/stop") }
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
                    if self.trouble?.isLocked != true { self.trouble = nil }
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
        if let done = reply.done { remember(done) }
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

    private func remember(_ done: [FinishedTask]) {
        guard let pairing else { return }
        let watched = Date.now.timeIntervalSince(lastReply) < 15
        lastReply = .now
        let new = history.adding(done, from: pairing, watched: watched)
        guard new != history else { return }
        history = new
        UserDefaults.standard.set(try? JSONEncoder().encode(new), forKey: "history")
    }

    // MARK: Mac

    func loadApps(_ query: String = "") async {
        do {
            let reply: AppsReply = try await ask { try await $0.call("apps", ["query": query]) }
            guard !Task.isCancelled else { return }
            windows = reply.windows
            foundApps = reply.apps
            trouble = nil
        } catch {
            note(error)
        }
    }

    func focus(_ window: MacWindow) async {
        do {
            let _: OKReply = try await ask { try await $0.call("focus", ["id": window.id]) }
            changes += 1
            if tab == .tap { await observe() } else { tab = .tap }
        } catch {
            if let message = note(error) { notice = message }
        }
    }

    func brain(_ action: String) async {
        guard !brainBusy else { return }
        brainBusy = action != "status"
        let asked = session
        defer { if asked == session { brainBusy = false } }
        do {
            let reply: BrainReply = try await ask {
                try await $0.call("brain", ["action": action], timeout: 110, look: action == "status")
            }
            brainLoaded = reply.loaded
            brainText = action == "status" ? reply.text.capitalizedFirst : reply.loaded ? "Running" : "Not running"
        } catch {
            if let message = note(error), action != "status" { notice = message }
        }
    }

    // MARK: Screen

    func screen(_ region: CGRect? = nil, since: String? = nil) async throws -> ScreenFrame {
        do {
            let frame = try await ask { try await $0.screen(region, since: since) }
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

    /// Where the pointer is once any motion still on its way has landed. Nil if the phone changed Macs meanwhile.
    func settledPointer() async -> CGPoint? {
        let asked = session
        await mover?.value
        guard asked == session else { return nil }
        if pointer == nil { _ = await send([:]) }
        return asked == session ? pointer : nil
    }

    func clickAtPointer(_ extra: JSONBody = [:]) async {
        guard let spot = await settledPointer() else { return }
        await click(at: spot, extra)
    }

    func drag(from start: CGPoint) async {
        let asked = session
        await mover?.value
        guard asked == session else { return }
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
        do {
            let reply: PointerReply = try await ask { try await $0.call("pointer", body, timeout: 10) }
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
