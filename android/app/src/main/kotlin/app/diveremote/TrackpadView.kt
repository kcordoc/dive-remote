package app.diveremote

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TrackpadPanel() {
    val model = LocalModel.current
    Column(Modifier.fillMaxWidth().background(Theme.sidebar).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        TrackpadSurface(model)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (kind in ClickKind.entries) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Theme.border)
                        .clickable(role = Role.Button) { model.launch { clickAtPointer(kind.args) } }
                        .heightIn(min = 48.dp)
                        .padding(4.dp),
                    Alignment.Center,
                ) {
                    Words(kind.title, style = Theme.subheadline, color = Theme.accent, align = TextAlign.Center)
                }
            }
        }
    }
}

private enum class Stroke { NONE, MOVE, SCROLL, HOLD }

/** Slow strokes stay precise and quick ones cross the screen. */
private fun gain(speed: Float) = min(1 + speed / 450, 4f)

/** One finger moves, a tap clicks, two fingers scroll or right-click, and press-and-hold drags. */
@Composable
private fun TrackpadSurface(model: AppModel) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(190.dp)
            .background(Theme.elevated, shape)
            .border(1.dp, Theme.border, shape)
            .testTag("trackpad")
            .clearAndSetSemantics { contentDescription = "Trackpad. Drag to move the computer's pointer." }
            .pointerInput(model) {
                // A single tap waits a moment, in case a second one follows.
                var single: Job? = null
                awaitEachGesture {
                    val first = awaitFirstDown()
                    val tracker = VelocityTracker()
                    var stroke = Stroke.NONE
                    var travel = Offset.Zero
                    var fingers = 1
                    var dragStart: CompletableDeferred<Offset?>? = null
                    val holdAt = first.uptimeMillis + viewConfiguration.longPressTimeoutMillis
                    var now = first.uptimeMillis
                    while (true) {
                        val event = if (stroke == Stroke.NONE && fingers == 1) {
                            withTimeoutOrNull((holdAt - now).coerceAtLeast(1)) { awaitPointerEvent() }
                        } else {
                            awaitPointerEvent()
                        }
                        if (event == null) {
                            stroke = Stroke.HOLD
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            val start = CompletableDeferred<Offset?>()
                            dragStart = start
                            model.launch { start.complete(settledPointer()) }
                            continue
                        }
                        now = event.changes.first().uptimeMillis
                        val down = event.changes.filter { it.pressed }
                        if (stroke == Stroke.NONE) fingers = maxOf(fingers, down.size)
                        event.changes.firstOrNull { it.id == first.id }?.let { tracker.addPosition(it.uptimeMillis, it.position) }
                        if (down.isNotEmpty()) {
                            // In dp, so it feels the same on every phone.
                            val delta = down.fold(Offset.Zero) { sum, change -> sum + change.positionChange() } / (down.size * density)
                            travel += delta
                            if (stroke == Stroke.NONE && travel.getDistance() * density > viewConfiguration.touchSlop) {
                                stroke = if (fingers > 1) Stroke.SCROLL else Stroke.MOVE
                            }
                            when (stroke) {
                                Stroke.NONE -> {}
                                Stroke.MOVE -> {
                                    val speed = tracker.calculateVelocity()
                                    model.movePointer(delta * gain(hypot(speed.x, speed.y) / density))
                                }
                                Stroke.SCROLL -> model.scrollPointer(delta.y)
                                Stroke.HOLD -> model.movePointer(delta * 2f)
                            }
                        }
                        event.changes.forEach { it.consume() }
                        if (down.isEmpty()) break
                    }
                    if (stroke == Stroke.HOLD) {
                        model.launch { dragStart?.await()?.let { drag(it) } }
                    } else if (stroke == Stroke.NONE && fingers > 1) {
                        model.launch { clickAtPointer(ClickKind.RIGHT.args) }
                    } else if (stroke == Stroke.NONE) {
                        if (single?.isActive == true) {
                            single?.cancel()
                            model.launch { clickAtPointer(ClickKind.DOUBLE.args) }
                        } else {
                            single = scope.launch {
                                delay(viewConfiguration.doubleTapTimeoutMillis)
                                model.launch { clickAtPointer() }
                            }
                        }
                    }
                }
            },
        Alignment.Center,
    ) {
        Words("Drag to move. Tap to click.\nTwo fingers scroll. Hold, then drag.", style = Theme.footnote, color = Theme.dim, align = TextAlign.Center)
    }
}
