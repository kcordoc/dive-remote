package app.diveremote

import android.content.Context
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Every task this phone has seen finish. */
@Composable
fun HistoryView(close: () -> Unit, runAgain: (PastTask) -> Unit) {
    val model = LocalModel.current
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val task = model.history.firstOrNull { it.id == opened }
    val back = { if (task != null) opened = null else close() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(Theme.void)) {
        Header(if (task == null) "History" else "Task", back = back)
        OfflineBanner()
        if (task != null) {
            Details(task, Modifier.weight(1f)) { runAgain(task) }
        } else if (model.history.isEmpty()) {
            Empty("No history yet", Icons.Rounded.History, "Finished tasks show up here.")
        } else {
            LazyColumn(Modifier.weight(1f), list, PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(model.history, { it.id }) { PastTaskRow(it) { opened = it.id } }
            }
        }
    }
}

@Composable
private fun PastTaskRow(task: PastTask, open: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(12.dp))
        .background(Theme.elevated)
        .clickable(role = Role.Button, onClick = open)
        .padding(12.dp),
    Arrangement.spacedBy(10.dp),
) {
    OutcomeIcon(task.success)
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Words(task.goal, maxLines = 2)
        if (task.summary.isNotEmpty()) Words(task.summary, style = Theme.subheadline, color = Theme.muted, maxLines = 2)
        Words(task.time(LocalContext.current), style = Theme.caption, color = Theme.dim)
    }
}

@Composable
private fun Details(task: PastTask, modifier: Modifier, runAgain: () -> Unit) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(14.dp)) {
        Bubble(task.goal)
        Outcome(task.success, task.summary)
        Words("${task.time(LocalContext.current)} on ${task.macName}", style = Theme.footnote, color = Theme.dim)
    }
    Box(Modifier.padding(16.dp)) { WideButton("Run again", prominent = true, onClick = runAgain) }
}

private fun PastTask.time(context: Context): String {
    val text = DateUtils.getRelativeDateTimeString(context, seen, DateUtils.DAY_IN_MILLIS, 2 * DateUtils.DAY_IN_MILLIS, 0)
    return if (watched) "$text" else "$text or earlier"
}
