package io.github.abuctf.yomu.reader

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.night
import io.github.abuctf.yomu.look.page
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.comic.ImageSize
import yomu.comic.Tiles

/** How large each page is shown. It outlives the page itself, which is only there while it is near. */
@Stable
internal class Zooms(private val scope: CoroutineScope, private val decay: DecayAnimationSpec<Float>) {
    private val all = HashMap<Page, ZoomState>()
    operator fun get(spread: Spread): ZoomState = all.getOrPut(spread.pages.first()) { ZoomState(scope, decay) }

    /** A page that was left is as it was before when someone comes back to it. */
    fun resetAllBut(spread: Spread?) = all.forEach { (page, zoom) -> if (spread == null || page !in spread.pages) zoom.reset() }
}

/**
 * Pages of a book, one or two at a time. After them comes a place for what is [end], and then the first page of the [next] chapter, if it is
 * ready already. [sought] is where a finger rests on the slider.
 */
@Composable
internal fun PagesView(
    pager: PagerState,
    chapter: LoadedChapter,
    spreads: List<Spread>,
    next: Spread?,
    zooms: Zooms,
    pictures: Pictures,
    night: Night,
    rightToLeft: Boolean,
    modifier: Modifier = Modifier,
    mayDrag: Boolean,
    sought: () -> Spread?,
    zone: (Offset, IntSize) -> Boolean?,
    waits: () -> Boolean,
    onTap: (zone: Boolean?) -> Unit,
    onZoom: () -> Unit,
    onMoved: () -> Unit,
    /** A finger rests on a page, and this says whether that did anything. */
    onHold: (Picked) -> Boolean,
    voice: Voice,
    panel: @Composable (Page) -> Unit,
    end: @Composable () -> Unit,
) {
    var view by remember { mutableStateOf(IntSize.Zero) }
    // From the same moment as the pages. The pager asks for keys later than that, and the place somebody waits at would turn into the end.
    val isArriving = chapter.isArriving
    val now by rememberUpdatedState(spreads)
    val after by rememberUpdatedState(next)
    val small by rememberUpdatedState(sought)

    LaunchedEffect(chapter, pictures) {
        // This page, the next two, and the one before.
        fun near() = listOf(0, 1, -1, 2).mapNotNull { by -> (pager.currentPage + by).let { now.getOrNull(it) ?: after.takeIf { _ -> it >= now.size } } }.distinct()
        snapshotFlow {
            val zoom = now.getOrNull(pager.currentPage)?.let(zooms::get)
            // Whenever other pieces are needed: another page, a page that turned out different, or a quarter of a screen further.
            listOf(view, pager.currentPage, near().map { it.pages.map { page -> page.note to page.isPart } }, zoom?.let { (it.zoom * 2).toInt() }, zoom?.let { (it.top * 4 / view.height.coerceAtLeast(1)).toInt() }, small())
        }.collect {
            if (view == IntSize.Zero) return@collect
            fun tiles(spread: Spread, later: Int, scale: Float = 1f) = spread.pieces.flatMap { it.tiles(IntSize(view.width / spread.parts, view.height), zooms[it], later, scale) }
            // What is on the screen first. A page can be so tall that not all of it fits into the memory.
            pictures.want((small()?.let { tiles(it, -1, SMALL) }.orEmpty() + near().flatMapIndexed { i, spread -> tiles(spread, i) }).sortedBy { it.second }.map { it.first }.distinct())
        }
    }
    LaunchedEffect(chapter) { snapshotFlow { now.getOrNull(pager.settledPage) }.collect(zooms::resetAllBut) }

    val tap by rememberUpdatedState(onTap)
    val zoneOf by rememberUpdatedState(zone)
    /** [side] is 1 for the right half of a book that lies open. Where a tap was is always meant for the whole screen. */
    fun zoneOn(side: Int) = { at: Offset -> zoneOf(at + Offset(side * view.width / 2f, 0f), view) }
    // A finger that rests is no tap, and there is nothing to make larger.
    fun tappable(side: Int) = Modifier.fillMaxSize().pointerInput(side) { detectTapGestures(onLongPress = {}) { tap(zoneOn(side)(it)) } }
        .semantics { hasControls(voice, hasPage = false) }
    HorizontalPager(
        pager,
        modifier.onSizeChanged { view = it },
        beyondViewportPageCount = 1,
        reverseLayout = rightToLeft,
        userScrollEnabled = mayDrag,
        // While pages are on their way, the last place turns into the next page. After that, it stays the last one.
        // What is announced has the key of the page that it turns into. The pager can know of more pages than this list for a moment, and each needs a key of its own.
        key = { i -> spreads.getOrNull(i)?.first ?: (i - spreads.size).let { after -> if (isArriving) (spreads.lastOrNull()?.last ?: -1) + 1 + after else -1 - after } },
    ) { i ->
        val spread = spreads.getOrNull(i) ?: next.takeIf { i > spreads.size }
        if (spread == null) Box(tappable(0)) { end() } else Row(Modifier.fillMaxSize()) {
            // Null is the half that waits for the next page.
            val halves = spread.pieces + if (spread.hasRoom) listOf(null) else emptyList()
            (if (rightToLeft) halves.asReversed() else halves).forEachIndexed { side, piece ->
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    // Only a page that is alone has something to say.
                    val page = piece?.pages?.first()
                    if (page == null) Box(tappable(side)) { end() }
                    else if (piece.size == null) Box(tappable(side).page().night(night).verticalScroll(rememberScrollState()), Alignment.Center) { panel(page) }
                    else {
                        // Half a book lies against its middle.
                        val lean = if (halves.size == 1) 0.5f else if (side == 0) 1f else 0f
                        key(piece.size, halves.size) {
                            ZoomPage(piece, rightToLeft, lean, isAlone = halves.size == 1, zooms[piece], pictures, night, Modifier.fillMaxSize(), zoneOn(side), waits, onTap, onZoom, onMoved, { i == pager.currentPage && !pager.isScrollInProgress && onHold(it) }, voice)
                        }
                        if (page.note.trouble != null) Box(Modifier.align(Alignment.BottomCenter)) { panel(page) }
                    }
                }
            }
        }
    }
}

