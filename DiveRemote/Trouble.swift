import Foundation

/// What keeps the phone from using the Mac, in words for the user.
enum Trouble: Equatable {
    /// `tailscale` is set when Tailscale could help.
    case unreachable(tailscale: Bool)
    case onlyTailscale
    case blocked
    case mismatch
    case unsure
    case unpaired
    case locked(String)
    case usedCode
    case lostCode
    case said(String)
    case unknown

    /// Nil when the request was simply cancelled.
    init?(_ error: any Error, address: MacAddress?) {
        switch error {
        case is CancellationError: return nil
        case let error as URLError where error.code == .cancelled: return nil
        case is URLError, RouteError.unreachable: self = address.map { .unreachable(tailscale: $0.hasTailscale) } ?? .onlyTailscale
        case RouteError.blocked: self = .blocked
        case RouteError.mismatch: self = .mismatch
        case RouteError.unsure: self = .unsure
        case let error as MacError:
            self = switch error.status {
            case 401: .unpaired
            case 423: .locked(error.message)
            default: .said(error.message)
            }
        default: self = .unknown
        }
    }

    /// The same, for a code being traded.
    init?(pairing error: any Error, address: MacAddress) {
        self.init(error, address: address)
        if self == .unsure { self = .lostCode }
        if (error as? MacError)?.status == 403 { self = .usedCode }
    }

    var message: String {
        switch self {
        case .unreachable(let tailscale):
            "Can't reach the computer. Check that it's awake and on the same Wi-Fi as this iPhone."
                + (tailscale ? " Away from that Wi-Fi, turn on Tailscale on both." : "")
        case .onlyTailscale: "Can't reach the computer. Check that Tailscale is on here and the computer is running."
        case .blocked: "This iPhone doesn't let Dive Remote use your local network. Turn on Local Network in the app's settings."
        case .mismatch: "Something else answered instead of your computer, so nothing was sent. If phone access was reset on the computer, pair again."
        case .unsure: "The connection dropped. The computer may have received that, so check before you try again."
        case .unpaired: "The computer no longer accepts this iPhone. Pair it again from the computer."
        case .locked(let message), .said(let message): message
        case .usedCode: "This code expired or was already used. If you didn't use it, press Disconnect phones on the computer, then get a new code."
        case .lostCode: "The connection dropped before the computer answered. Get a new code on the computer and scan it."
        case .unknown: "The computer sent something this app doesn't understand."
        }
    }

    var isLocked: Bool { if case .locked = self { true } else { false } }

    /// Nothing reached the Mac, so the same code may still work.
    var canRetryCode: Bool {
        switch self {
        case .unreachable, .blocked, .mismatch: true
        default: false
        }
    }
}
