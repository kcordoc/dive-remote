package app.diveremote

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.LooksTwo
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ClickKind(val title: String, val icon: ImageVector, val args: Map<String, Any?>) {
    CLICK("Click", Icons.Rounded.AdsClick, emptyMap()),
    DOUBLE("Double-Click", Icons.Rounded.LooksTwo, mapOf("double" to true)),
    RIGHT("Right-Click", Icons.Rounded.Menu, mapOf("right" to true)),
}

private class ScreenPicture(val image: ImageBitmap, val rect: Rect)

private suspend fun ScreenShot.picture(): ScreenPicture? = withContext(Dispatchers.Default) {
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { ScreenPicture(it.asImageBitmap(), rect) }
}

/** The pictures on show, and the fetching of them. */
private class ScreenFeed(private val model: AppModel) {
    var full by mutableStateOf<ScreenPicture?>(null)
    var detail by mutableStateOf<ScreenPicture?>(null)
    var problem by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var visible by mutableStateOf<Rect?>(null)

    /** The part worth fetching sharp, if zoomed in far enough for it to matter. */
    private val zoomed: Rect?
        get() {
            val full = full ?: return null
            return visible?.takeIf { it.width < full.rect.width * 0.7f }
        }

    /** Asks for the next picture as soon as the last one lands, so a slow link just means fewer frames. */
    suspend fun watch() {
        var lastArea: Rect? = null
        var lastId: String? = null
        while (true) {
            val area = zoomed
            try {
                val frame = model.screen(area, if (area == lastArea) lastId else null)
                lastArea = area
                lastId = frame.id
                problem = null
                frame.shot?.picture()?.let {
                    if (area == null) {
                        full = it
                        detail = null
                    } else {
                        detail = it
                    }
                }
                delay(if (frame.shot == null) 400.milliseconds else 60.milliseconds)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastArea = null
                lastId = null
                if (error is MacError) {
                    full = null
                    problem = error.message
                }
                delay(2.seconds)
            }
        }
    }

    suspend fun reload() {
        loading = true
        try {
            full = model.screen().shot?.picture() ?: return
            detail = null
            problem = null
            sharpen()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            full = null
            problem = Trouble.from(error, model.pairing?.address)?.message
        } finally {
            loading = false
        }
    }

