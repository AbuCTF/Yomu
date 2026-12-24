package io.github.abuctf.yomu.reader

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import yomu.comic.ImageSize
import yomu.comic.Tiles

/** Pages of a book, one at a time. The last place after them is for what comes next. */
@Composable
fun PagesView(
    pager: PagerState,
    chapter: LoadedChapter,
    pictures: Pictures,
    rightToLeft: Boolean,
    modifier: Modifier = Modifier,
    onTap: (Offset, IntSize) -> Unit,
    onControls: () -> Unit,
    panel: @Composable (Page) -> Unit,
    end: @Composable () -> Unit,
) {
    var view by remember { mutableStateOf(IntSize.Zero) }
    val zooms = remember(chapter) { HashMap<Int, ZoomState>() }
    val scope = rememberCoroutineScope()
    val decay = splineBasedDecay<Float>(LocalDensity.current)
    fun zoomOf(i: Int) = zooms.getOrPut(i) { ZoomState(scope, decay) }

    LaunchedEffect(chapter, pictures) {
        // This page, the next two, and the one before.
        fun near() = listOf(0, 1, -1, 2).mapNotNull { chapter.pages.getOrNull(pager.currentPage + it) }
        snapshotFlow {
            val zoom = zoomOf(pager.currentPage)
            // Whenever other pieces are needed: another page, a page that turned out different, or a quarter of a screen further.
            listOf(view, pager.currentPage, near().map { it.note }, (zoom.zoom * 2).toInt(), (zoom.top * 4 / view.height.coerceAtLeast(1)).toInt())
        }.collect {
            if (view == IntSize.Zero) return@collect
            // What is on the screen first. A page can be so tall that not all of it fits into the memory.
            pictures.want(near().flatMapIndexed { i, page -> page.tiles(view, zoomOf(page.index), i) }.sortedBy { it.second }.map { it.first })
        }
    }
    // A page that was left is as it was before when someone comes back to it.
    LaunchedEffect(chapter) {
        snapshotFlow { pager.settledPage }.collect { now -> zooms.forEach { (i, zoom) -> if (i != now) zoom.reset() } }
    }

    val tap by rememberUpdatedState(onTap)
    val tappable = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { tap(it, size) } }
        .semantics { onClick("Show or hide the controls") { onControls(); true } }
    HorizontalPager(
        pager,
        modifier.onSizeChanged { view = it },
        beyondViewportPageCount = 1,
        reverseLayout = rightToLeft,
        // While pages are on their way, the last place turns into the next page. After that, it stays the last one.
        key = { chapter.pages.getOrNull(it)?.index ?: if (chapter.isArriving) it else -1 },
    ) { i ->
        val page = chapter.pages.getOrNull(i)
        when {
            page == null -> Box(tappable) { end() }
            page.note.size == null -> Box(tappable.verticalScroll(rememberScrollState()), Alignment.Center) { panel(page) }
            else -> Box(Modifier.fillMaxSize()) {
                key(page.note.size) { ZoomPage(page, zoomOf(i), pictures, Modifier.fillMaxSize(), onTap, onControls) }
                if (page.note.trouble != null) Box(Modifier.align(Alignment.BottomCenter)) { panel(page) }
            }
        }
    }
}

/** The pieces of a page, and how many screens each is away. [later] is how many pages are more urgent than this one. */
private fun Page.tiles(view: IntSize, state: ZoomState, later: Int): List<Pair<Tile, Float>> {
    val size = note.size ?: return emptyList()
    val width = fitWidth(size, view) * state.zoom
    val shrink = Pictures.shrinkFor(size, width.toDouble())
    val scale = width / size.width
    return List(Tiles.count(size.height)) { i ->
        val rows = Tiles.rows(i, size.height)
        val above = -(state.top + (rows.last + 1) * scale)
        val below = state.top + rows.first * scale - view.height
        Tile(this, i, shrink) to maxOf(above * 2, below, 0f) / view.height + later
    }
}

/** As large as the screen allows. A page so tall that it would become a thin line fills the width, and scrolls. */
internal fun fitWidth(size: ImageSize, view: IntSize): Float {
    val byHeight = view.height.toFloat() * size.width / size.height
    return if (size.height > size.width * 2.5f) view.width.toFloat() else minOf(view.width.toFloat(), byHeight)
}

