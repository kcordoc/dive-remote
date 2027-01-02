package app.diveremote

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

// The few building blocks every screen uses.

@Composable
fun Words(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Theme.body,
    color: Color = Theme.text,
    align: TextAlign = TextAlign.Start,
    maxLines: Int = Int.MAX_VALUE,
) = BasicText(text, modifier, style.copy(color = color, textAlign = align), maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** Decoration unless it has a label. */
@Composable
fun Symbol(icon: ImageVector, modifier: Modifier = Modifier, label: String? = null, tint: Color = Theme.accent, size: Dp = 24.dp) =
    Image(icon, label, modifier.size(size), colorFilter = ColorFilter.tint(tint))

@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val turn by rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)))
    Canvas(modifier.size(size)) {
        val width = this.size.minDimension / 9
        drawArc(
            Theme.muted, turn, 270f, useCenter = false,
            topLeft = Offset(width / 2, width / 2),
            size = androidx.compose.ui.geometry.Size(this.size.width - width, this.size.height - width),
            style = Stroke(width, cap = StrokeCap.Round),
        )
    }
}

/** A full-width button. The prominent one is what most people want. */
@Composable
fun WideButton(text: String, modifier: Modifier = Modifier, prominent: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier
        .fillMaxWidth()
        .alpha(if (enabled) 1f else 0.4f)
        .clip(CircleShape)
        .background(if (prominent) Theme.accent else Theme.border)
        .clickable(enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 50.dp)
        .padding(horizontal = 16.dp, vertical = 12.dp),
    Alignment.Center,
) {
    Words(text, style = Theme.headline, color = if (prominent) Theme.onAccent else Theme.accent, align = TextAlign.Center)
}

@Composable
fun TextButton(text: String, modifier: Modifier = Modifier, color: Color = Theme.accent, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier
        .alpha(if (enabled) 1f else 0.4f)
        .clip(RoundedCornerShape(8.dp))
        .clickable(enabled, role = Role.Button, onClick = onClick)
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .padding(horizontal = 8.dp),
    Alignment.Center,
) {
    Words(text, style = Theme.headline, color = color)
}

@Composable
fun IconButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = Theme.accent,
    background: Color = Color.Transparent,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = Box(
    modifier
        .size(48.dp)
        .alpha(if (enabled) 1f else 0.4f)
        .clip(CircleShape)
        .background(background)
        .clickable(enabled, onClickLabel = null, role = Role.Button, onClick = onClick),
    Alignment.Center,
) {
    Symbol(icon, label = label, tint = tint)
}

/** The line across the top of a tab. */
@Composable
fun Header(title: String, subtitle: String? = null, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (back == null) 16.dp else 4.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (back != null) IconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = back)
    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
        Words(title, style = Theme.title3, maxLines = 1)
        if (!subtitle.isNullOrEmpty()) Words(subtitle, style = Theme.caption, color = Theme.dim, maxLines = 1)
    }
    actions()
}

/** A short list that opens from a button. Put it in the same box as the button. */
@Composable
fun Choices(open: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (!open) return
    Popup(Alignment.TopEnd, IntOffset(0, 0), close, PopupProperties(focusable = true)) {
        Column(
            Modifier
                .padding(8.dp)
                .width(IntrinsicSize.Max)
                .widthIn(min = 200.dp, max = 320.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Theme.elevated)
                .border(1.dp, Theme.border, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState())
                .padding(vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
fun Choice(text: String, icon: ImageVector? = null, color: Color = Theme.text, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp)
        .padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Words(text, Modifier.weight(1f), color = color)
    if (icon != null) Symbol(icon, tint = color, size = 20.dp)
}

/** A text field with the app's own look. */
@Composable
fun Field(
    text: String,
    change: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    maxLines: Int = 1,
    options: KeyboardOptions = KeyboardOptions.Default,
) = BasicTextField(
    text, change, modifier.semantics { contentDescription = placeholder },
    textStyle = Theme.body,
    keyboardOptions = options,
    singleLine = maxLines == 1,
    maxLines = maxLines,
    cursorBrush = SolidColor(Theme.blue),
) { field ->
    Row(
        Modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Theme.elevated)
            .border(1.dp, Theme.border, RoundedCornerShape(22.dp))
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        if (icon != null) Symbol(icon, tint = Theme.dim, size = 20.dp)
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) Words(placeholder, color = Theme.dim, maxLines = 1)
            field()
        }
    }
}

/** Fills a screen that has nothing to show yet. */
@Composable
fun Empty(title: String, icon: ImageVector, text: String? = null, modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) = Column(
    modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
    Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    Alignment.CenterHorizontally,
) {
    Symbol(icon, tint = Theme.dim, size = 48.dp)
    Words(title, style = Theme.title3, align = TextAlign.Center)
    if (text != null) Words(text, style = Theme.subheadline, color = Theme.muted, align = TextAlign.Center)
    actions()
}

/** A panel from the bottom that only its own buttons close. */
@Composable
fun Sheet(content: @Composable ColumnScope.() -> Unit) = Dialog(
    {}, DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
) {
    Box(Modifier.fillMaxSize().statusBarsPadding().imePadding(), Alignment.BottomCenter) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(Theme.surface)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, top = 36.dp, bottom = 24.dp),
            Arrangement.spacedBy(20.dp),
            Alignment.CenterHorizontally,
            content,
        )
    }
}

/** A short message, or a question when there is something to confirm. */
@Composable
fun Alert(title: String, text: String?, close: () -> Unit, confirm: String? = null, act: () -> Unit = {}) = Dialog(close) {
    Column(
        Modifier
            .widthIn(max = 340.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Theme.elevated)
            .border(1.dp, Theme.border, RoundedCornerShape(24.dp))
            .padding(start = 24.dp, end = 16.dp, top = 22.dp, bottom = 10.dp),
    ) {
        Words(title, style = Theme.title3)
        if (text != null) {
            Spacer(Modifier.height(8.dp))
            Words(text, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(end = 8.dp), color = Theme.muted)
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.End) {
            TextButton(if (confirm == null) "OK" else "Cancel", onClick = close)
            if (confirm != null) {
                TextButton(confirm, color = Theme.warning) {
                    close()
                    act()
                }
            }
        }
    }
}

val TextStyle.bold: TextStyle get() = copy(fontWeight = FontWeight.Bold)