    /** Fetches just the part on show, so small text gets sharp when zoomed in. */
    suspend fun sharpen() {
        val area = zoomed
        if (area == null) {
            detail = null
            return
        }
        delay(250.milliseconds)
        if (visible != area) return
        val picture = try {
            model.screen(area).shot?.picture()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return
        }
        if (visible == area) detail = picture
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScreenView() {
    val model = LocalModel.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val feed = remember { ScreenFeed(model) }
    var kind by remember { mutableStateOf(ClickKind.CLICK) }
    var live by rememberSaveable { mutableStateOf(false) }
    var trackpad by rememberSaveable { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.isImeVisible

    LaunchedEffect(model.changes) { feed.reload() }
    LaunchedEffect(live) { if (live) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { feed.watch() } }
    LaunchedEffect(Unit) { snapshotFlow { feed.visible }.collectLatest { feed.sharpen() } }
    // Swiping the keyboard away ends typing too. Android only reports that it's gone.
    var raised by remember { mutableStateOf(false) }
    LaunchedEffect(typing, keyboard) {
        if (typing && raised && !keyboard) typing = false
        raised = typing && keyboard
    }
    BackHandler(typing || trackpad) { if (typing) typing = false else trackpad = false }

    Column(Modifier.fillMaxSize().background(Theme.void)) {
        Header("Screen") {
            IconButton(if (live) Icons.Rounded.PauseCircle else Icons.Rounded.PlayCircle, if (live) "Stop Live View" else "Live View", tint = tint(live)) { live = !live }
            IconButton(Icons.Rounded.Mouse, if (trackpad) "Hide Trackpad" else "Trackpad", tint = tint(trackpad)) {
                trackpad = !trackpad
                if (trackpad) live = true
            }
            TapDoes(kind) { kind = it }
            IconButton(if (typing) Icons.Rounded.KeyboardHide else Icons.Rounded.Keyboard, if (typing) "Hide Keyboard" else "Type", tint = tint(typing)) {
                typing = !typing
                if (typing) live = true
            }
            KeysMenu()
            if (!live) IconButton(Icons.Rounded.Refresh, "Refresh", enabled = !feed.loading) { model.launch { feed.reload() } }
        }
        OfflineBanner()
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            val full = feed.full
            val problem = feed.problem
            if (full != null) {
                ZoomableScreen(full, feed.detail, model.pointer, { feed.visible = it }) { spot ->
                    val args = kind.args
                    kind = ClickKind.CLICK
                    model.launch { click(spot, args) }
                }
            } else if (problem != null) {
                Empty("No picture", Icons.Rounded.HideImage, problem) {
                    WideButton("Try Again", prominent = true) { model.launch { feed.reload() } }
                }
            } else {
                Spinner(size = 28.dp)
            }
        }
        if (trackpad) TrackpadPanel()
        LiveKeyboard(typing)
    }
}

private fun tint(on: Boolean) = if (on) Theme.blue else Theme.accent

/** What the next tap on the picture does. */
@Composable
private fun TapDoes(kind: ClickKind, choose: (ClickKind) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(kind.icon, "Tap Does: ${kind.title}", tint = tint(kind != ClickKind.CLICK)) { open = true }
        Choices(open, { open = false }) {
            for (each in ClickKind.entries) {
                Choice(each.title, if (each == kind) Icons.Rounded.Check else each.icon) {
                    open = false
                    choose(each)
                }
            }
        }
    }
}

/** Where the picture sits. `scale` is pixels on the phone for one point on the Mac. */
private class Zoom(private val density: Float) {
    var scale by mutableFloatStateOf(0f)
        private set
    var corner by mutableStateOf(Offset.Zero)
        private set
    private var view = Size.Zero
    private var content = Size.Zero
    private var smallest = 0f

    fun fit(view: Size, content: Size) {
        if (view.minDimension <= 0 || content.minDimension <= 0 || (view == this.view && content == this.content)) return
        val fit = min(view.width / content.width, view.height / content.height)
        // Only the height changes when the keyboard comes and goes, so keep the zoom and the spot.
        val keep = view.width == this.view.width && content == this.content
        this.view = view
        this.content = content
        smallest = if (keep) min(fit, scale) else fit
        if (!keep) {
            // Fill the height to begin with: on a tall phone that makes everything over twice as big.
            scale = max(fit, min(view.height / content.height, density))
            corner = Offset((view.width - content.width * scale) / 2, 0f)
        }
        corner = held(corner)
    }

    fun move(pan: Offset) {
        corner = held(corner + pan)
    }

    /** Keeps whatever is under the fingers under the fingers. */
    fun zoom(by: Float, around: Offset) {
        val next = (scale * by).coerceIn(smallest, max(smallest, 3 * density))
        corner = held(around - (around - corner) * (next / scale))
        scale = next
    }

    /** Centred when it fits, otherwise no gap at the edges. */
    private fun held(corner: Offset): Offset {
        val room = Offset(view.width - content.width * scale, view.height - content.height * scale)
        return Offset(
            if (room.x >= 0) room.x / 2 else corner.x.coerceIn(room.x, 0f),
            if (room.y >= 0) room.y / 2 else corner.y.coerceIn(room.y, 0f),
        )
    }

    fun spot(at: Offset): Offset? = ((at - corner) / scale).takeIf { it.x in 0f..content.width && it.y in 0f..content.height }

