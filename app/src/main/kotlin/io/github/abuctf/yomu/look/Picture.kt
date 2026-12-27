package io.github.abuctf.yomu.look

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt


/** Words that stand on a picture begin where this much of the fade is over, at most. White ones on a white page can still be read there. */
private const val WORDS = 0.55f

/**
 * Its lower part goes over into the page, until only the page is left for the last [solid]. That is where the words are.
 * [fade] is how long it takes, or longer if words of that [height] stand on it. With [veil] some of the page lies over all of it.
 * On a tablet it also melts at its [sides].
 */
@Composable
fun Modifier.melts(solid: Dp, fade: Dp, veil: Float = 0f, sides: Dp = 0.dp, height: () -> Int = { 0 }): Modifier {
    val isLow = isLow()
    return melts(veil, sides) { solid.toPx() to fadeOf(size.height, solid.toPx(), fade, height(), isLow) }
}

/** On a screen that isn't 700 high the fade is shorter, like the picture itself. [solid] is in pixels. */
internal fun Density.fadeOf(high: Float, solid: Float, fade: Dp, words: Int, isLow: Boolean): Float =
    maxOf(words / WORDS, if (isLow) minOf(fade.toPx(), 0.55f * (high - solid)) else fade.toPx())

/** How much higher a picture has to be, because the words on it are so high that the fade is longer than usual. */
internal fun Density.higherBy(fade: Dp, words: Int): Float = (words / WORDS - fade.toPx()).coerceAtLeast(0f)

/** A wide picture only has to reach down to where nothing is left of it. Any larger, and a face in it would stand behind the name. */
internal val ImageBitmap.isWide get() = width > 0.75f * height

/** Ends this much before the lower edge, and never any earlier: a wide picture would only be as high as its width gives, and end in a line before it has melted. */
internal fun Modifier.shorter(by: Density.() -> Float) = layout { inner, room ->
    val high = (room.maxHeight - by().toInt()).coerceAtLeast(0)
    val placed = inner.measure(room.copy(minHeight = high, maxHeight = high))
    layout(placed.width, room.maxHeight) { placed.place(0, 0) }
}

@Composable
internal fun isLow(): Boolean = LocalWindowInfo.current.containerDpSize.height < 700.dp

/** [where] says how high the solid part is, and the fade above it. */
@Composable
fun Modifier.melts(veil: Float, sides: Dp, where: CacheDrawScope.() -> Pair<Float, Float>): Modifier = melts(veil, { sides.toPx() }, where)

@Composable
private fun Modifier.melts(veil: Float, sides: CacheDrawScope.(solid: Float) -> Float, where: CacheDrawScope.() -> Pair<Float, Float>): Modifier {
    val light = light
    val dark = if (LocalDim.current) DIMS else 0f
    return drawWithCache {
        val (solid, fade) = where()
        val (low, high) = size.height - solid to size.height - solid - fade
        val below = Brush.verticalGradient(*BLACK_MELT, startY = low, endY = high)
        val wide = sides(solid)
        val left = Brush.horizontalGradient(*BLACK_MELT, startX = 0f, endX = wide)
        val right = Brush.horizontalGradient(*BLACK_MELT, startX = size.width, endX = size.width - wide)
        onDrawWithContent {
            drawContent()
            if (dark > 0f) drawRect(Color.Black, alpha = dark)
            if (veil > 0f) drawRect(light.page, alpha = veil)
            if (wide > 0f) {
                melt(left, light.page, Offset(-1f, 0f), Size(wide + 1, size.height))
                melt(right, light.page, Offset(size.width - wide, 0f), Size(wide + 1, size.height))
            }
            // One further than the picture, or a line of it can stay at the edge.
            melt(below, light.page, Offset(-1f, high), Size(size.width + 2, size.height - high + 1))
        }
    }
}

/** Darker at the top, so that the clock and the signs of the phone can be read on any picture. */
@Composable
fun Modifier.shaded(): Modifier {
    val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    return drawWithCache {
        val high = maxOf(84.dp, bar + 36.dp).toPx()
        val dark = Color.Black.copy(alpha = 0.45f)
        val shade = Brush.verticalGradient(0f to dark, bar.toPx() / high to dark, 1f to Color.Black.copy(alpha = 0f), endY = high)
        onDrawWithContent {
            drawContent()
            drawRect(shade, size = Size(size.width, high))
        }
    }
}

/**
 * A picture is never wider than so many times what can be seen of its height. On a phone on its side it would fill the screen with a
 * nose, and the face would be behind the name.
 */
private const val WIDEST = 2f

/** Not wider than [WIDEST] allows, in the middle of its place. */
private fun Modifier.narrow(solid: Dp) = layout { inner, room ->
    val wide = minOf(room.maxWidth, (WIDEST * (room.maxHeight - solid.toPx())).roundToInt().coerceAtLeast(0))
    val placed = inner.measure(Constraints.fixed(wide, room.maxHeight))
    layout(room.maxWidth, room.maxHeight) { placed.place((room.maxWidth - wide) / 2, 0) }
}

/**
 * The art of a comic behind the top of a screen. It is as wide as the screen and begins at its top edge, but on a wide and low screen it
 * ends before the sides and melts there too. [picture] is null while it loads, and then there is only the page, in which it comes up.
 * With [closer] it is a part of it, larger. [under] is how much of its top lies behind something, such as the field of the search.
 * [words] is how high the ones are that stand on it.
 */
