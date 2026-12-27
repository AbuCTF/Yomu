package io.github.abuctf.yomu.reader

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.SoftCopy
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.night
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import yomu.comic.Place
import yomu.comic.Tiles

/** The widest a strip gets on its own. On a tablet a wider one is only larger, not easier to read. */
private val WIDEST = 600.dp

/**
 * A webtoon: pages one below the other without a line between them.
 *
 * Pages are drawn, not laid out. Moving only draws again, which leaves the phone time to do it on every frame. Only
 * what has text or buttons, such as a card for a missing page, is laid out, and it moves along.
 */
@OptIn(FlowPreview::class)
@Composable
internal fun StripView(
    state: StripState,
    pictures: Pictures,
    night: Night,
    modifier: Modifier = Modifier,
    /** The next chapter, if it is ready and not in the strip yet. */
    ahead: () -> LoadedChapter?,
    /** Whether a tap there moves the strip on or back, see [zoneAt]. */
    zone: (Offset, IntSize) -> Boolean?,
    /** A tap can still turn out to be the first of two. */
    waits: () -> Boolean,
    onTap: (zone: Boolean?) -> Unit,
    onZoom: () -> Unit,
    /** A finger has really moved it. */
    onMoved: () -> Unit,
    /** Let go so far down that the next chapter comes, as fast as the finger was. The answer is whether the strip runs on by itself. */
    onPulledFar: (Float) -> Boolean,
    /** A finger rests on a page, and this says whether that did anything. */
    onHold: (Picked) -> Boolean,
    voice: Voice,
    panel: @Composable (Part) -> Unit,
) {
    val tap by rememberUpdatedState(onTap)
    val zoneOf by rememberUpdatedState(zone)
    val moved by rememberUpdatedState(onMoved)
    val pulledFar by rememberUpdatedState(onPulledFar)
    val hold by rememberUpdatedState(onHold)
    val next by rememberUpdatedState(ahead)
    val touch = LocalHapticFeedback.current
    val head = WindowInsets.displayCutout.getTop(LocalDensity.current)

    // Read what is on the screen and what comes next. Where a finger rests on the slider goes first, but only as sharp as a small picture has to be.
    LaunchedEffect(state, pictures) {
        snapshotFlow { listOf(state.wantKey, state.parts, state.sought, next()) }.distinctUntilChanged().collect {
            val sought = state.sought?.let { (chapter, part) -> state.smallTiles(chapter, part, high = 1.5 * state.width, SMALL) }.orEmpty()
            val after = next()?.let { state.tilesOf(it, Place.Start, screens = 1.5) }.orEmpty()
            pictures.want((sought + state.wantedTiles(ahead = 4.0, behind = 1.5) + after).distinct())
        }
    }
    // A page that turns out to be broken, or larger than it said, moves what is below it.
    LaunchedEffect(state) {
        snapshotFlow { state.parts.map { (it as? Part.OfPage)?.page?.note } }.collect { state.pageChanged() }
    }
    // The rest of a page that somebody sees the upper part of already.
    LaunchedEffect(state, pictures) {
        snapshotFlow { state.parts.mapNotNull { (it as? Part.OfPage)?.page?.file } }.distinctUntilChanged().collect { pictures.look() }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.isPulledFar }.collect { if (it) touch.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    }
    DisposableEffect(state) { onDispose { state.stop() } }

    val withPanels by remember(state) {
        derivedStateOf {
            state.partsInView(extraScreens = 1.0).mapNotNull { i ->
                val part = state.parts.getOrNull(i) ?: return@mapNotNull null
                if (part is Part.OfPage && (part.page.note.trouble == null && !part.page.isPart || part.page.isInGap)) null else i to part
            }
        }
    }
    // Only once the strip has come to rest, or somebody who listens would hear nothing but numbers.
    val placeNow by produceState<String?>(null, state) {
        var last: LoadedChapter? = null
        snapshotFlow { state.chapterInView()?.let { it to "${Math.round(state.partOf(it) * 100)} percent" } }.debounce(700).collect { now ->
            // Without a word between two chapters, 99 percent after 3 would say nothing.
            value = now?.let { (chapter, part) -> if (last == null || last === chapter) part else "${chapter.chapter.lowLabel()}, $part" }
            last = now?.first
        }
    }

    Layout(
        content = {
            for ((i, part) in withPanels) key(part) {
                Box(Modifier.layoutId(i)) { panel(part) }
            }
        },
        modifier = modifier
            .clipToBounds()
            .semantics {
                contentDescription = voice.chapter
                placeNow?.let { stateDescription = it }
                verticalScrollAxisRange = ScrollAxisRange({ state.offset.toFloat() }, { state.lowest.toFloat() })
                scrollBy { _, y -> state.scrollNow(y) != 0f }
                hasControls(voice)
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
                    onLetGo = { if (!state.isPulledFar || !pulledFar(-it.y)) state.letGo(it) },
                    onDown = {
                        way = Offset.Zero
                        state.touch(asksForMore = zoneOf(it, size) != null)
                    },
                    onTap = { tap(zoneOf(it, size)) },
                    onDoubleTap = {
                        onZoom()
                        state.toggleZoom(it)
                    },
                    mayZoom = { zoneOf(it, size) == null },
                    waits = waits,
                    keepsUpright = { state.zoom > 1f },
                    onHold = { at -> (state.picked(at.y)?.let(hold) == true).also { if (it) touch.performHapticFeedback(HapticFeedbackType.LongPress) } },
                )
            }
            .pointerInput(state) {
                // A mouse wheel, on a tablet or a Chromebook.
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        state.scrollNow(event.changes.sumOf { it.scrollDelta.y.toDouble() }.toFloat() * 64.dp.toPx())
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .drawBehind {
                drawPages(state, pictures)
                night(night)
            },
    ) { measurables, constraints ->
        val view = IntSize(constraints.maxWidth, constraints.maxHeight)
        val width = minOf(view.width, WIDEST.roundToPx())
        state.resize(view, width, head)
        val panels = measurables.map { measurable ->
            val i = measurable.layoutId as Int
            val part = state.parts.getOrNull(i)
            val overPage = part is Part.OfPage && part.page.note.size != null
            val placeable = measurable.measure(Constraints(minWidth = width, maxWidth = width))
            if (part != null && !overPage) state.measured(part, placeable.height)
            Triple(i, placeable, overPage)
        }
        val shown = state.parts
        layout(view.width, view.height) {
            for ((i, placeable, overPage) in panels) {
                if (i >= state.layout.count) continue
                // A note about a page that is there in part sits at the bottom of it.
                val y = if (overPage) state.bottom(i) - placeable.height * state.zoom else state.top(i)
                val isBetween = shown.getOrNull(i).let { it is Part.End || it is Part.Divider }
                placeable.placeWithLayer(state.left.toInt(), y.toInt()) {
                    // Beside the camera there would be half a line of it left. This is asked again before the panels are, so another part can be at this place by now, or none.
                    if (head > 0 && isBetween && state.parts === shown && i < state.layout.count) alpha = ((state.bottom(i) - head) / 16.dp.toPx()).coerceIn(0f, 1f)
                    scaleX = state.zoom
                    scaleY = state.zoom
                    transformOrigin = TransformOrigin(0f, 0f)
                }
            }
        }
    }
}

