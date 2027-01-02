package app.diveremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import java.text.BreakIterator
import java.util.UUID
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

enum class AppTab { ASK, TAP, SCREEN, MAC }

typealias Args = Map<String, Any?>

/** Something the Mac wants a yes for before it goes ahead. */
sealed interface Approval {
    val id: String

    data class Tap(val label: String, val tool: String, val args: Args, val approval: Long?) : Approval {
        override val id get() = "tap-$tool-$label"
    }

    data class Task(val pending: RunReply.Pending) : Approval {
        override val id get() = "task-${pending.id}"
    }
}

/** A link the user opened, waiting for a yes. Any app or web page can open one. */
sealed interface NewPairing {
    val macName: String
    val hosts: List<String>

    data class Ready(val pairing: Pairing) : NewPairing {
        override val macName get() = pairing.macName
        override val hosts get() = listOf(pairing.host)
    }

    data class Code(val offer: PairingOffer) : NewPairing {
        override val macName get() = offer.address.macName
        override val hosts get() = offer.address.hosts
    }
}

/** The app shows one sheet at a time, and pairing goes first. */
sealed interface RootSheet {
    val id: String

    data object Pairing : RootSheet {
        override val id get() = "pairing"
    }

    data class Approve(val approval: Approval) : RootSheet {
        override val id get() = approval.id
    }
}

/** A code being traded for a key. */
data class PairingAttempt(
    val offer: PairingOffer,
    /** Null while the phone is still trying. */
    val trouble: Trouble? = null,
    val id: UUID = UUID.randomUUID(),
    private val opened: Long = System.currentTimeMillis(),
) {
    val canRetry: Boolean get() = trouble?.canRetryCode == true && System.currentTimeMillis() < opened + lifetime

    private companion object {
        /** How long after opening a link the same code is worth another try. */
        val lifetime = 2.minutes.inWholeMilliseconds
    }
}

/** What stays on the phone between launches. */
interface Saved {
    var recent: List<String>
    var history: List<PastTask>

    /** False when it couldn't be saved, which leaves the old pairing in place. */
    fun save(pairing: Pairing): Boolean
    fun erase()
}

/** Everything here runs on `scope`'s one thread. New jobs must wait their turn, so its dispatcher can't be an immediate one. */
class AppModel(pairing: Pairing?, private val phone: Phone, private val saved: Saved, private val scope: CoroutineScope) {
    private var _pairing by mutableStateOf(pairing)
    var pairing: Pairing?
        get() = _pairing
        private set(new) {
            val old = client
            _pairing = new
            client = new?.let { MacClient(it, phone) }
            session += 1
            loadingNodes = false
            busyNode = null
            brainBusy = false
            old?.close()
        }

    /** Changes with each pairing, so nothing from the one before carries over. */
    var session by mutableIntStateOf(0)
        private set

    /** Kept between requests, because it remembers where the Mac answered. */
    private var client = pairing?.let { MacClient(it, phone) }
    var newPairing by mutableStateOf<NewPairing?>(null)
    var attempt by mutableStateOf<PairingAttempt?>(null)
        private set
    private var trade: Job? = null
    var tab by mutableStateOf(AppTab.ASK)
    var approval by mutableStateOf<Approval?>(null)
    val sheet: RootSheet? get() = if (newPairing != null || attempt != null) RootSheet.Pairing else approval?.let(RootSheet::Approve)
    var notice by mutableStateOf<String?>(null)

    var trouble by mutableStateOf<Trouble?>(null)
        private set

    /** How the phone reaches the Mac, for pairings that have a choice. */
    var connection by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf<StatusReply?>(null)
        private set

    // Tap
    var window by mutableStateOf<MacWindow?>(null)
        private set
    var rows by mutableStateOf<List<NodeRow>>(emptyList())
        private set
    var loadingNodes by mutableStateOf(false)
        private set
    var nodesError by mutableStateOf<String?>(null)
        private set
    var busyNode by mutableStateOf<String?>(null)
        private set

    private sealed interface Keystroke {
        data class Text(val text: String) : Keystroke
        data class Press(val keys: String) : Keystroke
    }