/** The same pages, small. As wide as there is room, or as high, so that nothing is left empty. */
internal fun DrawScope.drawSmall(spread: Spread, rightToLeft: Boolean, pictures: Pictures) {
    pictures.arrived
    val whole = spread.size ?: return
    val width = maxOf(size.width, size.height * whole.width / whole.height)
    val left = (size.width - width) / 2
    for ((page, from, to) in spread.sides(rightToLeft)) {
        val own = page.note.size ?: continue
        drawPage(page, own, left + width * from, left + width * to, Pictures.shrinkFor(own, width * (to - from).toDouble()), pictures) { row -> Math.round(width * whole.height / whole.width * row / own.height).toFloat() }
    }
}

/** What has to be there before a chapter begins with this. */
internal fun firstTiles(spread: Spread, view: IntSize): List<Tile> =
    if (view == IntSize.Zero) emptyList() else spread.pieces.flatMap { it.tiles(IntSize(view.width / spread.parts, view.height), null, 0, 1f) }.filter { it.second < 0.5f }.map { it.first }

/** The pieces of its pages, and how many screens each is away. [later] is how many places are more urgent than this one, and [scale] is for smaller ones. */
private fun Spread.tiles(view: IntSize, state: ZoomState?, later: Int, scale: Float): List<Pair<Tile, Float>> {
    val whole = size ?: return emptyList()
    val width = (state?.fit?.takeIf { it > 0f } ?: fitWidth(whole, view)) * (state?.zoom ?: 1f)
    val top = state?.top ?: 0f
    return sides(rightToLeft = false).flatMap { (page, from, to) ->
        val size = page.note.size!!
        val shrink = Pictures.shrinkFor(size, width * scale * (to - from).toDouble())
        val shown = width * (to - from) / size.width
        List(Tiles.count(size.height)) { i ->
            val rows = Tiles.rows(i, size.height)
            val above = -(top + (rows.last + 1) * shown)
            val below = top + rows.first * shown - view.height
            Tile(page, i, shrink) to maxOf(above * 2, below, 0f) / view.height + later
        }
    }
}

/** So many times as high as it is wide, a page is a piece of a strip. */
internal const val TALL = 2.5f

/**
 * As large as the screen allows. A page so tall that it would become a thin line fills the width, and scrolls. So does every page that is
 * alone where the screen is lower than [low], such as on a phone that lies on its side, up to [widest].
 */
internal fun fitWidth(size: ImageSize, view: IntSize, low: Float = 0f, widest: Float = Float.MAX_VALUE): Float {
    val byHeight = view.height.toFloat() * size.width / size.height
    return if (size.height > size.width * TALL) view.width.toFloat()
    else if (view.width > view.height && view.height < low) minOf(view.width.toFloat(), maxOf(widest, byHeight))
    else minOf(view.width.toFloat(), byHeight)
}