private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

private fun DrawScope.drawPages(state: StripState, pictures: Pictures) {
    pictures.arrived
    if (state.layout.count != state.parts.size) return
    val left = state.left
    val right = left + state.width * state.zoom
    for (i in state.partsInView()) {
        val page = (state.parts[i] as? Part.OfPage)?.page ?: continue
        val size = page.note.size ?: continue
        drawPage(page, size, left, right, Pictures.shrinkFor(size, state.width * state.zoom.toDouble()), pictures) { row ->
            state.edge(i, Tiles.edge(row, size.height, state.layout.heightOf(i)))
        }
    }
}

/** How sharp a small picture has to be, next to the strip itself. */
internal const val SMALL = 0.25f

/** What is at the place [progress] of [chapter], small. A card between the pages is only its color. */
internal fun DrawScope.drawSmall(state: StripState, chapter: LoadedChapter, progress: Double, pictures: Pictures) {
    pictures.arrived
    if (state.layout.count != state.parts.size || state.width == 0) return
    val scale = size.width / state.width
    val high = size.height / scale.toDouble()
    val start = state.topOfSmall(chapter, progress, high)
    for (i in state.layout.between(start, start + high)) {
        val page = (state.parts[i] as? Part.OfPage)?.page ?: continue
        val whole = page.note.size ?: continue
        drawPage(page, whole, 0f, size.width, Pictures.shrinkFor(whole, size.width.toDouble()), pictures) { row ->
            Math.round((state.layout.top(i) + Tiles.edge(row, whole.height, state.layout.heightOf(i)) - start) * scale).toFloat()
        }
    }
}

