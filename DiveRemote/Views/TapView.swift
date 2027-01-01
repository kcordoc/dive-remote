import SwiftUI

struct TapView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var editing: MacNode?

    private var shown: [NodeRow] {
        search.isEmpty ? model.rows : model.rows.filter { row in
            row.nodes.contains { $0.label.localizedStandardContains(search) || $0.value?.localizedStandardContains(search) == true }
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(spacing: 8) {
                    ForEach(shown) { row in
                        NodeRowView(row: row, busy: model.busyNode, edit: { editing = $0 })
                    }
                }
                .padding(.horizontal)
                .padding(.bottom)
            }
            .diveScreen()
            .overlay { emptyState }
            .refreshable { await model.observe() }
            .safeAreaInset(edge: .top) { OfflineBanner() }
            .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Find a button or field")
            .navigationTitle(model.window?.app ?? "Controls")
            .navigationSubtitle(model.window?.title ?? "")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { TapToolbar() }
            .sheet(item: $editing) { TypeView(node: $0) }
        }
        .task { await model.observe() }
    }

    @ViewBuilder private var emptyState: some View {
        if shown.isEmpty {
            if model.loadingNodes {
                ProgressView("Reading the computer's window…")
            } else if !search.isEmpty {
                ContentUnavailableView.search(text: search)
            } else {
                ContentUnavailableView {
                    Label("Nothing to tap here", systemImage: "hand.tap")
                } description: {
                    Text(model.nodesError ?? "This window doesn't list its buttons. Tap it on the Screen tab, or switch apps.")
                } actions: {
                    Button("Open Screen") { model.tab = .screen }.buttonStyle(.borderedProminent)
                    Button("Switch App") { model.tab = .mac }
                }
            }
        }
    }
}

private struct TapToolbar: ToolbarContent {
    @Environment(AppModel.self) private var model

    var body: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Button("Switch App", systemImage: "macwindow.on.rectangle") { model.tab = .mac }
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            KeysMenu()
            Button("Refresh", systemImage: "arrow.clockwise") { Task { await model.observe() } }
                .disabled(model.loadingNodes)
        }
    }
}

/// Keys and scrolling, for whatever is in front on the Mac.
struct KeysMenu: View {
    @Environment(AppModel.self) private var model

    private var keys: [(String, String, String)] {
        let windows = model.onWindows
        let main = windows ? "ctrl" : "cmd"
        return [
            ("Return", "enter", "return"), ("Escape", "escape", "escape"), ("Tab", "tab", "arrow.right.to.line"),
            ("Close Window", "\(main)+w", "xmark"), ("Back", windows ? "alt+left" : "cmd+[", "chevron.left"),
            ("Undo", "\(main)+z", "arrow.uturn.backward"), ("Copy", "\(main)+c", "doc.on.doc"), ("Paste", "\(main)+v", "clipboard"),
        ]
    }

    var body: some View {
        Menu("Keys", systemImage: model.onWindows ? "keyboard" : "command") {
            ControlGroup {
                Button("Scroll Up", systemImage: "arrow.up") { Task { await model.scroll("up") } }
                Button("Scroll Down", systemImage: "arrow.down") { Task { await model.scroll("down") } }
            }
            ForEach(keys, id: \.0) { name, keys, symbol in
                Button(name, systemImage: symbol) { Task { await model.press(keys) } }
            }
        }
    }
}

private struct NodeRowView: View {
    let row: NodeRow
    let busy: String?
    let edit: (MacNode) -> Void
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 8) {
            ForEach(row.nodes) { node in
                if node.role == "text", node.interactive {
                    Button { Task { await model.click(node) } } label: { NodeText(node: node) }
                        .buttonStyle(.plain)
                        .disabled(busy != nil)
                } else if node.interactive {
                    NodeButton(node: node, tile: row.nodes.count > 1, busy: busy == node.id, edit: edit)
                } else {
                    NodeText(node: node).textSelection(.enabled)
                }
            }
        }
    }
}

private struct NodeText: View {
    let node: MacNode

    private var text: String {
        guard let value = node.value, value != node.label else { return node.label }
        return node.label.isEmpty ? value : "\(node.label): \(value)"
    }