@Composable
fun Melting(
    picture: ImageBitmap?, height: Dp, modifier: Modifier = Modifier, solid: Dp = 42.dp, fade: Dp = 190.dp, veil: Float = 0f, closer: Float = 1f, sides: Dp = 0.dp,
    focus: LookAt = LookAt(), under: Dp = 0.dp, words: () -> Int = { 0 },
) {
    val isLow = isLow()
    val density = LocalDensity.current
    val now by rememberUpdatedState(words)
    val isWide = picture?.isWide == true
    val seen = remember(focus, solid, fade, under, isLow, isWide, density) {
        focus.over { space ->
            with(density) {
                val high = if (isWide) space + solid.toPx() else space
                val usual = minOf(0.4f * high, high - solid.toPx() - 0.87f * fadeOf(high, solid.toPx(), fade, now(), isLow))
                // On a phone on its side that can be behind the field. Then it is in the middle between that and the name.
                if (under > 0.dp) maxOf(usual, (under.toPx() + high - solid.toPx() - now()) / 2) else usual
            }
        }
    }
    val isThere = picture != null
    val comes = remember { Animatable(if (isThere) 1f else 0f) }
    LaunchedEffect(isThere) { if (isThere) comes.animateTo(1f, tween(150)) else comes.snapTo(0f) }
    val melts = Modifier.melts(
        veil, { low -> if (closer == 1f && size.width >= WIDEST * (size.height - low) - 2) maxOf(sides.toPx(), minOf(80.dp.toPx(), size.width / 4)) else sides.toPx() },
    ) { solid.toPx() to fadeOf(size.height, solid.toPx(), fade, now(), isLow) }
    Box(modifier.fillMaxWidth().height(height).clipToBounds()) {
        if (picture != null) Image(
            picture, null,
            // With a veil it is only what lies behind another picture.
            Modifier.matchParentSize().then(if (veil == 0f) Modifier.growsAlong() else Modifier).graphicsLayer { alpha = comes.value }.then(if (closer == 1f) Modifier.narrow(solid) else Modifier).then(melts).shaded()
                .shorter { if (picture.isWide) solid.toPx() else 0f }.graphicsLayer { scaleX = closer; scaleY = closer }.whole(picture, seen, ContentScale.Crop),
            alignment = seen, contentScale = ContentScale.Crop,
        )
    }
}

/** Keeps what matters in a picture in sight when it is cut, such as a face. That is at [x] and [y] of it, from 0 to 1. */
@Immutable
data class LookAt(val x: Float = 0.5f, val y: Float = 0.38f) : Alignment {
    override fun align(size: IntSize, space: IntSize, layoutDirection: LayoutDirection) = at(size, space, 0.4f * space.height)

    /** The same for a picture whose lower part can't be seen. [goal] is how far down that spot should be, for one of that height. */
    internal fun over(goal: (Float) -> Float) = Alignment { size, space, _ -> at(size, space, goal(space.height.toFloat())) }

    private fun at(size: IntSize, space: IntSize, goal: Float) = IntOffset(
        -(x * size.width - space.width / 2f).roundToInt().coerceIn(0, (size.width - space.width).coerceAtLeast(0)),
        -(y * size.height - goal).roundToInt().coerceIn(0, (size.height - space.height).coerceAtLeast(0)),
    )
}

/** How high a picture is that needs [usual] on a phone 360 wide, or [low] on one that isn't 700 high. On a screen 600 wide it is [more] times as high. [lying] is for a phone on its side. */
@Composable
fun pictureHeight(usual: Dp, low: Dp, more: Float = 1.32f, lying: Dp = LocalWindowInfo.current.containerDpSize.height / 2): Dp {
    val screen = LocalWindowInfo.current.containerDpSize
    val high = (if (isLow()) low else usual) * (1 + (more - 1) * ((screen.width - 360.dp) / 240.dp).coerceIn(0f, 1f))
    return if (isLying()) lying else high
}

/** A phone on its side. */
@Composable
fun isLying(): Boolean = LocalWindowInfo.current.containerDpSize.let { it.width > it.height && it.height < 480.dp }

/** A cover or another picture that stands for itself is as dark in the dimmed look as one that melts into the page. Never for one that may not be changed. */
@Composable
fun Modifier.dims(): Modifier = if (!LocalDim.current) this else drawWithContent {
    drawContent()
    drawRect(Color.Black, alpha = DIMS)
}

/** How much darker pictures are in the dimmed look. */
internal const val DIMS = 0.35f

/** For a picture that stands beside words: the last [part] of its width goes over into the page, or the first if they are before it. */
@Composable
fun Modifier.meltsToEnd(part: Float = 0.4f, atStart: Boolean = false): Modifier {
    val light = light
    val dark = if (LocalDim.current) DIMS else 0f
    return drawWithCache {
        val isRight = (layoutDirection == LayoutDirection.Ltr) != atStart
        val (start, end) = if (isRight) size.width * (1 - part) to size.width else size.width * part to 0f
        val beside = Brush.horizontalGradient(*BLACK_MELT, startX = end, endX = start)
        onDrawWithContent {
            drawContent()
            if (dark > 0f) drawRect(Color.Black, alpha = dark)
            melt(beside, light.page, Offset(minOf(start, end) - 1, 0f), Size(size.width * part + 2, size.height))
        }
    }
}
