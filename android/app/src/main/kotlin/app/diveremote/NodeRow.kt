package app.diveremote

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One line of the Tap list: either a single wide item, or small buttons that sit side by side on the Mac. */
data class NodeRow(val nodes: List<MacNode>) {
    val id: String get() = nodes.first().id

    companion object {
        private const val PER_ROW = 4

        fun build(nodes: List<MacNode>): List<NodeRow> {
            val rows = mutableListOf<NodeRow>()
            val line = mutableListOf<MacNode>()

            fun flush() {
                line.chunked(PER_ROW).mapTo(rows, ::NodeRow)
                line.clear()
            }

            for (node in nodes) {
                if (node.isBackdrop) continue
                if (!node.isTile) {
                    flush()
                    rows += NodeRow(listOf(node))
                    continue
                }
                val last = line.lastOrNull()
                if (last != null && abs((last.y + last.h / 2) - (node.y + node.h / 2)) > max(4, min(last.h, node.h) / 2)) flush()
                line += node
            }
            flush()
            return rows
        }
    }
}

/** Short enough to share a row. */
val MacNode.isTile: Boolean get() = interactive && role in setOf("btn", "tab", "rad") && label.length in 1..12

/** The pane or page everything else sits on. */
val MacNode.isBackdrop: Boolean get() = role == "pane" || role == "doc" || (role == "text" && label.isEmpty() && value == null)

/** The Mac shortens long values, so sending this one back would cut the original. */
val MacNode.isShortened: Boolean get() = value != null && value.length > 300 && value.endsWith("…")

val MacNode.label: String get() = name.ifEmpty { help.orEmpty() }

val MacNode.kind: String
    get() = when (role) {
        "btn" -> "Button"
        "edit" -> "Text field"
        "link" -> "Link"
        "chk" -> "Checkbox"
        "rad" -> "Option"
        "tab" -> "Tab"
        "menu", "combo" -> "Menu"
        "item" -> "Item"
        "slider" -> "Slider"
        else -> "Control"
    }

val MacNode.isOn: Boolean
    get() = value == "1" || state.orEmpty().lowercase().split(' ').any { it in setOf("checked", "selected", "on") }