    private val keys = mutableListOf<Keystroke>()
    private var sendingKeys = false

    /** Modifiers tapped on the key row, waiting for the next key. */
    var held by mutableStateOf<Set<String>>(emptySet())
    private var snapshot = 0

    // Mac
    var windows by mutableStateOf<List<MacWindow>>(emptyList())
        private set
    var foundApps by mutableStateOf<List<MacApp>>(emptyList())
        private set
    var brainLoaded by mutableStateOf<Boolean?>(null)
        private set
    var brainText by mutableStateOf<String?>(null)
        private set
    var brainBusy by mutableStateOf(false)
        private set

    // Ask
    data class Result(val success: Boolean, val summary: String)

    var running by mutableStateOf(false)
        private set
    var stopping by mutableStateOf(false)
        private set
    var goal by mutableStateOf<String?>(null)
        private set
    var steps by mutableStateOf<List<RunStep>>(emptyList())
        private set
    var result by mutableStateOf<Result?>(null)
        private set
    var recent by mutableStateOf(saved.recent)
        private set
    private var nextStep = 0
    private var poll: Job? = null
    private var answered: Int? = null
    var currentRun by mutableStateOf<Int?>(null)
        private set
    var queue by mutableStateOf<List<QueuedTask>>(emptyList())
        private set

    /** Newest first, as the Mac keeps them. */
    var finished by mutableStateOf<List<FinishedTask>>(emptyList())
        private set
    var history by mutableStateOf(saved.history)
        private set

    /** When the Mac last said how its tasks are going. */
    private var lastReply = 0L

    // Screen and trackpad
    var pointer by mutableStateOf<Offset?>(null)
        private set
    private var travel = Offset.Zero
    private var mover: Job? = null
    private var scrollTravel = 0f
    private var scroller: Job? = null

    /** Bumped after every action, so the Screen tab knows its picture is old. */
    var changes by mutableIntStateOf(0)
        private set

    /** Starts something that goes on even if the view that asked for it goes away. */
    fun launch(work: suspend AppModel.() -> Unit) {
        scope.launch { work() }
    }

    // Pairing

    fun open(link: String) {
        val offer = PairingOffer.from(link)
        if (offer != null) {
            // The same link can arrive twice while its code is already on the way.
            if (attempt?.offer == offer && attempt?.trouble == null) return
            newPairing = NewPairing.Code(offer)
            return
        }
        val new = Pairing.from(link)
        if (new == null) {
            notice = "That pairing link isn't valid."
        } else if (new != pairing) {
            newPairing = NewPairing.Ready(new)
        }
    }

    fun paste(text: String) {
        val link = text.trim()
        if (!link.startsWith("diveremote:")) {
            notice = "That isn't a pairing link. Press Copy link on the computer, then paste it here."
            return
        }
        open(link)
    }

    /** Only the certificate proves a link comes from the Mac already paired. */
    fun isSameMac(new: NewPairing): Boolean = new is NewPairing.Code && new.offer.address.fingerprint == pairing?.address?.fingerprint

    fun pair(new: NewPairing) {
        newPairing = null
        when (new) {
            is NewPairing.Ready -> {
                cancelPairing()
                use(new.pairing)
            }
            is NewPairing.Code -> {
                attempt = PairingAttempt(new.offer)
                tradeCode()
            }
        }
    }

    fun retryPairing() {
        attempt = attempt?.copy(trouble = null)
        tradeCode()
    }

    fun cancelPairing() {
        trade?.cancel()
        trade = null
        attempt = null
    }

    /** The old pairing stays until the Mac has given this phone a key. */
    private fun tradeCode() {
        val offer = attempt?.offer ?: return
        trade?.cancel()
        trade = scope.launch {
            try {
                val new = MacClient.pair(offer, phone)
                ensureActive()
                attempt = null
                use(new)
            } catch (error: Exception) {
                ensureActive()
                attempt = attempt?.copy(trouble = Trouble.fromPairing(error, offer.address))
            }
        }
    }

