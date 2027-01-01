package app.diveremote

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** Raises the phone's keyboard and hands each keystroke straight to the Mac. */
@Composable
fun LiveKeyboard(on: Boolean) {
    if (!on) return
    val model = LocalModel.current
    DisposableEffect(Unit) { onDispose { model.held = emptySet() } }
    Box {
        AndroidView({ KeyCatcher(it, model) }, Modifier.size(1.dp), onRelease = KeyCatcher::close)
        KeyRow()
    }
}

private class KeyCatcher(context: Context, private val model: AppModel) : View(context) {
    private val keyboard = context.getSystemService(InputMethodManager::class.java)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post {
            requestFocus()
            keyboard.showSoftInput(this, 0)
        }
    }

    fun close() {
        keyboard.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        // The Mac's field decides what gets corrected, so the phone changes nothing on the way.
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        info.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        info.initialSelStart = 0
        info.initialSelEnd = 0
        return Typing(this, model)
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        val typed = event.unicodeChar
        when {
            code == KeyEvent.KEYCODE_DEL -> model.backspace()
            code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER -> model.keystroke("\n")
            code in arrows -> model.tapKey(arrows.getValue(code))
            code == KeyEvent.KEYCODE_ESCAPE -> model.tapKey("escape")
            code == KeyEvent.KEYCODE_TAB -> model.tapKey("tab")
            typed != 0 && typed and android.view.KeyCharacterMap.COMBINING_ACCENT == 0 -> model.keystroke(String(Character.toChars(typed)))
            else -> return super.onKeyDown(code, event)
        }
        return true
    }

    private companion object {
        val arrows = mapOf(
            KeyEvent.KEYCODE_DPAD_LEFT to "left", KeyEvent.KEYCODE_DPAD_RIGHT to "right",
            KeyEvent.KEYCODE_DPAD_UP to "up", KeyEvent.KEYCODE_DPAD_DOWN to "down",
        )
    }
}

/** Keeps no text of its own: what the keyboard changes, the Mac gets as keys. */
private class Typing(view: View, private val model: AppModel) : BaseInputConnection(view, false) {
    /** The word some keyboards keep rewriting until it's finished. */
    private var draft = ""

    private fun rewrite(text: String) {
        val same = draft.commonPrefixWith(text)
        repeat(draft.codePointCount(same.length, draft.length)) { model.backspace() }
        val added = text.drop(same.length)
        // Return goes on its own, so the Mac sees a key press.
        for (part in added.split(Regex("(?<=\n)|(?=\n)"))) if (part.isNotEmpty()) model.keystroke(part)
        draft = text
    }

    override fun setComposingText(text: CharSequence, cursor: Int): Boolean {
        rewrite(text.toString())
        return true
    }

    override fun commitText(text: CharSequence, cursor: Int): Boolean {
        rewrite(text.toString())
        draft = ""
        return true
    }

    override fun finishComposingText(): Boolean {
        draft = ""
        return true
    }

    override fun setComposingRegion(start: Int, end: Int) = true

    override fun deleteSurroundingText(before: Int, after: Int): Boolean {
        repeat(before) { model.backspace() }
        draft = draft.dropLast(before)
        return true
    }

    override fun deleteSurroundingTextInCodePoints(before: Int, after: Int) = deleteSurroundingText(before, after)
}

private val macModifiers = listOf(Triple("⌃", "ctrl", "Control"), Triple("⌥", "option", "Option"), Triple("⌘", "cmd", "Command"), Triple("⇧", "shift", "Shift"))
private val windowsModifiers = listOf(Triple("ctrl", "ctrl", "Control"), Triple("alt", "option", "Alt"), Triple("win", "win", "Windows"), Triple("⇧", "shift", "Shift"))

/** The keys a phone's keyboard is missing, sitting on top of it. */
@Composable
private fun KeyRow() {
    val model = LocalModel.current
    Row(Modifier.fillMaxWidth().background(Theme.sidebar).padding(horizontal = 6.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
        Key("esc", "Escape") { model.tapKey("escape") }
        Key("tab", "Tab") { model.tapKey("tab") }
        // These stay lit until the next key, so one thumb can make a shortcut.
        for ((title, name, label) in if (model.onWindows) windowsModifiers else macModifiers) {
            val on = name in model.held
            Key(title, label, on) { model.held = if (on) model.held - name else model.held + name }
        }
        for ((title, name, label) in listOf(Triple("←", "left", "Left"), Triple("↓", "down", "Down"), Triple("↑", "up", "Up"), Triple("→", "right", "Right"))) {
            Key(title, label) { model.tapKey(name) }
        }
    }
}

@Composable
private fun RowScope.Key(title: String, label: String, on: Boolean = false, press: () -> Unit) = Box(
    Modifier
        .weight(1f)
        .clip(RoundedCornerShape(8.dp))
        .background(if (on) Theme.blue else Theme.elevated)
        .selectable(on, role = Role.Button, onClick = press)
        .heightIn(min = 44.dp)
        .semantics { contentDescription = label },
    Alignment.Center,
) {
    Words(title, style = Theme.callout, color = if (on) Theme.onAccent else Theme.text, maxLines = 1)
}