    val visible: Rect?
        get() {
            if (scale <= 0) return null
            val start = -corner / scale
            val area = Rect(start, view / scale).intersect(Rect(Offset.Zero, content))
            return if (area.width <= 0 || area.height <= 0) null else area
        }
}

/** A pinch-to-zoom picture of the Mac. */
@Composable
private fun ZoomableScreen(full: ScreenPicture, detail: ScreenPicture?, pointer: Offset?, moved: (Rect) -> Unit, tapped: (Offset) -> Unit) {
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val zoom = remember { Zoom(density) }
    var view by remember { mutableStateOf(IntSize.Zero) }
    var ring by remember { mutableStateOf<Offset?>(null) }
    val ringFade = remember { Animatable(0f) }
    val origin by rememberUpdatedState(full.rect.topLeft)
    val tap by rememberUpdatedState(tapped)
    zoom.fit(view.toSize(), full.rect.size)

    LaunchedEffect(Unit) {
        snapshotFlow { zoom.visible?.translate(origin) }.collectLatest { area ->
            if (area == null) return@collectLatest
            // Waits for the fingers and any glide to settle.
            delay(120.milliseconds)
            moved(Rect(floor(area.left), floor(area.top), ceil(area.right), ceil(area.bottom)))
        }
    }

    Canvas(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { view = it }
            .testTag("screen")
            .semantics { contentDescription = "The computer's screen" }
            .pointerInput(Unit) {
                var glide: Job? = null
                awaitEachGesture {
                    val first = awaitFirstDown()
                    glide?.cancel()
                    val tracker = VelocityTracker()
                    var travel = Offset.Zero
                    var moving = false
                    var pinched = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) return@awaitEachGesture
                        val down = event.changes.count { it.pressed }
                        if (down > 1) pinched = true
                        val pan = event.calculatePan()
                        travel += pan
                        if (travel.getDistance() > viewConfiguration.touchSlop || pinched) moving = true
                        if (moving) {
                            zoom.move(pan)
                            if (down > 1) zoom.zoom(event.calculateZoom(), event.calculateCentroid())
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                        event.changes.firstOrNull { it.id == first.id }?.let { tracker.addPosition(it.uptimeMillis, it.position) }
                        if (down == 0) break
                    }
                    if (!moving) {
                        val spot = zoom.spot(first.position) ?: return@awaitEachGesture
                        // Shows where the tap landed until the new picture arrives.
                        ring = spot
                        scope.launch {
                            ringFade.snapTo(1f)
                            ringFade.animateTo(0f, tween(500, delayMillis = 500))
                        }
                        tap(spot + origin)
                    } else if (!pinched) {
                        val speed = tracker.calculateVelocity()
                        glide = scope.launch {
                            for ((start, step) in listOf(speed.x to Offset(1f, 0f), speed.y to Offset(0f, 1f))) {
                                launch {
                                    var last = 0f
                                    AnimationState(0f, start).animateDecay(exponentialDecay(1.6f)) {
                                        zoom.move(step * (value - last))
                                        last = value
                                    }
                                }
                            }
                        }
                    }
                }
            },
    ) {
        picture(full, full.rect, zoom)
        if (detail != null) picture(detail, full.rect, zoom)
        ring?.let {
            if (ringFade.value > 0) drawCircle(Theme.blue, 18.dp.toPx(), zoom.corner + it * zoom.scale, ringFade.value, Stroke(3.dp.toPx()))
        }
        // The arrow's tip sits on the Mac's pointer.
        if (pointer != null && full.rect.contains(pointer)) arrow(zoom.corner + (pointer - origin) * zoom.scale)
    }
}

private fun DrawScope.picture(picture: ScreenPicture, full: Rect, zoom: Zoom) {
    val start = zoom.corner + (picture.rect.topLeft - full.topLeft) * zoom.scale
    val size = picture.rect.size * zoom.scale
    drawImage(
        picture.image,
        dstOffset = IntOffset(start.x.roundToInt(), start.y.roundToInt()),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        filterQuality = FilterQuality.Medium,
    )
}

/** Stays the same size on the phone at any zoom. */
private fun DrawScope.arrow(tip: Offset) = translate(tip.x, tip.y) {
    val unit = 1.dp.toPx()
    val path = Path().apply {
        moveTo(0f, 0f)
        for ((x, y) in listOf(0f to 17f, 4f to 13.4f, 6.8f to 19.6f, 9.6f to 18.4f, 6.9f to 12.4f, 12.2f to 12.2f)) lineTo(x * unit, y * unit)
        close()
    }
    drawPath(path, Color.Black, style = Stroke(3 * unit, join = StrokeJoin.Round))
    drawPath(path, Color.White)
}