@Stable
internal class ZoomState(private val scope: CoroutineScope, private val decay: DecayAnimationSpec<Float>) {
    var zoom by mutableFloatStateOf(1f)
        private set
    var left by mutableFloatStateOf(0f)
        private set
    var top by mutableFloatStateOf(0f)
        private set
    private var view = IntSize.Zero
    private var width = 0f
    private var height = 0f
    private var lean = 0.5f

    /** What a camera takes away at the top. A page that scrolls begins below it. */
    private var head = 0f
    private var movement: Job? = null

    /** Where a step leads that is still on its way. */
    private var target: Float? = null
    private var speed = 0f

    /** Somebody comes back from the page after this one, and goes on reading at its foot. */
    private var isAtFoot = false

    /** [lean] is where a page lies that is narrower than its room: 0 is at the left, 0.5 in the middle and 1 at the right. [fit] is how wide it is, see [fitWidth]. */
    fun resize(view: IntSize, size: ImageSize, fit: Float, lean: Float = 0.5f, head: Int = 0) {
        val tall = fit * size.height / size.width
        val above = if (tall > view.height) head.toFloat() else 0f
        if (view == this.view && fit == width && tall == height && lean == this.lean && above == this.head) return
        this.view = view
        this.lean = lean
        this.head = above
        width = fit
        height = tall
        place()
    }

    /** How wide the page is before it is made larger. */
    val fit: Float get() = width

    fun reset() {
        isAtFoot = false
        place()
    }

    fun goToFoot() {
        isAtFoot = true
        place()
    }

    private fun place() {
        stop()
        zoom = 1f
        left = keepAcross(0f)
        top = keepDown(if (isAtFoot) -height else head)
    }

    private fun stop() {
        movement?.cancel()
        target = null
        speed = 0f
    }

    private fun keepAcross(at: Float): Float = (width * zoom).let { if (it <= view.width) (view.width - it) * lean else at.coerceIn(view.width - it, 0f) }
    private fun keepDown(at: Float): Float = (height * zoom).let { if (it <= view.height) (view.height - it) / 2 else at.coerceIn(view.height - it, head) }

    /** A finger has come down, and this says how fast the page was. With [asksForMore] a step goes on that is still on its way. */
    fun touch(asksForMore: Boolean): Float {
        if (asksForMore && target != null) return 0f
        return (if (movement?.isActive == true) abs(speed) else 0f).also { stop() }
    }

    fun drag(by: Offset) {
        if (target != null) stop()
        left = keepAcross(left + by.x)
        top = keepDown(top + by.y)
    }

    /** False if the page has nothing more to show in this direction, or next to nothing. Then the movement turns the page. */
    fun mayDrag(by: Offset, little: Float): Boolean =
        if (abs(by.x) > abs(by.y)) abs(keepAcross(left + sign(by.x) * 2 * little) - left) > little else keepDown(top + by.y) != top || zoom > 1f

    fun letGo(velocity: Velocity) {
        if (target != null) return
        move {
            // Two fingers that came back to nearly the usual size meant exactly that.
            if (zoom > 1f && zoom < 1.1f) zoomTo(1f, Offset(view.width / 2f, view.height / 2f)) else {
                launch { glide(velocity.x) { drag(Offset(it, 0f)) } }
                launch { glide(velocity.y) { drag(Offset(0f, it)) } }
            }
        }
    }

    private fun move(block: suspend CoroutineScope.() -> Unit) {
        movement?.cancel()
        movement = scope.launch { coroutineScope(block) }
    }

    private suspend fun glide(from: Float, step: (Float) -> Unit) {
        withContext(AsItIs) {
            var last = 0f
            AnimationState(0f, from).animateDecay(decay) {
                speed = velocity
                step(value - last)
                last = value
            }
        }
    }

    /**
     * Down or up inside the page by a part of the screen, and to its end if next to nothing would be left. False if there is nothing more
     * of it in this direction, or if somebody has made it larger themselves. Then it is time to turn the page.
     */
    fun step(screens: Float): Boolean {
        if (zoom > 1.01f || height <= view.height + 1) return false
        val from = target ?: top
        val (last, first) = view.height - height to head
        if (if (screens > 0) from <= last + 1 else from >= first - 1) return false
        val to = (from - screens * view.height).let { if (screens > 0 && it < last + 0.15f * view.height) last else if (screens < 0 && it > first - 0.15f * view.height) first else it }
        target = to
        move {
            animate(top, to, speed, spring(stiffness = 400f, visibilityThreshold = 0.5f)) { value, now ->
                speed = now
                top = keepDown(value)
            }
            target = null
            speed = 0f
        }
        return true
    }

