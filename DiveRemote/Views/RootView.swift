import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(Voice.self) private var voice

    var body: some View {
        @Bindable var model = model
        Group {
            if model.pairing == nil { PairView() } else { MainTabs().id(model.session) }
        }
        // Only its buttons close a sheet.
        .sheet(item: Binding(get: { model.sheet }, set: { _ in })) { sheet in
            switch sheet {
            case .pairing: PairingSheet()
            case .approval(let approval): ApprovalView(approval: approval)
            }
        }
        .onChange(of: scenePhase, initial: true) {
            if scenePhase == .active { Task { await model.connect() } }
            if scenePhase == .background { voice.end() }
        }
        .onChange(of: model.finished.first) { voice.announce(model.finished) }
        .onChange(of: model.approval?.id) { _, id in
            if id != nil { voice.say("The computer needs a yes. Check your phone.") }
        }
        .alert("Dive Remote", isPresented: $model.notice.isPresent(), presenting: model.notice) { _ in
        } message: { Text($0) }
    }
}

private struct MainTabs: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        TabView(selection: $model.tab) {
            Tab("Ask", systemImage: "text.bubble", value: AppTab.ask) { AskView() }
            Tab("Controls", systemImage: "hand.tap", value: AppTab.tap) { TapView() }
            Tab("Screen", systemImage: "display", value: AppTab.screen) { ScreenView() }
            Tab("Computer", systemImage: "desktopcomputer", value: AppTab.mac) { MacView() }
        }
    }
}

private struct PairView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Image(systemName: "macbook.and.iphone")
                    .font(.system(size: 52))
                    .foregroundStyle(.tint)
                    .frame(maxWidth: .infinity)
                    .accessibilityHidden(true)
                Text("Pair with your computer").font(.title.bold()).frame(maxWidth: .infinity)
                step(1, "On your computer, open BUA Dive and go to Settings, then Phone.")
                step(2, "Turn on Allow control from your phone and press Pair phone. A code appears.")
                step(3, "Scan it with this iPhone's Camera and open the link.")
                VStack(spacing: 8) {
                    Text("Have the link instead?").font(.subheadline).foregroundStyle(Color.diveMuted)
                    PasteButton(payloadType: String.self) { texts in
                        Task { @MainActor in model.paste(texts.first ?? "") }
                    }
                }
                .frame(maxWidth: .infinity)
            }
            .padding(28)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .defaultScrollAnchor(.center, for: .alignment)
        .background(Color.diveVoid)
    }

    private func step(_ number: Int, _ text: LocalizedStringKey) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 14) {
            Text("\(number)").font(.headline).foregroundStyle(.tint)
            Text(text)
        }
        .accessibilityElement(children: .combine)
    }
}

/// Asks before pairing, then shows how it goes.
private struct PairingSheet: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Group {
            if let new = model.newPairing {
                ConfirmView(new: new)
            } else if let attempt = model.attempt {
                AttemptView(attempt: attempt)
            }
        }
        .multilineTextAlignment(.center)
        .padding(24)
        .padding(.top, 12)
        .presentationDetents([.medium, .large])
        .presentationBackground(Color.diveSurface)
        .interactiveDismissDisabled()
    }
}

private struct ConfirmView: View {
    let new: NewPairing
    @Environment(AppModel.self) private var model

    private var same: Bool { model.isSameMac(new) }

    private var title: String {
        if model.pairing == nil { "Pair with \(new.macName)?" } else if same { "Pair again with this computer?" } else { "Switch to \(new.macName)?" }
    }

    var body: some View {
        VStack(spacing: 20) {
            Image(systemName: "macbook.and.iphone")
                .font(.largeTitle)
                .foregroundStyle(.tint)
                .accessibilityHidden(true)
            Text(title).font(.title3.bold())
            Text("Continue only if you just opened this code in BUA Dive on your own computer.").foregroundStyle(Color.diveMuted)
            Text(new.hosts.joined(separator: "\n")).font(.footnote.monospaced()).foregroundStyle(Color.diveDim)
            Spacer(minLength: 0)
            VStack(spacing: 12) {
                Button { model.pair(new) } label: {
                    Text(model.pairing == nil ? "Pair" : same ? "Pair again" : "Switch")
                        .foregroundStyle(Color.diveOnAccent).frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                Button { model.newPairing = nil } label: { Text("Cancel").frame(maxWidth: .infinity) }
                    .buttonStyle(.bordered)
            }
            .controlSize(.large)
        }
    }
}

/// Shows a pairing under way, or why it stopped.
private struct AttemptView: View {
    let attempt: PairingAttempt
    @Environment(AppModel.self) private var model

