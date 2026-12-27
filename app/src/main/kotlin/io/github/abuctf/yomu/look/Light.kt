package io.github.abuctf.yomu.look

import android.app.UiModeManager
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberPlatformOverscrollFactory
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest

/** The colors that differ from comic to comic. Lines have to stand out more on a lighter page. It is [strong] on a phone that is set to more contrast. */
@Immutable
data class Shade(val page: Color, val lamp: Color, val onLamp: Color, val onWhite: Color, val line: Float = .62f, val strong: Boolean = false) {
    fun toward(other: Shade, part: Float) =
        Shade(lerp(page, other.page, part), lerp(lamp, other.lamp, part), lerp(onLamp, other.onLamp, part), lerp(onWhite, other.onWhite, part), line + (other.line - line) * part, other.strong)
}

fun Shine.shade(dim: Boolean = false, strong: Boolean = false) = Shade(Color(page), Color(lamp), Color(onLamp), Color(onWhite), if (strong) .85f else if (dim) .5f else .62f, strong)
fun ComicLight.shade(dim: Boolean, strong: Boolean = false): Shade = shine(dim, strong).shade(dim, strong)

/**
 * The colors of a screen, all of them from one comic. Only [page] and [lamp] change with it, and what stands on them. Text is
 * white, and everything else is white or black that lets some of the page through. So a new light only needs the page drawn again.
 */
@Stable
class Light(start: Shade, private val follows: (() -> Shade)? = null) {
    private var own by mutableStateOf(start)
    var shade: Shade
        get() = follows?.invoke() ?: own
        set(value) {
            own = value
        }

    // Most of what follows stays the same while one light crosses over to another. Whatever is built with it isn't built again then.
    private val isStrong by derivedStateOf { shade.strong }
    private val lineAlpha by derivedStateOf { shade.line }

    /** Read these where something is drawn and not where it is built, or a swipe builds the whole screen again and again. */
    val page: Color get() = shade.page

    /** What to do next, the one big number, and how far something has come. For marks, and for text of 24 and more. */
    val lamp: Color get() = shade.lamp
    val onLamp: Color get() = shade.onLamp

    /** On something chosen, which is white. */
    val onWhite: Color get() = shade.onWhite

    val text = Color.White
    val soft: Color get() = Color.White.copy(alpha = if (isStrong) 1f else 0.9f)
    val line: Color get() = Color.White.copy(alpha = lineAlpha)

    /** How thick an outline is. */
    val outline: Dp get() = if (isStrong) 2.dp else 1.5.dp

    /** What is on this phone, and groups of settings. */
    val card = Color.Black.copy(alpha = 0.16f)
    val button = Color.Black.copy(alpha = 0.3f)

    /** [button] for a place where a picture or anything else is behind it. */
    val solid: Color get() = button.compositeOver(page)
}

/** What to do with the picture of a chapter that isn't on this phone: see [Shine.notHere]. */
fun notHere(page: Color): ColorFilter = ColorFilter.colorMatrix(ColorMatrix(notHere(page.toArgb())))

/** Before any comic was opened. */
val FIRST = ComicLight.PEPPER_AND_CARROT.shade(dim = false)

val LocalLight = staticCompositionLocalOf { Light(FIRST) }

/** Short for the colors in use: `light.lamp`. */
val light: Light @Composable get() = LocalLight.current

/** [FULL] and [DIMMED] are the same on every phone, and [PHONE] is dimmed while the phone is dark. */
enum class Look { FULL, DIMMED, PHONE }

internal val LocalDim = staticCompositionLocalOf { false }
internal val LocalStrong = staticCompositionLocalOf { false }

/** The empty part of a line that fills. On a dimmed page there is nothing left to darken, so there it is lighter than the page. */
val track: Color @Composable get() = if (LocalDim.current) Color.White.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.5f)

/** The color of the page behind it. */
@Composable
fun Modifier.page(): Modifier {
    val (light, ground) = light to LocalGround.current
    return drawBehind { if (!ground.isDrawnFor(size)) drawRect(light.page) }
}

/** What a screen asks for. If it [moves], it is followed at once. */
internal class Asked(val moves: Boolean = false, val shade: (dim: Boolean, strong: Boolean) -> Shade)

/**
 * One light for the whole app: that of the comic on the screen in front. When that is another screen, or another comic, the one
 * light crosses over to the other. A screen that asks for nothing keeps the light of the screen that it was opened from.
 */
@Stable
class Lights(start: Shade) {
    val light = Light(start)
    internal val asked = mutableStateMapOf<Any, Asked>()

    /** How the user wants to see it. A screen that lies below others isn't there to ask again when that changes. */
    internal var dim by mutableStateOf(false)
    internal var strong by mutableStateOf(false)

    /** A screen that was closed for good. */
    fun forget(screen: Any) {
        asked -= screen
    }

    /** That of a page that comes or goes, and before it has asked for anything that of its card. */
    internal fun above(move: Move): Shade? = asked[move.page]?.shade?.invoke(dim, strong) ?: move.opened?.shade

