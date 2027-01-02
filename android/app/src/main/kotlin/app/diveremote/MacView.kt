package app.diveremote

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

@Composable
fun MacView() {
    val model = LocalModel.current
    var search by rememberSaveable { mutableStateOf("") }
    var confirmUnpair by remember { mutableStateOf(false) }

    LaunchedEffect(search) {
        if (search.isNotEmpty()) delay(300.milliseconds)
        model.loadApps(search)
        model.checkConnection()
    }
    LaunchedEffect(Unit) { model.brain("status") }

    Column(Modifier.fillMaxSize().background(Theme.void)) {
        Header("Computer") {
            IconButton(Icons.Rounded.Refresh, "Refresh") {
                model.launch {
                    loadApps(search)
                    checkConnection()
                    brain("status")
                }
            }
        }
        Field(search, { search = it }, "Open an app on the computer", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), Icons.Rounded.Search)
        OfflineBanner()
        if (search.isNotEmpty() && model.foundApps.isEmpty()) {
            NoResults(search, Modifier.weight(1f))
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (model.foundApps.isNotEmpty()) {
                    Group("Open") {
                        for (app in model.foundApps) ActionRow(app.name, open = true) { model.launch { openApp(app) } }
                    }
                }
                if (search.isEmpty()) {
                    if (model.windows.isNotEmpty()) {
                        Group("Windows") {
                            for (window in model.windows) WindowRow(window) { model.launch { focus(window) } }
                        }
                    }
                    if (model.status?.local_control == true) BrainGroup()
                    Group("This computer") {
                        Fact("Name", model.pairing?.macName.orEmpty())
                        model.connection?.let { Fact("Connection", it) }
                        Fact("Model", model.status?.main_model ?: "…")
                        ActionRow("Unpair", warn = true) { confirmUnpair = true }
                    }
                }
            }
        }
    }
    if (confirmUnpair) Alert("Unpair from this computer?", "This also clears the history on this phone.", { confirmUnpair = false }, "Unpair") { model.unpair() }
}

@Composable
fun NoResults(search: String, modifier: Modifier = Modifier) =
    Empty("No results for “$search”", Icons.Rounded.Search, "Check the spelling or try another search.", modifier)

@Composable
private fun Group(title: String, footer: String? = null, rows: @Composable ColumnScope.() -> Unit) {
    Words(title, Modifier.padding(start = 14.dp, bottom = 6.dp).semantics { heading() }, Theme.footnote, Theme.muted)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Theme.elevated), content = rows)
    if (footer != null) Words(footer, Modifier.padding(start = 14.dp, top = 6.dp), Theme.footnote, Theme.dim)
    Spacer(Modifier.height(22.dp))
}

@Composable
private fun Fact(name: String, value: String) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
    Arrangement.spacedBy(16.dp),
    Alignment.CenterVertically,
) {
    Words(name)
    Words(value, Modifier.weight(1f), color = Theme.muted, align = TextAlign.End)
}

@Composable
private fun ActionRow(text: String, open: Boolean = false, warn: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .alpha(if (enabled) 1f else 0.4f)
        .clickable(enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp)
        .padding(horizontal = 14.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    if (open) Symbol(Icons.AutoMirrored.Rounded.OpenInNew, size = 20.dp)
    Words(text, color = if (warn) Theme.warning else Theme.accent)
}

@Composable
private fun WindowRow(window: MacWindow, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Words(window.app)
        if (window.title.isNotEmpty() && window.title != window.app) Words(window.title, style = Theme.footnote, color = Theme.dim, maxLines = 1)
    }
    if (window.front) {
        Words("In front", style = Theme.footnote, color = Theme.blue)
    } else if (window.minimized) {
        Words("Minimized", style = Theme.footnote, color = Theme.dim)
    }
}

@Composable
private fun BrainGroup() {
    val model = LocalModel.current
    val name = model.status?.local_model ?: "Local model"
    val loaded = model.brainLoaded
    Group("Local model", "$name starts by itself when a task needs it.") {
        Fact(name, model.brainText ?: "…")
        ActionRow(if (loaded == true) "Stop $name" else "Start $name", enabled = !model.brainBusy && loaded != null) {
            model.launch { brain(if (loaded == true) "stop" else "start") }
        }
    }
}
