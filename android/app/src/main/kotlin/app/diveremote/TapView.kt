package app.diveremote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardCommandKey
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartButton
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun TapView() {
    val model = LocalModel.current
    var search by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<MacNode?>(null) }
    val shown = if (search.isEmpty()) model.rows else model.rows.filter { row ->
        row.nodes.any { it.label.contains(search, ignoreCase = true) || it.value?.contains(search, ignoreCase = true) == true }
    }
    LaunchedEffect(Unit) { model.observe() }

    Column(Modifier.fillMaxSize().background(Theme.void)) {
        Header(model.window?.app ?: "Controls", model.window?.title) {
            IconButton(Icons.Rounded.Apps, "Switch App") { model.tab = AppTab.MAC }
            KeysMenu()
            IconButton(Icons.Rounded.Refresh, "Refresh", enabled = !model.loadingNodes) { model.launch { observe() } }
        }
        Field(search, { search = it }, "Find a button or field", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), Icons.Rounded.Search)
        OfflineBanner()
        when {
            shown.isNotEmpty() -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown) { row -> NodeRowView(row) { editing = it } }
            }
            model.loadingNodes -> Column(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Spinner(size = 28.dp)
                Words("Reading the computer's window…", color = Theme.muted)
            }
            search.isNotEmpty() -> NoResults(search, Modifier.weight(1f))
            else -> Empty(
                "Nothing to tap here", Icons.Rounded.TouchApp,
                model.nodesError ?: "This window doesn't list its buttons. Tap it on the Screen tab, or switch apps.", Modifier.weight(1f),
            ) {
                WideButton("Open Screen", prominent = true) { model.tab = AppTab.SCREEN }
                TextButton("Switch App") { model.tab = AppTab.MAC }
            }
        }
    }
    editing?.let { TypeView(it) { editing = null } }
}

private val macKeys = listOf(
    "Return" to "enter", "Escape" to "escape", "Tab" to "tab", "Close Window" to "cmd+w", "Back" to "cmd+[",
    "Undo" to "cmd+z", "Copy" to "cmd+c", "Paste" to "cmd+v",
)

private val windowsKeys = listOf(
    "Return" to "enter", "Escape" to "escape", "Tab" to "tab", "Close Window" to "ctrl+w", "Back" to "alt+left",
    "Undo" to "ctrl+z", "Copy" to "ctrl+c", "Paste" to "ctrl+v",
)

/** Keys and scrolling, for whatever is in front on the Mac. */
@Composable
fun KeysMenu() {
    val model = LocalModel.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(if (model.onWindows) Icons.Rounded.Keyboard else Icons.Rounded.KeyboardCommandKey, "Keys") { open = true }
        Choices(open, { open = false }) {
            // Scrolling often takes more than one go, so the list stays.
            Choice("Scroll Up") { model.launch { scroll("up") } }
            Choice("Scroll Down") { model.launch { scroll("down") } }
            for ((name, keys) in if (model.onWindows) windowsKeys else macKeys) {
                Choice(name) {
                    open = false
                    model.launch { press(keys) }
                }
            }
        }
    }
}

@Composable
private fun NodeRowView(row: NodeRow, edit: (MacNode) -> Unit) {
    val model = LocalModel.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (node in row.nodes) {
            when {
                node.role == "text" && node.interactive -> NodeText(
                    node, Modifier.weight(1f).clickable(model.busyNode == null, role = Role.Button) { model.launch { click(node) } }.heightIn(min = 48.dp),
                )
                node.interactive -> NodeButton(node, row.nodes.size > 1, Modifier.weight(1f), edit)
                else -> SelectionContainer(Modifier.weight(1f)) { NodeText(node) }
            }
        }
    }
}

@Composable
private fun NodeText(node: MacNode, modifier: Modifier = Modifier) {
    val value = node.value
    val text = when {
        value == null || value == node.label -> node.label
        node.label.isEmpty() -> value
        else -> "${node.label}: $value"
    }
    Box(modifier.padding(horizontal = 4.dp), Alignment.CenterStart) { Words(text, style = Theme.subheadline, color = Theme.muted) }
}

