package io.github.abuctf.yomu.look

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.abuctf.yomu.R

/** The colors. Two of them mean something: [ready] is on this phone and whole, [needsYou] is something to do. */
@Immutable
data class InkColors(
    val ground: Color,
    val raised: Color,
    val pressed: Color,
    val line: Color,
    val ink: Color,
    val second: Color,
    val third: Color,
    /** Bars only, for what has been read. Too faint for text. */
    val read: Color,
    val ready: Color,
    val onReady: Color,
    val needsYou: Color,
    val dark: Boolean,
) {
    /** On a button that is filled with [ink]. */
    val onInk: Color get() = if (dark) Color(0xFF14181B) else Color(0xFFFFFFFF)
}

val Night = InkColors(
    ground = Color(0xFF121416),
    raised = Color(0xFF1C1F22),
    pressed = Color(0xFF292D31),
    line = Color(0xFF373C41),
    ink = Color(0xFFECEDEB),
    second = Color(0xFFC6CBCF),
    third = Color(0xFF9DA4AA),
    read = Color(0xFF747B81),
    ready = Color(0xFF92DCCF),
    onReady = Color(0xFF0A2B27),
    needsYou = Color(0xFFFF8A66),
    dark = true,
)

val Day = InkColors(
    ground = Color(0xFFFFFFFF),
    raised = Color(0xFFF2F4F3),
    pressed = Color(0xFFE3E7E5),
    line = Color(0xFFD0D6D3),
    ink = Color(0xFF14181B),
    second = Color(0xFF454D52),
    third = Color(0xFF5D656B),
    read = Color(0xFF848C91),
    ready = Color(0xFF0B7169),
    onReady = Color(0xFFFFFFFF),
    needsYou = Color(0xFFB8400E),
    dark = false,
)

private fun archivo(weight: Int, width: Float = 100f) = FontFamily(
    Font(
        R.font.archivo,
        FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
    ),
)

private fun style(size: Int, line: Int, weight: Int, width: Float = 100f): TextStyle = TextStyle(
    fontFamily = archivo(weight, width),
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = TextUnit.Unspecified,
    // Digits are all as wide as each other, so a number that counts up doesn't shake.
    fontFeatureSettings = "tnum",
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

@Immutable
object Type {
    /** The one number that a sheet is about. The second is for four digits. */
    val count = style(104, 86, 800, 62f)
    val countSmall = style(84, 76, 800, 62f)
    val section = style(26, 28, 740, 68f)
    val screen = style(28, 32, 650, 80f)
    val title = style(20, 24, 620, 84f)
    val strong = style(16, 24, 560)
    val body = style(16, 24, 400)
    val cover = style(14, 18, 560, 84f)
    val chip = style(14, 20, 560)
    val small = style(14, 20, 400)
    val tiny = style(12, 16, 500)
}

/** The same style, but it only follows a larger text size on the phone up to [most] times. For what is large already. */
@Composable
fun TextStyle.upTo(most: Float): TextStyle = with(LocalDensity.current) {
    val size = (fontSize.value * most).dp
    if (fontSize.toDp() <= size) this@upTo else copy(fontSize = size.toSp(), lineHeight = (lineHeight.value * most).dp.toSp())
}

val LocalInk = staticCompositionLocalOf { Night }

/** What a screen keeps at its lower edge. A message comes above it, and not over its buttons. */
class LowerEdge { var height by mutableStateOf(0.dp) }
val LocalLowerEdge = staticCompositionLocalOf { LowerEdge() }

/** Short for the colors in use: `ink.ready`. */
val ink: InkColors @Composable get() = LocalInk.current

enum class Look { PHONE, DAY, NIGHT }

@Composable
fun YomuTheme(look: Look = Look.PHONE, content: @Composable () -> Unit) {
    val dark = when (look) {
        Look.PHONE -> isSystemInDarkTheme()
        Look.DAY -> false
        Look.NIGHT -> true
    }
    InkTheme(if (dark) Night else Day, content)
}

/** Reading is always dark, whatever the rest of the app is. */
@Composable
fun InkTheme(colors: InkColors, content: @Composable () -> Unit) {
    val base = if (colors.dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = colors.ink,
        onPrimary = colors.onInk,
        background = colors.ground,
        onBackground = colors.ink,
        surface = colors.ground,
        onSurface = colors.ink,
        surfaceVariant = colors.raised,
        onSurfaceVariant = colors.second,
        surfaceContainerLow = colors.raised,
        surfaceContainer = colors.raised,
        surfaceContainerHigh = colors.raised,
        outline = colors.line,
        outlineVariant = colors.line,
        error = colors.needsYou,
    )
    CompositionLocalProvider(LocalInk provides colors) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
