import SwiftUI

/// Raises the iPhone's keyboard and hands each keystroke straight to the Mac.
struct LiveKeyboard: UIViewRepresentable {
    @Binding var on: Bool
    let model: AppModel

    func makeUIView(context: Context) -> KeyCatcher { KeyCatcher() }

    func updateUIView(_ view: KeyCatcher, context: Context) {
        view.model = model
        view.closed = { on = false }
        let wanted = on
        DispatchQueue.main.async {
            if wanted, !view.isFirstResponder { view.becomeFirstResponder() }
            if !wanted, view.isFirstResponder { view.resignFirstResponder() }
        }
    }
}

final class KeyCatcher: UIView, UIKeyInput {
    var model: AppModel?
    var closed: () -> Void = {}
    private var row: UIHostingController<KeyRow>?

    /// The keys an iPhone keyboard is missing, sitting on top of it.
    override var inputAccessoryView: UIView? {
        guard let model else { return nil }
        if row == nil {
            let row = UIHostingController(rootView: KeyRow(model: model))
            row.view.frame = CGRect(x: 0, y: 0, width: 0, height: 48)
            row.view.autoresizingMask = .flexibleWidth
            row.view.backgroundColor = UIColor(Color.diveSidebar)
            self.row = row
        }
        return row?.view
    }

    // The Mac's field decides what gets corrected, so the phone changes nothing on the way.
    var autocorrectionType = UITextAutocorrectionType.no
    var autocapitalizationType = UITextAutocapitalizationType.none
    var spellCheckingType = UITextSpellCheckingType.no
    var smartQuotesType = UITextSmartQuotesType.no
    var smartDashesType = UITextSmartDashesType.no

    override var canBecomeFirstResponder: Bool { true }
    var hasText: Bool { true }

    func insertText(_ text: String) { model?.keystroke(text) }
    func deleteBackward() { model?.backspace() }

    override func resignFirstResponder() -> Bool {
        let done = super.resignFirstResponder()
        if done {
            DispatchQueue.main.async { [closed, model] in
                model?.held = []
                closed()
            }
        }
        return done
    }
}

private struct KeyRow: View {
    let model: AppModel

    var body: some View {
        HStack(spacing: 4) {
            key("esc", "escape", "Escape")
            key("tab", "tab", "Tab")
            if model.onWindows {
                modifier("ctrl", "ctrl", "Control")
                modifier("alt", "option", "Alt")
                modifier("win", "win", "Windows")
            } else {
                modifier("⌃", "ctrl", "Control")
                modifier("⌥", "option", "Option")
                modifier("⌘", "cmd", "Command")
            }
            modifier("⇧", "shift", "Shift")
            key("←", "left", "Left")
            key("↓", "down", "Down")
            key("↑", "up", "Up")
            key("→", "right", "Right")
        }
        .padding(.horizontal, 6)
        .frame(maxHeight: .infinity)
    }

    private func key(_ title: String, _ name: String, _ label: String) -> some View {
        cap(title, label, on: false) { model.tapKey(name) }
    }

    /// Stays lit until the next key, so one thumb can make a shortcut.
    private func modifier(_ title: String, _ name: String, _ label: String) -> some View {
        cap(title, label, on: model.held.contains(name)) { model.held.formSymmetricDifference([name]) }
    }

    private func cap(_ title: String, _ label: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.callout)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .frame(maxWidth: .infinity, minHeight: 38)
                .foregroundStyle(on ? Color.diveOnAccent : .white)
                .background(on ? Color.diveBlue : Color.diveElevated, in: .rect(cornerRadius: 8))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}
