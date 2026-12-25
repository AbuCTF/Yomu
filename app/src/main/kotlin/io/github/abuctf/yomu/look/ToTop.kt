package io.github.abuctf.yomu.look

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlin.math.exp
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest

/** Somebody has tapped on the tab that is open already, and wants its screen to go back to the top. */
val LocalToTop = staticCompositionLocalOf<SharedFlow<Unit>> { MutableSharedFlow() }

/** For the list of a screen that has a tab. */
@Composable
fun GoesToTop(list: LazyListState) = GoesToTop(list, { list.layoutInfo.viewportSize.height.toFloat() }, { list.scrollToItem(0) }) {
    val info = list.layoutInfo
    val rows = info.visibleItemsInfo
    above(list.firstVisibleItemIndex, rows.sumOf { it.size + info.mainAxisItemSpacing } / rows.size.coerceAtLeast(1).toFloat(), list.firstVisibleItemScrollOffset)
}

@Composable
fun GoesToTop(grid: LazyGridState) = GoesToTop(grid, { grid.layoutInfo.viewportSize.height.toFloat() }, { grid.scrollToItem(0) }) {
    val info = grid.layoutInfo
    val rows = info.visibleItemsInfo.groupBy { it.row }.values.map { row -> row.maxOf { it.size.height } to row.size }
    val across = rows.maxOfOrNull { it.second } ?: 1
    above(grid.firstVisibleItemIndex.let { if (it == 0) 0 else (it - 1) / across + 1 }, rows.sumOf { it.first + info.mainAxisItemSpacing } / rows.size.coerceAtLeast(1).toFloat(), grid.firstVisibleItemScrollOffset)
}

@Composable
fun GoesToTop(page: ScrollState) = GoesToTop(page, { page.viewportSize.toFloat() }, { page.scrollTo(0) }) { page.value.toFloat() }

/** How far it is to the top: exact as soon as the first row is in sight, and until then as if all rows were like these. */
private fun above(rows: Int, usual: Float, offset: Int) = rows * usual + offset

/** From far away it first jumps to one screen below the top. The rest is a spring without any swing, that asks again in every frame how far it still is. */
@Composable
private fun GoesToTop(state: ScrollableState, screen: () -> Float, jump: suspend () -> Unit, left: () -> Float) {
    val taps = LocalToTop.current
    LaunchedEffect(state, taps) {
        taps.collectLatest {
            if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@collectLatest jump()
            if (left() > 3 * screen()) {
                jump()
                state.scrollBy(screen())
            }
            state.scroll {
                var speed = 0f
                var before = withFrameNanos { it }
                while (state.canScrollBackward) {
                    val now = withFrameNanos { it }
                    val (time, way) = (now - before) / 1e9f to left()
                    before = now
                    val (toward, fades) = (speed + SPRING * way) * time to exp(-SPRING * time)
                    val next = (way + toward) * fades
                    speed = (speed - SPRING * toward) * fades
                    if (next < 0.5f) scrollBy(-way - 1) else scrollBy(next - way)
                }
            }
        }
    }
}

/** The root of its stiffness, 400. */
private const val SPRING = 20f