    private var trouble: Trouble? { attempt.trouble }

    var body: some View {
        VStack(spacing: 20) {
            if let trouble {
                Image(systemName: "exclamationmark.triangle.fill")
                    .font(.largeTitle)
                    .foregroundStyle(Color.diveWarning)
                    .accessibilityHidden(true)
                Text("Not paired").font(.title3.bold())
                Text(trouble.message).foregroundStyle(Color.diveMuted)
            } else {
                ProgressView().controlSize(.large)
                Text("Pairing with \(attempt.offer.address.macName)").font(.title3.bold())
                Text("If iOS asks, let Dive Remote find devices on your local network.").foregroundStyle(Color.diveMuted)
            }
            Spacer(minLength: 0)
            VStack(spacing: 12) {
                if trouble == .blocked { SettingsLink() }
                if attempt.canRetry {
                    Button { model.retryPairing() } label: {
                        Text("Try again").foregroundStyle(Color.diveOnAccent).frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                }
                Button { model.cancelPairing() } label: { Text(trouble == nil ? "Cancel" : "Close").frame(maxWidth: .infinity) }
                    .buttonStyle(.bordered)
            }
            .controlSize(.large)
        }
    }
}

/// Opens this app's page in Settings, where Local Network is.
private struct SettingsLink: View {
    @Environment(\.openURL) private var openURL

    var body: some View {
        Button("Open Settings") { openURL(URL(string: UIApplication.openSettingsURLString)!) }.bold()
    }
}

struct ApprovalView: View {
    let approval: Approval
    @Environment(AppModel.self) private var model

    private var action: String {
        switch approval {
        case .tap: "Your tap needs a yes"
        case .task(let pending): pending.action
        }
    }

    private var target: String {
        switch approval {
        case .tap(let label, _, _, _): label
        case .task(let pending): pending.target
        }
    }

    var body: some View {
        VStack(spacing: 20) {
            Image(systemName: "hand.raised.fill")
                .font(.largeTitle)
                .foregroundStyle(Color.diveWarning)
                .accessibilityHidden(true)
            VStack(spacing: 6) {
                Text(action).font(.title3.bold())
                Text(target).foregroundStyle(Color.diveMuted)
            }
            .multilineTextAlignment(.center)
            Spacer(minLength: 0)
            HStack(spacing: 12) {
                Button { answer(false) } label: { Text("Don't Allow").frame(maxWidth: .infinity) }
                    .buttonStyle(.bordered)
                Button { answer(true) } label: { Text("Allow").foregroundStyle(Color.diveOnAccent).frame(maxWidth: .infinity) }
                    .buttonStyle(.borderedProminent)
            }
            .controlSize(.large)
        }
        .padding(24)
        .padding(.top, 12)
        .presentationDetents([.medium])
        .presentationBackground(Color.diveSurface)
        .interactiveDismissDisabled()
    }

    private func answer(_ yes: Bool) {
        Task { await model.answer(approval, yes: yes) }
    }
}

/// A line across the top while something keeps the phone from using the Mac.
struct OfflineBanner: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let trouble = model.trouble {
            HStack {
                Label(trouble.message, systemImage: trouble.symbol).font(.subheadline)
                Spacer()
                if trouble == .blocked {
                    SettingsLink()
                } else if trouble != .unpaired {
                    Button("Retry") { Task { await model.connect() } }.bold()
                }
            }
            .padding(12)
            .background(Color.diveWarning.opacity(0.18), in: .rect(cornerRadius: 12))
            .padding(.horizontal)
            .padding(.bottom, 8)
        }
    }
}

private extension Trouble {
    var symbol: String {
        switch self {
        case .locked: "lock.fill"
        case .unpaired: "iphone.slash"
        default: "wifi.exclamationmark"
        }
    }
}

extension Binding where Value: Sendable {
    func isPresent<Wrapped: Sendable>() -> Binding<Bool> where Value == Wrapped? {
        Binding<Bool>(get: { wrappedValue != nil }, set: { if !$0 { wrappedValue = nil } })
    }
}