    fun zoomBy(factor: Float, around: Offset, pan: Offset = Offset.Zero) {
        if (width == 0f) return
        target = null
        val to = (zoom * factor).coerceIn(1f, 5f)
        val x = (around.x - left) / zoom
        val y = (around.y - top) / zoom
        zoom = to
        left = keepAcross(around.x + pan.x - x * to)
        top = keepDown(around.y + pan.y - y * to)
    }

    fun toggle(at: Offset) {
        val to = if (zoom > 1.05f) 1f else 2.5f
        move { zoomTo(to, at) }
    }

    private suspend fun zoomTo(to: Float, at: Offset) = animate(zoom, to, animationSpec = spring(stiffness = 500f, visibilityThreshold = 0.002f)) { value, _ -> zoomBy(value / zoom, at) }

    val shownWidth: Float get() = width * zoom
    val shownHeight: Float get() = height * zoom

    /** The page of [spread] that is nearest to [x], or the first one, and all of them as they are to be seen here. */
    fun picked(spread: Spread, rightToLeft: Boolean, x: Float? = null): Picked? {
        // A key has moved it on under the finger.
        if (x != null && movement?.isActive == true) return null
        val sides = spread.sides(rightToLeft)
        val page = if (x == null) spread.pages.first() else sides.minByOrNull { (_, from, to) -> ((x - left) / shownWidth).let { abs(it - it.coerceIn(from, to)) } }?.first
        if (page?.file == null || page.note.size == null) return null
        return Picked(page, sides.mapNotNull { (one, from, to) -> seenOf(one, left + shownWidth * from, top, left + shownWidth * to, top + shownHeight, view) })
    }
}

@Composable
private fun ZoomPage(
    spread: Spread, rightToLeft: Boolean, lean: Float, isAlone: Boolean, state: ZoomState, pictures: Pictures, night: Night, modifier: Modifier,
    zone: (Offset) -> Boolean?, waits: () -> Boolean, onTap: (Boolean?) -> Unit, onZoom: () -> Unit, onMoved: () -> Unit, onHold: (Picked) -> Boolean, voice: Voice,
) {
    val tap by rememberUpdatedState(onTap)
    val zoneOf by rememberUpdatedState(zone)
    val moved by rememberUpdatedState(onMoved)
    val hold by rememberUpdatedState(onHold)
    val backwards by rememberUpdatedState(rightToLeft)
    val touch = LocalHapticFeedback.current
    val density = LocalDensity.current
    val head = WindowInsets.displayCutout.getTop(density)
    Box(
        modifier
            .clipToBounds()
            .semantics {
                contentDescription = voice.chapter
                stateDescription = spread.words()
                hasControls(voice)
            }
            .onSizeChanged { view ->
                val size = spread.size ?: return@onSizeChanged
                val (low, widest) = with(density) { 480.dp.toPx() to 600.dp.toPx() }
                state.resize(view, size, if (isAlone && spread.pages.size == 1) fitWidth(size, view, low, widest) else fitWidth(size, view), lean, head)
            }
            .pointerInput(state) {
                var way = Offset.Zero
                readGestures(
                    onDrag = {
                        state.drag(it)
                        way += it
                        if (way.getDistance() > 24.dp.toPx()) moved()
                    },
                    onZoom = state::zoomBy,
                    onLetGo = state::letGo,
                    onDown = {
                        way = Offset.Zero
                        state.touch(asksForMore = zoneOf(it) != null)
                    },
                    onTap = { tap(zoneOf(it)) },
                    onDoubleTap = {
                        onZoom()
                        state.toggle(it)
                    },
                    mayZoom = { zoneOf(it) == null },
                    waits = waits,
                    mayDrag = { state.mayDrag(it, little = 8.dp.toPx()) },
                    onHold = { at -> (state.picked(spread, backwards, at.x)?.let(hold) == true).also { if (it) touch.performHapticFeedback(HapticFeedbackType.LongPress) } },
                )
            }
            .drawBehind {
                pictures.arrived
                for ((page, from, to) in spread.sides(rightToLeft)) {
                    val size = page.note.size ?: continue
                    val left = state.left + state.shownWidth * from
                    val right = state.left + state.shownWidth * to
                    drawPage(page, size, left, right, Pictures.shrinkFor(size, (right - left).toDouble()), pictures) { row ->
                        Math.round(state.top + state.shownHeight * row / size.height).toFloat()
                    }
                }
                night(night)
            },
    )
}

/** "Page 5 of 20", "Pages 5 and 6 of 20" */
internal fun Spread.words(): String {
    val count = pages.first().chapter.count
    return "${if (pages.size == 1) "Page ${pages.first().number}" else pagesWords(pages.first().number, pages.last().number)} of $count"
}
