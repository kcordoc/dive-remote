import Foundation

/// One line of the Tap list: either a single wide item, or small buttons that sit side by side on the Mac.
struct NodeRow: Identifiable, Hashable {
    let nodes: [MacNode]

    var id: String { nodes.first?.id ?? "" }

    private static let perRow = 4

    static func build(_ nodes: [MacNode]) -> [NodeRow] {
        var rows: [NodeRow] = []
        var line: [MacNode] = []

        func flush() {
            var rest = line[...]
            while !rest.isEmpty {
                rows.append(NodeRow(nodes: Array(rest.prefix(perRow))))
                rest = rest.dropFirst(perRow)
            }
            line = []
        }

        for node in nodes where !node.isBackdrop {
            guard node.isTile else {
                flush()
                rows.append(NodeRow(nodes: [node]))
                continue
            }
            if let last = line.last, abs((last.y + last.h / 2) - (node.y + node.h / 2)) > max(4, min(last.h, node.h) / 2) {
                flush()
            }
            line.append(node)
        }
        flush()
        return rows
    }
}

extension MacNode {
    /// Short enough to share a row.
    var isTile: Bool { interactive && ["btn", "tab", "rad"].contains(role) && label.count <= 12 && !label.isEmpty }

    /// The pane or page everything else sits on.
    var isBackdrop: Bool { role == "pane" || role == "doc" || (role == "text" && label.isEmpty && value == nil) }

    /// The Mac shortens long values, so sending this one back would cut the original.
    var isShortened: Bool { value.map { $0.count > 300 && $0.hasSuffix("…") } ?? false }

    var label: String {
        if !name.isEmpty { return name }
        if let help, !help.isEmpty { return help }
        return ""
    }

    var kind: String {
        switch role {
        case "btn": "Button"
        case "edit": "Text field"
        case "link": "Link"
        case "chk": "Checkbox"
        case "rad": "Option"
        case "tab": "Tab"
        case "menu", "combo": "Menu"
        case "item": "Item"
        case "slider": "Slider"
        default: "Control"
        }
    }

    var symbol: String {
        switch role {
        case "edit": "character.cursor.ibeam"
        case "link": "link"
        case "chk": isOn ? "checkmark.square.fill" : "square"
        case "rad": isOn ? "largecircle.fill.circle" : "circle"
        case "tab": "rectangle.topthird.inset.filled"
        case "menu", "combo": "chevron.up.chevron.down"
        case "item": "list.bullet"
        case "slider": "slider.horizontal.3"
        default: "button.horizontal"
        }
    }

    private var isOn: Bool {
        value == "1" || ["checked", "selected", "on"].contains { state?.lowercased().split(separator: " ").contains(Substring($0)) == true }
    }
}