    /** [screens] is all that are open, the one in front last. While a page [grows], the light goes with it from one screen to the other. */
    suspend fun follow(grows: Growth, screens: () -> List<Any>): Nothing {
        // Without any comic yet it is the light of the last time, or the one that Yomu begins with.
        var last = if (light.shade == FIRST) Asked { dim, strong -> ComicLight.PEPPER_AND_CARROT.shade(dim, strong) } else null
        var isFirst = light.shade == FIRST
        snapshotFlow { Wanted(screens().asReversed().firstNotNullOfOrNull { asked[it] } ?: last, dim, strong, grows.now) }.collectLatest { (now, dim, strong, move) ->
            if (move != null) {
                // The page may already be taken from the open ones, but never what lies below it.
                val below = screens().let { all -> all.take(all.indexOf(move.under) + 1) }.asReversed().firstNotNullOfOrNull { asked[it] }
                val start = light.shade
                snapshotFlow {
                    val from = below?.shade?.invoke(dim, strong) ?: start
                    from.toward(above(move) ?: from, grows.part.coerceIn(0f, 1f))
                }.collect { light.shade = it }
            }
            last = now ?: return@collectLatest
            val before = light.shade
            // Nobody has seen another light yet, so there is nothing to cross over from.
            if (isFirst) light.shade = now.shade(dim, strong)
            isFirst = false
            if (before != now.shade(dim, strong) && light.shade == before) animate(0f, 1f, animationSpec = tween(300)) { part, _ -> light.shade = before.toward(now.shade(dim, strong), part) }
            if (now.moves) snapshotFlow { now.shade(dim, strong) }.collect { light.shade = it }
        }
        awaitCancellation()
    }
}

private data class Wanted(val asked: Asked?, val dim: Boolean, val strong: Boolean, val move: Move?)

val LocalLights = staticCompositionLocalOf { Lights(FIRST) }

/** Which screen something is on. */
val LocalScreen = staticCompositionLocalOf<Any> { "" }

/** Lights the screen it is on. Null asks for nothing, for as long as it isn't known. */
@Composable
fun LitBy(comic: ComicLight?) {
    val lights = LocalLights.current
    val screen = LocalScreen.current
    val asked = remember(comic) { if (comic == null) null else Asked { dim, strong -> comic.shade(dim, strong) } } ?: return
    SideEffect { if (lights.asked[screen] !== asked) lights.asked[screen] = asked }
}

/** For the page of a popular title, which has the color of its poster in both lights. */
@Composable
fun LitByPoster(title: String) {
    val lights = LocalLights.current
    val screen = LocalScreen.current
    val asked = remember(title) { ComicLight.poster(ComicLight.posterOf(title)).let { Asked { _, strong -> it.shade(strong = strong) } } }
    SideEffect { if (lights.asked[screen] !== asked) lights.asked[screen] = asked }
}

/** The same for a row of comics with a swipe from one to the next. [at] is how far the finger has come: 1.5 is between the second and the third. */
@Composable
fun LitBy(comics: List<ComicLight>, at: () -> Float) {
    val lights = LocalLights.current
    val screen = LocalScreen.current
    val latest by rememberUpdatedState(at)
    val asked = remember(comics) {
        val shades = listOf(false, true).associateWith { dim -> listOf(false, true).associateWith { strong -> comics.map { it.shade(dim, strong) } } }
        Asked(moves = true) { dim, strong ->
            val all = shades.getValue(dim).getValue(strong)
            val now = latest().coerceIn(0f, all.lastIndex.toFloat())
            all[now.toInt()].toward(all[minOf(now.toInt() + 1, all.lastIndex)], now % 1)
        }.takeIf { comics.isNotEmpty() }
    } ?: return
    SideEffect { if (lights.asked[screen] !== asked) lights.asked[screen] = asked }
}

/** For a card about another comic than the one that lights the screen. */
@Composable
fun Lit(comic: ComicLight, content: @Composable () -> Unit) {
    val (dim, strong) = LocalDim.current to LocalStrong.current
    CompositionLocalProvider(LocalLight provides remember(comic, dim, strong) { Light(comic.shade(dim, strong)) }, content = content)
}

/** Black, for a screen that stays on all night. */
@Composable
fun Unlit(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLight provides remember { Light(Shade(Color.Black, Color(0xFFD0D3D6), Color.Black, Color.Black, line = .5f)) }, content = content)
}

/** More contrast, as it can be set on Android 14, or the older switch for text that stands out. */
@Composable
private fun wantsContrast(): Boolean {
    val context = LocalContext.current
    return remember(LocalConfiguration.current) {
        Build.VERSION.SDK_INT >= 34 && (context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f) >= 0.5f ||
            Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1
    }
}

@Composable
fun YomuTheme(look: Look, lights: Lights, content: @Composable () -> Unit) {
    val dim = look == Look.DIMMED || look == Look.PHONE && isSystemInDarkTheme()
    val strong = wantsContrast()
    SideEffect {
        lights.dim = dim
        lights.strong = strong
    }
    // The app has only English words, and from right to left their numbers and full stops would change places. So it stands the same way on a phone in Arabic.
    CompositionLocalProvider(LocalLight provides lights.light, LocalLights provides lights, LocalDim provides dim, LocalStrong provides strong, LocalLayoutDirection provides LayoutDirection.Ltr) {
        MaterialTheme(colorScheme = remember { darkColorScheme(primary = Color.White, onPrimary = Color.Black) }, motionScheme = Movement) {
            // Always the first one: a screen that moves to another place while the size changes, as on a tablet that is folded, can't take a new one along, and Compose would end the app.
            val overscroll = rememberPlatformOverscrollFactory(glowColor = Color.White.copy(alpha = 0.24f)).let { remember { it } }
            // Inside of it, because it brings a touch of its own.
            CompositionLocalProvider(
                LocalContentColor provides Color.White, LocalIndication provides press(On.ROW), LocalOverscrollFactory provides overscroll,
                content = content,
            )
        }
    }
}