    private fun use(new: Pairing) {
        if (!saved.save(new)) {
            notice = "The phone couldn't save the pairing."
            return
        }
        if (new.address != null && new.address.fingerprint == pairing?.address?.fingerprint) stopPolling() else forget()
        pairing = new
        launch { connect() }
    }

    fun unpair() {
        saved.erase()
        recent = emptyList()
        history = emptyList()
        saved.recent = recent
        saved.history = history
        forget()
    }

    private fun stopPolling() {
        poll?.cancel()
        poll = null
    }

    private fun forget() {
        stopPolling()
        pairing = null
        status = null
        trouble = null
        connection = null
        window = null
        rows = emptyList()
        windows = emptyList()
        foundApps = emptyList()
        brainLoaded = null
        brainText = null
        running = false
        goal = null
        steps = emptyList()
        result = null
        nextStep = 0
        approval = null
        currentRun = null
        queue = emptyList()
        finished = emptyList()
        lastReply = 0
        pointer = null
        travel = Offset.Zero
        scrollTravel = 0f
        snapshot = 0
        nodesError = null
        keys.clear()
        held = emptySet()
        stopping = false
        answered = null
    }

    // Connection

    /** Asks the Mac something. An answer that comes after the pairing changed counts as cancelled. */
    private suspend fun <Answer> ask(question: suspend (MacClient) -> Answer): Answer {
        val client = client ?: throw CancellationException("Not paired")
        val asked = session
        val answer = try {
            question(client)
        } catch (error: Exception) {
            throw if (asked == session) error else CancellationException("The pairing changed")
        }
        if (asked != session) throw CancellationException("The pairing changed")
        return answer
    }

    /** Runs whenever the app comes to the front. */
    suspend fun connect() {
        val client = client ?: return
        client.route?.recheck()
        try {
            status = ask { it.call<StatusReply>("status") }
            trouble = null
            follow()
        } catch (error: Exception) {
            note(error)
            // A task goes on behind the lock screen.
            if (trouble?.isLocked == true) follow()
        }
        checkConnection()
    }

    suspend fun checkConnection() {
        val asked = session
        val usesTailscale = client?.route?.usesTailscale()
        if (asked != session) return
        connection = usesTailscale?.let { if (it) "Tailscale" else "Wi-Fi" }
    }

    /** Sorts a failure into something that stands in the way of everything, or an answer to one request. */
    private fun note(error: Exception): String? {
        val new = Trouble.from(error, pairing?.address) ?: return null
        if (new is Trouble.Said && (error as? MacError)?.status != 502) {
            // Tasks and the local model answer even while the Mac is locked.
            if (trouble?.isLocked != true) trouble = null
        } else {
            trouble = new
        }
        if (new == Trouble.Unpaired) {
            stopPolling()
            running = false
            stopping = false
        }
        return new.message
    }

    // Tap

    suspend fun observe() {
        if (client == null) return
        loadingNodes = true
        val asked = session
        try {
            var reply = ask { it.call<ObserveReply>("observe") }
            // Web pages fill in their list a moment after the first look.
            if (reply.sparse || reply.nodes.isEmpty()) {
                show(reply)
                delay(700.milliseconds)
                if (asked != session) return
                reply = ask { it.call("observe") }
            }
            show(reply)
            trouble = null
        } catch (error: Exception) {
            nodesError = note(error) ?: return
            rows = emptyList()
        } finally {
            if (asked == session) loadingNodes = false
        }
    }

    private fun show(reply: ObserveReply) {
        snapshot = reply.snapshot
        window = reply.window
        nodesError = null
        rows = NodeRow.build(reply.nodes)
    }

    suspend fun click(node: MacNode, extra: Args = emptyMap()) = act("click", extra + ("id" to node.id), node.id)

    /** Types into one field, or wherever the Mac's cursor is. */
    suspend fun type(text: String, into: MacNode?, replace: Boolean, pressReturn: Boolean) {
        var args: Args = mapOf("text" to text, "press_enter" to pressReturn)
        if (into != null) args = args + mapOf("id" to into.id, "clear" to replace)
        act("type_text", args, into?.id)
    }