@Stable
class ZoomState(private val scope: CoroutineScope, private val decay: DecayAnimationSpec<Float>) {
    var zoom by mutableFloatStateOf(1f)
        private set
    var left by mutableFloatStateOf(0f)
        private set
    var top by mutableFloatStateOf(0f)
        private set
    private var view = IntSize.Zero
    private var width = 0f
    private var height = 0f
    private var movement: Job? = null

    fun resize(view: IntSize, size: ImageSize) {
        val fit = fitWidth(size, view)
        val tall = fit * size.height / size.width
        if (view == this.view && fit == width && tall == height) return
        this.view = view
        width = fit
        height = tall
        reset()
    }

    fun reset() {
        movement?.cancel()
        zoom = 1f
        left = keepIn(0f, width, view.width)
        top = keepIn(0f, height, view.height)
    }

    private fun keepIn(at: Float, length: Float, room: Int): Float =
        if (length * zoom <= room) (room - length * zoom) / 2 else at.coerceIn(room - length * zoom, 0f)

    fun stop(): Boolean = (movement?.isActive == true).also { movement?.cancel() }

    fun drag(by: Offset) {
        left = keepIn(left + by.x, width, view.width)
        top = keepIn(top + by.y, height, view.height)
    }

    /** False if the page has nothing more to show in this direction. Then the movement turns the page. */
    fun mayDrag(by: Offset): Boolean =
        if (abs(by.x) > abs(by.y)) keepIn(left + by.x, width, view.width) != left else keepIn(top + by.y, height, view.height) != top || zoom > 1f

    fun letGo(velocity: Velocity) {
        movement = scope.launch {
            launch { glide(velocity.x) { drag(Offset(it, 0f)) } }
            launch { glide(velocity.y) { drag(Offset(0f, it)) } }
        }
    }

    private suspend fun glide(velocity: Float, step: (Float) -> Unit) {
        var last = 0f
        AnimationState(0f, velocity).animateDecay(decay) {
            step(value - last)
            last = value
        }
    }

    fun zoomBy(factor: Float, around: Offset, pan: Offset = Offset.Zero) {
        if (width == 0f) return
        val to = (zoom * factor).coerceIn(1f, 5f)
        val x = (around.x - left) / zoom
        val y = (around.y - top) / zoom
        zoom = to
        left = keepIn(around.x + pan.x - x * to, width, view.width)
        top = keepIn(around.y + pan.y - y * to, height, view.height)
    }

    fun toggle(at: Offset) {
        movement?.cancel()
        val to = if (zoom > 1.05f) 1f else 2.5f
        movement = scope.launch {
            animate(zoom, to, animationSpec = spring(stiffness = 500f, visibilityThreshold = 0.002f)) { value, _ -> zoomBy(value / zoom, at) }
        }
    }

    val shownWidth: Float get() = width * zoom
    val shownHeight: Float get() = height * zoom
}

@Composable
private fun ZoomPage(page: Page, state: ZoomState, pictures: Pictures, modifier: Modifier, onTap: (Offset, IntSize) -> Unit, onControls: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    Box(
        modifier
            .clipToBounds()
            .semantics {
                contentDescription = "Page ${page.number} of ${page.chapter.pages.size}"
                onClick("Show or hide the controls") {
                    onControls()
                    true
                }
            }
            .onSizeChanged { view -> page.note.size?.let { state.resize(view, it) } }
            .pointerInput(state) {
                readGestures(
                    onDrag = state::drag,
                    onZoom = state::zoomBy,
                    onLetGo = state::letGo,
                    onDown = state::stop,
                    onTap = { tap(it, size) },
                    onDoubleTap = state::toggle,
                    mayDrag = state::mayDrag,
                )
            }
            .drawBehind {
                pictures.arrived
                val size = page.note.size ?: return@drawBehind
                val fit = Pictures.shrinkFor(size, state.shownWidth.toDouble())
                drawPage(page, size, state.left, state.left + state.shownWidth, fit, pictures) { row ->
                    Math.round(state.top + state.shownHeight * row / size.height).toFloat()
                }
            },
    )
}
