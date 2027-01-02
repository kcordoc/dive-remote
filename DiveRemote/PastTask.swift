import Foundation

/// A finished task, kept on the phone after the Mac forgets it.
struct PastTask: Codable, Identifiable, Hashable, Sendable {
    var id = UUID()
    let goal: String
    let success: Bool
    let summary: String
    /// When this phone heard it was over. The Mac doesn't say when that was.
    let seen: Date
    /// False when the phone wasn't following along, so the task may have ended well before `seen`.
    let watched: Bool
    /// The certificate or address it came from.
    let mac: String
    let macName: String
    /// The Mac's own number for it, for as long as the Mac lists it. The numbers start over when BUA Dive restarts.
    var run: Int?
}

extension [PastTask] {
    /// Newest first. `done` is everything the Mac still remembers, so most of it is usually here already.
    func adding(_ done: [FinishedTask], from pairing: Pairing, watched: Bool, now: Date = .now) -> [PastTask] {
        let mac = pairing.address?.fingerprint.base64EncodedString() ?? pairing.url.absoluteString
        func isSame(_ old: PastTask, _ task: FinishedTask) -> Bool {
            old.mac == mac && old.run == task.id && old.goal == task.goal && old.success == task.success && old.summary == task.summary
        }
        let new = done.filter { task in !contains { isSame($0, task) } }.map {
            PastTask(goal: $0.goal, success: $0.success, summary: $0.summary, seen: now, watched: watched, mac: mac, macName: pairing.macName, run: $0.id)
        }
        let old = map { old in
            var old = old
            if old.mac == mac, !done.contains(where: { isSame(old, $0) }) { old.run = nil }
            return old
        }
        return Array((new + old).prefix(100))
    }
}
