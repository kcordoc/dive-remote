package app.diveremote

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp

@Composable
fun AskView() {
    val model = LocalModel.current
    val storage = LocalStorage.current
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var brain by remember { mutableStateOf(storage.brain) }
    var history by rememberSaveable { mutableStateOf(false) }
    val earlier = model.finished.filter { it.id != model.currentRun }.reversed()
    val blank = model.goal == null && model.finished.isEmpty()

    if (history) {
        HistoryView({ history = false }) {
            history = false
            model.launch { start(it.goal, brain) }
        }
        return
    }
    Column(Modifier.fillMaxSize().background(Theme.void)) {
        Header("Ask") {
            if (model.models.size > 1) {
                ModelPicker(model.choice(brain)) {
                    brain = it
                    storage.brain = it
                }
            }
            HandsFree()
            IconButton(Icons.Rounded.History, "History") {
                focus.clearFocus()
                history = true
            }
        }
        OfflineBanner()
        Box(Modifier.weight(1f).pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }) {
            if (blank && model.recent.isEmpty()) {
                Empty("Ask your computer", Icons.Rounded.ChatBubbleOutline, "Type or say a task. The computer does the clicking.")
            } else {
                val scroll = rememberScrollState()
                // Waits for the new lines to be laid out, so the end is where they end.
                LaunchedEffect(scroll.maxValue, model.steps.size, model.queue.size, model.finished.size) {
                    if (!blank) scroll.animateScrollTo(scroll.maxValue)
                }
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp), Arrangement.spacedBy(14.dp)) {
                    for (task in earlier) {
                        Bubble(task.goal)
                        Outcome(task.success, task.summary)
                    }
                    model.goal?.let {
                        Bubble(it)
                        Progress()
                    }
                    for (task in model.queue) Queued(task) { model.launch { unqueue(task) } }
                    if (blank) Recent { text = it }
                }
            }
        }
        Composer(text, { text = it }, brain)
    }
}

@Composable
private fun HandsFree() {
    val model = LocalModel.current
    val voice = LocalVoice.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) voice.begin() else model.notice = "Hands-free needs the microphone. Turn it on in the app's settings."
    }
    IconButton(Icons.Rounded.GraphicEq, if (voice.on) "End Hands-Free" else "Hands-Free", tint = if (voice.on) Theme.blue else Theme.accent) {
        focus.clearFocus()
        when {
            voice.on -> voice.end()
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> voice.begin()
            else -> ask.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

@Composable
private fun ModelPicker(chosen: String, choose: (String) -> Unit) {
    val model = LocalModel.current
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Choose a model", role = Role.DropdownList) { open = true }.heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Words(model.models.firstOrNull { it.id == chosen }?.name ?: "Model", style = Theme.subheadline, color = Theme.accent, maxLines = 1)
            Symbol(Icons.Rounded.UnfoldMore, size = 18.dp)
        }
        Choices(open, { open = false }) {
            for (choice in model.models) {
                Choice(choice.name, if (choice.id == chosen) Icons.Rounded.Check else null) {
                    open = false
                    choose(choice.id)
                }
            }
        }
    }
}

@Composable
private fun Progress() {
    val model = LocalModel.current
    for (step in model.steps) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val failed = step.kind == "error"
            Symbol(if (failed) Icons.Rounded.Close else Icons.Rounded.Check, tint = if (failed) Theme.warning else Theme.success, size = 16.dp)
            Words(step.label, style = Theme.subheadline, color = Theme.muted)
        }
    }
    model.result?.let { Outcome(it.success, it.summary, Modifier.testTag("result")) }
    if (model.running) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner()
            Words(if (model.steps.isEmpty()) "Thinking…" else "Working…", color = Theme.dim)
        }
    }
}

@Composable
private fun Recent(choose: (String) -> Unit) {
    Words("Recent", style = Theme.footnote, color = Theme.dim)
    for (task in LocalModel.current.recent) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Theme.surface)
                .clickable(role = Role.Button) { choose(task) }
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            Alignment.CenterStart,
        ) {
            Words(task, maxLines = 2)
        }
    }
}

@Composable
private fun Composer(text: String, change: (String) -> Unit, brain: String) {
    val model = LocalModel.current
    val voice = LocalVoice.current
    val focus = LocalFocusManager.current
    var sending by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(Theme.sidebar).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
        if (voice.on) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol(Icons.Rounded.GraphicEq, tint = Theme.muted, size = 18.dp)
                Words(voice.heard.ifEmpty { voice.phase }, style = Theme.subheadline, color = Theme.muted, maxLines = 3)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
            Field(
                text, change, if (model.running) "Queue the next task" else "What should the computer do?",
                Modifier.weight(1f).testTag("task"), maxLines = 5,
                options = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            if (model.running) {
                IconButton(Icons.Rounded.Stop, "Stop", tint = Color.White, background = Color(0xFFFF453A), enabled = !model.stopping) { model.launch { stop() } }
            }
            if (!model.running || text.isNotBlank()) {
                val empty = text.isBlank()
                IconButton(
                    if (model.running) Icons.AutoMirrored.Rounded.PlaylistAdd else Icons.Rounded.ArrowUpward,
                    if (model.running) "Queue" else "Start",
                    tint = if (empty) Theme.dim else Theme.onAccent,
                    background = if (empty) Theme.elevated else Theme.accent,
                    enabled = !empty && !sending,
                ) {
                    focus.clearFocus()
                    sending = true
                    model.launch {
                        if (start(text, brain)) change("")
                        sending = false
                    }
                }
            }
        }
    }
}

/** What you asked for, drawn the way the Mac app draws it. */
@Composable
fun Bubble(text: String, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(start = 40.dp), Alignment.CenterEnd) {
    Words(text, Modifier.background(Theme.blue, RoundedCornerShape(18.dp)).padding(horizontal = 15.dp, vertical = 10.dp))
}

@Composable
fun Outcome(success: Boolean, summary: String, modifier: Modifier = Modifier) = Row(modifier, Arrangement.spacedBy(10.dp)) {
    OutcomeIcon(success)
    SelectionContainer { Words(summary) }
}

@Composable
fun OutcomeIcon(success: Boolean) = Symbol(
    if (success) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
    label = if (success) "Done" else "Didn't work", tint = if (success) Theme.success else Theme.warning, size = 22.dp,
)

@Composable
private fun Queued(task: QueuedTask, remove: () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(Icons.Rounded.Close, "Remove from Queue", tint = Theme.dim, onClick = remove)
    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp), Alignment.End) {
        Bubble(task.goal, Modifier.alpha(0.55f))
        Words("Queued", style = Theme.caption, color = Theme.dim)
    }
}
