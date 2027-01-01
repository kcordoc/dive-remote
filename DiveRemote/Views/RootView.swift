import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(Voice.self) private var voice

    var body: some View {
        @Bindable var model = model
        Group {
            if model.pairing == nil { PairView() } else { MainTabs() }
        }
        .onChange(of: scenePhase, initial: true) {
            if scenePhase == .active { Task { await model.connect() } }
            if scenePhase == .background { voice.end() }
        }
        .onChange(of: model.finished.first) { voice.announce(model.finished) }
        .onChange(of: model.approval?.id) { _, id in
            if id != nil { voice.say("The Mac needs a yes. Check your phone.") }
        }
        .sheet(item: $model.approval) { ApprovalView(approval: $0) }
        .alert("Dive Remote", isPresented: $model.notice.isPresent(), presenting: model.notice) { _ in
        } message: { Text($0) }
        .alert("Switch to another Mac?", isPresented: $model.newPairing.isPresent(), presenting: model.newPairing) { new in
            Button("Switch") { model.pair(new) }
            Button("Cancel", role: .cancel) {}
        } message: { Text("This phone would control \($0.macName) instead.") }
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
            Tab("Mac", systemImage: "macmini", value: AppTab.mac) { MacView() }
        }
    }
}

private struct PairView: View {
    var body: some View {
        ContentUnavailableView {
            Label("Pair with your Mac", systemImage: "macmini.and.iphone")
        } description: {
            Text("Open the pairing link from the Mac on this iPhone. Keep Tailscale on.")
        }
        .background(Color.diveVoid)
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
        case .tap(let label, _, _): label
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

/// A line across the top while the Mac is out of reach.
struct OfflineBanner: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let offline = model.offline {
            HStack {
                Label(offline, systemImage: "wifi.exclamationmark").font(.subheadline)
                Spacer()
                Button("Retry") { Task { await model.connect() } }.bold()
            }
            .padding(12)
            .background(Color.diveWarning.opacity(0.18), in: .rect(cornerRadius: 12))
            .padding(.horizontal)
            .padding(.bottom, 8)
        }
    }
}

extension Binding where Value: Sendable {
    func isPresent<Wrapped: Sendable>() -> Binding<Bool> where Value == Wrapped? {
        Binding<Bool>(get: { wrappedValue != nil }, set: { if !$0 { wrappedValue = nil } })
    }
}
