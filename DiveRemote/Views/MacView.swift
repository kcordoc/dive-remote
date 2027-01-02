import SwiftUI

struct MacView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var confirmUnpair = false

    var body: some View {
        NavigationStack {
            List {
                Group {
                if !model.foundApps.isEmpty {
                    Section("Open") {
                        ForEach(model.foundApps) { app in
                            Button(app.name, systemImage: "arrow.up.forward.app") { Task { await model.openApp(app) } }
                        }
                    }
                }
                if search.isEmpty {
                    Section("Windows") {
                        ForEach(model.windows) { window in
                            Button { Task { await model.focus(window) } } label: { WindowRow(window: window) }
                        }
                    }
                    if model.status?.local_control == true { BrainSection() }
                    Section("This computer") {
                        LabeledContent("Name", value: model.pairing?.macName ?? "")
                        if let connection = model.connection { LabeledContent("Connection", value: connection) }
                        LabeledContent("Model", value: model.status?.main_model ?? "…")
                        Button("Unpair", role: .destructive) { confirmUnpair = true }
                            .confirmationDialog("Unpair from this computer?", isPresented: $confirmUnpair, titleVisibility: .visible) {
                                Button("Unpair", role: .destructive) { model.unpair() }
                            } message: {
                                Text("This also clears the history on this phone.")
                            }
                    }
                }
                }
                .listRowBackground(Color.diveElevated)
            }
            .diveScreen()
            .overlay {
                if !search.isEmpty, model.foundApps.isEmpty { ContentUnavailableView.search(text: search) }
            }
            .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Open an app on the computer")
            .safeAreaInset(edge: .top) { OfflineBanner() }
            .refreshable { await refresh() }
            .navigationTitle("Computer")
        }
        .task(id: search) {
            if !search.isEmpty { try? await Task.sleep(for: .milliseconds(300)) }
            guard !Task.isCancelled else { return }
            await model.loadApps(search)
            await model.checkConnection()
        }
        .task { await model.brain("status") }
    }

    private func refresh() async {
        await model.loadApps(search)
        await model.brain("status")
    }
}

private struct WindowRow: View {
    let window: MacWindow

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(window.app).foregroundStyle(Color.primary)
                if !window.title.isEmpty, window.title != window.app {
                    Text(window.title).font(.footnote).foregroundStyle(Color.diveDim).lineLimit(1)
                }
            }
            Spacer()
            if window.front {
                Text("In front").font(.footnote).foregroundStyle(.tint)
            } else if window.minimized {
                Text("Minimized").font(.footnote).foregroundStyle(Color.diveDim)
            }
        }
        .contentShape(.rect)
    }
}

private struct BrainSection: View {
    @Environment(AppModel.self) private var model

    private var name: String { model.status?.local_model ?? "Local model" }

    var body: some View {
        Section {
            LabeledContent(name, value: model.brainText ?? "…")
            Button(model.brainLoaded == true ? "Stop \(name)" : "Start \(name)") {
                Task { await model.brain(model.brainLoaded == true ? "stop" : "start") }
            }
            .disabled(model.brainBusy || model.brainLoaded == nil)
        } header: {
            Text("Local model")
        } footer: {
            Text("\(name) starts by itself when a task needs it.")
        }
    }
}
