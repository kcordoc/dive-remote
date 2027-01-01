package app.diveremote

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BackHand
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MobileOff
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

@Composable
fun RootView() {
    val model = LocalModel.current
    val voice = LocalVoice.current
    val view = LocalView.current

    Box(Modifier.fillMaxSize().background(Theme.void)) {
        if (model.pairing == null) PairView() else key(model.session) { MainTabs() }
    }
    when (val sheet = model.sheet) {
        RootSheet.Pairing -> PairingSheet()
        is RootSheet.Approve -> ApprovalView(sheet.approval)
        null -> {}
    }
    model.notice?.let { Alert("Dive Remote", it, { model.notice = null }) }

    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.launch { connect() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { voice.end() }
    LaunchedEffect(model.finished.firstOrNull()) { voice.announce(model.finished) }
    LaunchedEffect(model.approval?.id) {
        if (model.approval != null) voice.say("The computer needs a yes. Check your phone.")
    }
    DisposableEffect(voice.on) {
        view.keepScreenOn = voice.on
        onDispose { view.keepScreenOn = false }
    }
}

private val AppTab.title: String
    get() = when (this) {
        AppTab.ASK -> "Ask"
        AppTab.TAP -> "Controls"
        AppTab.SCREEN -> "Screen"
        AppTab.MAC -> "Computer"
    }

private val AppTab.icon: ImageVector
    get() = when (this) {
        AppTab.ASK -> Icons.Rounded.ChatBubbleOutline
        AppTab.TAP -> Icons.Rounded.TouchApp
        AppTab.SCREEN -> Icons.Rounded.DesktopWindows
        AppTab.MAC -> Icons.Rounded.Computer
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainTabs() {
    val model = LocalModel.current
    val kept = rememberSaveableStateHolder()
    BackHandler(model.tab != AppTab.ASK) { model.tab = AppTab.ASK }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).imePadding()) {
        Box(Modifier.weight(1f)) {
            kept.SaveableStateProvider(model.tab) {
                when (model.tab) {
                    AppTab.ASK -> AskView()
                    AppTab.TAP -> TapView()
                    AppTab.SCREEN -> ScreenView()
                    AppTab.MAC -> MacView()
                }
            }
        }
        if (!WindowInsets.isImeVisible) {
            Row(Modifier.fillMaxWidth().background(Theme.sidebar).navigationBarsPadding()) {
                for (tab in AppTab.entries) {
                    val chosen = tab == model.tab
                    Column(
                        Modifier.weight(1f).selectable(chosen, role = Role.Tab) { model.tab = tab }.padding(vertical = 8.dp),
                        Arrangement.spacedBy(2.dp),
                        Alignment.CenterHorizontally,
                    ) {
                        Symbol(tab.icon, tint = if (chosen) Theme.blue else Theme.dim)
                        Words(tab.title, style = Theme.caption, color = if (chosen) Theme.blue else Theme.dim, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun PairView() {
    val model = LocalModel.current
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).widthIn(max = 520.dp).fillMaxWidth().padding(28.dp),
            Arrangement.spacedBy(24.dp),
        ) {
            Symbol(Icons.Rounded.Devices, Modifier.align(Alignment.CenterHorizontally), size = 64.dp)
            Words("Pair with your computer", Modifier.fillMaxWidth(), Theme.title, align = TextAlign.Center)
            Step(1, "On your computer, open BUA Dive and go to Settings, then Phone.")
            Step(2, "Turn on Allow control from your phone and press Pair phone. A code appears.")
            Step(3, "Scan it with this phone's camera and open the link.")
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                Words("Have the link instead?", style = Theme.subheadline, color = Theme.muted)
                WideButton("Paste", Modifier.widthIn(max = 160.dp)) { model.paste(context.clipboardText()) }
            }
        }
    }
}

private fun Context.clipboardText(): String =
    getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()

@Composable
private fun Step(number: Int, text: String) = Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(14.dp)) {
    Words("$number", Modifier.alignByBaseline(), Theme.headline, Theme.accent)
    Words(text, Modifier.alignByBaseline())
}

/** Asks before pairing, then shows how it goes. */
@Composable
private fun PairingSheet() = Sheet {
    val model = LocalModel.current
    val new = model.newPairing
    val attempt = model.attempt
    if (new != null) Confirm(new) else if (attempt != null) Attempt(attempt)
}

@Composable
private fun Confirm(new: NewPairing) {
    val model = LocalModel.current
    val context = LocalContext.current
    val same = model.isSameMac(new)
    val title = when {
        model.pairing == null -> "Pair with ${new.macName}?"
        same -> "Pair again with this computer?"
        else -> "Switch to ${new.macName}?"
    }
    // Android asks once. Without a yes the Mac is still reachable over Tailscale, so pairing goes on either way.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.pair(new) }
    Symbol(Icons.Rounded.Devices, size = 40.dp)
    Words(title, style = Theme.title3, align = TextAlign.Center)
    Words("Continue only if you just opened this code in BUA Dive on your own computer.", color = Theme.muted, align = TextAlign.Center)
    Words(new.hosts.joinToString("\n"), style = Theme.code, color = Theme.dim, align = TextAlign.Center)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WideButton(if (model.pairing == null) "Pair" else if (same) "Pair again" else "Switch", prominent = true) {
            if (Build.VERSION.SDK_INT < 37 || ThisPhone.mayUseLocalNetwork(context)) model.pair(new) else ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        WideButton("Cancel") { model.newPairing = null }
    }
}

/** Shows a pairing under way, or why it stopped. */
@Composable
private fun Attempt(attempt: PairingAttempt) {
    val model = LocalModel.current
    val trouble = attempt.trouble
    if (trouble != null) {
        Symbol(Icons.Rounded.Warning, tint = Theme.warning, size = 40.dp)
        Words("Not paired", style = Theme.title3, align = TextAlign.Center)
        Words(trouble.message, color = Theme.muted, align = TextAlign.Center)
    } else {
        Spinner(size = 36.dp)
        Words("Pairing with ${attempt.offer.address.macName}", style = Theme.title3, align = TextAlign.Center)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (trouble == Trouble.Blocked) SettingsLink()
        if (attempt.canRetry) WideButton("Try again", prominent = true) { model.retryPairing() }
        WideButton(if (trouble == null) "Cancel" else "Close") { model.cancelPairing() }
    }
}

/** Opens this app's page in Settings, where its permissions are. */
@Composable
private fun SettingsLink() {
    val context = LocalContext.current
    TextButton("Open Settings") {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }
}

@Composable
private fun ApprovalView(approval: Approval) = Sheet {
    val model = LocalModel.current
    val (action, target) = when (approval) {
        is Approval.Tap -> "Your tap needs a yes" to approval.label
        is Approval.Task -> approval.pending.action to approval.pending.target
    }
    Symbol(Icons.Rounded.BackHand, tint = Theme.warning, size = 40.dp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Words(action, style = Theme.title3, align = TextAlign.Center)
        Words(target, color = Theme.muted, align = TextAlign.Center)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WideButton("Don't Allow", Modifier.weight(1f)) { model.launch { answer(approval, false) } }
        WideButton("Allow", Modifier.weight(1f), prominent = true) { model.launch { answer(approval, true) } }
    }
}

/** A line across the top while something keeps the phone from using the Mac. */
@Composable
fun OfflineBanner() {
    val model = LocalModel.current
    val trouble = model.trouble ?: return
    Row(
        Modifier
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .fillMaxWidth()
            .background(Theme.warning.copy(alpha = 0.18f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        Symbol(trouble.symbol, tint = Theme.warning, size = 20.dp)
        Words(trouble.message, Modifier.weight(1f).padding(vertical = 8.dp), Theme.subheadline)
        if (trouble == Trouble.Blocked) SettingsLink() else if (trouble != Trouble.Unpaired) TextButton("Retry") { model.launch { connect() } }
    }
}

private val Trouble.symbol: ImageVector
    get() = when (this) {
        is Trouble.Locked -> Icons.Rounded.Lock
        Trouble.Unpaired -> Icons.Rounded.MobileOff
        else -> Icons.Rounded.WifiOff
    }