    fun keystroke(text: String) {
        // Return goes as a key press, so the Mac can ask before it sends a message.
        if (text == "\n") {
            tapKey("return")
            return
        }
        // With a modifier waiting, the letter is a shortcut. A capital means Shift was on too.
        if (held.isNotEmpty() && text.codePointCount(0, text.length) == 1) {
            if (text != text.lowercase()) held = held + "shift"
            tapKey(if (text == " ") "space" else text.lowercase())
            return
        }
        val last = keys.lastOrNull()
        if (last is Keystroke.Text) keys[keys.lastIndex] = Keystroke.Text(last.text + text) else keys += Keystroke.Text(text)
        sendKeys()
    }

    /** Windows has other shortcuts and no Command key. */
    val onWindows: Boolean get() = (status?.platform ?: pairing?.platform) == "windows"

    /** A key press, along with whatever modifiers are waiting for it. */
    fun tapKey(key: String) {
        val combo = listOf("ctrl", "option", "shift", "cmd", "win").filter { it in held } + key
        held = emptySet()
        keys += Keystroke.Press(combo.joinToString("+"))
        sendKeys()
    }

    fun backspace() {
        if (held.isNotEmpty()) {
            tapKey("backspace")
            return
        }
        val last = keys.lastOrNull()
        if (last is Keystroke.Text) {
            val rest = last.text.withoutLastCharacter()
            keys.removeAt(keys.lastIndex)
            if (rest.isNotEmpty()) keys += Keystroke.Text(rest)
        } else {
            keys += Keystroke.Press("backspace")
        }
        sendKeys()
    }

    /** One request at a time keeps the letters in order; whatever is typed meanwhile goes together. */
    private fun sendKeys() {
        if (sendingKeys || client == null) return
        sendingKeys = true
        scope.launch {
            try {
                while (keys.isNotEmpty()) {
                    val (tool, args) = when (val key = keys.removeAt(0)) {
                        is Keystroke.Text -> "type_text" to mapOf("text" to key.text)
                        is Keystroke.Press -> "hotkey" to mapOf("keys" to key.keys)
                    }
                    try {
                        val body = mapOf("tool" to tool, "args" to args, "snapshot" to snapshot)
                        val reply = ask { it.call<ActReply>("act", body, 30.seconds) }
                        trouble = null
                        if (reply.needs_approval != null) {
                            keys.clear()
                            approval = Approval.Tap(reply.needs_approval, tool, args, reply.approval)
                        }
                    } catch (error: Exception) {
                        ensureActive()
                        // Otherwise the keys are already for another Mac.
                        note(error)?.let {
                            keys.clear()
                            notice = it
                        }
                    }
                }
                changes += 1
            } finally {
                sendingKeys = false
            }
        }
    }

    suspend fun press(keys: String) = act("hotkey", mapOf("keys" to keys))

    suspend fun scroll(direction: String, at: Offset? = null) {
        var args: Args = mapOf("direction" to direction, "amount" to 5)
        if (at != null) args = args + at.args
        act("scroll", args)
    }

    suspend fun click(at: Offset, extra: Args = emptyMap()) = act("click", extra + at.args)

    suspend fun openApp(app: MacApp) {
        act("open_app", mapOf("app" to app.name))
        tab = AppTab.TAP
    }

    suspend fun act(tool: String, args: Args, node: String? = null, approved: Boolean = false, approval: Long? = null) {
        if (client == null || busyNode != null) return
        busyNode = node ?: "screen"
        val asked = session
        try {
            try {
                // Versions of BUA Dive that give no id go by `approved`.
                val body = mapOf("tool" to tool, "args" to args, "snapshot" to snapshot, "approved" to approved, "approval" to approval)
                val reply = ask { it.call<ActReply>("act", body, 30.seconds) }
                trouble = null
                if (reply.needs_approval != null) {
                    this.approval = Approval.Tap(reply.needs_approval, tool, args, reply.approval)
                    return
                }
                delay(250.milliseconds)
            } catch (error: Exception) {
                note(error)?.let { notice = it }
                if ((error as? MacError)?.isStale != true) return
            }
            changes += 1
            if (tab == AppTab.TAP) observe()
        } finally {
            if (asked == session) busyNode = null
        }
    }

