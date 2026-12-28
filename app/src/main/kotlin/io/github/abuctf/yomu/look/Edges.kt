package io.github.abuctf.yomu.look

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** How much of the picture is gone, from where the words begin up to where nothing covers it. A straight line would show where it begins. */
internal val MELT = listOf(0f to 1f, 0.18f to 0.98f, 0.42f to 0.92f, 0.55f to 0.8f, 0.7f to 0.48f, 0.87f to 0.12f, 1f to 0f)

/** In black, and drawn in whatever color the page has at that moment. So a new light only needs it drawn again. */
internal val BLACK_MELT = MELT.map { (at, part) -> at to Color.Black.copy(alpha = part) }.toTypedArray()

internal fun DrawScope.melt(brush: Brush, page: Color, at: Offset, size: Size, alpha: Float = 1f) =
    drawRect(brush, at, size, alpha, colorFilter = ColorFilter.tint(page, BlendMode.SrcIn))

/** How long an edge is. A list needs as much room at its end, so that its last row can leave it. */
val EDGE = 24.dp

/**
 * What goes under something that stands still melts into the page there, and is never cut off. [top], [bottom] and [end] are how strong
 * that is, from 0 to 1. They are only read while it is drawn.
 */
@Composable
fun Modifier.edges(top: () -> Float = { 0f }, bottom: () -> Float = { 0f }, end: () -> Float = { 0f }, high: Dp = EDGE): Modifier {
    val light = light
    return drawWithCache {
        val long = high.toPx()
        val above = Brush.verticalGradient(*BLACK_MELT, startY = 0f, endY = long)
        val below = Brush.verticalGradient(*BLACK_MELT, startY = size.height, endY = size.height - long)
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val beside = if (isRtl) Brush.horizontalGradient(*BLACK_MELT, startX = 0f, endX = long) else Brush.horizontalGradient(*BLACK_MELT, startX = size.width, endX = size.width - long)
        onDrawWithContent {
            drawContent()
            top().let { if (it > 0f) melt(above, light.page, Offset.Zero, Size(size.width, long), it.coerceAtMost(1f)) }
            bottom().let { if (it > 0f) melt(below, light.page, Offset(0f, size.height - long), Size(size.width, long + 1), it.coerceAtMost(1f)) }
            end().let { if (it > 0f) melt(beside, light.page, Offset(if (isRtl) 0f else size.width - long, 0f), Size(long, size.height), it.coerceAtMost(1f)) }
        }
    }
}

/** The same for something that scrolls: at its lower edge for as long as more is hidden there, and with [top] also above. */
@Composable
fun Modifier.edges(scroll: ScrollableState, top: Boolean = false): Modifier = edges(top = { if (top) scroll.scrolled() else 0f }, bottom = { if (scroll.canScrollForward) 1f else 0f })

/** From 0 at its top to 1 after the first 24. */
private fun ScrollableState.scrolled(): Float = when (this) {
    is LazyListState -> if (firstVisibleItemIndex > 0) 1f else firstVisibleItemScrollOffset / 60f
    is LazyGridState -> if (firstVisibleItemIndex > 0) 1f else firstVisibleItemScrollOffset / 60f
    else -> if (canScrollBackward) 1f else 0f
}

/**
 * The page behind the signs of the phone and whatever stays at the top. It is only there as far as [part] says, from 0 to 1, and
 * melts into what is below it.
 */
@Composable
fun TopEdge(high: Dp, modifier: Modifier = Modifier, part: () -> Float) {
    val light = light
    Box(modifier.fillMaxWidth().height(high + EDGE).drawBehind {
        val now = part().coerceIn(0f, 1f)
        if (now == 0f) return@drawBehind
        val solid = high.toPx()
        drawRect(light.page, Offset.Zero, Size(size.width, solid), now)
        melt(Brush.verticalGradient(*BLACK_MELT, startY = solid, endY = size.height), light.page, Offset(0f, solid), Size(size.width, size.height - solid), now)
    })
}

/** The same for something that stays where it is and lets a list go under it: the page behind it, that melts below its lower edge. */
@Composable
fun Modifier.band(part: () -> Float = { 1f }): Modifier {
    val light = light
    return drawBehind {
        val now = part().coerceIn(0f, 1f)
        if (now == 0f) return@drawBehind
        drawRect(light.page, Offset.Zero, size, now)
        melt(Brush.verticalGradient(*BLACK_MELT, startY = size.height, endY = size.height + EDGE.toPx()), light.page, Offset(0f, size.height), Size(size.width, EDGE.toPx()), now)
    }
}

/** How far the page has come in behind the signs of the phone, while the name of a comic gets near to it. Nothing of it can be seen before somebody has [scrolled]. All in pixels. */
fun Density.comesIn(bandEnds: Float, nameBegins: Float, scrolled: Float): Float = (minOf(bandEnds + 56.dp.toPx() - nameBegins, scrolled) / 56.dp.toPx()).coerceIn(0f, 1f)

/** How far the content stays away from the edges, and how far its cards from each other. A large tablet has more room for both. */
@Composable
internal fun edge(): Dp = if (LocalWindowInfo.current.containerDpSize.width >= 800.dp) 24.dp else 16.dp

@Composable
internal fun gap(): Dp = if (LocalWindowInfo.current.containerDpSize.width >= 800.dp) 12.dp else 8.dp