private val from = Rect()
private val to = Rect()

/** Draws the pieces of a page that are on the screen. [edgeAt] says where a row of the picture is. */
internal inline fun DrawScope.drawPage(page: Page, size: yomu.comic.ImageSize, left: Float, right: Float, shrink: Int, pictures: Pictures, edgeAt: (Int) -> Float) {
    for (tile in 0 until Tiles.count(size.height)) {
        val rows = Tiles.rows(tile, size.height)
        val top = edgeAt(rows.first)
        val bottom = edgeAt(rows.last + 1)
        if (bottom <= 0f || top >= this.size.height) continue
        val piece = pictures.get(Tile(page, tile, shrink))
        // Until it is there, the page is soft. Without a small copy only the dark around the pages is to be seen.
        if (piece != null) drawPiece(piece, left, top, right, bottom) else page.chapter.soft?.let { drawSoft(it, page.index, left, right, top..bottom, edgeAt(0)..edgeAt(size.height)) }
    }
}

private val shown = RectF()

/** What is at [part] of the screen of a page that reaches over [whole], out of the small copy of its chapter. */
@PublishedApi
internal fun DrawScope.drawSoft(copy: SoftCopy, page: Int, left: Float, right: Float, part: ClosedFloatingPointRange<Float>, whole: ClosedFloatingPointRange<Float>) {
    val rows = copy.rowsOf(page) ?: return
    val high = (whole.endInclusive - whole.start) / rows.count()
    drawIntoCanvas {
        val canvas = it.nativeCanvas
        canvas.save()
        canvas.clipRect(Math.round(left).toFloat(), part.start, Math.round(right).toFloat(), part.endInclusive)
        for (i in rows.first / SoftCopy.HIGH..rows.last / SoftCopy.HIGH) {
            val piece = copy.pieces.getOrNull(i) ?: continue
            val above = i * SoftCopy.HIGH
            val (first, after) = maxOf(rows.first, above) to minOf(rows.last + 1, above + SoftCopy.HIGH)
            shown.set(left, whole.start + (first - rows.first) * high, right, whole.start + (after - rows.first) * high)
            if (shown.bottom <= part.start || shown.top >= part.endInclusive) continue
            val scale = piece.height / copy.rowsIn(i).toFloat()
            from.set(0, ((first - above) * scale).toInt(), piece.width, Math.round((after - above) * scale))
            canvas.drawBitmap(piece, from, shown, smooth)
        }
        canvas.restore()
    }
}

@PublishedApi
internal fun DrawScope.drawPiece(picture: android.graphics.Bitmap, left: Float, top: Float, right: Float, bottom: Float) {
    from.set(0, 0, picture.width, picture.height)
    to.set(Math.round(left), top.toInt(), Math.round(right), bottom.toInt())
    drawIntoCanvas { it.nativeCanvas.drawBitmap(picture, from, to, smooth) }
}

/** Behind everything in the reader. */
internal val Black = Color(0xFF000000)