    // Approvals

    suspend fun answer(approval: Approval, yes: Boolean) {
        this.approval = null
        when (approval) {
            is Approval.Tap -> if (yes) act(approval.tool, approval.args, approved = true, approval = approval.approval)
            is Approval.Task -> {
                answered = approval.pending.id
                try {
                    ask { it.call<OKReply>("run/approve", mapOf("id" to approval.pending.id, "approve" to yes)) }
                } catch (error: Exception) {
                    note(error)?.let { notice = it }
                }
            }
        }
    }

    // Ask

    /** The models the Mac says it can use. */
    val models: List<ModelChoice> get() = status?.models.orEmpty()

    /** A saved pick the Mac no longer offers falls back to the Mac's own model. */
    fun choice(saved: String): String = if (models.any { it.id == saved }) saved else "main"

    suspend fun start(task: String, brain: String): Boolean {
        val text = task.trim()
        if (text.isEmpty()) return false
        val reply = try {
            ask { it.call<StartReply>("run", mapOf("goal" to text, "brain" to choice(brain))) }
        } catch (error: Exception) {
            note(error)?.let { notice = it }
            return false
        }
        recent = (listOf(text) + recent.filter { it != text }).take(8)
        saved.recent = recent
        if (reply.queued == true) {
            running = true
            follow()
            return true
        }
        currentRun = null
        stopPolling()
        goal = text
        steps = emptyList()
        result = null
        nextStep = 0
        running = true
        stopping = false
        follow()
        return true
    }

    suspend fun unqueue(task: QueuedTask) {
        try {
            ask { it.call<OKReply>("run/unqueue", mapOf("id" to task.id)) }
            queue = queue.filter { it.id != task.id }
        } catch (error: Exception) {
            note(error)?.let { notice = it }
        }
    }

    suspend fun stop() {
        stopping = true
        try {
            ask { it.call<OKReply>("run/stop") }
        } catch (error: Exception) {
            stopping = false
            note(error)?.let { notice = "$it The task may still be running." }
        }
    }

    /** Follows the current task until it ends. Safe to call again at any time. */
    private fun follow() {
        val client = client
        if (poll != null || client == null) return
        poll = scope.launch {
            var misses = 0
            while (true) {
                val after = nextStep
                try {
                    val reply = client.call<RunReply>("run/status", mapOf("after" to after), 10.seconds)
                    ensureActive()
                    misses = 0
                    // The Mac reports on its task even while it's locked.
                    if (trouble?.isLocked != true) trouble = null
                    show(reply, after)
                    if (!reply.running) break
                } catch (error: Exception) {
                    ensureActive()
                    misses += 1
                    note(error)
                    if (misses > 20) break
                }
                delay(if (misses == 0) 600.milliseconds else 2.seconds)
            }
            ensureActive()
            poll = null
        }
    }

    private fun show(reply: RunReply, after: Int) {
        queue = reply.queue.orEmpty()
        finished = reply.done.orEmpty()
        reply.done?.let(::remember)
        // A queued task took over, or one started before this phone was looking.
        val changed = reply.run != currentRun
        if (changed) {
            currentRun = reply.run
            steps = emptyList()
        }
        goal = reply.goal
        if (changed && after > 0) {
            // These steps were cut at the old task's position, so ask again from the start.
            nextStep = 0
        } else {
            steps = steps + reply.steps.filter { step -> steps.none { it.n == step.n } }
            nextStep = reply.next
        }
        if (running && !reply.running) changes += 1
        running = reply.running
        if (!running) stopping = false
        result = if (reply.running) null else reply.success?.let { Result(it, reply.summary.orEmpty()) }
        if (reply.pending != null) {
            if (approval == null && reply.pending.id != answered) approval = Approval.Task(reply.pending)
        } else if (approval is Approval.Task) {
            approval = null
        }
    }

    private fun remember(done: List<FinishedTask>) {
        val pairing = pairing ?: return
        val now = System.currentTimeMillis()
        val watched = now - lastReply < 15_000
        lastReply = now
        val new = history.adding(done, pairing, watched, now)
        if (new == history) return
        history = new
        saved.history = new
    }

