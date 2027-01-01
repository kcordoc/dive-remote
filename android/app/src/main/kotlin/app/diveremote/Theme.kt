package app.diveremote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** The same palette and text sizes as the iPhone app and BUA Dive itself. Always dark. */
object Theme {
    val void = Color(0xFF000000)
    val sidebar = Color(0xFF050506)
    val surface = Color(0xFF09090B)
    val elevated = Color(0xFF111113)
    val border = Color(0xFF303034)
    val text = Color.White
    val muted = Color(0xFFB8B8C0)
    val dim = Color(0xFF94949D)
    val accent = Color(0xFFE4E4E7)
    val onAccent = Color(0xFF0A0A0A)
    val blue = Color(0xFF0A84FF)
    val success = Color(0xFF81D7BC)
    val warning = Color(0xFFF3AB9E)

    val title = style(28, 34, FontWeight.Bold)
    val title3 = style(20, 25, FontWeight.Bold)
    val headline = style(17, 22, FontWeight.SemiBold)
    val body = style(17, 22)
    val callout = style(16, 21)
    val subheadline = style(15, 20)
    val footnote = style(13, 18)
    val caption = style(12, 16)
    val code = footnote.copy(fontFamily = FontFamily.Monospace)

    private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
        TextStyle(color = text, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)
}

val LocalModel = staticCompositionLocalOf<AppModel> { error("No model") }
val LocalVoice = staticCompositionLocalOf<Voice> { error("No voice") }
val LocalStorage = staticCompositionLocalOf<Storage> { error("No storage") }

@Composable
fun DiveTheme(app: DiveRemoteApp, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalModel provides app.model, LocalVoice provides app.voice, LocalStorage provides app.storage, content = content)