    var body: some View {
        Text(text)
            .font(.subheadline)
            .foregroundStyle(Color.diveMuted)
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 4)
            .contentShape(.rect)
    }
}

private struct NodeButton: View {
    let node: MacNode
    let tile: Bool
    let busy: Bool
    let edit: (MacNode) -> Void
    @Environment(AppModel.self) private var model

    var body: some View {
        Button(action: tap) {
            Group {
                if tile { tileLabel } else { wideLabel }
            }
            .frame(maxWidth: .infinity, minHeight: 56)
            .padding(.horizontal, tile ? 6 : 14)
            .background(Color.diveElevated, in: .rect(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color.diveBorder))
            .overlay { if busy { RoundedRectangle(cornerRadius: 14).stroke(.tint, lineWidth: 2) } }
            .contentShape(.rect(cornerRadius: 14))
        }
        .buttonStyle(.plain)
        .disabled(!node.enabled || model.busyNode != nil)
        .opacity(node.enabled ? 1 : 0.4)
        .contextMenu {
            Button("Click", systemImage: "cursorarrow.click") { click() }
            Button("Double-Click", systemImage: "cursorarrow.click.2") { click(["double": true]) }
            Button("Right-Click", systemImage: "contextualmenu.and.cursorarrow") { click(["right": true]) }
        }
        .sensoryFeedback(.impact, trigger: busy) { _, now in now }
        .accessibilityLabel(node.label.isEmpty ? "Unnamed \(node.kind.lowercased())" : node.label)
        .accessibilityValue(node.value ?? "")
    }

    private var tileLabel: some View {
        Text(node.label)
            .font(.body.weight(.medium))
            .lineLimit(2)
            .minimumScaleFactor(0.7)
            .multilineTextAlignment(.center)
    }

    private var wideLabel: some View {
        HStack(spacing: 12) {
            Image(systemName: node.symbol).foregroundStyle(.tint).frame(width: 26)
            VStack(alignment: .leading, spacing: 2) {
                Text(node.label.isEmpty ? "Unnamed \(node.kind.lowercased())" : node.label)
                    .font(.body.weight(.medium))
                    .lineLimit(2)
                if node.protected {
                    Text("Password. Type this one on the computer.").font(.footnote).foregroundStyle(Color.diveDim)
                } else if let value = node.value, !value.isEmpty, node.role != "chk", node.role != "rad" {
                    Text(value).font(.footnote).foregroundStyle(Color.diveDim).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .multilineTextAlignment(.leading)
    }

    private func tap() {
        if node.role == "edit", !node.protected { edit(node) } else { click() }
    }

    private func click(_ extra: JSONBody = [:]) {
        Task { await model.click(node, extra) }
    }
}

/// Types into one field, or into whatever has the cursor on the Mac when `node` is nil.
struct TypeView: View {
    let node: MacNode?
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @State private var pressReturn = false
    @FocusState private var typing: Bool

    init(node: MacNode?) {
        self.node = node
        _text = State(initialValue: node?.isShortened == true ? "" : node?.value ?? "")
    }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                TextField("Text", text: $text, axis: .vertical)
                    .lineLimit(2...8)
                    .focused($typing)
                    .accessibilityIdentifier("typed")
                if node?.isShortened == true {
                    Text("This field holds a lot of text, so what you type is added at the cursor.")
                        .font(.footnote)
                        .foregroundStyle(Color.diveDim)
                }
                Toggle("Press Return after", isOn: $pressReturn)
                if let node {
                    Button("Just Click the Field") {
                        dismiss()
                        Task { await model.click(node) }
                    }
                }
                }
                .listRowBackground(Color.diveElevated)
            }
            .diveScreen()
            .navigationTitle(node.map { $0.label.isEmpty ? "Text field" : $0.label } ?? "Type on the computer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Send", action: send).disabled(text.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear { typing = true }
    }

    private func send() {
        dismiss()
        // Nothing to write, just put the cursor there.
        if let node, text == node.value {
            Task {
                await model.click(node)
                if pressReturn { await model.press("enter") }
            }
            return
        }
        Task { await model.type(text, into: node, replace: node?.isShortened != true, pressReturn: pressReturn) }
    }
}