    // Mac

    suspend fun loadApps(query: String = "") {
        try {
            val reply = ask { it.call<AppsReply>("apps", mapOf("query" to query)) }
            currentCoroutineContext().ensureActive()
            windows = reply.windows
            foundApps = reply.apps
            trouble = null
        } catch (error: Exception) {
            note(error)
        }
    }

    suspend fun focus(window: MacWindow) {
        try {
            ask { it.call<OKReply>("focus", mapOf("id" to window.id)) }
            changes += 1
            if (tab == AppTab.TAP) observe() else tab = AppTab.TAP
        } catch (error: Exception) {
            note(error)?.let { notice = it }
        }
    }

    suspend fun brain(action: String) {
        if (brainBusy) return
        brainBusy = action != "status"
        val asked = session
        try {
            val reply = ask { it.call<BrainReply>("brain", mapOf("action" to action), 110.seconds, look = action == "status") }
            brainLoaded = reply.loaded
            brainText = if (action == "status") reply.text.replaceFirstChar(Char::uppercase) else if (reply.loaded) "Running" else "Not running"
        } catch (error: Exception) {
            val message = note(error)
            if (message != null && action != "status") notice = message
        } finally {
            if (asked == session) brainBusy = false
        }
    }

    // Screen

    suspend fun screen(region: Rect? = null, since: String? = null): ScreenFrame = try {
        val frame = ask { it.screen(region, since) }
        trouble = null
        if (mover == null) pointer = frame.pointer
        frame
    } catch (error: Exception) {
        note(error)
        throw error
    }

    // Trackpad

    /** Motion piles up while a request is out, then goes in one piece. */
    fun movePointer(delta: Offset) {
        travel += delta
        if (mover != null) return
        mover = scope.launch {
            while (abs(travel.x) >= 1 || abs(travel.y) >= 1) {
                val dx = travel.x.toInt()
                val dy = travel.y.toInt()
                travel -= Offset(dx.toFloat(), dy.toFloat())
                if (!send(mapOf("dx" to dx, "dy" to dy))) travel = Offset.Zero
            }
            mover = null
        }
    }

    /** Where the pointer is once any motion still on its way has landed. Null if the phone changed Macs meanwhile. */
    suspend fun settledPointer(): Offset? {
        val asked = session
        mover?.join()
        if (asked != session) return null
        if (pointer == null) send(emptyMap())
        return if (asked == session) pointer else null
    }

    suspend fun clickAtPointer(extra: Args = emptyMap()) {
        click(settledPointer() ?: return, extra)
    }

    suspend fun drag(start: Offset) {
        val asked = session
        mover?.join()
        if (asked != session) return
        send(mapOf("from" to listOf(start.x.toInt(), start.y.toInt())))
        changes += 1
    }

    /** Positive travel means the fingers moved down, which scrolls toward the top. */
    fun scrollPointer(distance: Float) {
        scrollTravel += distance
        if (scroller != null || abs(scrollTravel) < 30) return
        scroller = scope.launch {
            while (abs(scrollTravel) >= 30) {
                val spot = settledPointer() ?: break
                val up = scrollTravel > 0
                scrollTravel = 0f
                scroll(if (up) "up" else "down", spot)
            }
            scrollTravel = 0f
            scroller = null
        }
    }

    private suspend fun send(body: Args): Boolean = try {
        val reply = ask { it.call<PointerReply>("pointer", body, 10.seconds) }
        pointer = Offset(reply.x.toFloat(), reply.y.toFloat())
        trouble = null
        true
    } catch (error: Exception) {
        note(error)?.let { notice = it }
        false
    }
}

private val Offset.args: Args get() = mapOf("x" to x.toInt(), "y" to y.toInt())

/** An emoji can take several chars, and one press of backspace removes all of it. */
private fun String.withoutLastCharacter(): String {
    val characters = BreakIterator.getCharacterInstance().also { it.setText(this) }
    characters.last()
    return substring(0, characters.previous().coerceAtLeast(0))
}