@Composable
private fun NodeButton(node: MacNode, tile: Boolean, modifier: Modifier, edit: (MacNode) -> Unit) {
    val model = LocalModel.current
    val shape = RoundedCornerShape(14.dp)
    val busy = model.busyNode == node.id
    val name = node.label.ifEmpty { "Unnamed ${node.kind.lowercase()}" }
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .alpha(if (node.enabled) 1f else 0.4f)
                .clip(shape)
                .background(Theme.elevated)
                .border(if (busy) 2.dp else 1.dp, if (busy) Theme.blue else Theme.border, shape)
                .combinedClickable(node.enabled && model.busyNode == null, role = Role.Button, onLongClickLabel = "More ways to click", onLongClick = { menu = true }) {
                    if (node.role == "edit" && !node.protected) edit(node) else model.launch { click(node) }
                }
                .semantics {
                    contentDescription = name
                    if (node.role == "chk" || node.role == "rad") {
                        stateDescription = if (node.isOn) "On" else "Off"
                    } else if (!node.value.isNullOrEmpty()) {
                        stateDescription = node.value
                    }
                }
                .heightIn(min = 56.dp)
                .padding(horizontal = if (tile) 6.dp else 14.dp, vertical = 8.dp),
            if (tile) Alignment.Center else Alignment.CenterStart,
        ) {
            val medium = Theme.body.copy(fontWeight = FontWeight.Medium)
            if (tile) {
                Words(node.label, style = medium, align = TextAlign.Center, maxLines = 2)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol(node.symbol)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Words(name, style = medium, maxLines = 2)
                        if (node.protected) {
                            Words("Password. Type this one on the computer.", style = Theme.footnote, color = Theme.dim)
                        } else if (!node.value.isNullOrEmpty() && node.role != "chk" && node.role != "rad") {
                            Words(node.value, style = Theme.footnote, color = Theme.dim, maxLines = 1)
                        }
                    }
                }
            }
        }
        Choices(menu, { menu = false }) {
            for (kind in ClickKind.entries) {
                Choice(kind.title, kind.icon) {
                    menu = false
                    model.launch { click(node, kind.args) }
                }
            }
        }
    }
}

private val MacNode.symbol: ImageVector
    get() = when (role) {
        "edit" -> Icons.Rounded.TextFields
        "link" -> Icons.Rounded.Link
        "chk" -> if (isOn) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank
        "rad" -> if (isOn) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked
        "tab" -> Icons.Rounded.Tab
        "menu", "combo" -> Icons.Rounded.UnfoldMore
        "item" -> Icons.AutoMirrored.Rounded.List
        "slider" -> Icons.Rounded.Tune
        else -> Icons.Rounded.SmartButton
    }

/** Types into one field. */
@Composable
private fun TypeView(node: MacNode, close: () -> Unit) = Sheet {
    val model = LocalModel.current
    val focus = remember { FocusRequester() }
    var text by rememberSaveable { mutableStateOf(if (node.isShortened) "" else node.value.orEmpty()) }
    var pressReturn by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Words(node.label.ifEmpty { "Text field" }, style = Theme.title3, align = TextAlign.Center, maxLines = 2)
    Field(text, { text = it }, "Text", Modifier.fillMaxWidth().focusRequester(focus).testTag("typed"), maxLines = 8)
    if (node.isShortened) {
        Words("This field holds a lot of text, so what you type is added at the cursor.", style = Theme.footnote, color = Theme.dim)
    }
    Row(
        Modifier.fillMaxWidth().toggleable(pressReturn, role = Role.Checkbox) { pressReturn = it }.heightIn(min = 48.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Symbol(if (pressReturn) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank, tint = if (pressReturn) Theme.blue else Theme.muted)
        Words("Press Return after")
    }
    TextButton("Just Click the Field") {
        close()
        model.launch { click(node) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WideButton("Cancel", Modifier.weight(1f), onClick = close)
        WideButton("Send", Modifier.weight(1f), prominent = true, enabled = text.isNotEmpty()) {
            close()
            model.launch {
                if (text == node.value) {
                    // Nothing to write, just put the cursor there.
                    click(node)
                    if (pressReturn) press("enter")
                } else {
                    type(text, node, replace = !node.isShortened, pressReturn = pressReturn)
                }
            }
        }
    }
}
